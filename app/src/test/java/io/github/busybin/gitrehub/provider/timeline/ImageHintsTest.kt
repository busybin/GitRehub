package io.github.busybin.gitrehub.provider.timeline

import io.github.busybin.gitrehub.provider.timeline.handler.drawable.ImageHints
import org.htmlcleaner.HtmlCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `<img>` size parsing, taken from the bottom of `Niko1221/Strata`'s README.
 *
 * GitHub keeps the author's presentational attributes and adds an inline style. Both have to be
 * respected or the image falls back to the intrinsic bitmap, which for these avatars and logos
 * meant "as wide as the screen".
 */
class ImageHintsTest {

    @Test
    fun widthAndHeightAttributesAreReadAsCssPixels() {
        val hints = ImageHints.fromAttributes(width = "120", height = "120", style = null)
        assertEquals(120f, hints.widthCss)
        assertEquals(120f, hints.heightCss)
        assertFalse(hints.isEmpty)
    }

    @Test
    fun aPxSuffixIsAccepted() {
        val hints = ImageHints.fromAttributes(width = "130px", height = null, style = null)
        assertEquals(130f, hints.widthCss)
    }

    @Test
    fun theStrataAvatarStyleIsRead() {
        val hints = ImageHints.fromAttributes(
            width = "120",
            height = "120",
            style = "max-width: 100%; height: auto; max-height: 120px;; aspect-ratio: 120 / 120; " +
                "background-color: var(--bgColor-muted); border-radius: 6px",
        )
        assertEquals(120f, hints.widthCss)
        // `height: auto` wins over the attribute; the cap is still 120 CSS px.
        assertNull(hints.heightCss)
        assertTrue(hints.heightAuto)
        assertEquals(120f, hints.maxHeightCss)
        // `max-width: 100%` has no pixel value; the view width already caps the image.
        assertNull(hints.maxWidthCss)
    }

    @Test
    fun aSponsorLogoWidthAttributeIsRead() {
        val hints = ImageHints.fromAttributes(width = "130", height = null, style = null)
        assertEquals(130f, hints.widthCss)
    }

    @Test
    fun styleWidthOverridesTheAttribute() {
        val hints = ImageHints.fromAttributes(width = "200", height = null, style = "width: 100px")
        assertEquals(100f, hints.widthCss)
    }

    @Test
    fun percentagesAreDiscarded() {
        assertNull(ImageHints.cssPixels("100%"))
        assertNull(ImageHints.cssPixels("50%"))
        assertTrue(ImageHints.fromAttributes(width = "50%", height = null, style = null).isEmpty)
    }

    @Test
    fun fontRelativeUnitsAreDiscarded() {
        assertNull(ImageHints.cssPixels("2em"))
        assertNull(ImageHints.cssPixels("1.5rem"))
        assertNull(ImageHints.cssPixels("auto"))
    }

    @Test
    fun aMissingTagSaysNothing() {
        assertTrue(ImageHints.fromAttributes(null, null, null).isEmpty)
        assertEquals(ImageHints.NONE, ImageHints.fromAttributes("", "", " "))
    }

    /**
     * The pipeline feeds HtmlSpanner's HtmlCleaner output into [ImageHints]. If the cleaner dropped
     * `width` / `style`, the fix would silently do nothing on the real README.
     */
    @Test
    fun htmlCleanerKeepsTheSizeAttributesTheHandlerReads() {
        val html = "<p><img src=\"thanks.png\" width=\"120\" height=\"120\" alt=\"x\" " +
            "style=\"max-width: 100%; height: auto; max-height: 120px;\" " +
            "class=\"js-gh-image-fallback\"></p>"
        val img = HtmlCleaner().clean(html).findElementByName("img", true)
        val hints = ImageHints.fromAttributes(
            width = img.getAttributeByName("width"),
            height = img.getAttributeByName("height"),
            style = img.getAttributeByName("style"),
        )
        assertEquals(120f, hints.widthCss)
        assertNull(hints.heightCss)
        assertEquals(120f, hints.maxHeightCss)
    }
}
