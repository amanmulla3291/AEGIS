package com.aegis.bastion.data

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aegis.bastion.BuildConfig
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.settingsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "aegis_connection")

/** Polling cadence offered in Settings. [seconds] == 0 means paused. */
enum class PollInterval(val seconds: Int, val label: String) {
    TWO(2, "2s"),
    THREE(3, "3s"),
    FIVE(5, "5s"),
    TEN(10, "10s"),
    PAUSED(0, "Paused");

    companion object {
        fun fromSeconds(value: Int): PollInterval =
            entries.firstOrNull { it.seconds == value } ?: THREE
    }
}

data class ConnectionSettings(
    val baseUrl: String,
    val token: String,
    val pollInterval: PollInterval,
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank()

    /** Retrofit requires a trailing slash on the base URL. */
    val normalizedBaseUrl: String
        get() = baseUrl.trim().let { if (it.endsWith("/")) it else "$it/" }
}

/**
 * Connection settings on DataStore. The Bearer token is sealed with a Tink AEAD
 * whose keyset is wrapped by an Android Keystore master key, so it is never at
 * rest in plain text and never touches the main thread.
 */
class TokenStore(private val context: Context) {

    private val keyBaseUrl = stringPreferencesKey("base_url")
    private val keyTokenCipher = stringPreferencesKey("token_cipher")
    private val keyPollSeconds = intPreferencesKey("poll_seconds")

    private val aeadLock = Any()
    @Volatile private var cachedAead: Aead? = null

    // AndroidKeysetManager is the supported Keystore-wrapped path on Tink for
    // Android; it carries a deprecation warning on recent Tink releases.
    @Suppress("DEPRECATION")
    private fun aead(): Aead = cachedAead ?: synchronized(aeadLock) {
        cachedAead ?: run {
            AeadConfig.register()
            val handle = AndroidKeysetManager.Builder()
                .withSharedPref(context, KEYSET_NAME, KEYSET_PREF_FILE)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
            handle.getPrimitive(Aead::class.java).also { cachedAead = it }
        }
    }

    private fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val bytes = aead().encrypt(plain.toByteArray(Charsets.UTF_8), ASSOCIATED_DATA)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun decrypt(cipher: String): String {
        if (cipher.isEmpty()) return ""
        return runCatching {
            val bytes = Base64.decode(cipher, Base64.NO_WRAP)
            String(aead().decrypt(bytes, ASSOCIATED_DATA), Charsets.UTF_8)
        }.getOrDefault("")
    }

    val settings: Flow<ConnectionSettings> = context.settingsDataStore.data.map { prefs ->
        ConnectionSettings(
            baseUrl = prefs[keyBaseUrl] ?: BuildConfig.DEFAULT_BASE_URL,
            token = decrypt(prefs[keyTokenCipher].orEmpty()),
            pollInterval = PollInterval.fromSeconds(prefs[keyPollSeconds] ?: 3),
        )
    }

    suspend fun current(): ConnectionSettings = settings.first()

    suspend fun save(baseUrl: String, token: String, interval: PollInterval) =
        withContext(Dispatchers.IO) {
            val cipher = encrypt(token)
            context.settingsDataStore.edit { prefs ->
                prefs[keyBaseUrl] = baseUrl.trim()
                prefs[keyTokenCipher] = cipher
                prefs[keyPollSeconds] = interval.seconds
            }
            Unit
        }

    suspend fun setPollInterval(interval: PollInterval) = withContext(Dispatchers.IO) {
        context.settingsDataStore.edit { it[keyPollSeconds] = interval.seconds }
        Unit
    }

    private companion object {
        const val KEYSET_NAME = "aegis_token_keyset"
        const val KEYSET_PREF_FILE = "aegis_tink_keyset"
        const val MASTER_KEY_URI = "android-keystore://aegis_master_key"
        val ASSOCIATED_DATA = "aegis.bearer".toByteArray(Charsets.UTF_8)
    }
}
