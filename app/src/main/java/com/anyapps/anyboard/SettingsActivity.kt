package com.anyapps.anyboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var s1: TextView
    private lateinit var s2: TextView
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        val sv = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(18), dp(18), dp(18), dp(40))
        sv.addView(col)

        fun title(t: String) {
            val v = TextView(this)
            v.text = t
            v.textSize = 18f
            v.setPadding(0, dp(18), 0, dp(6))
            col.addView(v)
        }
        fun btn(t: String, a: () -> Unit) {
            val v = Button(this)
            v.text = t
            v.setOnClickListener { a() }
            col.addView(v)
        }
        fun sw(t: String, key: String, def: Boolean) {
            val v = Switch(this)
            v.text = t
            v.isChecked = prefs.b(key, def)
            v.setOnCheckedChangeListener { _, c -> prefs.put(key, c) }
            v.setPadding(0, dp(8), 0, dp(8))
            col.addView(v)
        }

        val h = TextView(this)
        h.text = "AnyBoard"
        h.textSize = 26f
        col.addView(h)

        title("Setup")
        s1 = TextView(this); col.addView(s1)
        btn("1. Enable AnyBoard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        s2 = TextView(this); col.addView(s2)
        btn("2. Select AnyBoard as keyboard") {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
        title("Try it")
        val et = EditText(this)
        et.hint = "Type here to test"
        col.addView(et)

        title("Typing")
        sw("Word suggestion bar (no autocorrect)", "suggest", true)
        sw("Swipe typing (English)", "swipe", true)
        sw("Number row", "numrow", true)
        sw("Key preview popup", "preview", true)
        title("Feedback")
        sw("Vibration", "vibrate", true)
        sw("Key sound", "sound", false)
        title("Look")
        sw("Pure black (AMOLED) in dark mode", "amoled", false)
        val hl = TextView(this)
        hl.text = "Keyboard height"
        col.addView(hl)
        val sb = SeekBar(this)
        sb.max = 60
        sb.progress = (prefs.height - 70).coerceIn(0, 60)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { prefs.put("height", p + 70) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(sb)

        title("Data")
        btn("Forget learned words") {
            Dict.get(this).clearLearned()
            Toast.makeText(this, "Done", Toast.LENGTH_SHORT).show()
        }
        btn("Clear clipboard history") {
            prefs.put("clips", "")
            Toast.makeText(this, "Done", Toast.LENGTH_SHORT).show()
        }
        setContentView(sv)
    }

    override fun onResume() {
        super.onResume()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val en = imm.enabledInputMethodList.any { it.packageName == packageName }
        val cur = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        s1.text = if (en) "✓ Enabled" else "Not enabled yet"
        s2.text = if (cur.startsWith(packageName)) "✓ Selected" else "Not selected yet"
    }
}
