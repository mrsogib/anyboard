package com.anyapps.anyboard

import android.content.Context

val OPTS = listOf(
    "edit" to "Select", "float" to "Float", "clip" to "Clipboard", "voice" to "Voice typing",
    "onehand" to "One-handed", "theme" to "Theme (AMOLED)", "resize" to "Resize", "emoji" to "Emoji",
    "keymap" to "Key map / learn", "settings" to "Settings"
)
private val TOOLBAR_DEFAULT = setOf("edit", "float", "clip", "voice")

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

    /** pre = "tb" (toolbar) or "mn" (menu). Toolbar: select, float, clipboard, voice. Menu: everything else. */
    fun opt(pre: String, id: String): Boolean =
        b(pre + "_" + id, if (pre == "tb") id in TOOLBAR_DEFAULT else id !in TOOLBAR_DEFAULT)

    /** Toolbar order (left to right): Select, Float, Clipboard first unless the user reordered. */
    fun order(): List<String> {
        val saved = s("tb_order", "").split(',').filter { id -> OPTS.any { it.first == id } }
        return saved + OPTS.map { it.first }.filter { it !in saved }
    }

    val vibrate get() = b("vibrate", true)
    val vibStrength get() = i("vib_str", 50).coerceIn(0, 100)
    val sound get() = b("sound", false)
    val soundStrength get() = i("snd_str", 50).coerceIn(0, 100)
    val autoCorrect get() = b("autocorrect", true)
    val swipe get() = b("swipe", true)
    val numRow get() = b("numrow", true)
    val preview get() = b("preview", true)
    val amoled get() = b("amoled", false)
    val height get() = i("height", 100)
    val floating get() = b("float", false)
    val oneHand get() = i("onehand", 0)

    /** dp: the toolbar row, the row under the keys of the regular keyboard and the grip row of the floating one share this height */
    val barDp get() = i("bar", 32).coerceIn(20, 48)
    val followSystem get() = b("follow", true)
    val appTheme get() = i("app_theme", 1)   // used when followSystem is off: 0 light, 1 dark, 2 AMOLED
    val showAvro get() = b("show_avro", true)
    val showBijoy get() = b("show_bijoy", true)
}
