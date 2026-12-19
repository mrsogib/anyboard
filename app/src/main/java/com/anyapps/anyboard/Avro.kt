package com.anyapps.anyboard

/**
 * Small rule-based Avro-style phonetic engine: Latin typing -> Bangla.
 *
 * CHANGE [18 Dec 2026, owner request] OWNER REQUIREMENT [R31] (README, "Protected requirements"): the letter rules are now
 *   vowels   o = অ (inherent)   a / A = আ   i = ই   I / ii / ee = ঈ   u = উ   U / uu = ঊ   rri = ঋ   e / E = এ   OI = ঐ   O / oo = ও   OU / W = ঔ
 *   w        = ও on its own, but AFTER A CONSONANT it is the ব-ফলা (্ব):  bishwas = বিশ্বাস, swadhin = স্বাধীন
 *   y        = য় on its own, but AFTER A CONSONANT it is the য-ফলা (্য):  byakoron = ব্যাকরণ
 *   gg = জ্ঞ (19 Dec 2026)   q = ক, qh = খ        k = ক   kh / Kh / KH / kH = খ        g / G = গ   gh = ঘ   Ng = ঙ   ng = ং
 *   j / J = জ   jh = ঝ   NG = ঞ        s = স   S / sh = শ   Sh / SH = ষ        t = ত   th = থ   T = ট   Th = ঠ   TH / t_ / Tt = ৎ
 *   others as before: Y / z = য, R = ড়, Rh = ঢ়, C = ঁ, : = ঃ, x = ক্স (_i #i _u #u = forced vowel).
 * OLD (before 18 Dec 2026): w = ঔ / ৌ, q = ঋ, E = ঐ, S = ষ, G = ঙ, J = ঞ, y = য় everywhere, TH = ট্হ, "Kh" = ক্হ.
 * Two consonants in a row join (kSh = ক্ষ, bY = ব্য, jihba = জিহ্বা); an "o" between them keeps them apart (apnader / aponader).
 */
object Avro {
    private const val H = "\u09CD" // hasant

    private val SP = mapOf("ng" to "ং", ":" to "ঃ", "C" to "ঁ", "t_" to "ৎ", "Tt" to "ৎ", "t`" to "ৎ", "TH" to "ৎ")   // [R31] TH added (OLD: no TH)

    // independent form, dependent (vowel sign) form
    private val V = mapOf(
        "OI" to Pair("ঐ", "ৈ"), "OU" to Pair("ঔ", "ৌ"), "rri" to Pair("ঋ", "ৃ"),
        "ii" to Pair("ঈ", "ী"), "ee" to Pair("ঈ", "ী"), "uu" to Pair("ঊ", "ূ"), "oo" to Pair("ও", "ো"),
        "_i" to Pair("ই", "ই"), "#i" to Pair("ই", "ই"), "_u" to Pair("উ", "উ"), "#u" to Pair("উ", "উ"),
        "a" to Pair("আ", "া"), "A" to Pair("আ", "া"), "i" to Pair("ই", "ি"), "I" to Pair("ঈ", "ী"),
        "u" to Pair("উ", "ু"), "U" to Pair("ঊ", "ূ"), "e" to Pair("এ", "ে"),
        "E" to Pair("এ", "ে"),   // [R31] E = e = এ (OLD: E = ঐ; ঐ is OI)
        "O" to Pair("ও", "ো"),
        "W" to Pair("ঔ", "ৌ")    // [R31] capital W = ঔ (OLD: lower-case w = ঔ; w is now ও / ব-ফলা, see convert)
        // OLD: "w" to Pair("ঔ", "ৌ"), "q" to Pair("ঋ", "ৃ")   (q is the consonant ক now; ঋ is rri)
    )

    private val C = mapOf(
        "kh" to "খ", "Kh" to "খ", "KH" to "খ", "kH" to "খ",   // [R31] every capital variant of kh is খ (OLD: only "kh")
        "gg" to "জ${H}ঞ",                                      // [19 Dec 2026, owner] gg = জ্ঞ (biggan = বিজ্ঞান), not গ্গ
        "qh" to "খ",                                            // [R31] qh = খ too
        "gh" to "ঘ", "Ng" to "ঙ", "NG" to "ঞ", "ch" to "ছ", "jh" to "ঝ", "Th" to "ঠ", "Dh" to "ঢ",
        "th" to "থ", "dh" to "ধ", "ph" to "ফ", "bh" to "ভ", "sh" to "শ", "Rh" to "\u09DD",
        "Sh" to "ষ", "SH" to "ষ",                              // [R31] Sh = SH = ষ (OLD: capital S alone was ষ)
        "k" to "ক", "q" to "ক",                                // [R31] q = ক (OLD: q = ঋ)
        "g" to "গ", "G" to "গ",                                // [R31] G = g = গ (OLD: G = ঙ; ঙ is Ng)
        "c" to "চ",
        "j" to "জ", "J" to "জ",                                // [R31] J = j = জ (OLD: J = ঞ; ঞ is NG)
        "T" to "ট", "D" to "ড", "N" to "ণ",
        "t" to "ত", "d" to "দ", "n" to "ন", "p" to "প", "f" to "ফ", "b" to "ব", "v" to "ভ", "m" to "ম",
        "z" to "য", "Y" to "য", "r" to "র", "l" to "ল",
        "S" to "শ",                                            // [R31] S = sh = শ (OLD: S = ষ)
        "s" to "স", "h" to "হ",
        "R" to "\u09DC", "x" to "ক${H}স"
        // y is not here: see convert (য় on its own, য-ফলা after a consonant).  OLD: "y" to "\u09DF"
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
                // [R31] w and y change their meaning AFTER A CONSONANT (the ফলা signs); this must be checked before the tables.
                //  w: after a consonant = ্ব (ব-ফলা), else = ও.   y: after a consonant = ্য (য-ফলা), else = য় (a consonant, takes a vowel sign).
                //  WHY: "bishwas" gave বিশৌআস (w was ঔ) and the owner needs বিশ্বাস; y gave ক্য় instead of ক্য.
                if (len == 1 && (t == "w" || t == "y")) {
                    if (prev) { sb.append(H).append(if (t == "w") "ব" else "য"); prev = true }
                    else if (t == "w") { sb.append("ও"); prev = false }
                    else { sb.append("\u09DF"); prev = true }
                    i += 1; done = true; break
                }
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
