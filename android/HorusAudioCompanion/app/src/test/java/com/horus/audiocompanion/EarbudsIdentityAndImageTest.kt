package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.EarbudsFormFactor
import com.horus.audiocompanion.bluetooth.EarbudsIdentityResolver
import com.horus.audiocompanion.bluetooth.EarbudsImageRepository
import com.horus.audiocompanion.bluetooth.EarbudsImageSlot
import com.horus.audiocompanion.bluetooth.PersistedImageLoadState
import com.horus.audiocompanion.bluetooth.WikimediaCommonsSearcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class EarbudsIdentityAndImageTest {
    @Test
    fun formFactorClassifiesInEarAndOverEarHeadsets() {
        assertEquals(
            EarbudsFormFactor.IN_EAR,
            EarbudsIdentityResolver.inferFormFactor(null, "Redmi Buds 4 Lite"),
        )
        assertEquals(
            EarbudsFormFactor.OVER_EAR,
            EarbudsIdentityResolver.inferFormFactor(null, "Sony WH-1000XM5"),
        )
        assertEquals(
            EarbudsFormFactor.UNKNOWN,
            EarbudsIdentityResolver.inferFormFactor(null, "Living Room Speaker"),
        )
    }

    @Test
    fun wikimediaResponseParserExtractsHttpsImageAndLicense() {
        val sampleJson = """
            {
              "query": {
                "pages": {
                  "12345": {
                    "title": "File:Redmi_Buds.jpg",
                    "imageinfo": [
                      {
                        "url": "https://upload.wikimedia.org/wikipedia/commons/a/ab/Redmi_Buds.jpg",
                        "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Redmi_Buds.jpg/640px-Redmi_Buds.jpg",
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:Redmi_Buds.jpg",
                        "extmetadata": {
                          "LicenseShortName": { "value": "CC BY-SA 4.0" }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val match = WikimediaCommonsSearcher.parseWikimediaResponse(sampleJson)
        assertNotNull(match)
        assertTrue(match!!.imageUrl.startsWith("https://upload.wikimedia.org/"))
        assertEquals("CC BY-SA 4.0", match.license)
    }

    @Test
    fun saveCustomPhotoPersistsIntoEarbudsModelDirectory() {
        val tmpDir = Files.createTempDirectory("horus_img_test").toFile()
        try {
            val repo = EarbudsImageRepository(tmpDir)
            val saved = repo.saveCustomOrFetchedPhoto(
                modelId = "redmi_buds_4_lite",
                slot = EarbudsImageSlot.FULL,
                bytes = byteArrayOf(1, 2, 3, 4, 5),
                sourceUrl = "content://media/1",
                license = "User Gallery",
                sourcePage = "Local Device",
            )
            assertNotNull(saved)
            assertEquals(PersistedImageLoadState.PERSISTENT_LOCAL, saved!!.loadState)
            assertTrue(saved.file!!.exists())
            val found = repo.findAnyLocalPhoto("redmi_buds_4_lite", EarbudsImageSlot.FULL)
            assertNotNull(found)
            assertEquals(saved.file!!.absolutePath, found!!.file!!.absolutePath)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
