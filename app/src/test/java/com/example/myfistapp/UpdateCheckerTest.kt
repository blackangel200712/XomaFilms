package com.example.myfistapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    private val releaseJson = """
        {
          "tag_name": "1.2.14",
          "name": "Xoma Films 1.2.14",
          "body": "Что нового: исправлены ошибки.",
          "assets": [
            {
              "name": "README.txt",
              "browser_download_url": "https://example.com/README.txt",
              "size": 100
            },
            {
              "name": "XomaFilms-1.2.14.apk",
              "browser_download_url": "https://github.com/blackangel200712/XomaFilms/releases/download/1.2.14/XomaFilms-1.2.14.apk",
              "size": 63113832
            }
          ]
        }
    """.trimIndent()

    @Test
    fun newerVersionIsDetected() {
        assertTrue(UpdateChecker.isNewerVersion("1.2.14", "1.2.13"))
        assertTrue(UpdateChecker.isNewerVersion("1.3.0", "1.2.99"))
        assertTrue(UpdateChecker.isNewerVersion("2.0", "1.99.99"))
        assertTrue(UpdateChecker.isNewerVersion("1.2.13.1", "1.2.13"))
        assertTrue(UpdateChecker.isNewerVersion("v1.2.14", "1.2.13"))
        assertTrue(UpdateChecker.isNewerVersion("1.2.14-beta", "1.2.13"))
    }

    @Test
    fun sameOrOlderVersionIsNotNewer() {
        assertFalse(UpdateChecker.isNewerVersion("1.2.13", "1.2.13"))
        assertFalse(UpdateChecker.isNewerVersion("1.2.12", "1.2.13"))
        assertFalse(UpdateChecker.isNewerVersion("1.2", "1.2.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.10.0", "1.2.13")) // числовое, а не строковое сравнение
        assertFalse(UpdateChecker.isNewerVersion("v1.2.13", "1.2.13"))
    }

    @Test
    fun releaseWithNewVersionAndApkIsParsed() {
        val info = UpdateChecker.parseLatestRelease(releaseJson, "1.2.13")
        assertNotNull(info)
        assertEquals("1.2.14", info!!.version)
        assertEquals("Что нового: исправлены ошибки.", info.notes)
        assertEquals(
            "https://github.com/blackangel200712/XomaFilms/releases/download/1.2.14/XomaFilms-1.2.14.apk",
            info.apkUrl
        )
        assertEquals(63113832L, info.apkSize)
    }

    @Test
    fun releaseWithSameVersionReturnsNull() {
        assertNull(UpdateChecker.parseLatestRelease(releaseJson, "1.2.14"))
        assertNull(UpdateChecker.parseLatestRelease(releaseJson, "1.2.100"))
    }

    @Test(expected = java.io.IOException::class)
    fun releaseWithoutApkFails() {
        val json = """{"tag_name":"9.9.9","body":"","assets":[{"name":"notes.txt","browser_download_url":"https://example.com/n.txt"}]}"""
        UpdateChecker.parseLatestRelease(json, "1.2.13")
    }

    @Test(expected = java.io.IOException::class)
    fun releaseWithEmptyAssetsFails() {
        UpdateChecker.parseLatestRelease("""{"tag_name":"9.9.9","body":"","assets":[]}""", "1.2.13")
    }
}
