package com.anyapps.anyboard

/**
 * Small rule-based Avro-style phonetic engine: Latin typing -> Bangla, following the Banglish key map:
 * o = অ-কার / inherent vowel, a/A আ, i ই, ii/ee/I ঈ, u উ, uu/U ঊ, rri/q ঋ, e এ, OI/E ঐ, O/oo ও, OU/w ঔ (_i #i _u #u = forced vowel);
 * consonants as in the table (S ষ, sh শ, Y/z য, y য়, R ড়, Rh ঢ়, Ng/G ঙ, NG/J ঞ, ng ং, : ঃ, C ঁ, t_ / Tt ৎ).
 * Two consonants in a row join (kS = ক্ষ, bY = ব্য, jihba = জিহ্বা); an "o" between them keeps them apart (apnader / aponader).
 */
object Avro {
    private const val H = "\u09CD" // hasant

    private val SP = mapOf("ng" to "ং", ":" to "ঃ", "C" to "ঁ", "t_" to "ৎ", "Tt" to "ৎ", "t`" to "ৎ")

    // independent form, dependent (vowel sign) form
    private val V = mapOf(
        "OI" to Pair("ঐ", "ৈ"), "OU" to Pair("ঔ", "ৌ"), "rri" to Pair("ঋ", "ৃ"),
        "ii" to Pair("ঈ", "ী"), "ee" to Pair("ঈ", "ী"), "uu" to Pair("ঊ", "ূ"), "oo" to Pair("ও", "ো"),
        "_i" to Pair("ই", "ই"), "#i" to Pair("ই", "ই"), "_u" to Pair("উ", "উ"), "#u" to Pair("উ", "উ"),
        "a" to Pair("আ", "া"), "A" to Pair("আ", "া"), "i" to Pair("ই", "ি"), "I" to Pair("ঈ", "ী"),
        "u" to Pair("উ", "ু"), "U" to Pair("ঊ", "ূ"), "e" to Pair("এ", "ে"), "E" to Pair("ঐ", "ৈ"),
        "O" to Pair("ও", "ো"), "w" to Pair("ঔ", "ৌ"), "q" to Pair("ঋ", "ৃ")
    )

    private val C = mapOf(
        "kh" to "খ", "gh" to "ঘ", "Ng" to "ঙ", "NG" to "ঞ", "ch" to "ছ", "jh" to "ঝ", "Th" to "ঠ", "Dh" to "ঢ",
        "th" to "থ", "dh" to "ধ", "ph" to "ফ", "bh" to "ভ", "sh" to "শ", "Rh" to "\u09DD",
        "k" to "ক", "g" to "গ", "G" to "ঙ", "c" to "চ", "j" to "জ", "J" to "ঞ", "T" to "ট", "D" to "ড", "N" to "ণ",
        "t" to "ত", "d" to "দ", "n" to "ন", "p" to "প", "f" to "ফ", "b" to "ব", "v" to "ভ", "m" to "ম",
        "z" to "য", "Y" to "য", "r" to "র", "l" to "ল", "S" to "ষ", "s" to "স", "h" to "হ",
        "R" to "\u09DC", "y" to "\u09DF", "x" to "ক${H}স"
    )

    fun convert(s: String): String {
        val sb = StringBuilder()
        var i = 0
        var prev = false // last emitted item is a consonant (takes vowel signs / joins)
        while (i < s.length) {
            var done = false
            for (len in 3 downTo 1) {
                if (i + len > s.length) continue
                val t = s.substring(i, i + len)
                val sp = SP[t]
                if (sp != null) { sb.append(sp); prev = false; i += len; done = true; break }
                val v = V[t]
                if (v != null) { sb.append(if (prev) v.second else v.first); prev = false; i += len; done = true; break }
                val c = C[t]
                if (c != null) { if (prev) sb.append(H); sb.append(c); prev = true; i += len; done = true; break }
            }
            if (done) continue
            val ch = s[i]
            if (ch == 'o') {
                if (!prev) sb.append("অ")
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
