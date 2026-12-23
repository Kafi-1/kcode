package com.kafi.iptv.data.auth

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/** Lightweight, provider-agnostic view of the signed-in user. */
data class AuthUser(
    val uid: String,
    val email: String?,
    val isAnonymous: Boolean,
    val displayName: String?
)

/**
 * Authentication facade. Email/guest sign-in always works via a local, offline
 * account store; Firebase is used opportunistically for cloud features (tier,
 * backup) and is required only for Google sign-in. Every Firebase call is
 * defensive so a placeholder config degrades to a friendly message, never a crash.
 */
class AuthRepository(private val context: Context) {

    private val local = LocalAuthStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Initializing Firebase reads app resources and persisted auth state, so it
    // is kept off the constructor/main-thread path and warmed up on IO instead.
    private val auth: FirebaseAuth? by lazy { runCatching { FirebaseAuth.getInstance() }.getOrNull() }

    private val _state = MutableStateFlow(initialUser())
    val authState: Flow<AuthUser?> = _state.asStateFlow()

    private val _cloudUid = MutableStateFlow<String?>(null)

    /**
     * Why the last Firebase (cloud) sign-in failed, or null when a cloud
     * session exists. Local sign-in never fails because of this — it only
     * disables cloud backup/tier until re-established.
     */
    private val _cloudError = MutableStateFlow<String?>(null)
    val cloudError: StateFlow<String?> = _cloudError.asStateFlow()

    /** Firebase uid used by cloud data (`accounts/`, `users/`); null without a cloud session. */
    val cloudUid: String? get() = _cloudUid.value

    init {
        scope.launch {
            val fb = auth ?: return@launch
            _cloudUid.value = runCatching { fb.currentUser?.uid }.getOrNull()
            fb.addAuthStateListener { fbAuth ->
                val cloudUser = runCatching { fbAuth.currentUser?.toAuthUser() }.getOrNull()
                _cloudUid.value = runCatching { fbAuth.currentUser?.uid }.getOrNull()
                _state.value = cloudUser ?: local.current()
            }
        }
    }

    /** True when a real Firebase project is available for Google sign-in / cloud. */
    val isConfigured: Boolean get() = cloudAvailable()

    val currentUser: AuthUser? get() = _state.value ?: local.current()

    // ---- sign-in methods ------------------------------------------------

    suspend fun signInAnonymously(): Result<AuthUser> {
        val user = local.signInGuest()
        _state.value = user
        // The local guest session is usable immediately; the cloud guest session
        // (account tier + backup) is established in the background so a slow or
        // unreachable network never blocks sign-in.
        scope.launch { syncGuestSession() }
        return Result.success(user)
    }

    private suspend fun syncGuestSession() {
        val cloudResult = runCatching { auth?.signInAnonymously()?.await() }
        val cloudUser = cloudResult.getOrNull()?.user
        if (cloudUser != null) {
            _cloudError.value = null
            _cloudUid.value = cloudUser.uid
            _state.value = cloudUser.toAuthUser()
        } else {
            _cloudError.value = if (!cloudAvailable()) {
                "Firebase isn't configured on this build."
            } else {
                readable(cloudResult.exceptionOrNull() ?: IllegalStateException("Cloud sign-in failed"))
            }
        }
    }

    suspend fun signInWithEmail(email: String, password: String): Result<AuthUser> {
        val e = email.trim()
        if (e.isBlank()) return fail("Enter your email address.")
        val localResult = withContext(Dispatchers.Default) { local.signIn(e, password) }
        if (localResult.isSuccess) {
            val localUser = localResult.getOrThrow()
            _state.value = localUser
            scope.launch { ensureCloudSession(e, password, localUser.displayName) }
            return localResult
        }
        if (cloudAvailable()) {
            return firebase { auth!!.signInWithEmailAndPassword(e, password).await().user!!.toAuthUser() }
                .onSuccess {
                    _cloudUid.value = it.uid
                    _state.value = it
                }
        }
        return localResult
    }

    suspend fun registerWithEmail(
        email: String,
        password: String,
        name: String? = null
    ): Result<AuthUser> {
        val e = email.trim()
        if (e.isBlank() || !e.contains("@")) return fail("Enter a valid email address.")
        if (password.length < 6) return fail("Password must be at least 6 characters.")
        val result = withContext(Dispatchers.Default) { local.register(e, password, name) }
        result.onSuccess { _state.value = it }
        if (result.isSuccess) scope.launch { ensureCloudSession(e, password, name) }
        return result
    }

    suspend fun sendPasswordReset(email: String): Result<Unit> {
        val e = email.trim()
        if (e.isBlank()) return Result.failure(IllegalStateException("Enter your email address."))
        if (!cloudAvailable()) {
            return Result.failure(
                IllegalStateException("Cloud isn't configured — this device-only account signs in with its existing password.")
            )
        }
        return firebaseUnit { auth!!.sendPasswordResetEmail(e).await() }
    }

    /** Links an anonymous account to email/password so progress is preserved. */
    suspend fun linkEmail(email: String, password: String, name: String? = null): Result<AuthUser> {
        val e = email.trim()
        if (e.isBlank() || !e.contains("@")) return fail("Enter a valid email address.")
        if (password.length < 6) return fail("Password must be at least 6 characters.")
        val result = withContext(Dispatchers.Default) { local.link(e, password, name) }
        result.onSuccess { _state.value = it }
        if (result.isSuccess) scope.launch { syncLinkToCloud(e, password, name) }
        return result
    }

    private suspend fun syncLinkToCloud(email: String, password: String, name: String?) {
        val linked = runCatching {
            val current = auth?.currentUser
            val cred = EmailAuthProvider.getCredential(email, password)
            when {
                current == null -> null
                current.isAnonymous -> current.linkWithCredential(cred).await().user
                current.email.equals(email, ignoreCase = true) -> current
                else -> null
            }
        }.getOrNull()
        if (linked != null) {
            _cloudError.value = null
            _cloudUid.value = linked.uid
            if (!name.isNullOrBlank() && linked.displayName.isNullOrBlank()) {
                runCatching {
                    linked.updateProfile(
                        UserProfileChangeRequest.Builder().setDisplayName(name.trim()).build()
                    ).await()
                }
            }
            _state.value = linked.toAuthUser()
        } else {
            ensureCloudSession(email, password, name)
        }
    }

    /**
     * Renames the signed-in account: local store first (always works), then
     * Firebase profile and the `accounts/{uid}` doc in the background.
     */
    suspend fun updateDisplayName(name: String): Result<AuthUser> {
        val clean = name.trim()
        if (clean.isEmpty()) return fail("Enter a name.")
        if (clean.length > 60) return fail("Name is too long (max 60 characters).")
        local.rename(clean)
        val updated = _state.value?.copy(displayName = clean)
            ?: currentUser?.copy(displayName = clean)
        if (updated != null) _state.value = updated
        scope.launch {
            runCatching {
                val user = auth?.currentUser ?: return@runCatching
                user.updateProfile(
                    UserProfileChangeRequest.Builder().setDisplayName(clean).build()
                ).await()
            }
        }
        return updated?.let { Result.success(it) }
            ?: fail("Sign in first to set a name.")
    }

    /**
     * Builds the interactive Google client, or null when the app has no Web OAuth
     * client id (google-services.json `oauth_client` is empty). Without one no ID
     * token can ever be issued, so callers should show a setup message instead.
     */
    fun googleSignInClient(context: Context): GoogleSignInClient? {
        val clientId = googleWebClientId(context) ?: return null
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(clientId)
            .requestEmail()
            .build()
        return GoogleSignIn.getClient(context, options)
    }

    /** Extracts a Google ID token from the sign-in activity result. */
    fun googleIdTokenFromResult(data: Intent?): Result<String> = try {
        val account = GoogleSignIn.getSignedInAccountFromIntent(data)
            .getResult(ApiException::class.java)
        val token = account?.idToken
        if (token.isNullOrBlank()) {
            Result.failure(
                IllegalStateException(
                    "Google returned no ID token — add a Web OAuth client in Firebase and regenerate google-services.json."
                )
            )
        } else {
            Result.success(token)
        }
    } catch (e: ApiException) {
        Result.failure(IllegalStateException(readable(e)))
    }

    /** Exchanges a Google ID token for a Firebase session (links anonymous accounts). */
    suspend fun signInWithGoogleIdToken(idToken: String): Result<AuthUser> {
        if (!cloudAvailable()) return fail("Google sign-in needs a Firebase project — add a real google-services.json.")
        return firebase {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            val user = auth!!.currentUser
            if (user != null && user.isAnonymous) {
                user.linkWithCredential(credential).await().user!!.toAuthUser()
            } else {
                auth!!.signInWithCredential(credential).await().user!!.toAuthUser()
            }
        }.onSuccess {
            _cloudUid.value = it.uid
            _state.value = it
        }
    }

    fun signOut() {
        local.signOut()
        runCatching { auth?.signOut() }
        runCatching {
            GoogleSignIn.getClient(
                context,
                GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
            ).signOut()
        }
        _cloudError.value = null
        _cloudUid.value = null
        _state.value = null
    }

    // ---- internals ------------------------------------------------------

    /**
     * Makes sure a Firebase session exists for an email that has already been
     * signed in locally — cloud backup, the account doc and the tier are all
     * keyed by the Firebase uid, so without this they silently no-op.
     */
    private suspend fun ensureCloudSession(
        email: String,
        password: String,
        name: String? = null
    ) {
        if (!cloudAvailable()) {
            _cloudError.value = "Firebase isn't configured on this build."
            return
        }
        val a = auth ?: return
        if (a.currentUser?.email.equals(email, ignoreCase = true)) {
            _cloudError.value = null
            _cloudUid.value = a.currentUser?.uid
            applyCloudName(a.currentUser, name)
            return
        }
        val signedIn = runCatching { a.signInWithEmailAndPassword(email, password).await() }
        if (signedIn.isSuccess) {
            _cloudError.value = null
            _cloudUid.value = a.currentUser?.uid
            applyCloudName(a.currentUser, name)
            return
        }
        // The local account may predate its Firebase counterpart (the old
        // register path ignored this error) — create the Firebase user now.
        val created = runCatching { a.createUserWithEmailAndPassword(email, password).await() }
        _cloudError.value = if (created.isSuccess) {
            _cloudUid.value = a.currentUser?.uid
            applyCloudName(a.currentUser, name)
            null
        } else {
            readable(
                created.exceptionOrNull() ?: signedIn.exceptionOrNull()
                    ?: IllegalStateException("Cloud sign-in failed")
            )
        }
    }

    private suspend fun applyCloudName(user: FirebaseUser?, name: String?) {
        if (user == null || name.isNullOrBlank() || !user.displayName.isNullOrBlank()) return
        runCatching {
            user.updateProfile(
                UserProfileChangeRequest.Builder().setDisplayName(name.trim()).build()
            ).await()
        }
    }

    private fun initialUser(): AuthUser? = local.current()

    private fun cloudAvailable(): Boolean =
        auth != null && runCatching { FirebaseApp.getApps(context).isNotEmpty() }.getOrDefault(false)

    /** Reads the auto-generated OAuth client id if the real config provides one. */
    private fun googleWebClientId(context: Context): String? {
        val id = context.resources.getIdentifier(
            "default_web_client_id", "string", context.packageName
        )
        return if (id != 0) context.getString(id) else null
    }

    private fun fail(message: String): Result<AuthUser> =
        Result.failure(IllegalStateException(message))

    private inline fun firebase(block: () -> AuthUser): Result<AuthUser> = try {
        if (!cloudAvailable()) error("Firebase is not configured (placeholder google-services.json)")
        Result.success(block())
    } catch (e: Exception) {
        Result.failure(IllegalStateException(readable(e)))
    }

    private inline fun firebaseUnit(block: () -> Unit): Result<Unit> = try {
        if (!cloudAvailable()) error("Firebase is not configured")
        Result.success(block())
    } catch (e: Exception) {
        Result.failure(IllegalStateException(readable(e)))
    }

    /** Turns Firebase/Google error codes into actionable messages for the UI. */
    private fun readable(e: Throwable): String = when (e) {
        is FirebaseAuthException -> when (e.errorCode) {
            "operation-not-allowed" ->
                "This sign-in method is disabled. Firebase Console → Authentication → Sign-in method: enable Email/Password and Google."
            "invalid-email" -> "That email address is not valid."
            "user-not-found" -> "No account exists for that email."
            "wrong-password", "invalid-credential", "invalid-login-credentials" ->
                "Wrong email or password."
            "email-already-in-use" -> "That email is already registered — use Sign in instead."
            "weak-password" -> "Password must be at least 6 characters."
            "network-request-failed" -> "Network error — check your internet connection."
            "too-many-requests" -> "Too many attempts — wait a moment and try again."
            "api-key-not-valid", "invalid-api-key" ->
                "Firebase API key rejected — check the API key restrictions and this app's SHA-1 in Google Cloud."
            "firebase-app-check-token-is-invalid", "app-check-token-request-failed" ->
                "App Check blocked this request — register the debug token or turn off App Check enforcement in Firebase Console while testing."
            "user-disabled" -> "This account has been disabled."
            else -> "Auth error (${e.errorCode}): ${e.message}"
        }
        is ApiException -> when (e.statusCode) {
            10 -> "Google sign-in misconfigured (DEVELOPER_ERROR) — add this app's SHA-1 + a Web OAuth client in Firebase Console, then rebuild."
            7, 8 -> "Network error during Google sign-in."
            12500 -> "Google sign-in failed — verify the SHA-1 and OAuth client in Firebase."
            12501 -> "Google sign-in cancelled."
            else -> "Google sign-in failed (code ${e.statusCode})."
        }
        else -> e.message ?: "Auth failed"
    }

    private fun FirebaseUser.toAuthUser() =
        AuthUser(uid = uid, email = email, isAnonymous = isAnonymous, displayName = displayName)
}
