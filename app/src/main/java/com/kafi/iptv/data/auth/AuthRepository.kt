package com.kafi.iptv.data.auth

import android.app.Activity
import android.content.Context
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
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

    suspend fun signInWithGoogle(activity: Activity): Result<AuthUser> = firebase {
        val clientId = googleWebClientId(activity)
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .apply { if (!clientId.isNullOrBlank()) requestIdToken(clientId) }
            .requestEmail()
            .build()
        val client = GoogleSignIn.getClient(activity, options)
        val account = client.silentSignIn().await()
        val idToken = account?.idToken ?: error("Google sign-in returned no ID token")
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val user = auth!!.currentUser
        if (user != null && user.isAnonymous) {
            user.linkWithCredential(credential).await().user!!.toAuthUser()
        } else {
            auth.signInWithCredential(credential).await().user!!.toAuthUser()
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

    private inline fun firebase(block: () -> AuthUser?): Result<AuthUser> = runCatching {
        if (auth == null || FirebaseApp.getApps(context).isEmpty()) {
            error("Firebase is not configured (placeholder google-services.json)")
        }
        block() ?: error("No user returned")
    }

    private inline fun firebaseUnit(block: () -> Unit): Result<Unit> = runCatching {
        if (auth == null) error("Firebase is not configured")
        block()
    }

    private fun FirebaseUser.toAuthUser() =
        AuthUser(uid = uid, email = email, isAnonymous = isAnonymous, displayName = displayName)
}