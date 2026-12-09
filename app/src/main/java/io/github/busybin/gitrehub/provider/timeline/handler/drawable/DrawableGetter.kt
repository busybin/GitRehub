package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.text.Html.ImageGetter
import android.widget.TextView
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Dimension
import coil.size.Size
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.provider.timeline.MarkdownPalette
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * Loads body images through Coil and draws a space-reserving placeholder until each one arrives.
 * The target text view is held weakly: a click may leave the screen while a request is in flight.
 *
 * Two rules keep README images at their intended size, and both are needed:
 *
 *  - **Raster images are requested at their original size.** Coil otherwise falls back to a
 *    `DisplaySizeResolver`, which decodes *every* image at screen width: a 90 × 20 badge came back
 *    as ~1080 px wide and was drawn at ~831 px. `Size.ORIGINAL` makes the intrinsic size the real
 *    one, so an image is only ever scaled **down** to [maxWidth].
 *  - **SVGs are detected from their bytes** ([SvgProbe]) instead of from the URL, then decoded at
 *    exactly `width/height × density`. Guessing from the URL missed camo's hex-encoded originals
 *    and `badge.svg?branch=main`; a miss drew the badge at screenshot size.
 *  - **The tag's own size wins.** README authors write `<img width="120">` or
 *    `style="max-height: 48px"`; [ImageHints] turns those into the box, so a 120 px avatar stays
 *    120 px instead of becoming one screen wide.
 */
class DrawableGetter(
    textView: TextView,
    private val maxWidth: Int,
    private val palette: MarkdownPalette,
    private val inline: Boolean = false,
    private val alt: String? = null,
    private val hints: ImageHints = ImageHints.NONE,
) : ImageGetter, Drawable.Callback {

    private val target = WeakReference(textView)

    /**
     * Request size for a raster image: bound it by the view width, leave the height unbounded.
     *
     * `Size.ORIGINAL` would be the obvious choice, but a full-size screenshot is decoded at its
     * native pixel count — a 1600 × 3575 PNG is ~23 MB of bitmap for something that is drawn at
     * 831 px wide. Coil never upscales a raster unless `allowInexactSize` is off (it is on by
     * default), so `maxWidth` here only ever *downsamples*.
     */
    /**
     * Hard ceiling for any decode height. Width was always clamped to the view, but height
     * went in raw: a hostile or broken image declaring an astronomical height (viewBox
     * `1×100000000`, `height="100000"`, a 1000×1000000 PNG) made Coil allocate gigabytes and
     * the process died with an OutOfMemoryError that Coil's Exception handling cannot catch.
     * Four view-widths is far taller than anything a README legitimately shows inline.
     */
    private val maxHeightPx: Int =
        (maxWidth.toLong() * MAX_HEIGHT_FACTOR).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            .coerceAtLeast(1)

    private fun clampHeightPx(px: Int): Int = px.coerceIn(1, maxHeightPx)

    private val rasterSize: Size = Size(maxWidth.coerceAtLeast(1), maxHeightPx)

    private companion object {
        const val MAX_HEIGHT_FACTOR = 4L
        /**
         * Probe pool. Four is enough to saturate a page of badges without opening dozens of sockets
         * at once; the queue absorbs a large README.
         */
        val PROBES: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newFixedThreadPool(4) { runnable ->
                Thread(runnable, "svg-probe").apply { isDaemon = true }
            }
    }

    override fun getDrawable(url: String): Drawable {
        val slot = UrlDrawable()
        val textView = target.get() ?: return slot
        slot.setPlaceholder(placeholder(textView, failed = false))
        slot.callback = this
        if (SvgProbe.looksLikeRaster(url)) {
            // A png/jpg/gif can never be an SVG: skip the probe and its extra request.
            enqueue(url, textView, slot, requestedSize(textView) ?: rasterSize, kind = Kind.RASTER)
            return slot
        }
        // The URL shape cannot answer "is this an SVG" (camo hides the original, shields.io URLs
        // carry no .svg, GitHub Actions badges put a query after it), so read the document.
        // A bounded shared pool instead of one bare Thread per image: a README with forty badges
        // used to start forty threads, each holding the text view for up to the probe timeout.
        PROBES.execute {
            val probe = SvgProbeCache.probe(url)
            textView.post {
                if (probe.isSvg) {
                    enqueueVector(url, textView, slot, probe.size)
                } else {
                    enqueue(url, textView, slot, requestedSize(textView) ?: rasterSize, kind = Kind.RASTER)
                }
            }
        }
        return slot
    }

    /** SVG: decode at the tag's size when it has one, otherwise at the document's own CSS size. */
    private fun enqueueVector(
        url: String,
        textView: TextView,
        slot: UrlDrawable,
        cssSize: Pair<Float, Float>?,
    ) {
        val hinted = vectorSize(textView, cssSize)
        if (hinted != null) {
            // A README tag such as `<img width="130">` overrides a document that declares 512 px.
            enqueue(url, textView, slot, hinted, kind = Kind.SVG_SIZED)
            return
        }
        if (cssSize == null) {
            // No absolute width/height and no viewBox: bound the decode anyway — a sizeless
            // document's natural size is attacker-controlled, and [applyImage] only caps the
            // box AFTER the bitmap already exists.
            enqueue(
                url, textView, slot,
                size = Size(maxWidth.coerceAtLeast(1), maxHeightPx),
                kind = Kind.SVG_UNSIZED,
            )
            return
        }
        val density = textView.resources.displayMetrics.density
        val width = (cssSize.first * density).roundToInt().coerceIn(1, maxWidth)
        val height = clampHeightPx((width * cssSize.second / cssSize.first).roundToInt())
        enqueue(url, textView, slot, Size(width, height), kind = Kind.SVG_SIZED)
    }

    /** Request size for a raster image: the tag's box when it declares one. */
    private fun requestedSize(textView: TextView): Size? {
        val density = textView.resources.displayMetrics.density
        val width = hints.widthCss?.let { (it * density).roundToInt().coerceIn(1, maxWidth) }
        val height = hints.heightCss?.let { clampHeightPx((it * density).roundToInt()) }
        return when {
            width != null && height != null -> Size(width, height)
            // The undefined axis is bounded too: an unbounded height on a width-only request
            // is exactly the 1000×1000000-PNG decode-to-OOM path.
            width != null -> Size(width, maxHeightPx)
            height != null -> Size(Dimension.Undefined, height)
            else -> null
        }
    }

    /**
     * Request size for an SVG: the tag's box, with an undefined axis filled from the document's
     * own ratio so Coil-svg decodes it without guessing.
     */
    private fun vectorSize(textView: TextView, cssSize: Pair<Float, Float>?): Size? {
        val density = textView.resources.displayMetrics.density
        val width = hints.widthCss?.let { (it * density).roundToInt().coerceIn(1, maxWidth) }
        val height = hints.heightCss?.let { clampHeightPx((it * density).roundToInt()) }
        return when {
            width != null && height != null -> Size(width, height)
            width != null -> {
                val derived = cssSize?.let { (width.toFloat() * it.second / it.first).roundToInt() }
                if (derived != null && derived > 0) Size(width, clampHeightPx(derived))
                else Size(width, maxHeightPx)
            }
            height != null -> {
                val derived = cssSize?.let { (height.toFloat() * it.first / it.second).roundToInt() }
                if (derived != null && derived > 0) Size(derived.coerceIn(1, maxWidth.coerceAtLeast(1)), height)
                else Size(maxWidth.coerceAtLeast(1), height)
            }
            else -> null
        }
    }

    private fun enqueue(
        url: String,
        textView: TextView,
        slot: UrlDrawable,
        size: Size?,
        kind: Kind,
    ) {
        val builder = ImageRequest.Builder(textView.context)
            .data(url)
            // Animated GIFs cannot be drawn on a hardware canvas.
            .allowHardware(false)
            .target(
                onSuccess = { picture -> applyImage(slot, textView, picture, kind) },
                onError = { applyFailure(slot, textView) },
            )
        if (size != null) builder.size(size)
        textView.context.imageLoader.enqueue(builder.build())
    }

    private fun applyImage(slot: UrlDrawable, textView: TextView, picture: Drawable, kind: Kind) {
        textView.post {
            val intrinsicWidth = picture.intrinsicWidth.coerceAtLeast(1)
            val intrinsicHeight = picture.intrinsicHeight.coerceAtLeast(1)
            val density = textView.resources.displayMetrics.density
            val fallback = when (kind) {
                Kind.SVG_SIZED -> ImageBox.svgSized(intrinsicWidth, intrinsicHeight, maxWidth)
                Kind.SVG_UNSIZED -> ImageBox.svgUnsized(intrinsicWidth, intrinsicHeight, maxWidth, density)
                Kind.RASTER -> ImageBox.raster(intrinsicWidth, intrinsicHeight, maxWidth)
            }
            val (width, height) = ImageBox.resolve(
                intrinsicWidth,
                intrinsicHeight,
                fallback,
                maxWidth,
                density,
                hints,
            )
            val rect = Rect(0, 0, width, height)
            picture.bounds = rect
            slot.bounds = rect
            slot.setImage(picture)
            slot.setPlaceholder(null)
            if (picture is Animatable) picture.start()
            // One re-layout for a whole burst of arrivals; per-image re-layout is what stuttered.
            TextRelayout.request(textView)
        }
    }

    private fun applyFailure(slot: UrlDrawable, textView: TextView) {
        textView.post {
            slot.setImage(null)
            slot.setPlaceholder(placeholder(textView, failed = true))
            TextRelayout.request(textView)
        }
    }

    /** Loading/failed slot: follows the tag's own box so a 120 px avatar reserves 120 px. */
    private fun placeholder(textView: TextView, failed: Boolean): ImageSlotDrawable {
        if (inline) {
            return ImageSlotDrawable.inline(textView.context, palette, alt, maxWidth, failed = failed)
        }
        val box = hintBox(textView)
        return if (box == null) {
            if (failed) ImageSlotDrawable.failed(textView.context, palette, maxWidth)
            else ImageSlotDrawable.loading(textView.context, palette, maxWidth)
        } else {
            if (failed) {
                ImageSlotDrawable.failed(
                    textView.context,
                    palette,
                    widthPx = box.first,
                    heightPx = box.second,
                    minWidthPx = 1,
                )
            } else {
                ImageSlotDrawable.loading(
                    textView.context,
                    palette,
                    widthPx = box.first,
                    heightPx = box.second,
                    minWidthPx = 1,
                )
            }
        }
    }

    /** The tag's box before the image arrives; the height is a guess when only width is declared. */
    private fun hintBox(textView: TextView): Pair<Int, Int>? {
        val density = textView.resources.displayMetrics.density
        val width = hints.widthCss?.let { (it * density).roundToInt().coerceIn(1, maxWidth) }
        val height = hints.heightCss?.let { clampHeightPx((it * density).roundToInt()) }
        return when {
            width != null && height != null -> width to height
            width != null -> width to clampHeightPx((width * 0.42f).roundToInt())
            height != null -> (height * 2.4f).roundToInt().coerceIn(1, maxWidth.coerceAtLeast(1)) to height
            else -> null
        }
    }

    override fun invalidateDrawable(drawable: Drawable) {
        target.get()?.invalidate()
    }

    override fun scheduleDrawable(drawable: Drawable, runnable: Runnable, whenMillis: Long) = Unit

    override fun unscheduleDrawable(drawable: Drawable, runnable: Runnable) = Unit

    init {
        textView.setTag(R.id.drawable_callback, this)
    }

    /** What the bytes turned out to be; Coil returns a bitmap either way, so this is carried along. */
    private enum class Kind { RASTER, SVG_SIZED, SVG_UNSIZED }

}
