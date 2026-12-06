package io.github.busybin.gitrehub.provider.timeline

import io.github.busybin.gitrehub.provider.timeline.handler.drawable.SvgProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Image format detection, which used to be a guess from the URL.
 *
 * The regression this pins: `seeARMS/keystone`'s CI badge is
 * `github.com/.../badge.svg?branch=main&event=push`. It does not *end* in `.svg`, so the old
 * `endsWith(".svg")` check called it a raster image, Coil decoded it at screen width, and the
 * badge was drawn at 831 × 184 px on a 1080 px screen while its neighbours stayed 20 CSS px tall.
 */
class SvgProbeTest {

    @Test
    fun queryStringAfterSvgStillCountsAsSvgWhenReadFromBytes() {
        // Detection no longer uses the URL at all: the bytes decide. A raster-looking extension is
        // still a useful negative, which is why that check exists — but it must never fire here.
        assertFalse(SvgProbe.looksLikeRaster("https://github.com/seeARMS/keystone/actions/workflows/ci.yml/badge.svg?branch=main&event=push"))
        assertTrue(SvgProbe.isSvgDocument("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"20\"><title>CI - passing</title></svg>"))
    }

    @Test
    fun shieldsIoAndCamoURLsAreNotClassifiedAsRaster() {
        assertFalse(SvgProbe.looksLikeRaster("https://img.shields.io/badge/License-Apache_2.0-blue"))
        assertFalse(SvgProbe.looksLikeRaster("https://img.shields.io/github/v/release/seeARMS/keystone?logo=github"))
        // camo serves the original hex-encoded; the extension lives in the encoded tail.
        assertFalse(
            SvgProbe.looksLikeRaster(
                "https://camo.githubusercontent.com/e20965b202c8ca23efe595d70bb7cc2ba5d46b922f54c3d08a7495f30095986e/" +
                    "68747470733a2f2f696d672e736869656c64732e696f2f6769746875622f762f72656c656173652f73656541524d532f6b657973746f6e65",
            ),
        )
    }

    @Test
    fun realScreenshotsSkipTheProbe() {
        assertTrue(SvgProbe.looksLikeRaster("docs/images/protect-devices.png"))
        assertTrue(SvgProbe.looksLikeRaster("screenshots/home.png?raw=true"))
        assertTrue(SvgProbe.looksLikeRaster("https://user-images.githubusercontent.com/1/2.jpeg#fragment"))
        // No extension at all must be probed, not assumed raster.
        assertFalse(SvgProbe.looksLikeRaster("https://example.test/badge"))
    }

    @Test
    fun svgSizeReadsAbsoluteWidthAndHeight() {
        assertEquals(
            90f to 20f,
            SvgProbe.svgSize("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"20\"></svg>"),
        )
        assertEquals(
            78f to 20f,
            SvgProbe.svgSize("<svg width=\"78px\" height=\"20px\"></svg>"),
        )
    }

    @Test
    fun svgSizeFallsBackToViewBox() {
        assertEquals(84f to 20f, SvgProbe.svgSize("<svg viewBox=\"0 0 84 20\"></svg>"))
    }

    @Test
    fun relativeOrUnitlessSizesAreNotTrusted() {
        // A percentage or em describes a container, not a badge; guessing there is what produced
        // oversized images. The caller then caps the height instead.
        assertNull(SvgProbe.svgSize("<svg width=\"100%\" height=\"100%\"></svg>"))
        assertNull(SvgProbe.svgSize("<svg width=\"10em\" height=\"2em\"></svg>"))
    }

    @Test
    fun prologAndCommentsDoNotHideTheRootElement() {
        assertTrue(
            SvgProbe.isSvgDocument(
                "<?xml version=\"1.0\"?>\n<!-- generator -->\n<svg width=\"10\" height=\"10\"/>",
            ),
        )
        assertFalse(SvgProbe.isSvgDocument("<html><body>not an image</body></html>"))
        assertFalse(SvgProbe.isSvgDocument(""))
    }
}
