package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import kotlin.math.roundToInt

/**
 * Turns a decoded image's intrinsic size into the box the text layout should reserve.
 *
 * Kept out of [DrawableGetter] because that class needs a `TextView` and a `Context`, which makes
 * it untestable off-device — and this calculation is exactly where the README badge bug lived.
 */
internal object ImageBox {

    /** Badges are 20 CSS px tall; a small margin keeps an unusual SVG readable. */
    const val BADGE_HEIGHT_CSS = 24f

    /** Screenshots keep a margin so they do not dominate the text. */
    const val RASTER_INSET = 1.3f

    /**
     * An SVG decoded at exactly its own CSS size: use it, clamped to the view. Only a badge wider
     * than the screen still needs shrinking.
     */
    /** Absolute height ceiling, mirroring DrawableGetter: declared heights are untrusted. */
    private fun maxHeight(maxWidth: Int): Int =
        (maxWidth.toLong() * 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)

    fun svgSized(intrinsicWidth: Int, intrinsicHeight: Int, maxWidth: Int): Pair<Int, Int> {
        val w = intrinsicWidth.coerceAtLeast(1)
        val h = intrinsicHeight.coerceAtLeast(1)
        val cap = maxHeight(maxWidth)
        if (w <= maxWidth) return w to h.coerceAtMost(cap)
        return maxWidth to (h.toFloat() * maxWidth / w).roundToInt().coerceIn(1, cap)
    }

    /**
     * An SVG whose own size could not be read: cap the **height** at a badge's, never the width.
     * Capping the width is what let an oversized decode fill the whole line.
     */
    fun svgUnsized(intrinsicWidth: Int, intrinsicHeight: Int, maxWidth: Int, density: Float): Pair<Int, Int> {
        val w = intrinsicWidth.coerceAtLeast(1)
        val h = intrinsicHeight.coerceAtLeast(1)
        val cap = (BADGE_HEIGHT_CSS * density).roundToInt().coerceAtLeast(1)
        var height = h.coerceAtMost(cap)
        var width = (w.toFloat() * height / h).roundToInt().coerceAtLeast(1)
        if (width > maxWidth) {
            width = maxWidth
            height = (h.toFloat() * width / w).roundToInt().coerceAtLeast(1)
        }
        return width to height
    }

    /**
     * A raster image: real pixels, fitted into the view with [RASTER_INSET] and **never scaled up**.
     * Scaling up is what turned a 90 × 20 badge into an 831 px-wide image.
     */
    fun raster(intrinsicWidth: Int, intrinsicHeight: Int, maxWidth: Int): Pair<Int, Int> {
        val w = intrinsicWidth.coerceAtLeast(1)
        val h = intrinsicHeight.coerceAtLeast(1)
        val target = (maxWidth / RASTER_INSET).roundToInt().coerceAtLeast(1)
        val cap = maxHeight(maxWidth)
        if (w <= target) return w to h.coerceAtMost(cap)
        return target to (h.toFloat() * target / w).roundToInt().coerceIn(1, cap)
    }

    /**
     * Applies the `<img>` tag's own size on top of [fallback].
     *
     * A declared width wins over the intrinsic size (an `<img width="120">` is 120 CSS px even if
     * the file is 512 px), a declared height alone derives the width from the intrinsic ratio, and
     * `max-width` / `max-height` clamp the result. [fallback] is the old behaviour and only runs
     * when the tag says nothing about its size.
     */
    fun resolve(
        intrinsicWidth: Int,
        intrinsicHeight: Int,
        fallback: Pair<Int, Int>,
        maxWidth: Int,
        density: Float,
        hints: ImageHints,
    ): Pair<Int, Int> {
        if (hints.isEmpty) return fallback
        val w = intrinsicWidth.coerceAtLeast(1)
        val h = intrinsicHeight.coerceAtLeast(1)
        val ratio = w.toFloat() / h

        val declaredWidth = hints.widthCss?.let { (it * density).roundToInt().coerceAtLeast(1) }
        val declaredHeight = hints.heightCss?.let { (it * density).roundToInt().coerceAtLeast(1) }

        var width: Int
        var height: Int
        when {
            declaredWidth != null && declaredHeight != null -> {
                width = declaredWidth
                height = declaredHeight
            }
            declaredWidth != null -> {
                width = declaredWidth
                height = (width / ratio).roundToInt().coerceAtLeast(1)
            }
            declaredHeight != null -> {
                height = declaredHeight
                width = (height * ratio).roundToInt().coerceAtLeast(1)
            }
            else -> {
                width = fallback.first.coerceAtLeast(1)
                height = fallback.second.coerceAtLeast(1)
            }
        }

        val maxW = (hints.maxWidthCss?.let { (it * density).roundToInt() } ?: maxWidth)
            .coerceIn(1, maxWidth.coerceAtLeast(1))
        val maxH = hints.maxHeightCss?.let { (it * density).roundToInt() }?.takeIf { it > 0 }
        val scale = minOf(
            if (width > maxW) maxW.toFloat() / width else 1f,
            if (maxH != null && height > maxH) maxH.toFloat() / height else 1f,
        )
        if (scale < 1f) {
            width = (width * scale).roundToInt().coerceAtLeast(1)
            height = (height * scale).roundToInt().coerceAtLeast(1)
        }
        // Final safety net: a declared width over an extreme intrinsic ratio (or a declared
        // height) must never reserve an astronomical box for the layout.
        val capH = maxHeight(maxWidth)
        if (height > capH) {
            val shrink = capH.toFloat() / height
            width = (width * shrink).roundToInt().coerceAtLeast(1)
            height = capH
        }
        return width to height
    }
}
