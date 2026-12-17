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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/** Lightweight, provider-agnostic view of the signed-in user. */
data class AuthUser(
    val uid: String,
    val email: String?,
    val isAnonymous: Boolean,
    val displayName: String?
)

/**
 * Wraps FirebaseAuth. Every entry point is defensive: when the app is built with
 * the placeholder google-services.json (or Firebase cannot initialize), calls
 * fail with a readable error instead of crashing the UI.
 */
class AuthRepository(private val context: Context) {

    private val auth: FirebaseAuth? = runCatching { FirebaseAuth.getInstance() }.getOrNull()

    val isConfigured: Boolean get() = auth != null

    val currentUser: AuthUser? get() = auth?.currentUser?.toAuthUser()

    /** Emits on every sign-in/out. Never emits when Firebase is unavailable. */
    val authState: Flow<AuthUser?> = callbackFlow {
        val a = auth
        if (a == null) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.toAuthUser()) }
        a.addAuthStateListener(listener)
        awaitClose { a.removeAuthStateListener(listener) }
    }

    suspend fun signInAnonymously(): Result<AuthUser> = firebase {
        auth!!.signInAnonymously().await().user?.toAuthUser()
            ?: error("Anonymous sign-in returned no user")
    }

    suspend fun signInWithEmail(email: String, password: String): Result<AuthUser> = firebase {
        auth!!.signInWithEmailAndPassword(email.trim(), password).await().user!!.toAuthUser()
    }

    suspend fun registerWithEmail(email: String, password: String): Result<AuthUser> = firebase {
        auth!!.createUserWithEmailAndPassword(email.trim(), password).await().user!!.toAuthUser()
    }

    suspend fun sendPasswordReset(email: String): Result<Unit> = firebaseUnit {
        auth!!.sendPasswordResetEmail(email.trim()).await()
    }

    /** Links an anonymous account to email/password so progress is preserved. */
    suspend fun linkEmail(email: String, password: String): Result<AuthUser> = firebase {
        val user = auth!!.currentUser ?: error("Not signed in")
        val cred = EmailAuthProvider.getCredential(email.trim(), password)
        user.linkWithCredential(cred).await().user!!.toAuthUser()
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
    suspend fun signInWithGoogleIdToken(idToken: String): Result<AuthUser> = firebase {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val user = auth!!.currentUser
        if (user != null && user.isAnonymous) {
            user.linkWithCredential(credential).await().user!!.toAuthUser()
        } else {
            auth!!.signInWithCredential(credential).await().user!!.toAuthUser()
        }
    }

    fun signOut() {
        runCatching { auth?.signOut() }
        runCatching {
            GoogleSignIn.getClient(
                context,
                GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
            ).signOut()
        }
    }

    /** Reads the auto-generated OAuth client id if the real config provides one. */
    private fun googleWebClientId(context: Context): String? {
        val id = context.resources.getIdentifier(
            "default_web_client_id", "string", context.packageName
        )
        return if (id != 0) context.getString(id) else null
    }

    private inline fun firebase(block: () -> AuthUser?): Result<AuthUser> = try {
        if (auth == null || FirebaseApp.getApps(context).isEmpty()) {
            error("Firebase is not configured (placeholder google-services.json)")
        }
        Result.success(block() ?: error("No user returned"))
    } catch (e: Exception) {
        Result.failure(IllegalStateException(readable(e)))
    }

    private inline fun firebaseUnit(block: () -> Unit): Result<Unit> = try {
        if (auth == null) error("Firebase is not configured")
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