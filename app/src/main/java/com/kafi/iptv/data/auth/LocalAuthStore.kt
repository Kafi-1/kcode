package com.kafi.iptv.data.auth

import android.content.Context
import android.util.Base64
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Offline account store so sign-in works even when Firebase is not configured.
 * Passwords are kept only as salted PBKDF2 hashes in app-private preferences;
 * nothing is uploaded and no plaintext password is ever persisted.
 */
class LocalAuthStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The signed-in local user, if any. */
    fun current(): AuthUser? {
        val uid = prefs.getString(KEY_UID, null) ?: return null
        val email = prefs.getString(KEY_EMAIL, null)
        val anonymous = prefs.getBoolean(KEY_ANON, false)
        return AuthUser(uid = uid, email = email, isAnonymous = anonymous, displayName = null)
    }

    fun signInGuest(): AuthUser {
        val uid = "local-guest-" + randomToken()
        save(uid, null, anonymous = true)
        return AuthUser(uid, null, true, null)
    }

    fun register(email: String, password: String): Result<AuthUser> {
        val key = email.trim().lowercase()
        if (prefs.contains(acctKey(key))) {
            return Result.failure(IllegalStateException("That email is already registered — use Sign in instead."))
        }
        val salt = newSalt()
        prefs.edit()
            .putString(acctKey(key), salt + ":" + hash(password, salt))
            .putString(emailKey(key), email.trim())
            .apply()
        val uid = "local-$key"
        save(uid, email.trim(), anonymous = false)
        return Result.success(AuthUser(uid, email.trim(), false, null))
    }

    fun signIn(email: String, password: String): Result<AuthUser> {
        val key = email.trim().lowercase()
        val stored = prefs.getString(acctKey(key), null)
            ?: return Result.failure(IllegalStateException("No account exists for that email — register first."))
        val salt = stored.substringBefore(':')
        val expected = stored.substringAfter(':', "")
        if (hash(password, salt) != expected) {
            return Result.failure(IllegalStateException("Wrong email or password."))
        }
        val display = prefs.getString(emailKey(key), email.trim()) ?: email.trim()
        val uid = "local-$key"
        save(uid, display, anonymous = false)
        return Result.success(AuthUser(uid, display, false, null))
    }

    /** Upgrades the current guest session to an email/password account. */
    fun link(email: String, password: String): Result<AuthUser> = register(email, password)

    fun signOut() {
        prefs.edit().remove(KEY_UID).remove(KEY_EMAIL).remove(KEY_ANON).apply()
    }

    private fun save(uid: String, email: String?, anonymous: Boolean) {
        prefs.edit()
            .putString(KEY_UID, uid)
            .putString(KEY_EMAIL, email)
            .putBoolean(KEY_ANON, anonymous)
            .apply()
    }

    private fun newSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun hash(password: String, salt: String): String {
        val spec = PBEKeySpec(password.toCharArray(), Base64.decode(salt, Base64.NO_WRAP), 12000, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec)
        return Base64.encodeToString(key.encoded, Base64.NO_WRAP)
    }

    private fun randomToken(): String {
        val bytes = ByteArray(9)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP).trimEnd('=')
    }

    private fun acctKey(email: String) = "acct_$email"
    private fun emailKey(email: String) = "email_$email"

    private companion object {
        const val PREFS = "kafi_local_auth"
        const val KEY_UID = "session_uid"
        const val KEY_EMAIL = "session_email"
        const val KEY_ANON = "session_anon"
    }
}
