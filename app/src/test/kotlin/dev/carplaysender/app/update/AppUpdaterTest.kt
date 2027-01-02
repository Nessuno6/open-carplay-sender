package dev.carplaysender.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppUpdaterTest {
    private fun release(version: String) = UpdateRelease("v$version", version, version, "", true, null, null, 0L, "")

    @Test
    fun `every opening checks, but not twice in a row or during a download`() {
        val now = 10_000_000L
        assertTrue(AppUpdater.shouldCheckOnOpen(UpdateUiState(lastCheckedMs = 0L), now))
        assertTrue(AppUpdater.shouldCheckOnOpen(UpdateUiState(lastCheckedMs = now - 61_000L), now))
        assertTrue("a clock set back must not stop checks", AppUpdater.shouldCheckOnOpen(UpdateUiState(lastCheckedMs = now + 1_000L), now))
        assertFalse(AppUpdater.shouldCheckOnOpen(UpdateUiState(lastCheckedMs = now - 1_000L), now))
        assertFalse(AppUpdater.shouldCheckOnOpen(UpdateUiState(checking = true), now))
        assertFalse(AppUpdater.shouldCheckOnOpen(UpdateUiState(downloadProgress = .5f), now))
    }

    @Test
    fun `a check keeps a finished download of the same version only`() = with(AppUpdater.Companion) {
        val ready = UpdateUiState(available = release("9.0.0"), downloadedApkPath = "a.apk", statusMessage = "Ready to install 9.0.0")
        val same = ready.withAvailable(release("9.0.0"), 1L)
        assertEquals("a.apk" to "Ready to install 9.0.0", same.downloadedApkPath to same.statusMessage)
        val newer = ready.withAvailable(release("9.0.1"), 1L)
        assertEquals(null, newer.downloadedApkPath)
        assertEquals("New beta version available: 9.0.1", newer.statusMessage)
    }

    @Test
    fun `semantic beta version ordering works across alpha beta rc and stable`() {
        assertTrue(AppVersion.isNewer("0.2.0-beta.1", "0.2.0-alpha"))
        assertTrue(AppVersion.isNewer("v0.2.0-beta.2", "0.2.0-beta.1"))
        assertTrue(AppVersion.isNewer("v0.2.0-beta.10", "0.2.0-beta.2"))
        assertTrue(AppVersion.isNewer("0.2.0-rc.1", "0.2.0-beta.10"))
        assertTrue(AppVersion.isNewer("0.2.0", "0.2.0-beta.10"))
        assertTrue(AppVersion.isNewer("0.3.0-beta.1", "0.2.0"))

        assertFalse(AppVersion.isNewer("0.2.0-beta.1", "0.2.0-beta.1"))
        assertFalse(AppVersion.isNewer("0.2.0-beta.1", "0.2.0-beta.2"))
        assertFalse(AppVersion.isNewer("0.2.0-alpha", "0.2.0-beta.1"))
    }

    @Test
    fun `parseHighestRelease picks newest non-draft beta release and extracts apk asset`() {
        val sampleJson = """
            [
              {
                "tag_name": "v0.2.0-beta.3",
                "name": "v0.2.0-beta.3 (Draft)",
                "draft": true,
                "prerelease": true,
                "body": "Not published yet",
                "html_url": "https://github.com/Nessuno6/open-carplay-sender/releases/tag/v0.2.0-beta.3",
                "assets": []
              },
              {
                "tag_name": "v0.2.0-beta.1",
                "name": "Beta 1",
                "draft": false,
                "prerelease": true,
                "body": "First beta",
                "html_url": "https://github.com/Nessuno6/open-carplay-sender/releases/tag/v0.2.0-beta.1",
                "assets": [
                  {
                    "name": "open-carplay-sender-0.2.0-beta.1.apk",
                    "size": 1000,
                    "browser_download_url": "https://example.com/b1.apk"
                  }
                ]
              },
              {
                "tag_name": "v0.2.0-beta.2",
                "name": "Beta 2",
                "draft": false,
                "prerelease": true,
                "body": "- Fixed Gemini crackling\n- Added swap overlay",
                "html_url": "https://github.com/Nessuno6/open-carplay-sender/releases/tag/v0.2.0-beta.2",
                "assets": [
                  {
                    "name": "open-carplay-sender-0.2.0-beta.2.apk",
                    "size": 123456,
                    "browser_download_url": "https://example.com/b2.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val best = AppUpdater.parseHighestRelease(sampleJson)
        assertNotNull(best)
        assertEquals("0.2.0-beta.2", best!!.versionName)
        assertTrue(best.isBeta)
        assertEquals("https://example.com/b2.apk", best.apkUrl)
        assertEquals(123456L, best.apkSizeBytes)
    }
}
