package com.anyapps.anyboard

import android.content.Context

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
