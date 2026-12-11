package com.horus.audiocompanion.media.iptv

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

data class StoredIptvCredentials(
    val m3uUrl: String = "",
    val xtreamServerUrl: String = "",
    val xtreamUsername: String = "",
    val xtreamPassword: String = "",
    val customUserAgent: String = DEFAULT_IPTV_USER_AGENT,
) {
    fun toXtreamConfig(): HorusXtreamConfig = HorusXtreamConfig(
        serverUrl = xtreamServerUrl,
        username = xtreamUsername,
        password = xtreamPassword,
    )

    /** Safe non-sensitive diagnostic summary — NEVER exposes username, password, or tokenized URLs. */
    fun redactedSummary(): String {
        val host = xtreamServerUrl.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore('?')
            .ifBlank { "<unset>" }
        val hasCreds = xtreamUsername.isNotBlank() && xtreamPassword.isNotBlank()
        return "Xtream(host=$host, credentials=${if (hasCreds) "[ENCRYPTED]" else "[EMPTY]"})"
    }

    companion object {
        const val DEFAULT_IPTV_USER_AGENT = "HORUS-Audio-Suite/10.1.0 (Android; Media3)"
    }
}

interface IptvCredentialStore {
    fun load(): StoredIptvCredentials
    fun save(credentials: StoredIptvCredentials)
    fun clear()
}

/**
 * Hardware/Keystore-backed credential vault using AndroidX `EncryptedSharedPreferences`
 * (AES-256-SIV key encryption + AES-256-GCM value encryption).
 * Zero credential logging is enforced across all methods.
 */
class EncryptedIptvCredentialStore(context: Context) : IptvCredentialStore {
    companion object {
        private const val PREFS_FILE = "horus_iptv_credentials_encrypted"
        private const val KEY_M3U_URL = "m3u_url"
        private const val KEY_XTREAM_SERVER = "xtream_server_url"
        private const val KEY_XTREAM_USER = "xtream_username"
        private const val KEY_XTREAM_PASS = "xtream_password"
        private const val KEY_USER_AGENT = "custom_user_agent"
    }

    private val encryptedPrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun load(): StoredIptvCredentials = runCatching {
        StoredIptvCredentials(
            m3uUrl = encryptedPrefs.getString(KEY_M3U_URL, "").orEmpty(),
            xtreamServerUrl = encryptedPrefs.getString(KEY_XTREAM_SERVER, "").orEmpty(),
            xtreamUsername = encryptedPrefs.getString(KEY_XTREAM_USER, "").orEmpty(),
            xtreamPassword = encryptedPrefs.getString(KEY_XTREAM_PASS, "").orEmpty(),
            customUserAgent = encryptedPrefs.getString(KEY_USER_AGENT, StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT)
                ?.ifBlank { StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT }
                ?: StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
        )
    }.getOrDefault(StoredIptvCredentials())

    override fun save(credentials: StoredIptvCredentials) {
        val safeM3u = credentials.m3uUrl.trim().takeIf { it.isEmpty() || HorusIptvParser.isSafeStreamUrl(it) }.orEmpty()
        val safeServer = credentials.xtreamServerUrl.trim().takeIf { it.isEmpty() || HorusIptvParser.isSafeStreamUrl(it) }.orEmpty()
        val safeUa = credentials.customUserAgent.trim()
            .filter { it.code >= 0x20 && it.code != 0x7F }
            .take(180)
            .ifBlank { StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT }
        runCatching {
            encryptedPrefs.edit()
                .putString(KEY_M3U_URL, safeM3u)
                .putString(KEY_XTREAM_SERVER, safeServer)
                .putString(KEY_XTREAM_USER, credentials.xtreamUsername.trim())
                .putString(KEY_XTREAM_PASS, credentials.xtreamPassword)
                .putString(KEY_USER_AGENT, safeUa)
                .apply()
        }
    }

    override fun clear() {
        runCatching { encryptedPrefs.edit().clear().apply() }
    }
}

/**
 * Pure JVM test double for [IptvCredentialStore].
 */
class InMemoryIptvCredentialStore(
    initial: StoredIptvCredentials = StoredIptvCredentials(),
) : IptvCredentialStore {
    private var current = initial
    override fun load(): StoredIptvCredentials = current
    override fun save(credentials: StoredIptvCredentials) {
        current = credentials
    }
    override fun clear() {
        current = StoredIptvCredentials()
    }
}
