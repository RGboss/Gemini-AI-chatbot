package com.orbit.chatbot.data

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.orbit.chatbot.security.KeystoreCryptoHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import java.security.SecureRandom

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "orbit_settings")

class SettingsRepository(private val context: Context) {

    companion object {
        val KEY_MY_GEMINI = stringPreferencesKey("my_gemini_api_key")
        val KEY_SELECTED_MODEL = stringPreferencesKey("selected_model")
        val KEY_GATEWAY_URL = stringPreferencesKey("gateway_url")
        val KEY_ACCOUNT_EMAIL = stringPreferencesKey("account_email")
        val KEY_ACCOUNT_PASSWORD_HASH = stringPreferencesKey("account_password_hash")
        val KEY_ACCOUNT_SALT = stringPreferencesKey("account_salt")
        val KEY_SIGNED_IN = booleanPreferencesKey("account_signed_in")

        const val DEFAULT_MY_GEMINI_KEY = ""
        const val DEFAULT_MODEL = "gemini-3.5-flash"
        const val DEFAULT_GATEWAY_URL = "http://192.168.29.94:8081"
        private const val ENCRYPTION_PREFIX = "enc:v1:"
        private val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }

    private val crypto = KeystoreCryptoHelper()

    private fun encryptValue(value: String): String {
        if (value.isBlank()) return ""
        return ENCRYPTION_PREFIX + crypto.encrypt(value)
    }

    private fun decryptValue(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        if (!value.startsWith(ENCRYPTION_PREFIX)) return value
        return try {
            crypto.decrypt(value.removePrefix(ENCRYPTION_PREFIX))
        } catch (e: Exception) {
            ""
        }
    }

    private fun hashPassword(password: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt.toByteArray(Charsets.UTF_8))
        val hashed = digest.digest(password.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(hashed, Base64.NO_WRAP)
    }

    private fun generateSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    val myGeminiKeyFlow: Flow<String> = context.dataStore.data.map { prefs ->
        decryptValue(prefs[KEY_MY_GEMINI] ?: DEFAULT_MY_GEMINI_KEY)
    }

    val selectedModelFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_SELECTED_MODEL] ?: DEFAULT_MODEL
    }

    val gatewayUrlFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_GATEWAY_URL] ?: DEFAULT_GATEWAY_URL
    }

    val accountEmailFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_ACCOUNT_EMAIL] ?: ""
    }

    val isSignedInFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_SIGNED_IN] ?: false
    }

    suspend fun saveMyGeminiKey(key: String) {
        context.dataStore.edit { it[KEY_MY_GEMINI] = encryptValue(key) }
    }

    suspend fun saveSelectedModel(model: String) {
        context.dataStore.edit { it[KEY_SELECTED_MODEL] = model }
    }

    suspend fun createAccount(email: String, password: String): String? {
        val normalizedEmail = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(normalizedEmail)) {
            return "Please enter a valid email address."
        }
        if (password.length < 6) {
            return "Password must be at least 6 characters."
        }
        val prefs = context.dataStore.data.first()
        if (!prefs[KEY_ACCOUNT_EMAIL].isNullOrBlank()) {
            return "An account already exists on this device. Please sign in instead."
        }
        val salt = generateSalt()
        val hash = hashPassword(password, salt)
        context.dataStore.edit {
            it[KEY_ACCOUNT_EMAIL] = normalizedEmail
            it[KEY_ACCOUNT_SALT] = salt
            it[KEY_ACCOUNT_PASSWORD_HASH] = hash
            it[KEY_SIGNED_IN] = true
        }
        return null
    }

    suspend fun signIn(email: String, password: String): String? {
        val normalizedEmail = email.trim().lowercase()
        if (normalizedEmail.isEmpty() || password.isEmpty()) {
            return "Please enter your email and password."
        }
        val prefs = context.dataStore.data.first()
        val storedEmail = prefs[KEY_ACCOUNT_EMAIL].orEmpty()
        if (storedEmail.isBlank()) {
            return "No account found yet. Switch to Create Account to get started."
        }
        if (normalizedEmail != storedEmail) {
            return "That email doesn't match our records."
        }
        val salt = prefs[KEY_ACCOUNT_SALT].orEmpty()
        val storedHash = prefs[KEY_ACCOUNT_PASSWORD_HASH].orEmpty()
        val enteredHash = hashPassword(password, salt)
        if (!MessageDigest.isEqual(
                storedHash.toByteArray(Charsets.UTF_8),
                enteredHash.toByteArray(Charsets.UTF_8)
            )
        ) {
            return "Incorrect password. Please try again."
        }
        context.dataStore.edit { it[KEY_SIGNED_IN] = true }
        return null
    }

    suspend fun signOut() {
        context.dataStore.edit { it[KEY_SIGNED_IN] = false }
    }
}
