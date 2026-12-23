package com.uskali.spotkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTest {
    @Test fun comparesVersionsAsNumbers() {
        assertTrue(Release.isNewer("0.2.1", "0.2.0"))
        assertTrue(Release.isNewer("0.10.0", "0.9.1"))
        assertTrue(Release.isNewer("1.0", "0.9.9"))
        assertFalse(Release.isNewer("0.2.1", "0.2.1"))
        assertFalse(Release.isNewer("0.2", "0.2.0"))
        assertFalse(Release.isNewer("0.1.1", "0.2.1"))
    }

    @Test fun picksTheApkFromARelease() {
        val r = Release.parse("""{"tag_name":"v0.1.1","assets":[
            {"name":"MustacheOS-Installer.zip","size":9625,"digest":"sha256:e5","browser_download_url":"https://x/i.zip"},
            {"name":"MustacheOS.apk","size":42,"digest":"sha256:AB12","browser_download_url":"https://x/m.apk"}]}""")
        assertEquals(Release("0.1.1", "https://x/m.apk", 42, "ab12"), r)
    }

    @Test fun acceptsAReleaseWithoutDigest() {
        val r = Release.parse("""{"tag_name":"v1.0.0","assets":[
            {"name":"MustacheOS.apk","size":42,"digest":null,"browser_download_url":"https://x/m.apk"}]}""")
        assertNull(r!!.sha256)
    }

    @Test fun ignoresAReleaseWithoutApk() = assertNull(Release.parse("""{"tag_name":"v1.0.0","assets":[]}"""))
}
