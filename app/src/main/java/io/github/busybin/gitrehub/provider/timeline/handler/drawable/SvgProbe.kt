package io.github.busybin.gitrehub.provider.timeline.handler.drawable

/**
 * Decides whether an image is an SVG from its **bytes**, not from its URL.
 *
 * The previous implementation guessed from the URL shape (`.svg` suffix, or an allow-list of
 * badge hosts, or the camo hex-encoded original). Every one of those guesses has a hole:
 * `.../badge.svg?branch=main` does not end in `.svg`, shields.io also serves
 * `?logo=…&logoColor=…`, camo hides the original behind a hex segment, and any new host is
 * missed. A miss is not cosmetic: Coil then decodes the SVG at the *display* size and the badge
 * is drawn at screenshot size.
 *
 * So the only reliable question is "does this document start with `<svg`", which is exactly what
 * [isSvgDocument] answers. Everything here is pure, so it is unit-testable without a device.
 */
internal object SvgProbe {

    /** Bytes requested for a probe; an SVG root tag is always inside this window. */
    const val PROBE_BYTES = 2048

    /**
     * Raster extensions that can be trusted without a probe. Only formats whose URLs never carry
     * an `svg` document are listed: a query string or fragment is stripped before the check, so
     * `screenshot.png?raw=true` still short-circuits.
     */
    private val RASTER_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "avif", "bmp", "heic", "heif", "ico", "tif", "tiff",
    )

    /** True when the URL's path ends in an extension that is certainly not an SVG document. */
    fun looksLikeRaster(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        val extension = path.substringAfterLast('.', "").lowercase()
        return extension in RASTER_EXTENSIONS
    }

    /** An SVG document is XML whose root element is `<svg`; comments/prolog may precede it. */
    fun isSvgDocument(text: String): Boolean {
        val head = text.take(PROBE_BYTES).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (!head.startsWith("<")) return false
        // Skip an XML declaration, DOCTYPE or comment before the root element.
        val root = Regex("<svg[\\s>/]", RegexOption.IGNORE_CASE).containsMatchIn(head)
        return root
    }

    /**
     * CSS-pixel size of an SVG: its `width`/`height` attributes, else its `viewBox`.
     *
     * SVG lengths may carry a unit (`px`, `pt`, `em`, `%`). Only absolute px-like values are
     * trusted: a percentage or `em` describes "some container", not a badge, and guessing there is
     * what produced the oversized badges in the first place. Returns null when neither is usable,
     * and the caller then falls back to the raster path.
     */
    fun svgSize(text: String): Pair<Float, Float>? {
        val head = text.take(PROBE_BYTES)
        val tag = Regex("<svg\\b[^>]*>", RegexOption.IGNORE_CASE).find(head)?.value ?: return null
        fun attribute(name: String): String? =
            Regex("\\b$name\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(1)

        val width = attribute("width")?.let(::cssPixels)
        val height = attribute("height")?.let(::cssPixels)
        if (width != null && height != null && width > 0f && height > 0f) return width to height

        val box = attribute("viewBox")?.trim()?.split(Regex("[\\s,]+"))
            ?.mapNotNull { it.toFloatOrNull() }
        if (box != null && box.size == 4 && box[2] > 0f && box[3] > 0f) return box[2] to box[3]
        return null
    }

    /** A bare number or an explicit `px` length is a CSS pixel value; anything else is unknown. */
    private fun cssPixels(raw: String): Float? {
        val value = raw.trim().lowercase()
        val number = when {
            value.endsWith("px") -> value.removeSuffix("px")
            value.none { it.isLetter() || it == '%' } -> value
            else -> return null
        }
        return number.trim().toFloatOrNull()
    }
}
