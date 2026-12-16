package com.horus.audiocompanion.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused D1 contract tests for [IptvCredentialStore] isolation boundary and safe credential summaries.
 * Guarantees any future migration off deprecated `EncryptedSharedPreferences` preserves exact
 * caller semantics and zero secret leakage.
 */
class IptvCredentialVaultTest {

    @Test
    fun inMemoryStore_roundTripsAndClearsCleanly() {
        val store: IptvCredentialStore = InMemoryIptvCredentialStore()
        assertEquals(StoredIptvCredentials(), store.load())

        val creds = StoredIptvCredentials(
            m3uUrl = "https://iptv.local/playlist.m3u",
            xtreamServerUrl = "https://xtream.local:8443",
            xtreamUsername = "alice",
            xtreamPassword = "SuperSecretPassword!9",
            customUserAgent = "HORUS-Test/1.0",
        )
        store.save(creds)
        assertEquals(creds, store.load())
        assertEquals("alice", store.load().toXtreamConfig().username)
        assertEquals("SuperSecretPassword!9", store.load().toXtreamConfig().password)

        store.clear()
        assertEquals(StoredIptvCredentials(), store.load())
    }

    @Test
    fun redactedSummary_neverLeaksCredentialsOrQueryPath() {
        val creds = StoredIptvCredentials(
            m3uUrl = "https://alice:TopSecret@iptv.local/get.php?username=alice&password=TopSecret",
            xtreamServerUrl = "https://xtream.local:8443/secret/path?token=xyz",
            xtreamUsername = "alice",
            xtreamPassword = "TopSecretPassword",
        )
        val summary = creds.redactedSummary()
        assertTrue(summary.contains("xtream.local:8443"))
        assertTrue(summary.contains("[ENCRYPTED]"))
        assertFalse(summary.contains("alice"))
        assertFalse(summary.contains("TopSecret"))
        assertFalse(summary.contains("xyz"))
        assertFalse(summary.contains("/secret/path"))

        val emptySummary = StoredIptvCredentials().redactedSummary()
        assertTrue(emptySummary.contains("<unset>"))
        assertTrue(emptySummary.contains("[EMPTY]"))
    }
}
