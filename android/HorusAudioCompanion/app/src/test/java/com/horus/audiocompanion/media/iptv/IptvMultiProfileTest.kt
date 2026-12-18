package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvMultiProfileTest {
    @Test
    fun multiProfileStore_keepsProfilesIndependentSupportsSwitchRenameDeleteAndSearch() = runBlocking {
        val store = InMemoryIptvProfileStore()

        val p1 = IptvPlaylistProfileEntity(
            id = "m3u_provider_a",
            displayName = "Provider A",
            sourceType = IptvProfileSourceType.M3U_URL.name,
            sourceUriOrUrl = "https://example.com/a.m3u",
            credentialRef = null,
            importedAtMs = 1000L,
            lastRefreshedAtMs = 1000L,
            lastSyncSuccessAtMs = 1000L,
            channelCount = 2,
            categoryCount = 1,
            enabled = true,
            isDefault = true,
        )
        val p2 = IptvPlaylistProfileEntity(
            id = "xtream_provider_b",
            displayName = "Provider B",
            sourceType = IptvProfileSourceType.XTREAM.name,
            sourceUriOrUrl = "https://xtream.example.org",
            credentialRef = "xtream_provider_b",
            importedAtMs = 2000L,
            lastRefreshedAtMs = 2000L,
            lastSyncSuccessAtMs = 2000L,
            channelCount = 1,
            categoryCount = 1,
            enabled = true,
            isDefault = false,
        )

        store.upsertProfile(p1)
        store.upsertProfile(p2)

        store.replaceProfileChannels(
            p1.id,
            listOf(
                HorusIptvChannel("a1", "News One", "News", "https://a.example/1.m3u8"),
                HorusIptvChannel("a2", "Sports HD", "Sports", "https://a.example/2.m3u8"),
            ),
        )
        store.replaceProfileChannels(
            p2.id,
            listOf(
                HorusIptvChannel("b1", "News One", "Live", "https://b.example/1.m3u8"),
            ),
        )

        // Independent channel association even when channel names match
        assertEquals(2, store.getChannelsForProfile(p1.id).size)
        assertEquals(1, store.getChannelsForProfile(p2.id).size)

        // Cross-profile search returns matches from both enabled profiles
        val searchHits = store.searchAcrossEnabledProfiles("News")
        assertEquals(2, searchHits.size)

        // Rename & switch default
        store.renameProfile(p2.id, "My Xtream")
        store.setDefaultProfile(p2.id)
        val profiles = store.getAllProfiles()
        assertEquals(p2.id, profiles.first().id)
        assertEquals("My Xtream", profiles.first().displayName)

        // Disable p1 excludes it from enabled search
        store.setProfileEnabled(p1.id, false)
        assertEquals(1, store.searchAcrossEnabledProfiles("News").size)

        // Delete p1 leaves p2 intact
        store.deleteProfile(p1.id)
        assertTrue(store.getChannelsForProfile(p1.id).isEmpty())
        assertEquals(1, store.getAllProfiles().size)
    }
}
