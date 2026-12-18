package com.anyapps.anyboard

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The Avro / Bijoy key map: tricky letters and joint letters (যুক্তাক্ষর), opened from the app or from the keyboard menu. */
class KeyMapActivity : Activity() {
    private var tab = 0
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        tab = intent.getIntExtra("tab", Prefs(this).i("mode", 0).let { if (it == Layouts.BIJOY) 1 else 0 })
        show()
    }

    private fun show() {
        title = "Key map"   // (only the name in the recent-apps list now: the screen has no title bar, see R23)
        val sv = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(12), dp(12), dp(32))
        sv.addView(col)
        // CHANGE [16 Dec 2026, R23] the heading is the first line of the page (it scrolls with it); there is no fixed title bar any more
        val head = TextView(this)
        head.text = "Key map"
        head.textSize = 26f
        head.setPadding(dp(4), dp(4), 0, dp(8))
        col.addView(head)

        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        fun tabBtn(t: String, i: Int) {
            val bt = Button(this)
            bt.text = t
            // OWNER REQUIREMENT [R4] (see README, "Protected requirements"): the ACTIVE tab must be easy to see (solid blue,
            // white bold text); the inactive tab keeps the plain default button look. Do not go back to a disabled button.
            if (tab == i) {
                val bg = GradientDrawable()
                bg.setColor(0xFF1A73E8.toInt())
                bg.cornerRadius = dp(8).toFloat()
                bt.background = bg
                bt.setTextColor(0xFFFFFFFF.toInt())
                bt.setTypeface(bt.typeface, Typeface.BOLD)
            }
            bt.setOnClickListener { if (tab != i) { tab = i; show() } }
            tabs.addView(bt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        tabBtn("Avro (অভ্র)", 0)
        tabBtn("Bijoy (বিজয়)", 1)
        col.addView(tabs)

        val tip = TextView(this)
        tip.text = if (tab == 0) KeyMap.avroTip else KeyMap.bijoyTip
        tip.textSize = 13f
        tip.setPadding(dp(4), dp(10), dp(4), dp(4))
        col.addView(tip)

        fun sec(t: String) {
            val v = TextView(this)
            v.text = t
            v.textSize = 16f
            v.setPadding(dp(4), dp(16), dp(4), dp(6))
            col.addView(v)
        }
        fun row(r: KmRow) {
            val h = LinearLayout(this)
            h.orientation = LinearLayout.HORIZONTAL
            h.gravity = Gravity.CENTER_VERTICAL
            val bg = GradientDrawable()
            bg.setColor(0xFFF1F3F4.toInt())
            bg.cornerRadius = dp(10).toFloat()
            h.background = bg
            val left = LinearLayout(this)
            left.orientation = LinearLayout.VERTICAL
            left.gravity = Gravity.CENTER
            val g = TextView(this)
            g.text = r.glyph
            g.textSize = 24f
            g.gravity = Gravity.CENTER
            val ex = TextView(this)
            ex.text = r.example
            ex.textSize = 12f
            ex.gravity = Gravity.CENTER
            left.addView(g)
            left.addView(ex)
            val how = TextView(this)
            how.text = r.how
            how.textSize = 14f
            how.setPadding(dp(8), dp(8), dp(12), dp(8))
            h.addView(left, LinearLayout.LayoutParams(dp(112), LinearLayout.LayoutParams.WRAP_CONTENT))
            h.addView(how, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, dp(3), 0, dp(3))
            col.addView(h, lp)
        }
        sec("Special marks and tricky letters")
        (if (tab == 0) KeyMap.avroMarks else KeyMap.bijoyMarks).forEach { row(it) }
        sec("Joint letters (যুক্তাক্ষর)")
        (if (tab == 0) KeyMap.avroJoint else KeyMap.bijoyJoint).forEach { row(it) }
        setContentView(sv)
        padForSystemBars(sv)   // targetSdk 36: edge to edge, see padForSystemBars in SettingsActivity.kt
    }
}
