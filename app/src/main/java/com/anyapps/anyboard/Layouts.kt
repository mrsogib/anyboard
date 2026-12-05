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

/** hold: long-press action 1 undo, 2 copy, 3 paste, 4 open clipboard, 5 redo. icon: Icons.* or -1. */
class Key(
    val label: String,
    val w: Float = 1f,
    val type: Int = T_CHAR,
    val alts: String = "",
    val shiftLabel: String? = null,
    val hold: Int = 0,
    val icon: Int = -1
) {
    val isNum: Boolean get() = type == T_CHAR && label.length == 1 && label[0].isDigit()

    /** upper = capital letters / shifted letters; sym = number row shows its symbols (only after an explicit Shift tap). */
    fun shown(upper: Boolean, sym: Boolean): String =
        if (isNum) (if (sym) (shiftLabel ?: label) else label)
        else if (upper) (shiftLabel ?: label.uppercase()) else label

    val altList: List<String> get() = if (alts.isBlank()) emptyList() else alts.trim().split(' ')
}

object Layouts {
    const val EN = 0
    const val BIJOY = 1
    const val AVRO = 2

    private const val BD = "১২৩৪৫৬৭৮৯০"
    private const val SHSYM = "!@#\$%^&*()"

    // Gboard-style symbol hints on letter keys (first item of the long-press popup)
    private val HINT = mapOf(
        'q' to "%", 'w' to "\\", 'e' to "|", 'r' to "=", 't' to "[", 'y' to "]", 'u' to "<", 'i' to ">",
        'o' to "{", 'p' to "}", 'a' to "@", 's' to "#", 'd' to "\$", 'f' to "_", 'g' to "&", 'h' to "-",
        'j' to "+", 'k' to "(", 'l' to ")", 'z' to "*", 'x' to "\"", 'c' to "'", 'v' to ":",
        'b' to ";", 'n' to "!", 'm' to "?"
    )

    private val LAT = mapOf(
        'a' to "à á â ä æ ã å ā", 'e' to "è é ê ë ē ė ę", 'i' to "î ï í ī į ì", 'o' to "ô ö ò ó œ ø ō õ",
        'u' to "û ü ù ú ū", 'c' to "ç ć č", 'n' to "ñ ń", 's' to "ß ś š", 'y' to "ÿ ý", 'z' to "ž ź ż",
        'l' to "ł", 'd' to "ð"
    )

    private val AVRO_ALT = mapOf(
        'n' to "ং \u0981 ঃ", 't' to "\u09CE", 'r' to "ঋ ৃ \u09DC \u09DD", 'y' to "\u09DF",
        'k' to "ক\u09CDষ", 'g' to "জ\u09CDঞ"
    )

    private val SYMALT = mapOf(
        "$" to "৳ ¢ £ € ¥ ₹", "-" to "_ – — •", "(" to "[ { <", ")" to "] } >", "/" to "÷ \\", "*" to "† ‡ ★",
        "+" to "± ×", "\"" to "“ ” „ « »", "'" to "‘ ’ ‚ ‹ ›", "!" to "¡", "?" to "¿", "=" to "≠ ≈ ∞",
        "%" to "‰", "#" to "№", "&" to "§", "~" to "≈"
    )

    // number-row popups (first item = the digit itself)
    private val NUMALT = listOf(
        "1 ¹ ½ ⅓ ¼ ⅕ ⅙ ⅛", "2 ² ⅔ ⅖", "3 ³ ¾ ⅗ ⅜", "4 ⁴ ⅘", "5 ⁵ ⅚ ⅝", "6 ⁶", "7 ⁷ ⅞", "8 ⁸", "9 ⁹"
    )

    // Bijoy independent vowels, extra marks, common conjuncts (long-press)
    private val BN_ALT = mapOf(
        "ঙ" to "ং ঃ \u0981 \u09CE", "া" to "আ অ", "ি" to "ই ঈ", "ু" to "উ ঊ", "ৃ" to "ঋ এ ঐ ও ঔ",
        "ক" to "ক\u09CDষ", "জ" to "জ\u09CDঞ"
    )

    // ===== Bijoy layout table (checked against a physical Bijoy keyboard): "normal shifted" =====
    private const val BJ1 = "ঙ ং,য \u09DF,ড ঢ,প ফ,ট ঠ,চ ছ,জ ঝ,হ ঞ,গ ঘ,\u09DC \u09DD"
    private const val BJ2 = "ৃ র\u09CD,ু ূ,ি ী,া অ,\u09CD ।,ব ভ,ক খ,ত থ,দ ধ"
    private const val BJ3 = "\u09CDর \u09CDয,ও ৗ,ে ৈ,র ল,ন ণ,স ষ,ম শ"

    private val HOLD = intArrayOf(1, 2, 2, 3) // z x c v : undo copy copy paste (y = redo, hold 5)

    private fun pairs(s: String) = s.split(',').map { it.split(' ') }

    // every Bangla letter appears once: popup letters already on a key (or its Shift) are dropped
    private val BJ_USED: Set<String> by lazy { (pairs(BJ1) + pairs(BJ2) + pairs(BJ3)).flatten().toSet() }

    private fun bnAlt(l: String, numRow: Boolean, i: Int): String {
        val extra = (BN_ALT[l] ?: "").split(' ').filter { it.isNotEmpty() && it !in BJ_USED }.distinct().joinToString(" ")
        return ((if (!numRow && i >= 0) "${BD[i]} " else "") + extra).trim()
    }

    private fun latAlt(c: Char, mode: Int, numRow: Boolean, i: Int): String {
        val d = if (!numRow && i >= 0) "${(i + 1) % 10} " else ""
        val h = (HINT[c] ?: "") + " "
        val l = if (mode == EN) (LAT[c] ?: "") else (AVRO_ALT[c] ?: "")
        return (d + h + l).trim()
    }

    private fun symKey(s: String) = Key(s, 1f, T_CHAR, SYMALT[s] ?: "")

    fun build(mode: Int, page: Int, numRow: Boolean): List<List<Key>> {
        val rows = ArrayList<List<Key>>()
        val bn = mode != EN
        val dg = if (bn) BD else "1234567890"
        if (numRow) rows.add(dg.mapIndexed { i, ch ->
            Key(ch.toString(), 1f, T_CHAR, if (!bn && i < 9) NUMALT[i] else "", SHSYM[i].toString(), if (i == 9) 4 else 0)
        })
        val sp = Key(
            when (mode) {
                EN -> "English"
                BIJOY -> "বাংলা · বিজয়"
                else -> "বাংলা · অভ্র"
            }, 5f, T_SPACE
        )
        val enter = Key("", 1.5f, T_ENTER, icon = Icons.ENTER)
        val del = Key("", 1.5f, T_DEL, icon = Icons.DEL)
        if (page == 0) {
            val top = ArrayList<Key>()
            val mid = ArrayList<Key>()
            val low = ArrayList<Key>()
            if (mode == BIJOY) {
                pairs(BJ1).forEachIndexed { i, p ->
                    top.add(Key(p[0], 1f, T_CHAR, bnAlt(p[0], numRow, i), p[1], if (i == 5) 5 else 0))
                }
                pairs(BJ2).forEach { p -> mid.add(Key(p[0], 1f, T_CHAR, bnAlt(p[0], true, -1), p[1])) }
                pairs(BJ3).forEachIndexed { i, p ->
                    low.add(if (i < 4) Key(p[0], 1f, T_CHAR, "", p[1], HOLD[i]) else Key(p[0], 1f, T_CHAR, "", p[1]))
                }
            } else {
                "qwertyuiop".forEachIndexed { i, c ->
                    top.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, numRow, i), null, if (c == 'y') 5 else 0))
                }
                "asdfghjkl".forEach { c -> mid.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, true, -1))) }
                "zxcvbnm".forEachIndexed { i, c ->
                    low.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, true, -1), null, if (i < 4) HOLD[i] else 0))
                }
            }
            val dot = if (mode == AVRO) Key("।", 1f, T_CHAR, ". ? ! : ; … ॥")
            else Key(".", 1f, T_CHAR, if (bn) "। ॥ ? ! : ; …" else "? ! : ; ' \" - …")
            rows.add(top)
            rows.add(listOf(Key("", 0.5f, T_PAD)) + mid + Key("", 0.5f, T_PAD))
            rows.add(listOf(Key("", 1.5f, T_SHIFT, icon = Icons.SHIFT)) + low + del)
            rows.add(listOf(Key("?123", 1.5f, T_SYM), Key(",", 1f, T_CHAR, "; : ! ? ' \" -"), sp, dot, enter))
        } else {
            val s1: List<String>
            val s2: List<String>
            val s3: List<String>
            if (page == 1) {
                s1 = listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/", "*")
                s2 = listOf("\"", "'", ":", ";", "!", "?", "%", "`", "÷", "=", "×")
                s3 = listOf("π", "√", "{", "}", "[", "]", "^", ">", "<")
            } else {
                s1 = listOf("~", "|", "•", "§", "∆", "£", "¢", "€", "¥", "₹", "৳")
                s2 = listOf("°", "\\", "©", "®", "™", "✓", "±", "¿", "¡", "…", "¶")
                s3 = listOf("«", "»", "‹", "›", "†", "‡", "★", "№", "≈")
            }
            rows.add(s1.map { symKey(it) })
            rows.add(s2.map { symKey(it) })
            rows.add(listOf(Key(if (page == 1) "=\\<" else "?123", 1.5f, T_PAGE)) + s3.map { symKey(it) } + del)
            rows.add(listOf(Key("ABC", 1.5f, T_ABC), Key(","), sp, Key("."), enter))
        }
        return rows
    }
}
