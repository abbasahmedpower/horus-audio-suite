package com.horus.audiocompanion.bluetooth

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wp5EarbudImagesTest {
    private fun resolveRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "android/HorusAudioCompanion/app/src/main/assets/earbuds_catalog.json").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repository root")
    }

    @Test
    fun catalogSchema_parsesAssetsAndRejectsInvalidImageSpecs() {
        val root = resolveRepoRoot()
        val catalogFile = File(root, "android/HorusAudioCompanion/app/src/main/assets/earbuds_catalog.json")
        val loaded = EarbudsCatalogParser.parse(catalogFile.readText())
        assertEquals(2, loaded.schemaVersion)
        assertEquals(0, loaded.rejectedInvalidCount)
        assertTrue(loaded.entries.isNotEmpty())

        val invalidJson = """
            {
              "schema_version": 2,
              "catalog_version": "test",
              "entries": [
                {
                  "model_id": "BAD1",
                  "vendor_id": "0x038F",
                  "display_name": "Bad Image Spec",
                  "source_url": "https://example.com/spec",
                  "last_verified_date": "2026-12-11",
                  "images": {
                    "full": {
                      "url": "https://example.com/full.webp",
                      "sha256": "not_a_sha256",
                      "license": "CC-BY-4.0",
                      "source_page": "https://example.com/page",
                      "fetched_date": "2026-12-11"
                    },
                    "left": null,
                    "right": null,
                    "case": null
                  }
                }
              ]
            }
        """.trimIndent()
        val invalidResult = EarbudsCatalogParser.parse(invalidJson)
        assertEquals(0, invalidResult.entries.size)
        assertEquals(1, invalidResult.rejectedInvalidCount)
    }

    @Test
    fun hashMismatch_rejectsPayloadAndDoesNotPersist() = runBlocking {
        val tempRoot = Files.createTempDirectory("horus_wp5_hash").toFile()
        try {
            val payload = "fake-webp-bytes".toByteArray()
            val wrongSha = "0".repeat(64)
            val spec = EarbudsImageAssetSpec(
                url = "https://example.com/m2231e1/full.webp",
                sha256 = wrongSha,
                license = "Owner-Provided",
                sourcePage = "https://example.com/m2231e1",
                fetchedDate = "2026-12-11",
            )
            val repo = EarbudsImageRepository(
                filesDir = tempRoot,
                fetcher = object : EarbudsImageHttpFetcher {
                    override suspend fun fetchBytes(url: String, maxBytes: Int) = Result.success(payload)
                },
                isWifiConnected = { true },
                delayFn = {},
            )
            val res = repo.resolveSlot("M2231E1", EarbudsImageSlot.FULL, spec, allowMobileData = false)
            assertEquals(PersistedImageLoadState.HASH_MISMATCH_REJECTED, res.loadState)
            assertNull(res.file)
            assertFalse(repo.slotFile("M2231E1", EarbudsImageSlot.FULL).exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun offlineAndMobileDataGuard_fallsBackCleanly() = runBlocking {
        val tempRoot = Files.createTempDirectory("horus_wp5_offline").toFile()
        try {
            val payload = "valid-webp".toByteArray()
            val sha = EarbudsImageRepository.sha256Hex(payload)
            val spec = EarbudsImageAssetSpec(
                url = "https://example.com/m2231e1/left.webp",
                sha256 = sha,
                license = "Owner-Provided",
                sourcePage = "https://example.com/m2231e1",
                fetchedDate = "2026-12-11",
            )
            var fetchCalls = 0
            val repo = EarbudsImageRepository(
                filesDir = tempRoot,
                fetcher = object : EarbudsImageHttpFetcher {
                    override suspend fun fetchBytes(url: String, maxBytes: Int): Result<ByteArray> {
                        fetchCalls++
                        return Result.success(payload)
                    }
                },
                isWifiConnected = { false },
                delayFn = {},
            )
            val blockedMobile = repo.resolveSlot("M2231E1", EarbudsImageSlot.LEFT, spec, allowMobileData = false)
            assertEquals(PersistedImageLoadState.NETWORK_SKIPPED_MOBILE_DATA, blockedMobile.loadState)
            assertEquals(0, fetchCalls)

            val nullSlot = repo.resolveSlot("M2231E1", EarbudsImageSlot.RIGHT, null, allowMobileData = true)
            assertEquals(PersistedImageLoadState.BUNDLED_FALLBACK, nullSlot.loadState)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun fakeHttpSource_retriesPersistsHitsCacheAndInvalidatesOnHashChange() = runBlocking {
        val tempRoot = Files.createTempDirectory("horus_wp5_persist").toFile()
        try {
            val payloadV1 = "webp-v1-bytes".toByteArray()
            val shaV1 = EarbudsImageRepository.sha256Hex(payloadV1)
            val payloadV2 = "webp-v2-bytes".toByteArray()
            val shaV2 = EarbudsImageRepository.sha256Hex(payloadV2)
            var activePayload = payloadV1
            var attempts = 0

            val repo = EarbudsImageRepository(
                filesDir = tempRoot,
                fetcher = object : EarbudsImageHttpFetcher {
                    override suspend fun fetchBytes(url: String, maxBytes: Int): Result<ByteArray> {
                        attempts++
                        return if (attempts == 1) {
                            Result.failure(RuntimeException("Transient 503"))
                        } else {
                            Result.success(activePayload)
                        }
                    }
                },
                isWifiConnected = { true },
                delayFn = {},
            )

            val specV1 = EarbudsImageAssetSpec(
                url = "https://example.com/m2231e1/full.webp",
                sha256 = shaV1,
                license = "Owner-Provided",
                sourcePage = "https://example.com/m2231e1",
                fetchedDate = "2026-12-11",
            )
            val first = repo.resolveSlot("M2231E1", EarbudsImageSlot.FULL, specV1)
            assertEquals(PersistedImageLoadState.PERSISTENT_LOCAL, first.loadState)
            assertNotNull(first.file)
            assertTrue(first.file!!.exists())
            assertEquals(2, attempts)

            // Second resolve must hit persistent disk cache without calling HTTP fetcher
            val cached = repo.resolveSlot("M2231E1", EarbudsImageSlot.FULL, specV1)
            assertEquals(PersistedImageLoadState.PERSISTENT_LOCAL, cached.loadState)
            assertEquals(2, attempts)

            // Hash change in catalog invalidates old file and re-fetches
            activePayload = payloadV2
            val specV2 = specV1.copy(sha256 = shaV2)
            val refreshed = repo.resolveSlot("M2231E1", EarbudsImageSlot.FULL, specV2)
            assertEquals(PersistedImageLoadState.PERSISTENT_LOCAL, refreshed.loadState)
            assertEquals(3, attempts)
            assertEquals(shaV2, EarbudsImageRepository.sha256Hex(refreshed.file!!.readBytes()))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
