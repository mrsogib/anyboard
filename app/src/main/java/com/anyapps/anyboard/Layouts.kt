package com.anyapps.anyboard

const val T_CHAR = 0
const val T_SHIFT = 1
const val T_DEL = 2
const val T_ENTER = 3
const val T_SPACE = 4
const val T_SYM = 5
const val T_ABC = 6
const val T_PAD = 8

/**
 * One key of the keyboard.
 *
 * [hold] is a long-press ACTION that replaces the popup. It only works after an explicit Shift tap ("power" mode),
 * except Enter's, which always works:
 *   1 undo, 2 copy, 3 paste, 5 redo, 7 select all, 8 cut, 6 open emoji (long-press Enter, no Shift needed).
 * (There is deliberately no action 4: the clipboard opens from the toolbar icon or Shift + long-press Space.)
 * Defaults to 0 = no action, the popup of [alts] is shown instead.
 *
 * [shiftAlts] = long-press popup while Shift is on. [ext] = the strip under the key also counts as this key.
 * [cross] = the popup is an arrow pad (up on top, left/down/right below). [icon] = Icons.* or -1.
 */
class Key(
    val label: String,
    val w: Float = 1f,
    val type: Int = T_CHAR,
    val alts: String = "",
    val shiftLabel: String? = null,
    val hold: Int = 0,
    val icon: Int = -1,
    val shiftAlts: String = "",
    val cross: Boolean = false,
    val ext: Boolean = false
) {
    val isNum: Boolean get() = type == T_CHAR && label.length == 1 && label[0].isDigit()

    /** upper = capital letters / shifted letters; sym = number row shows its symbols (only after an explicit Shift tap). */
    fun shown(upper: Boolean, sym: Boolean): String =
        if (isNum) (if (sym) (shiftLabel ?: label) else label)
        else if (upper) (shiftLabel ?: label.uppercase()) else label

    val altList: List<String> get() = split(alts)
    val shiftAltList: List<String> get() = split(shiftAlts)
    private fun split(s: String) = s.split(' ').filter { it.isNotEmpty() }
}

object Layouts {
    const val EN = 0
    const val BIJOY = 1
    const val AVRO = 2

    fun name(mode: Int) = when (mode) { BIJOY -> "Bijoy"; AVRO -> "Avro"; else -> "English" }

    private const val BD = "১২৩৪৫৬৭৮৯০"
    private const val SHSYM = "!@#\$%^&*()"

    /**
     * OWNER REQUIREMENT [R1] + [R16] (README, "Protected requirements"): the symbol positions below, the symbol plate in [build]
     * and the shifted-Bijoy symbols are the owner's hand-made layout. They were lost once by a "tidy-up" and had to be recovered.
     * NEVER move, merge, add or remove a symbol here without asking the owner first. (z x c n were added on the owner's request,
     * 13 Dec 2026, because those keys had no symbols at all.)
     *
     * Symbols behind the letter keys. They follow the symbol plate BY POSITION: q..p = the plate's 3rd row, a..l = its 4th row.
     * The first symbol is the key's own face on the plate, the rest are its extras. Each symbol sits behind exactly one letter
     * key (no letter key repeats a symbol that another letter key already carries):
     *
     *   q w e r t y u i o p :   ~  :  ;  √ π µ  _  -  =  +  [  ]
     *   a s d f g h j k l   :   "  '  °  ©  < ≤  > ≥  ∆  {  }
     *   v b m               :   \  /  ?     (the 4th plate row's last three keys)
     *   z x c n             :   € £ ¥ ₹ ¢ | “ ” ‘ ’ „ | ← → ↑ ↓ | ¿ ¡ § †   (currencies, typographic quotes, arrows, Spanish marks)
     *   OWNER REQUEST [16 Dec 2026]: ≤ ≥ π µ mirror the plate (√ π µ on r, < ≤ on g, > ≥ on h) and « ‹ » › sit behind ( ) of the number
     *   row (Shift), as on the plate. So c, which carried ≤ ≥ π µ before, now carries arrows (no symbol behind two letter keys).
     *
     * Avro and Bijoy read this same table through their `hint` letter, so every Bangla key (plain and shifted) gets the symbols
     * of the English key at its position. Plate-only extras (× ★ on *, № on #, ∞ ‰ on %) sit behind the number row instead.
     * Keep this table and the symbol plate in [build] in sync.
     */
    private val SYM = mapOf(
        'q' to "~", 'w' to ":", 'e' to ";", 'r' to "√ π µ", 't' to "_", 'y' to "- — –", 'u' to "= ≠ ≈", 'i' to "+ ±", 'o' to "[", 'p' to "]",
        'a' to "\"", 's' to "' `", 'd' to "° • ¶ ৳", 'f' to "© ® ™ ✓", 'g' to "< ≤", 'h' to "> ≥", 'j' to "∆", 'k' to "{", 'l' to "}",
        'v' to "\\ |", 'b' to "/ ÷", 'm' to "?",
        'z' to "€ £ ¥ ₹ ¢", 'x' to "“ ” ‘ ’ „", 'c' to "← → ↑ ↓", 'n' to "¿ ¡ § †"
    )

    private val LAT = mapOf(
        'a' to "à á â ä æ ã å ā", 'e' to "è é ê ë ē ė ę", 'i' to "î ï í ī į ì", 'o' to "ô ö ò ó œ ø ō õ",
        'u' to "û ü ù ú ū", 'c' to "ç ć č", 'n' to "ñ ń", 's' to "ß ś š", 'y' to "ÿ ý", 'z' to "ž ź ż",
        'l' to "ł", 'd' to "ð"
    )

    private val AVRO_ALT = mapOf(
        'n' to "ং \u0981 ঃ", 't' to "\u09CE", 'r' to "ঋ ৃ \u09DC \u09DD", 'y' to "\u09DF",
        // NEW [18 Dec 2026, owner request, R31] long-press w in Avro: ঃ  :  ।  (in that order; the typed colon is a plain colon,
        // only the letters of a word are converted). The plain ":" that SYM already puts behind w is not repeated (see latAlt).
        'w' to "ঃ : ।"
    )

    // OWNER REQUIREMENT [R2] + [R15] (README, "Protected requirements"): long-press of the digit keys 1..9, 0 (fractions, powers,
    // and for 0: ⁰ ⁿ ∅ °). They show on the number row AND on the symbol plate's digit row, in English, Avro and Bijoy. In the
    // Bangla modes the Latin digit comes first, so Latin digits stay reachable. They were once removed by mistake. Do not
    // remove them without asking.
    private val NUMALT = listOf(
        "¹ ½ ⅓ ¼ ⅕ ⅙ ⅛", "² ⅔ ⅖", "³ ¾ ⅗ ⅜", "⁴ ⅘", "⁵ ⅚ ⅝", "⁶", "⁷ ⅞", "⁸", "⁹", "⁰ ⁿ ∅ °"
    )

    // Bijoy: vowel letters on the vowel-sign keys, extra marks. (ঁ is on Shift+hold of ন/ণ, ৎ on hold of ত.)
    private val BN_ALT = mapOf(
        "ঙ" to "ঃ", "া" to "আ অ", "ি" to "ই ঈ", "ু" to "উ ঊ", "ৃ" to "ঋ এ ঐ ও ঔ", "ত" to "\u09CE"
    )
    private val BN_SHIFT_ALT = mapOf("ন" to "\u0981")

    // ===== Bijoy layout table (checked against a physical Bijoy keyboard): "normal shifted" =====
    // OWNER REQUIREMENT [R3]: Bijoy follows the basic HARDWARE Bijoy keyboard layout. Do not rearrange these keys.
    // The shifted Bijoy plate also carries the same long-press symbols as the English key at that position ([bijoyKey] `hint`).
    private const val BJ1 = "ঙ ং,য \u09DF,ড ঢ,প ফ,ট ঠ,চ ছ,জ ঝ,হ ঞ,গ ঘ,\u09DC \u09DD"
    private const val BJ2 = "ৃ র\u09CD,ু ূ,ি ী,া অ,\u09CD ।,ব ভ,ক খ,ত থ,দ ধ"
    private const val BJ3 = "\u09CDর \u09CDয,ও ৗ,ে ৈ,র ল,ন ণ,স ষ,ম শ"

    // after the hasant key: vowel signs show their full vowel (ও keeps the opposite order: sign upfront)
    private val HASANT = mapOf(
        "া" to "আ", "ি" to "ই", "ী" to "ঈ", "ু" to "উ", "ূ" to "ঊ", "ৃ" to "ঋ", "ে" to "এ", "ৈ" to "ঐ",
        "ও" to "ো", "ৗ" to "ৌ"
    )

    /**
     * Hold actions of the bottom letter row, left to right: z = undo (1), x = CUT (8), c = copy (2), v = paste (3).
     * Not a mistake: x really cuts. Its on-key hint says "cut" and the 'a' key says "all" (select all, action 7).
     * y = redo (5) is set where the top row is built.
     */
    private val HOLD = intArrayOf(1, 8, 2, 3)

    private fun pairs(s: String) = s.split(',').map { it.split(' ') }

    private val BJ_USED: Set<String> by lazy { (pairs(BJ1) + pairs(BJ2) + pairs(BJ3)).flatten().toSet() }

    private fun bnAlt(l: String, numRow: Boolean, i: Int, hint: Char?): String {
        val extra = (BN_ALT[l] ?: "").split(' ').filter { it.isNotEmpty() && it !in BJ_USED }.distinct().joinToString(" ")
        val sym = if (hint != null) SYM[hint] ?: "" else ""   // the same symbols as on the English keys, after the Bangla extras
        return ((if (!numRow && i >= 0) "${BD[i]} " else "") + extra + " " + sym).trim()
    }

    private fun latAlt(c: Char, mode: Int, numRow: Boolean, i: Int): String {
        val d = if (!numRow && i >= 0) "${(i + 1) % 10} " else ""
        // CHANGE [18 Dec 2026, R31] in Avro the w key shows ঃ : । (AVRO_ALT) and the ":" of SYM is part of that list, so it is not added twice.
        // OLD: val h = (SYM[c] ?: "") + " "   (w showed : only)
        val h = if (mode == AVRO && c == 'w') "" else (SYM[c] ?: "") + " "
        val l = if (mode == EN) (LAT[c] ?: "") else (AVRO_ALT[c] ?: "")
        return (d + h + l).trim()
    }

    /** a symbol-plate key */
    private fun sk(s: String, alts: String = "", cross: Boolean = false, w: Float = 1f) = Key(s, w, T_CHAR, alts, null, 0, -1, "", cross)

    private fun bijoyKey(p: List<String>, hasant: Boolean, alts: String, hold: Int = 0, hint: Char? = null): Key {
        val a = if (hasant) HASANT[p[0]] ?: p[0] else p[0]
        val b = if (hasant) HASANT[p[1]] ?: p[1] else p[1]
        // the shifted Bijoy plate carries the same symbols as the English keys at that position
        val sh = ((BN_SHIFT_ALT[p[0]] ?: "") + " " + (if (hint != null) SYM[hint] ?: "" else "")).trim()
        return Key(a, 1f, T_CHAR, alts, b, hold, -1, sh)
    }

    fun build(mode: Int, page: Int, numRow: Boolean, hasant: Boolean = false): List<List<Key>> {
        val rows = ArrayList<List<Key>>()
        val bn = mode != EN
        val dg = if (bn) BD else "1234567890"
        if (numRow || page == 1) rows.add(dg.mapIndexed { i, ch ->
            val face = if (i == 3 && bn) "৳" else SHSYM[i].toString()
            val behind = when {
                i == 3 -> if (bn) "$" else "৳"
                i == 2 -> "№"
                i == 4 -> "∞ ‰"
                i == 7 -> "× ★"
                i == 8 -> "« ‹"   // [16 Dec 2026] behind ( : mirrors the symbol plate
                i == 9 -> "» ›"   // [16 Dec 2026] behind ) : mirrors the symbol plate
                bn && i == 6 -> "\u0981"   // Shift + hold 7 (&) = ঁ
                else -> ""
            }
            Key(ch.toString(), 1f, T_CHAR, (if (bn) "${(i + 1) % 10} " else "") + NUMALT[i], face, 0, -1, behind)
        })
        val sp = Key(name(mode), 5f, T_SPACE, ext = true)
        val enter = Key("", 1.5f, T_ENTER, icon = Icons.ENTER, hold = 6, ext = true)
        val del = Key("", 1.5f, T_DEL, icon = Icons.DEL)
        if (page == 0) {
            val top = ArrayList<Key>()
            val mid = ArrayList<Key>()
            val low = ArrayList<Key>()
            if (mode == BIJOY) {
                "qwertyuiop".let { q ->
                    pairs(BJ1).forEachIndexed { i, p -> top.add(bijoyKey(p, hasant, bnAlt(p[0], numRow, i, q[i]), if (i == 5) 5 else 0, q[i])) }
                }
                "asdfghjkl".let { q -> pairs(BJ2).forEachIndexed { i, p -> mid.add(bijoyKey(p, hasant, bnAlt(p[0], true, -1, q[i]), if (i == 0) 7 else 0, q[i])) } }
                "zxcvbnm".let { q ->
                    pairs(BJ3).forEachIndexed { i, p -> low.add(bijoyKey(p, hasant, bnAlt(p[0], true, -1, q[i]), if (i < 4) HOLD[i] else 0, q[i])) }
                }
            } else {
                "qwertyuiop".forEachIndexed { i, c ->
                    top.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, numRow, i), null, if (c == 'y') 5 else 0))
                }
                "asdfghjkl".forEach { c -> mid.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, true, -1), null, if (c == 'a') 7 else 0)) }
                "zxcvbnm".forEachIndexed { i, c ->
                    low.add(Key(c.toString(), 1f, T_CHAR, latAlt(c, mode, true, -1), null, if (i < 4) HOLD[i] else 0))
                }
            }
            // Bijoy and Avro share one dot key: the Bangla full stop is the face, the Latin dot and "…" are behind it.
            // (Before: two identical branches, one per mode.)
            val dot = if (bn) Key("।", 1f, T_CHAR, ". …") else Key(".", 1f, T_CHAR, "…")
            rows.add(top)
            rows.add(listOf(Key("", 0.5f, T_PAD)) + mid + Key("", 0.5f, T_PAD))
            rows.add(listOf(Key("", 1.5f, T_SHIFT, icon = Icons.SHIFT)) + low + del)
            rows.add(listOf(Key("?123", 1.5f, T_SYM, ext = true), Key(",", 1f, T_CHAR, ";"), sp, dot, enter))
        } else {
            // symbol plate: 4 rows of 10 keys + the bottom row. Every symbol has its own key; a second symbol sits behind it.
            // $ and ৳: the one that matches the keyboard is on the face, the other is behind.
            val cur = if (bn) sk("৳", "$") else sk("$", "৳")
            rows.add(listOf(sk("!"), sk("@"), sk("#", "№"), cur, sk("%", "∞ ‰"), sk("^", "↑ ← ↓ →", true), sk("&"), sk("*", "× ★"), sk("(", "« ‹"), sk(")", "» ›")))
            // OWNER REQUEST [15 Dec 2026]: ≤ ≥ π µ are on the symbol plate, each BEHIND an existing key (hold the key). No key was added or
            // removed, so the plate of R1 below is unchanged.
            // OWNER REQUEST [16 Dec 2026] (revision, README R1): µ now sits on √ together with π (OLD: µ behind °); the quote signs « ‹ moved
            // behind ( and » › behind ) (OLD: « ‹ behind < and » › behind >), so < keeps only ≤ and > only ≥. The same symbols are
            // behind the matching LETTER keys and number keys (see SYM and the number row above): √ r, < g, > h, ( 9, ) 0.
            // OWNER REQUIREMENT [R1]: 3rd row (10 keys) and 4th row (9 keys + backspace) are the owner's plate. Ask before changing.
            // Every symbol has its own key; a few extras sit behind them.
            rows.add(listOf(
                sk("~"), sk(":"), sk(";"), sk("√", "π µ"), sk("_"), sk("-", "— –"), sk("=", "≠ ≈"), sk("+", "±"), sk("[", "{"), sk("]", "}")
            ))
            // the backspace is as wide as the average of a normal key and Enter; the other nine keys give the space
            val w9 = (10f - (1f + 1.5f) / 2f) / 9f
            rows.add(listOf(
                sk("\"", w = w9), sk("'", "`", w = w9), sk("°", "• ¶", w = w9), sk("©", "® ™ ✓", w = w9), sk("\\", "|", w = w9),
                sk("<", "≤", w = w9), sk(">", "≥", w = w9), sk("/", "÷", w = w9), sk("?", w = w9),
                Key("", (1f + 1.5f) / 2f, T_DEL, icon = Icons.DEL)
            ))
            rows.add(listOf(Key("ABC", 1.5f, T_ABC, ext = true), Key(",", 1f, T_CHAR, ";"), sp, Key(".", 1f, T_CHAR, "…"), enter))
        }
        return rows
    }
}
