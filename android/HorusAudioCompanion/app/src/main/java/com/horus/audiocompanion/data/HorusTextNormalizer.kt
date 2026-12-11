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
 * - Treats filename separators (`_`, `-`, `–`, `—`, `/`, `\`, `|`, `¦`, brackets, punctuation)
 *   as token spaces so real MediaStore filenames like `موسيقى_حزينه_جدا_(360p)` match `موسيقى حزينة`.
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
                '_', '-', '\u2013', '\u2014', '/', '\\', '|', '\u00A6',
                '(', ')', '[', ']', '{', '}', '"', '\'', '\u201C', '\u201D',
                ',', '\u060C', ';', '\u061B', ':', '.', '!', '?' -> ' '
                else -> ch
            }
            if (mapped.isWhitespace()) {
                if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
            } else {
                sb.append(mapped.lowercaseChar())
                prevSpace = false
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    /**
     * Splits a query into normalized non-empty search tokens.
     */
    fun tokenize(query: String): List<String> {
        val norm = normalize(query)
        if (norm.isEmpty()) return emptyList()
        return norm.split(' ').filter { it.isNotEmpty() }
    }

    /**
     * Returns the fast-scroll index bucket label (Arabic initial letter, A–Z, or `#`).
     */
    fun indexBucket(normalizedTitle: String): String {
        val first = normalizedTitle.firstOrNull { !it.isWhitespace() } ?: return "#"
        return when {
            first in '\u0621'..'\u064A' -> first.toString()
            first in 'a'..'z' -> first.uppercaseChar().toString()
            else -> "#"
        }
    }

    /**
     * Arabic-aware deterministic comparator on pre-normalized keys:
     * Orders Arabic alphabetically first (with Alef/Teh-Marbuta/Yeh already unified),
     * then Latin A–Z, then numerals/symbols.
     */
    fun compareNormalizedKeys(a: String, b: String): Int {
        val len = minOf(a.length, b.length)
        for (i in 0 until len) {
            val ca = a[i]
            val cb = b[i]
            if (ca != cb) {
                val ga = charSortGroup(ca)
                val gb = charSortGroup(cb)
                if (ga != gb) return ga.compareTo(gb)
                return ca.compareTo(cb)
            }
        }
        return a.length.compareTo(b.length)
    }

    private fun charSortGroup(ch: Char): Int = when {
        ch in '\u0621'..'\u064A' -> 0 // Arabic letters first in normalized order
        ch in 'a'..'z' -> 1           // Latin letters
        ch in '0'..'9' -> 2           // Digits
        else -> 3
    }
}
