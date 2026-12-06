package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The probe must answer "is this an SVG" without downloading the image.
 *
 * Regression this pins: camo URLs carry no file extension, so a README screenshot used to be
 * fetched in full and turned into a String just to discover it is a PNG. On a page with several
 * screenshots that is megabytes of pointless traffic, per open.
 */
class SvgProbeHeadTest {

    @Test
    fun aBitmapSignalIsAnAsciiSvgOnlyWhenTheDocumentSaysSo() {
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"20\"></svg>"
        assertTrue(SvgProbe.isSvgDocument(svg))
        // A PNG's magic bytes are not text; a bounded read of them must not look like a document.
        assertEquals(false, SvgProbe.isSvgDocument("\u0089PNG\r\n\u001a\n"))
    }

    @Test
    fun probeWindowIsSmallEnoughThatAHeadReadIsEnough() {
        // The size attributes live in the root tag, so 2 KB is ample for shields.io and camo SVGs.
        assertTrue(SvgProbe.PROBE_BYTES in 512..4096)
        val head = "<svg width=\"100\" height=\"28\"" + " ".repeat(64) + "></svg>"
        assertEquals(100f to 28f, SvgProbe.svgSize(head))
    }
}
