package com.anyapps.anyboard

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

val OPTS = listOf(
    "edit" to "Select", "float" to "Float", "clip" to "Clipboard", "voice" to "Voice typing",
    "onehand" to "One-handed", "theme" to "Theme (AMOLED)", "resize" to "Resize", "emoji" to "Emoji",
    "keymap" to "Key map / learn", "settings" to "Settings"
)
private val TOOLBAR_DEFAULT = setOf("edit", "float", "clip", "voice")

class Prefs(private val ctx: Context) {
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

    /** dp under the last key row, shared by regular and floating mode */
    val bottomDp get() = i("bottom", 12).coerceIn(0, 40)

    /** dp of the grip bar under the floating keyboard */
    val floatMarginDp get() = i("fmargin", 24).coerceIn(12, 48)
    val followSystem get() = b("follow", true)
    val appTheme get() = i("app_theme", 1)   // used when followSystem is off: 0 light, 1 dark, 2 AMOLED
    val showAvro get() = b("show_avro", true)
    val showBijoy get() = b("show_bijoy", true)

    /** keeps the launcher entry in line with the setting (called when the keyboard or the settings start) */
    fun applyHidden() = setAppHidden(b("hide_app", false))

    /** The launcher entry is an alias, so it can be switched off while the keyboard keeps working. */
    fun setAppHidden(hidden: Boolean) {
        put("hide_app", hidden)
        try {
            ctx.packageManager.setComponentEnabledSetting(
                ComponentName(ctx, "com.anyapps.anyboard.Launcher"),
                if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (e: Exception) {
        }
    }
}
