package com.anyapps.anyboard

import android.content.Context

val OPTS = listOf(
    "edit" to "Text editing", "clip" to "Clipboard", "float" to "Floating keyboard",
    "onehand" to "One-handed", "theme" to "Theme (AMOLED)", "resize" to "Resize", "emoji" to "Emoji", "keymap" to "Key map / learn", "settings" to "Settings"
)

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
        }
        e.apply()
    }

    /** pre = "tb" (toolbar) or "mn" (menu). Defaults: toolbar = float + voice; menu = everything else. */
    fun opt(pre: String, id: String): Boolean =
        b(pre + "_" + id, if (pre == "tb") (id == "float") else (id != "float"))

    /** Toolbar order (left to right), saved from the drag list in Settings. */
    fun order(): List<String> {
        val saved = s("tb_order", "").split(',').filter { id -> OPTS.any { it.first == id } }
        return saved + OPTS.map { it.first }.filter { it !in saved }
    }

    val vibrate get() = b("vibrate", true)
    val sound get() = b("sound", false)
    val suggest get() = b("suggest", true)
    val swipe get() = b("swipe", true)
    val numRow get() = b("numrow", true)
    val preview get() = b("preview", true)
    val amoled get() = b("amoled", false)
    val height get() = i("height", 100)
    val floating get() = b("float", false)
    val oneHand get() = i("onehand", 0)
}
