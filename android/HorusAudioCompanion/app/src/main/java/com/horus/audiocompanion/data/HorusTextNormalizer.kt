package com.horus.audiocompanion.data

import java.text.Normalizer
import java.util.Locale

/**
 * Clean-room Unicode-safe Arabic + English text normalizer for unified Audio, Video, and IPTV search.
 *
 * Rules:
 * - Decomposes Latin accents & Arabic combining marks via NFD and strips all non-spacing marks
 *   (Arabic tashkeel U+064B..U+065F, hamza/madda marks, superscript alef U+0670, Quranic marks,
 *   and Latin diacritics such as é -> e).
 * - Strips Arabic tatweel (U+0640).
 * - Normalizes Alef forms (أ إ آ ٱ -> ا), Teh Marbuta (ة -> ه), Alef Maksura / Yeh-Hamza (ى ئ -> ي),
 *   and Waw-Hamza (ؤ -> و).
 * - Lowercases using Locale.ROOT and collapses whitespace.
 */
object HorusTextNormalizer {
    fun normalize(input: String): String {
        if (input.isEmpty()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        var prevSpace = true
        for (ch in decomposed) {
            val code = ch.code
            if (code == 0x0640 ||
                code in 0x064B..0x065F ||
                code == 0x0670 ||
                code in 0x06D6..0x06ED ||
                Character.getType(ch) == Character.NON_SPACING_MARK.toInt()
            ) {
                continue
            }
            val mapped = when (ch) {
                '\u0622', '\u0623', '\u0625', '\u0671' -> '\u0627' // آ أ إ ٱ -> ا
                '\u0629' -> '\u0647'                               // ة -> ه
                '\u0649', '\u0626' -> '\u064A'                     // ى ئ -> ي
                '\u0624' -> '\u0648'                               // ؤ -> و
                else -> ch
            }
            if (mapped.isWhitespace()) {
                if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
            } else {
                sb.append(mapped.toString().lowercase(Locale.ROOT))
                prevSpace = false
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }
}
