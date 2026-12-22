package app.botphone.iphonebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    private val body = """{"sha":"abc","version_code":30,"version_name":"0.3.23","url":"/api/v1/companion/botphone-companion.apk"}"""

    @Test fun versionLineShowsNameAndCode() = assertEquals("Version 0.3.22 (29)", UpdateCheck.versionLine("0.3.22", 29))

    @Test fun aNewerReleaseOpensTheDownloadOnTheConfiguredServer() {
        val r = UpdateCheck.fromResponse(200, body, 29, "botphone.app/")
        assertTrue(r is UpdateCheck.Result.Newer)
        assertEquals("https://botphone.app/api/v1/companion/botphone-companion.apk", (r as UpdateCheck.Result.Newer).url)
        assertEquals("Version 0.3.23 (30) is available.", UpdateCheck.message(r))
    }

    @Test fun theSameOrAnOlderReleaseIsUpToDate() {
        assertEquals(UpdateCheck.Result.UpToDate, UpdateCheck.fromResponse(200, body, 30, "https://x.example"))
        assertEquals(UpdateCheck.Result.UpToDate, UpdateCheck.fromResponse(200, body, 31, "https://x.example"))
        assertEquals("You're up to date.", UpdateCheck.message(UpdateCheck.Result.UpToDate))
    }

    @Test fun errorsAreShortMessagesNotCrashes() {
        for ((status, b) in listOf(404 to "{}", 500 to "oops", 200 to "not json", 200 to "{}")) {
            val r = UpdateCheck.fromResponse(status, b, 29, "https://x.example")
            assertTrue("$status $b", r is UpdateCheck.Result.Failed && UpdateCheck.message(r).isNotEmpty())
        }
        assertTrue(UpdateCheck.message(UpdateCheck.fromResponse(404, "", 29, "https://x.example")).contains("No update"))
    }

    @Test fun aDownloadPathOutsideTheCompanionRoutesIsRefused() {
        for (u in listOf("https://evil.example/a.apk", "/other/a.apk", "/api/v1/companion/../x", "//evil.example/a.apk", ""))
            assertNull(u, UpdateCheck.parse("""{"version_code":30,"version_name":"x","url":"$u"}"""))
        assertNull(UpdateCheck.parse("""{"version_code":0,"url":"/api/v1/companion/a.apk"}"""))
    }
}
