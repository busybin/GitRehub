package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.provider.timeline.MarkdownPalette
import kotlin.math.min

/** Failure red, readable on both light and dark themes (no Compose theme available here). */
private const val FAILED_TINT = 0xFFE5534B.toInt()

/**
 * Placeholder for a body image that has not been drawn yet: rounded box + glyph + label. Body images
 * load asynchronously and [UrlDrawable] draws nothing before Coil answers, so without this the text
 * does not even show that an image is there. Colors come from [MarkdownPalette]; the size is set by
 * the caller via `setBounds`.
 *
 * [compact] is the inline variant used for badges: no glyph, just the alt text in a pill, so a row
 * of badges does not reserve a full-width box each.
 */
internal class ImageSlotDrawable(
    private val label: CharSequence,
    private val palette: MarkdownPalette,
    private val failed: Boolean,
    private val density: Float,
    private val compact: Boolean = false,
) : Drawable() {

    private val tint: Int = if (failed) FAILED_TINT else palette.text

    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(tint, 0x14)
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = ColorUtils.setAlphaComponent(tint, 0x33)
    }
    private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(tint, 0x59)
    }
    private val glyphStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        color = ColorUtils.setAlphaComponent(tint, 0x59)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = (if (compact) 11f else 12f) * density
        color = ColorUtils.setAlphaComponent(if (failed) FAILED_TINT else palette.text, 0xB0)
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        if (compact) {
            drawCompact(canvas, w, h)
            return
        }
        val radius = min(10f * density, min(w, h) / 6f)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, background)
        val half = border.strokeWidth / 2f
        canvas.drawRoundRect(half, half, w - half, h - half, radius, radius, border)

        val textHeight = labelPaint.fontMetrics.let { it.descent - it.ascent }
        val glyphSize = min(40f * density, min(w * 0.22f, h * 0.34f))
        val gap = 6f * density
        // Too narrow or short for the label: draw the glyph only.
        val showLabel = glyphSize > 10f * density &&
            labelPaint.measureText(label, 0, label.length) <= w - 12f * density
        val blockHeight = if (showLabel) glyphSize + gap + textHeight else glyphSize
        val top = ((h - blockHeight) / 2f).coerceAtLeast(4f * density)
        val glyphLeft = (w - glyphSize) / 2f
        drawGlyph(canvas, RectF(glyphLeft, top, glyphLeft + glyphSize, top + glyphSize))
        if (showLabel) {
            val baseline = top + glyphSize + gap - labelPaint.fontMetrics.ascent
            canvas.drawText(label, 0, label.length, w / 2f, baseline, labelPaint)
        }
    }

    /** Inline badge placeholder: a pill with the alt text instead of the full-width image box. */
    private fun drawCompact(canvas: Canvas, w: Float, h: Float) {
        val radius = h / 2f
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, background)
        val half = border.strokeWidth / 2f
        canvas.drawRoundRect(half, half, w - half, h - half, radius, radius, border)
        val text = fitLabel(w - 10f * density)
        if (text.isEmpty()) return
        val baseline = h / 2f - (labelPaint.ascent() + labelPaint.descent()) / 2f
        canvas.drawText(text, 0, text.length, w / 2f, baseline, labelPaint)
    }

    /**
     * Truncates with an ellipsis so a long `alt` never overflows the pill. Binary search: the
     * old walk decremented one char at a time re-measuring the whole prefix each step, which
     * is O(n²) per draw — a 60000-char alt made every frame jank into an ANR.
     */
    private fun fitLabel(maxWidth: Float): CharSequence {
        if (label.isEmpty() || maxWidth <= 0f) return ""
        if (labelPaint.measureText(label, 0, label.length) <= maxWidth) return label
        var lo = 1
        var hi = label.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (labelPaint.measureText(label, 0, mid) <= maxWidth) lo = mid else hi = mid - 1
        }
        if (lo <= 1) return ""
        return label.subSequence(0, lo - 1).toString() + "…"
    }

    /** Hand-drawn "image" glyph: frame + hill + sun. */
    private fun drawGlyph(canvas: Canvas, rect: RectF) {
        val corner = rect.width() * 0.14f
        canvas.drawRoundRect(rect, corner, corner, glyphStroke)
        val inset = rect.width() * 0.18f
        val left = rect.left + inset
        val right = rect.right - inset
        val top = rect.top + inset
        val bottom = rect.bottom - inset
        val width = right - left
        val height = bottom - top
        if (width <= 0f || height <= 0f) return
        val path = Path().apply {
            moveTo(left, bottom)
            lineTo(left + width * 0.34f, top + height * 0.42f)
            lineTo(left + width * 0.62f, bottom)
            close()
        }
        canvas.drawPath(path, glyphFill)
        canvas.drawCircle(right - width * 0.22f, top + height * 0.26f, width * 0.12f, glyphFill)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private fun labelWidth(): Int =
        labelPaint.measureText(label, 0, label.length).toInt()

    private fun labelHeight(): Int =
        (labelPaint.descent() - labelPaint.ascent()).toInt()

    companion object {
        /**
         * Image not loaded yet: placeholder that also reserves the space.
         *
         * When the tag declared a box, [heightPx] and [minWidthPx] keep the placeholder at that
         * size: the old minimum of 140 dp turned a 22 px icon into a wide empty box.
         */
        fun loading(
            context: Context,
            palette: MarkdownPalette,
            widthPx: Int,
            heightPx: Int? = null,
            minWidthPx: Int? = null,
        ): ImageSlotDrawable =
            sized(context, palette, false, R.string.m3_image_loading, widthPx, heightPx, minWidthPx)

        /** Load failed: show a placeholder instead of blank space. */
        fun failed(
            context: Context,
            palette: MarkdownPalette,
            widthPx: Int,
            heightPx: Int? = null,
            minWidthPx: Int? = null,
        ): ImageSlotDrawable =
            sized(context, palette, true, R.string.m3_image_failed, widthPx, heightPx, minWidthPx)

        /** Inline badge: a small pill sized to its alt text. */
        fun inline(
            context: Context,
            palette: MarkdownPalette,
            alt: CharSequence?,
            maxWidth: Int,
            failed: Boolean = false,
        ): ImageSlotDrawable {
            val density = context.resources.displayMetrics.density
            val label = alt?.takeIf { it.isNotBlank() }
                ?: context.getString(if (failed) R.string.m3_image_failed else R.string.m3_image_loading)
            val drawable = ImageSlotDrawable(label, palette, failed, density, compact = true)
            val width = (drawable.labelWidth() + 22f * density).toInt()
                .coerceIn((44f * density).toInt(), maxWidth.coerceAtLeast(1))
            val height = (drawable.labelHeight() + 10f * density).toInt()
            drawable.setBounds(0, 0, width, height)
            return drawable
        }

        private fun sized(
            context: Context,
            palette: MarkdownPalette,
            failed: Boolean,
            @androidx.annotation.StringRes label: Int,
            widthPx: Int,
            heightPx: Int?,
            minWidthPx: Int?,
        ): ImageSlotDrawable {
            val density = context.resources.displayMetrics.density
            val drawable = ImageSlotDrawable(context.getString(label), palette, failed, density)
            val minimum = minWidthPx ?: (140f * density).toInt()
            val width = widthPx.coerceAtLeast(minimum.coerceAtLeast(1))
            // A declared height is exact; otherwise use an image-like ratio, short enough to read
            // as a picture but not so tall that the text jumps when the bitmap arrives.
            val height = heightPx?.coerceAtLeast(1)
                ?: (width * 0.42f).coerceIn(96f * density, 220f * density).toInt()
            drawable.setBounds(0, 0, width, height)
            return drawable
        }
    }
}
