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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val auth: FirebaseAuth? = runCatching { FirebaseAuth.getInstance() }.getOrNull()

    private val _state = MutableStateFlow(initialUser())
    val authState: Flow<AuthUser?> = _state.asStateFlow()

    init {
        auth?.addAuthStateListener { fbAuth ->
            _state.value = fbAuth.currentUser?.toAuthUser() ?: local.current()
        }
    }

    /** True when a real Firebase project is available for Google sign-in / cloud. */
    val isConfigured: Boolean get() = cloudAvailable()

    val currentUser: AuthUser? get() = auth?.currentUser?.toAuthUser() ?: local.current()

    // ---- sign-in methods ------------------------------------------------

    suspend fun signInAnonymously(): Result<AuthUser> {
        val user = local.signInGuest()
        _state.value = user
        // Best-effort: a cloud guest session enables the account tier + backup.
        runCatching { auth?.signInAnonymously()?.await() }
        return Result.success(user)
    }

    suspend fun signInWithEmail(email: String, password: String): Result<AuthUser> {
        val e = email.trim()
        if (e.isBlank()) return fail("Enter your email address.")
        val localResult = local.signIn(e, password)
        if (localResult.isSuccess) {
            _state.value = localResult.getOrThrow()
            runCatching { auth?.signInWithEmailAndPassword(e, password)?.await() }
            return localResult
        }
        if (cloudAvailable()) {
            return firebase { auth!!.signInWithEmailAndPassword(e, password).await().user!!.toAuthUser() }
                .onSuccess { _state.value = it }
        }
        return localResult
    }

    suspend fun registerWithEmail(email: String, password: String): Result<AuthUser> {
        val e = email.trim()
        if (e.isBlank() || !e.contains("@")) return fail("Enter a valid email address.")
        if (password.length < 6) return fail("Password must be at least 6 characters.")
        val result = local.register(e, password)
        result.onSuccess { _state.value = it }
        if (result.isSuccess) runCatching { auth?.createUserWithEmailAndPassword(e, password)?.await() }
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
    suspend fun linkEmail(email: String, password: String): Result<AuthUser> {
        val e = email.trim()
        if (e.isBlank() || !e.contains("@")) return fail("Enter a valid email address.")
        if (password.length < 6) return fail("Password must be at least 6 characters.")
        val result = local.link(e, password)
        result.onSuccess { _state.value = it }
        if (result.isSuccess && cloudAvailable()) {
            runCatching {
                val user = auth!!.currentUser
                val cred = EmailAuthProvider.getCredential(e, password)
                if (user != null && user.isAnonymous) user.linkWithCredential(cred).await()
            }
        }
        return result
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
        }.onSuccess { _state.value = it }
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
        _state.value = null
    }

    // ---- internals ------------------------------------------------------

    private fun initialUser(): AuthUser? =
        runCatching { auth?.currentUser?.toAuthUser() }.getOrNull() ?: local.current()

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
