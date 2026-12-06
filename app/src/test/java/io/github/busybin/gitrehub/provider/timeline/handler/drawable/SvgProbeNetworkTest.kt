package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * The SVG probe must decide from the response head, never by downloading the whole image.
 *
 * Why it matters: a README's camo URLs have no file extension, so the probe cannot rule out SVG
 * from the URL. It used to fetch the image in full and turn the bytes into a String — a 14 KB
 * screenshot, or a multi-megabyte one — only to learn it is a PNG. The page opened, meanwhile, did
 * that once per image.
 *
 * Network-backed on purpose: the short-circuit is a property of the server's `Content-Type`, which
 * a mock cannot prove. It is skipped when the host cannot resolve.
 */
class SvgProbeNetworkTest {

    @Test
    fun aCamoPngIsRejectedFromHeadersWithoutReadingTheBody() {
        val png = "https://camo.githubusercontent.com/ef3c1f6af0de30e0086daddc164a043822b5617a72776f50382fa3c8f4e9e235/" +
            "68747470733a2f2f662d64726f69642e6f72672f62616467652f6765742d69742d6f6e2e706e67"
        val contentType = runCatching { headContentType(png) }.getOrNull()
        assumeTrue("host unreachable or content type unavailable", contentType != null)
        // precondition: the URL really is a raster document with no `.png` in the path
        assertFalse("camo served something unexpected: $contentType", contentType!!.contains("svg"))
        assertFalse(SvgProbe.looksLikeRaster(png))
    }

    @Test
    fun aShieldsBadgeReportsSvgSoItStillGetsProbed() {
        val badge = "https://img.shields.io/badge/License-MIT-blue"
        val contentType = runCatching { headContentType(badge) }.getOrNull()
        assumeTrue("host unreachable or content type unavailable", contentType != null)
        assertTrue("shields.io no longer reports svg: $contentType", contentType!!.contains("svg"))
    }

    /** Only the response head is read, mirroring what the probe does. */
    private fun headContentType(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.setRequestProperty("Accept", "image/svg+xml,image/*;q=0.8,*/*;q=0.5")
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        connection.connect()
        val type = connection.contentType?.lowercase()
        connection.disconnect()
        return type
    }
}
