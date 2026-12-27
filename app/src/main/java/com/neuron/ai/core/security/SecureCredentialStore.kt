package com.neuron.ai.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.neuron.ai.core.log.Logger

/**
 * Storage for secrets (API keys, tokens). Implementations must never write
 * credentials to normal preferences, databases, or logs.
 */
interface SecureCredentialStore {
    fun put(key: String, value: String)
    fun get(key: String): String?
    fun remove(key: String)
    fun clear()
}

/** Non-persisting fallback used only when hardware-backed encryption is unavailable. */
class InMemorySecureCredentialStore : SecureCredentialStore {

    private val values = mutableMapOf<String, String>()

    @Synchronized
    override fun put(key: String, value: String) {
        values[key] = value
    }

    @Synchronized
    override fun get(key: String): String? = values[key]

    @Synchronized
    override fun remove(key: String) {
        values.remove(key)
    }

    @Synchronized
    override fun clear() {
        values.clear()
    }
}

/**
 * Chooses the best available secure store. If the Android Keystore-backed
 * implementation cannot be created (rare device issues), it degrades to an
 * in-memory store and logs a warning — never crashes, never downgrades to
 * plain-text persistence.
 */
object SecureCredentialStoreFactory {

    fun create(context: Context, logger: Logger): SecureCredentialStore = try {
        AndroidEncryptedCredentialStore(context.applicationContext, logger)
    } catch (t: Throwable) {
        logger.w("SecureStore", "Encrypted store unavailable, using in-memory fallback", t)
        InMemorySecureCredentialStore()
    }
}

private class AndroidEncryptedCredentialStore(
    private val context: Context,
    private val logger: Logger
) : SecureCredentialStore {

    private val fallback by lazy { InMemorySecureCredentialStore() }
    private val initLock = Any()
    @Volatile
    private var cachedPrefs: SharedPreferences? = null
    @Volatile
    var isDegradedInMemory: Boolean = false
        private set

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun getOrInitPrefs(): SharedPreferences? {
        cachedPrefs?.let { return it }
        return synchronized(initLock) {
            cachedPrefs?.let { return@synchronized it }
            try {
                createEncryptedPrefs().also {
                    cachedPrefs = it
                    isDegradedInMemory = false
                }
            } catch (firstErr: Throwable) {
                logger.w("SecureStore", "Encrypted store init failed; attempting recovery", firstErr)
                runCatching { context.deleteSharedPreferences(FILE_NAME) }
                try {
                    createEncryptedPrefs().also {
                        cachedPrefs = it
                        isDegradedInMemory = false
                    }
                } catch (secondErr: Throwable) {
                    isDegradedInMemory = true
                    logger.e("SecureStore", "Encrypted store unavailable after recovery; using volatile memory", secondErr)
                    null
                }
            }
        }
    }

    override fun put(key: String, value: String) {
        val prefs = getOrInitPrefs()
        if (prefs != null) prefs.edit().putString(key, value).apply()
        else fallback.put(key, value)
    }

    override fun get(key: String): String? =
        getOrInitPrefs()?.getString(key, null) ?: fallback.get(key)

    override fun remove(key: String) {
        val prefs = getOrInitPrefs()
        if (prefs != null) prefs.edit().remove(key).apply()
        else fallback.remove(key)
    }

    override fun clear() {
        val prefs = getOrInitPrefs()
        if (prefs != null) prefs.edit().clear().apply()
        else fallback.clear()
    }

    private companion object {
        const val FILE_NAME = "neuron_secure_prefs"
    }
}
