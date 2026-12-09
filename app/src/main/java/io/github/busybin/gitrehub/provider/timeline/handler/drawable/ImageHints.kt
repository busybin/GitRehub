package io.github.busybin.gitrehub.provider.timeline.handler.drawable

/**
 * The size an `<img>` tag asks for, in CSS pixels.
 *
 * GitHub renders README HTML with the author's `width` / `height` attributes and with inline
 * styles such as `max-width: 100%; height: auto; max-height: 120px`. Ignoring them is what let a
 * 120 px thanks avatar (and a 130 px sponsor logo) be drawn at the full text width: the only
 * remaining input was the decoded bitmap, and every picture then became "one screen wide".
 *
 * Everything here is pure string parsing, so the rules can be unit-tested without a device.
 * Percentages and font-relative units are deliberately discarded: their value depends on a
 * container this layer does not know, and the view width already caps the result.
 */
data class ImageHints(
    val widthCss: Float? = null,
    val heightCss: Float? = null,
    val maxWidthCss: Float? = null,
    val maxHeightCss: Float? = null,
    /** `width: auto` was declared: the attribute must not be used as a fixed width. */
    val widthAuto: Boolean = false,
    /** `height: auto` was declared: the attribute must not be used as a fixed height. */
    val heightAuto: Boolean = false,
) {

    /** True when at least one bound can change the box; false means "use the old behaviour". */
    val isEmpty: Boolean
        get() = widthCss == null &&
            heightCss == null &&
            maxWidthCss == null &&
            maxHeightCss == null &&
            !widthAuto &&
            !heightAuto

    companion object {

        val NONE = ImageHints()

        /**
         * Reads the tag's presentational attributes and its `style` attribute.
         *
         * CSS wins over the attributes, exactly as in a browser: an explicit `style` declaration
         * replaces `width="…"`, and `style="height: auto"` cancels `height="…"`.
         */
        fun fromAttributes(width: String?, height: String?, style: String?): ImageHints {
            val declarations = parseStyle(style)
            val styleWidth = declarations["width"]
            val styleHeight = declarations["height"]
            return ImageHints(
                widthCss = if (styleWidth != null) cssPixels(styleWidth) else cssPixels(width),
                heightCss = if (styleHeight != null) cssPixels(styleHeight) else cssPixels(height),
                maxWidthCss = cssPixels(declarations["max-width"]),
                maxHeightCss = cssPixels(declarations["max-height"]),
                widthAuto = styleWidth.equals("auto", ignoreCase = true),
                heightAuto = styleHeight.equals("auto", ignoreCase = true),
            )
        }

        /** Splits `a: 1px; b: 2px` into lower-case property names and trimmed values. */
        private fun parseStyle(style: String?): Map<String, String> {
            if (style.isNullOrBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (declaration in style.split(';')) {
                val colon = declaration.indexOf(':')
                if (colon <= 0) continue
                val name = declaration.substring(0, colon).trim().lowercase()
                // `!important` is emphasis, not part of the value: `120px !important` must
                // still parse as 120px (it used to fail every shape check and drop the hint).
                var value = declaration.substring(colon + 1).trim()
                if (value.lowercase().endsWith("!important")) {
                    value = value.dropLast("!important".length).trim()
                }
                if (name.isNotEmpty() && value.isNotEmpty()) result[name] = value
            }
            return result
        }

        /**
         * A bare number or an explicit `px` length is a CSS pixel value. `auto`, percentages and
         * font-relative units return null: they do not describe a size on their own.
         */
        fun cssPixels(raw: String?): Float? {
            val value = raw?.trim()?.lowercase() ?: return null
            if (value.isEmpty()) return null
            val number = when {
                value.endsWith("px") -> value.removeSuffix("px").trim()
                value.any { it.isLetter() || it == '%' } -> return null
                else -> value
            }
            return number.toFloatOrNull()?.takeIf { it > 0f }
        }
    }
}
