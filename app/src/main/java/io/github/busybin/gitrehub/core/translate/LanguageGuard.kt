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
            // Simplified and Traditional are different targets: a Simplified paragraph still
            // needs converting for a zh-TW user (and vice versa). Disambiguate with characters
            // that exist in only one of the two scripts; shared characters prove neither way.
            "zh-CN" -> hangul == 0 && cjk >= letters * 0.3 && !containsTraditionalOnly(text)
            "zh-TW" -> hangul == 0 && cjk >= letters * 0.3 && !containsSimplifiedOnly(text)
            "zh" -> hangul == 0 && cjk >= letters * 0.3
            // Latin-script targets are not detected: an English paragraph in a French README is a
            // legitimate thing to translate, and guessing by stopwords is unreliable at this size.
            else -> false
        }
    }

    /**
     * True when [text] is predominantly CJK-script (kana, hangul or ≥30% Han letters).
     * The on-device engine only ships English-source models, so feeding it Chinese/Japanese/
     * Korean text produces garbage that then gets cached permanently; it refuses such blocks.
     * Latin-script non-English (Spanish, French…) cannot be told apart from English by script
     * and remains a known limitation of the on-device path.
     */
    fun isCjkDominant(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        if (letters == 0) return false
        val kana = text.count { it in '\u3040'..'\u309F' || it in '\u30A0'..'\u30FF' }
        val hangul = text.count { it in '\uAC00'..'\uD7AF' }
        val cjk = text.count { isCjk(it) }
        // Kana uses the same 5% floor as the Japanese target check: a mostly-English paragraph
        // that merely quotes one kana word is still English source, while real Japanese text
        // clears the floor trivially.
        return (kana > 0 && kana >= letters * 0.05) || hangul >= letters * 0.2 || cjk >= letters * 0.3
    }

    /** Characters used only in Simplified Chinese (their Traditional forms are different codepoints). */
    private val SIMPLIFIED_ONLY: Set<Char> =
        "简汉语言说国这为来时个们产业务乐发开关门问间远进还点热现环亲体气电车书长买读认议论识变让设访证评讲词诗话谁课谢应该调难观规觉运场边过达迟适选递邮乡写画医县厅压万亿仅尽条录队阶险随隐备复称".toSet()

    /** Characters used only in Traditional Chinese (their Simplified forms are different codepoints). */
    private val TRADITIONAL_ONLY: Set<Char> =
        "簡漢語說國這為來時個們產業務樂發開關門問間遠進還點熱現環親體氣電車書長買讀認議論識變讓設訪證評講詞詩話誰課謝應該調難觀規覺運場邊過達遲適選遞郵鄉寫畫醫縣廳壓萬億僅盡條錄隊階險隨隱備復稱複".toSet()

    private fun containsSimplifiedOnly(text: String): Boolean = text.any { it in SIMPLIFIED_ONLY }

    private fun containsTraditionalOnly(text: String): Boolean = text.any { it in TRADITIONAL_ONLY }

    private fun isCjk(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c in '\uF900'..'\uFAFF'
}
