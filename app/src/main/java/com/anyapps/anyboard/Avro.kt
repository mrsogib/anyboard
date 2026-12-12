package com.anyapps.anyboard

/**
 * Small rule-based Avro-style phonetic engine: Latin typing -> Bangla.
 * It follows the Avro key map table (vowels, vowel signs, consonants, marks, digits, ফলা and রেফ rules).
 * Two consonants typed one after the other join with a hasant; a small "o" between them stops the joining.
 */
object Avro {
    private const val H = "\u09CD" // hasant

    // marks and symbols that never join with a letter
    private val SP = mapOf(
        "ng" to "ং", ":" to "ঃ", "C" to "ঁ", "Tt" to "ৎ", "t_" to "ৎ", "@:" to ":", ",," to H, "." to "।"
    )

    // always the independent vowel, even right after a consonant
    private val IND = mapOf("_i" to "ই", "#i" to "ই", "_u" to "উ", "#u" to "উ")

    // independent form, dependent (vowel sign) form
    private val V = mapOf(
        "rri" to Pair("ঋ", "ৃ"), "q" to Pair("ঋ", "ৃ"),
        "OI" to Pair("ঐ", "ৈ"), "E" to Pair("ঐ", "ৈ"),
        "OU" to Pair("ঔ", "ৌ"), "w" to Pair("ঔ", "ৌ"),
        "oo" to Pair("ও", "ো"), "O" to Pair("ও", "ো"),
        "ii" to Pair("ঈ", "ী"), "ee" to Pair("ঈ", "ী"), "I" to Pair("ঈ", "ী"),
        "uu" to Pair("ঊ", "ূ"), "U" to Pair("ঊ", "ূ"),
        "a" to Pair("আ", "া"), "A" to Pair("আ", "া"),
        "i" to Pair("ই", "ি"), "u" to Pair("উ", "ু"), "e" to Pair("এ", "ে")
    )

    private val C = mapOf(
        "kkh" to "ক${H}ষ",
        "kh" to "খ", "gh" to "ঘ", "Ng" to "ঙ", "NG" to "ঞ", "ch" to "ছ", "jh" to "ঝ", "Th" to "ঠ", "Dh" to "ঢ",
        "th" to "থ", "dh" to "ধ", "ph" to "ফ", "bh" to "ভ", "Sh" to "ষ", "sh" to "শ", "Rh" to "\u09DD",
        "k" to "ক", "g" to "গ", "G" to "ঙ", "c" to "চ", "j" to "জ", "J" to "ঞ", "T" to "ট", "D" to "ড", "N" to "ণ",
        "t" to "ত", "d" to "দ", "n" to "ন", "p" to "প", "f" to "ফ", "b" to "ব", "v" to "ভ", "m" to "ম", "z" to "য",
        "Y" to "য", "r" to "র", "l" to "ল", "S" to "ষ", "s" to "স", "h" to "হ", "R" to "\u09DC", "y" to "\u09DF",
        "x" to "ক${H}স"
    )

    private const val BD = "০১২৩৪৫৬৭৮৯"

    fun convert(s: String): String {
        val sb = StringBuilder()
        var i = 0
        var prev = false // last emitted item is a consonant (takes vowel signs / joins)
        while (i < s.length) {
            var done = false
            for (len in minOf(3, s.length - i) downTo 1) {
                val t = s.substring(i, i + len)
                val ind = IND[t]
                val sp = SP[t]
                val v = V[t]
                val c = C[t]
                if (ind != null) { sb.append(ind); prev = false; done = true }
                else if (sp != null) { sb.append(sp); prev = false; done = true }
                else if (v != null) { sb.append(if (prev) v.second else v.first); prev = false; done = true }
                else if (c != null) { if (prev) sb.append(H); sb.append(c); prev = true; done = true }
                if (done) { i += len; break }
            }
            if (done) continue
            val ch = s[i]
            if (ch == 'o') {
                if (!prev) sb.append("অ")   // a small o after a consonant is only its own sound: it writes nothing
                prev = false
            } else if (ch in '0'..'9') {
                sb.append(BD[ch - '0'])
                prev = false
            } else {
                val lc = ch.lowercase()
                val v = V[lc]
                val c = C[lc]
                if (v != null) { sb.append(if (prev) v.second else v.first); prev = false }
                else if (c != null) { if (prev) sb.append(H); sb.append(c); prev = true }
                else { sb.append(ch); prev = false }
            }
            i++
        }
        return sb.toString()
    }
}
