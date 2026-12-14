package app.yearbook.update

import app.yearbook.net.Http
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppReleaseTest {
    private fun release(tag: String, extra: String = "") = AppRelease.parse(
        Http.json.parseToJsonElement(
            """{"tag_name":"$tag","html_url":"https://example.test/r","body":"Что нового"$extra,"assets":[
            {"name":"yearbook-1.0.3-windows-x64.msi","browser_download_url":"https://example.test/a.msi","size":96165271,"digest":"sha256:AB12"},
            {"name":"yearbook-1.0.3-android.apk","browser_download_url":"https://example.test/a.apk","size":7,"digest":null}]}""",
        ),
    )

    @Test
    fun readsGitHubRelease() {
        val r = release("v1.0.3")!!
        assertEquals("1.0.3", r.version)
        assertEquals(ReleaseAsset("yearbook-1.0.3-windows-x64.msi", "https://example.test/a.msi", 96165271, "ab12"), r.asset("-windows-x64.msi"))
        assertNull(r.asset("-android.apk")!!.sha256)
        assertNull(r.asset("-linux-x64.deb"))
    }

    @Test
    fun skipsDraftsAndUnknownTags() {
        assertNull(release("v1.0.3", ""","prerelease":true"""))
        assertNull(release("v1.0.3", ""","draft":true"""))
        assertNull(release("nightly"))
    }

    @Test
    fun comparesVersionsAsNumbers() {
        assertTrue(AppVersion.isNewer("1.0.10", "1.0.9"))
        assertTrue(AppVersion.isNewer("1.1", "1.0.9"))
        assertTrue(AppVersion.isNewer("1.0.6.1", "1.0.6"))
        assertTrue(AppVersion.isNewer("1.0.7", "1.0.6.1"))
        assertFalse(AppVersion.isNewer("1.0.2", "1.0.2"))
        assertFalse(AppVersion.isNewer("1.0.1", "1.0.2"))
        assertFalse(AppVersion.isNewer("1.1", "1.1.0"))
        // Сборке из CI без релизной версии обновления не предлагаются.
        assertFalse(AppVersion.isNewer("1.0.3", "1.0.0-ci.17"))
    }
}
