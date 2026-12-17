package com.anyapps.anyboard

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Editor for the learned-words file:  typed = right  (one per line, sections [English] and [Bangla]). */
class LearnedActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = "Learned words"
        val d = Dict.get(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(12), dp(10), dp(12), dp(10))
        // CHANGE [16 Dec 2026, R23] the heading is the first line of the page; there is no fixed title bar any more
        val head = TextView(this)
        head.text = "Learned words"
        head.textSize = 26f
        head.setPadding(dp(4), dp(4), 0, dp(8))
        root.addView(head)
        val hint = TextView(this)
        hint.text = "typed = right, one per line (a mistake or a short form on the left, the word you want on the right).\n" +
            "A word on its own line = a correct word. [English] is for English, [Bangla] for Bijoy and Avro together. Lines with # are ignored.\nFile: " + d.learnedPath()
        hint.textSize = 12f
        root.addView(hint)
        val et = EditText(this)
        et.setText(d.learnedFileText())
        et.gravity = Gravity.TOP or Gravity.START
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.typeface = Typeface.MONOSPACE
        et.textSize = 14f
        root.addView(et, LinearLayout.LayoutParams(-1, 0, 1f))
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        fun bt(t: String, a: () -> Unit) {
            val x = Button(this)
            x.text = t
            x.setOnClickListener { a() }
            row.addView(x, LinearLayout.LayoutParams(0, -2, 1f))
        }
        bt("Save") { d.saveLearnedText(et.text.toString()); Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show() }
        bt("Reload file") { d.loadLearned(); et.setText(d.learnedFileText()) }
        bt("Close") { finish() }
        root.addView(row)
        setContentView(root)
        padForSystemBars(root)   // targetSdk 36: edge to edge, see padForSystemBars in SettingsActivity.kt
    }
}
