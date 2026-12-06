package io.github.busybin.gitrehub.provider.timeline

import io.github.busybin.gitrehub.provider.timeline.handler.drawable.ImageBox
import io.github.busybin.gitrehub.provider.timeline.handler.drawable.ImageHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The layout box an image gets, which is where the oversized-badge bug actually lived.
 *
 * Numbers below come from a measured run: on a 1080 px view at density 2.75, the `seeARMS/keystone`
 * badge row rendered 258 × 55, **831 × 184**, 341 × 55, 365 × 55 — the CI badge, whose URL does not
 * end in `.svg`, was the outlier. It must now be 55 px tall like the others (247 px wide for its
 * 90 × 20 document).
 */
class ImageBoxTest {

    private val maxWidth = 1080
    private val density = 2.75f

    @Test
    fun aSizedBadgeKeepsItsCssHeight() {
        // 90 × 20 CSS px at 2.75 density = 247.5 × 55.
        val (w, h) = ImageBox.svgSized(intrinsicWidth = 248, intrinsicHeight = 55, maxWidth = maxWidth)
        assertEquals(248, w)
        assertEquals(55, h)
    }

    @Test
    fun aBadgeWiderThanTheScreenIsScaledDownNotUp() {
        val (w, h) = ImageBox.svgSized(intrinsicWidth = 2000, intrinsicHeight = 55, maxWidth = maxWidth)
        assertEquals(maxWidth, w)
        assertTrue("aspect ratio must survive the clamp", h in 25..35)
    }

    @Test
    fun anUnsizedSvgIsCappedByHeightEvenWhenCoilDecodesItAtScreenWidth() {
        // The observed failure: Coil decoded the 90 × 20 badge at display width.
        val (w, h) = ImageBox.svgUnsized(
            intrinsicWidth = 1080,
            intrinsicHeight = 240,
            maxWidth = maxWidth,
            density = density,
        )
        assertEquals((ImageBox.BADGE_HEIGHT_CSS * density).toInt(), h)
        // Width follows the aspect ratio: 1080 * 66 / 240 = 297.
        assertEquals(297, w)
    }

    @Test
    fun anUnsizedSvgKeepsItsAspectRatio() {
        val (w, h) = ImageBox.svgUnsized(1080, 240, maxWidth, density)
        assertEquals(1080f / 240f, w.toFloat() / h, 0.2f)
    }

    @Test
    fun rasterImagesAreNeverScaledUp() {
        // A 24 px icon must stay 24 px, not be blown up to the view width.
        assertEquals(24 to 24, ImageBox.raster(24, 24, maxWidth))
        assertEquals(90 to 20, ImageBox.raster(90, 20, maxWidth))
    }

    @Test
    fun aLargeScreenshotIsFittedWithTheUsualInset() {
        // 2560 × 861 fits into 1080 / 1.3 = 831 wide, keeping the aspect ratio.
        val (w, h) = ImageBox.raster(2560, 861, maxWidth)
        assertEquals(831, w)
        assertEquals(279, h)
    }

    /**
     * `Niko1221/Strata` bottom section, measured against the real GitHub HTML. Every image there
     * carries `width`/`height` (or a `style` bound), and before this fix all of them were drawn at
     * the text width: two 120 px avatars filled a whole screen each.
     */
    @Test
    fun aThanksAvatarKeepsItsDeclaredWidth() {
        val hints = ImageHints(widthCss = 120f, heightCss = 120f, maxHeightCss = 120f)
        // 120 CSS px × 2.75 density = 330.
        assertEquals(330 to 330, box(240, 240, hints))
    }

    @Test
    fun eightyAndFiftySixPixelAvatarsStaySmall() {
        assertEquals(220 to 220, box(160, 160, ImageHints(widthCss = 80f, heightCss = 80f)))
        assertEquals(154 to 154, box(112, 112, ImageHints(widthCss = 56f, heightCss = 56f)))
    }

    @Test
    fun aSponsorLogoUsesItsWidthAttributeNotTheSvgDocumentSize() {
        // The SVG file declares 512 px; the tag says 130. 130 × 2.75 = 357.5, rounded.
        val (w, _) = box(512, 128, ImageHints(widthCss = 130f))
        assertEquals(358, w)
    }

    @Test
    fun aModelIconStaysAnIcon() {
        // `<img src="qwen.svg" width="22">`: 22 × 2.75 = 60.5, rounded.
        assertEquals(61, box(512, 512, ImageHints(widthCss = 22f)).first)
    }

    @Test
    fun aHeightOnlyImageDerivesItsWidthFromTheRatio() {
        // `<img ... height="48">` on a 4:1 badge: 48 × 2.75 = 132 tall, 528 wide.
        assertEquals(528 to 132, box(1200, 300, ImageHints(heightCss = 48f)))
    }

    @Test
    fun aMaxHeightStyleCapsTheBox() {
        // width 300 → 825 px square, but `max-height: 120px` caps it at 330.
        val (w, h) = box(512, 512, ImageHints(widthCss = 300f, maxHeightCss = 120f))
        assertEquals(330 to 330, w to h)
    }

    @Test
    fun aDeclaredScreenshotWidthIsClampedToTheView() {
        // `<img width="900">` is wider than a 1080 px view once density is applied.
        val (w, h) = box(1600, 900, ImageHints(widthCss = 900f))
        assertEquals(maxWidth, w)
        // Aspect ratio 16:9 survives: 1080 * 900 / 1600 = 607.
        assertTrue(h in 600..615)
    }

    @Test
    fun noHintsMeansTheOldFallbackStillRuns() {
        // `style="max-width: 100%"` parses to nothing, so the measured raster rules apply.
        val hints = ImageHints.fromAttributes(width = null, height = null, style = "max-width: 100%")
        assertTrue(hints.isEmpty)
        assertEquals(831 to 279, box(2560, 861, hints))
    }

    private fun box(intrinsicWidth: Int, intrinsicHeight: Int, hints: ImageHints): Pair<Int, Int> {
        val fallback = ImageBox.raster(intrinsicWidth, intrinsicHeight, maxWidth)
        return ImageBox.resolve(intrinsicWidth, intrinsicHeight, fallback, maxWidth, density, hints)
    }
}
