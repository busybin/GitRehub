package io.github.busybin.gitrehub.core.translate

/**
 * Decides whether a paragraph is already in the target language.
 *
 * Without this, a Chinese README opened by a Chinese user is sent off to be "translated" into
 * Chinese: it costs money, returns near-identical text, and caches rubbish. The check is script
 * based, not a language-identification model — it only has to be right about "this paragraph is
 * already Chinese/Japanese/Korean", which script ranges answer reliably.
 */
object LanguageGuard {

    /**
     * True when [text] is predominantly in [target] and should be left alone.
     *
     * Conservative on purpose: mixed CJK + Latin (the common case for technical Chinese) still
     * counts as Chinese when CJK makes up a meaningful share, because translating it would mangle
     * the English identifiers inside.
     */
    fun alreadyInTarget(text: String, target: String): Boolean {
        val cjk = text.count { isCjk(it) }
        val hiragana = text.count { it in '\u3040'..'\u309F' }
        val katakana = text.count { it in '\u30A0'..'\u30FF' }
        val hangul = text.count { it in '\uAC00'..'\uD7AF' }
        val letters = text.count { it.isLetter() }
        if (letters == 0) return true

        return when (target) {
            // Japanese needs kana: kanji-only text is Chinese as far as this check can tell, and a
            // false negative (translating it) is much cheaper than a false positive (skipping it).
            "ja" -> (hiragana + katakana) > 0 && (hiragana + katakana) >= letters * 0.05
            "ko" -> hangul >= letters * 0.2
            "zh-CN", "zh-TW", "zh" -> hangul == 0 && cjk >= letters * 0.3
            // Latin-script targets are not detected: an English paragraph in a French README is a
            // legitimate thing to translate, and guessing by stopwords is unreliable at this size.
            else -> false
        }
    }

    private fun isCjk(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c in '\uF900'..'\uFAFF'
}
