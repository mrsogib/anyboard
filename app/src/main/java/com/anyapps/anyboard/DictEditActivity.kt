package com.anyapps.anyboard

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** A plain text editor for one dictionary file (learned words, English, Bijoy or Avro). The same files can be edited with any file editor. */
class DictEditActivity : Activity() {
    private lateinit var box: EditText
    private var which = UserFiles.LEARNED

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        which = intent.getIntExtra("which", UserFiles.LEARNED).coerceIn(0, 3)
        val f = UserFiles.file(this, which)
        title = f.name
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(10), dp(10), dp(10), dp(10))
        val note = TextView(this)
        note.text = "One entry per line:  typed = corrected.  Change the right side to change what a word becomes, delete a line to forget it. " +
            "Lines starting with # are ignored.\n" + f.absolutePath
        note.textSize = 12f
        col.addView(note)
        box = EditText(this)
        box.typeface = Typeface.MONOSPACE
        box.textSize = 14f
        box.gravity = Gravity.TOP or Gravity.START
        box.setHorizontallyScrolling(false)
        try { box.setText(if (f.exists()) f.readText() else "") } catch (e: Exception) { box.setText("") }
        col.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val save = Button(this)
        save.text = "Save"
        save.isAllCaps = false
        save.setOnClickListener { save() }
        val close = Button(this)
        close.text = "Close"
        close.isAllCaps = false
        close.setOnClickListener { finish() }
        row.addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(close, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(row)
        setContentView(col)
    }

    private fun save() {
        try {
            val f = UserFiles.file(this, which)
            f.writeText(box.text.toString())
            Dict.get(this).reloadUser()
            if (which == UserFiles.LEARNED) Thread { Backup.mirrorLearned(applicationContext, f) }.start()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not save: " + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }
}
