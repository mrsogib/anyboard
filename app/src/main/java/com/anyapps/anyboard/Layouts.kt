package com.anyapps.anyboard

const val T_CHAR = 0
const val T_SHIFT = 1
const val T_DEL = 2
const val T_ENTER = 3
const val T_SPACE = 4
const val T_SYM = 5
const val T_ABC = 6
const val T_PAGE = 7
const val T_PAD = 8

class Key(
    val label: String,
    val w: Float = 1f,
    val type: Int = T_CHAR,
    val alts: String = "",
    val shiftLabel: String? = null,
    val hold: Int = 0 // long-press action: 1 undo, 2 copy, 3 paste
) {
    fun shown(shift: Boolean): String = if (shift) (shiftLabel ?: label.uppercase()) else label
    val altList: List<String> get() = if (alts.isBlank()) emptyList() else alts.trim().split(' ')
}

object Layouts {
    const val EN = 0
    const val BIJOY = 1
    const val AVRO = 2

    private const val BD = "১২৩৪৫৬৭৮৯০"

    private val LAT = mapOf(
        'a' to "à á â ä æ ã å ā", 'e' to "è é ê ë ē ė ę", 'i' to "î ï í ī į ì", 'o' to "ô ö ò ó œ ø ō õ",
        'u' to "û ü ù ú ū", 'c' to "ç ć č", 'n' to "ñ ń", 's' to "ß ś š", 'y' to "ÿ ý", 'z' to "ž ź ż",
        'l' to "ł", 'd' to "ð"
    )

    // Long-press alternates for Bijoy keys: independent vowels, extra marks, common conjuncts.
    private val BN_ALT = mapOf(
        "ঙ" to "ং ঃ \u0981 \u09CE", "া" to "আ অ", "ি" to "ই ঈ", "ু" to "উ ঊ", "ৃ" to "ঋ এ ঐ ও ঔ",
        "ক" to "ক\u09CDষ", "জ" to "জ\u09CDঞ"
    )

    // ===== Bijoy layout table: "normal shifted" per key. Edit here if your Bijoy differs. =====
    private const val BJ1 = "ঙ ং,য \u09DF,ড ঢ,প ফ,ট ঠ,চ ছ,জ ঝ,হ ঞ,গ ঘ,\u09DC \u09DD"
    private const val BJ2 = "ৃ র\u09CD,ু ূ,ি ী,া অ,\u09CD ।,ব ভ,ক খ,ত থ,দ ধ"
    private const val BJ3 = "\u09CDর \u09CDয,ও ৗ,ে ৈ,র ল,ন ণ,স ষ,ম শ"

    private val HOLD = intArrayOf(1, 2, 2, 3) // z x c v

    private fun pairs(s: String) = s.split(',').map { it.split(' ') }

    private fun bnAlt(l: String, numRow: Boolean, i: Int): String =
        ((if (!numRow && i >= 0) "${BD[i]} " else "") + (BN_ALT[l] ?: "")).trim()

    private fun latAlt(c: Char, mode: Int, numRow: Boolean, i: Int): String {
        val d = if (!numRow && i >= 0) "${(i + 1) % 10} " else ""
        val l = if (mode == EN) (LAT[c] ?: "") else when (c) {
            'n' -> "ং \u0981 ঃ"
            't' -> "\u09CE"
            else -> ""
        }
        return (d + l).trim()
    }

    fun build(mode: Int, page: Int, numRow: Boolean): List<List<Key>> {
        val rows = ArrayList<List<Key>>()
        val bn = mode != EN
        val dg = if (bn) BD else "1234567890"
        if (numRow) rows.add(dg.map { Key(it.toString()) })
        val sp = Key(
            when (mode) {
                EN -> "English"
                BIJOY -> "বাংলা · বিজয়"
                else -> "বাংলা · অভ্র"
            }, 4f, T_SPACE
        )
        if (page == 0) {
            val top = ArrayList<Key>()
            val mid = ArrayList<Key>()
            val low = ArrayList<Key>()
            if (mode == BIJOY) {
                pairs(BJ1).forEachIndexed { i, p -> top.add(Key(p[0], 1f, T_CHAR, bnAlt(p[0], numRow, i), p[1])) }
                pairs(BJ2).forEach { p -> mid.add(Key(p[0], 1f, T_CHAR, bnAlt(p[0], true, -1), p[1])) }
                pairs(BJ3).forEachIndexed { i, p ->
                    low.add(if (i < 4) Key(p[0], 1f, T_CHAR, "", p[1], HOLD[i]) else Key(p[0], 1f, T_CHAR, bnAlt(p[0], true, -1), p[1]))
                }
            } else {
                "qwertyuiop".forEachIndexed { i, c -> top.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, numRow, i))) }
                "asdfghjkl".forEach { c -> mid.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, true, -1))) }
                "zxcvbnm".forEachIndexed { i, c ->
                    low.add(if (i < 4) Key(c.toString(), 1f, T_CHAR, "", null, HOLD[i]) else Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, true, -1)))
                }
            }
            val dot = if (mode == AVRO) Key("।", 1f, T_CHAR, ". ? ! : ; … ॥")
            else Key(".", 1f, T_CHAR, if (bn) "। ॥ ? ! : ; …" else "? ! : ; ' \" - …")
            rows.add(top)
            rows.add(listOf(Key("", 0.5f, T_PAD)) + mid + Key("", 0.5f, T_PAD))
            rows.add(listOf(Key("⇧", 1.5f, T_SHIFT)) + low + Key("⌫", 1.5f, T_DEL))
            rows.add(listOf(Key("?123", 1.5f, T_SYM), Key(",", 1f, T_CHAR, "; : ! ? ' \" -"), sp, dot, Key("↵", 1.5f, T_ENTER)))
        } else {
            val s1 = if (page == 1) listOf("@", "#", "৳", "%", "&", "-", "+", "(", ")", "/")
            else listOf("$", "€", "£", "¥", "₹", "©", "®", "™", "°", "•")
            val s2 = if (page == 1) listOf("*", "\"", "'", ":", ";", "!", "?", "_", "=")
            else listOf("[", "]", "\\", "|", "^", "±", "×", "÷", "§")
            val s3 = if (page == 1) listOf("~", "`", "<", ">", "{", "}", "¿")
            else listOf("¡", "…", "«", "»", "‹", "›", "¶")
            rows.add(s1.map { Key(it) })
            rows.add(listOf(Key("", 0.5f, T_PAD)) + s2.map { Key(it) } + Key("", 0.5f, T_PAD))
            rows.add(listOf(Key(if (page == 1) "=\\<" else "1/2", 1.5f, T_PAGE)) + s3.map { Key(it) } + Key("⌫", 1.5f, T_DEL))
            rows.add(listOf(Key("ABC", 1.5f, T_ABC), Key(","), sp, Key("."), Key("↵", 1.5f, T_ENTER)))
        }
        return rows
    }
}
