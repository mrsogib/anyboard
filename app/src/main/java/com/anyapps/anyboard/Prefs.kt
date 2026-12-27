package com.anyapps.anyboard

import android.content.Context

val OPTS = listOf(
    "edit" to "Select", "float" to "Float", "clip" to "Clipboard", "voice" to "Voice typing",
    "onehand" to "One-handed", "theme" to "Theme (AMOLED)", "resize" to "Resize", "emoji" to "Emoji",
    "keymap" to "Key map / learn", "settings" to "Settings"
)

// ---------------------------------------------------------------------------------------------------------------------------------
// NEW [16 Dec 2026] OWNER REQUIREMENT [R20] (README, "Protected requirements"): DEFAULT SETTINGS = the owner's own settings.
//  WHAT: a fresh install starts with exactly what the owner uses (screenshots of his Settings, 16 Dec 2026):
//        toolbar buttons Float, One-handed, Clipboard, Select (in this order); menu items Theme, Key map / learn, Settings;
//        vibration on at 50 %; key sound on at 15 %; follow the phone's colours on, in-app theme Dark, pure black off;
//        contrast of Shift / Backspace / Enter / ?123 = High; space between keys = Normal; keyboard height 92 %; bar height 40 dp.
//  HOW:  every value is a "default" argument (what is used while the setting has never been saved). The constants below are the single
//        place for them; Prefs, SettingsActivity and AnyBoardService read them, so the three can never disagree.
//  WHY:  the owner wants the app to start the way he set it up.
//  WHEN: only for a setting that was never saved. A phone where the owner already changed a setting keeps his value: nothing is reset.
//  Do not change a default here without asking the owner.
// ---------------------------------------------------------------------------------------------------------------------------------
private val TOOLBAR_DEFAULT = setOf("float", "onehand", "clip", "edit")
private val MENU_DEFAULT = setOf("theme", "keymap", "settings")
/** The toolbar order of a fresh install (left to right). Items the user never moved follow in this order. */
private val ORDER_DEFAULT = listOf("float", "onehand", "clip", "edit", "voice", "theme", "resize", "emoji", "keymap", "settings")
const val DEF_VIBRATION_STRENGTH = 50
const val DEF_SOUND = true
const val DEF_SOUND_STRENGTH = 15
const val DEF_CONTRAST = 1      // 0 Low, 1 High, 2 Max
const val DEF_KEY_GAP = 0       // 0 Normal, 1 Wide, 2 Wider
const val DEF_HEIGHT_PERCENT = 92
const val DEF_BAR_DP = 40

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("anyboard", Context.MODE_PRIVATE)
    fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    fun i(k: String, d: Int) = sp.getInt(k, d)
    fun s(k: String, d: String) = sp.getString(k, d) ?: d
    fun put(k: String, v: Any) {
        val e = sp.edit()
        when (v) {
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is String -> e.putString(k, v)
            is Float -> e.putFloat(k, v)   // before: a Float or Long was silently NOT saved
            is Long -> e.putLong(k, v)
            else -> android.util.Log.w("AnyBoard", "Prefs.put: unsupported type for $k: ${v.javaClass.name}")
        }
        e.apply()
    }

    init {
        // version 2: new default toolbar (Select, Float, Clipboard, Voice) and menu
        if (i("layout_v", 0) < 2) {
            val e = sp.edit()
            sp.all.keys.filter { it.startsWith("tb_") || it.startsWith("mn_") }.forEach { e.remove(it) }
            e.putInt("layout_v", 2).apply()
        }
    }

    /** pre = "tb" (toolbar) or "mn" (menu). Toolbar: float, one-handed, clipboard, select. Menu: theme, key map, settings. (R20) */
    fun opt(pre: String, id: String): Boolean =
        b(pre + "_" + id, if (pre == "tb") id in TOOLBAR_DEFAULT else id in MENU_DEFAULT)   // [R20] (OLD: the menu defaulted to "everything not in the toolbar")

    /** Toolbar order (left to right): Float, One-handed, Clipboard, Select first unless the user reordered. */
    fun order(): List<String> {
        val saved = s("tb_order", "").split(',').filter { id -> OPTS.any { it.first == id } }
        return saved + ORDER_DEFAULT.filter { it !in saved }   // [R20] (OLD: OPTS order: Select, Float, Clipboard, Voice ...)
    }

    val vibrate get() = b("vibrate", true)
    val vibStrength get() = i("vib_str", DEF_VIBRATION_STRENGTH).coerceIn(0, 100)
    val sound get() = b("sound", DEF_SOUND)
    val soundStrength get() = i("snd_str", DEF_SOUND_STRENGTH).coerceIn(0, 100)
    val autoCorrect get() = b("autocorrect", true)
    /** NEW [16 Dec 2026, R22] emoji hints in the suggestion bar (Settings > Typing > Emoji suggestions) */
    val emojiSuggest get() = b("emoji_sugg", true)
    val swipe get() = b("swipe", true)
    val numRow get() = b("numrow", true)
    val preview get() = b("preview", true)
    val amoled get() = b("amoled", false)
    val height get() = i("height", DEF_HEIGHT_PERCENT)
    val floating get() = b("float", false)
    val oneHand get() = i("onehand", 0)

    /** dp: the toolbar row, the row under the keys of the regular keyboard and the grip row of the floating one share this height */
    val barDp get() = i("bar", DEF_BAR_DP).coerceIn(20, 48)
    val followSystem get() = b("follow", true)
    val appTheme get() = i("app_theme", 1)   // used when followSystem is off: 0 light, 1 dark, 2 AMOLED
    /**
     * NEW [18 Dec 2026, owner request] OWNER REQUIREMENT [R29] (README): "Form" fill-up mode, the toggle at the far right of the toolbar (visible on the clipboard
     * plate only). ON = every time the keyboard opens it shows the clipboard plate scrolled to the pinned items; OFF (default) = it opens on the keys.
     */
    val formMode get() = b("form_mode", false)
    /**
     * NEW [27 Dec 2026, owner request] the empty row under the keys (the "bottom row", Settings > Bar height). ON (default) = as before; OFF = the keys run
     * down to the bottom of the keyboard and the row is gone. The floating keyboard's grip row is not affected.
     */
    val bottomRow get() = b("bottom_row", true)
    /** NEW [27 Dec 2026, owner request] toolbar / suggestion row height as a percentage of the visible key height: 50 - 150, default 100. */
    val toolPct get() = i("tool_pct", 100).coerceIn(50, 150)
    val showAvro get() = b("show_avro", true)
    val showBijoy get() = b("show_bijoy", true)
}
