package com.anyapps.anyboard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var s1: TextView
    private lateinit var s2: TextView
    private lateinit var s4: TextView
    private lateinit var s5: TextView
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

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
        fun swOpt(pre: String, id: String, label: String) {
            val v = Switch(this)
            v.text = label
            v.isChecked = prefs.opt(pre, id)
            v.setOnCheckedChangeListener { _, c -> prefs.put(pre + "_" + id, c) }
            v.setPadding(0, dp(6), 0, dp(6))
            col.addView(v)
        }
        fun radio(label: String, key: String, opts: List<String>, def: Int) {
            val t = TextView(this)
            t.text = label
            t.setPadding(0, dp(10), 0, 0)
            col.addView(t)
            val g = RadioGroup(this)
            g.orientation = RadioGroup.HORIZONTAL
            opts.forEachIndexed { i, o ->
                val rb = RadioButton(this)
                rb.text = o
                rb.id = 1000 + i
                g.addView(rb)
            }
            g.check(1000 + prefs.i(key, def).coerceIn(0, opts.size - 1))
            g.setOnCheckedChangeListener { _, id -> prefs.put(key, id - 1000) }
            col.addView(g)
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
        btn("Key map: Avro and Bijoy tricky letters (যুক্তাক্ষর)") { startActivity(Intent(this, KeyMapActivity::class.java)) }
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
        radio("Contrast of Shift, Backspace, Enter and ?123", "contrast", listOf("Low", "High", "Max"), 1)
        radio("Space between keys", "gapi", listOf("Normal", "Wide", "Wider"), 1)
        val hl = TextView(this)
        hl.text = "Keyboard height"
        hl.setPadding(0, dp(10), 0, 0)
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

        // ---- toolbar order: drag the ≡ handle up or down (up = further left in the toolbar)
        title("Toolbar: drag ≡ to reorder (up = left). The switch shows or hides it.")
        val orderBox = LinearLayout(this)
        orderBox.orientation = LinearLayout.VERTICAL
        col.addView(orderBox)
        fun saveOrder() {
            val ids = (0 until orderBox.childCount).map { orderBox.getChildAt(it).tag as String }
            prefs.put("tb_order", ids.joinToString(","))
        }
        prefs.order().forEach { id ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.tag = id
            row.setBackgroundColor(0xFFF1F3F4.toInt())
            val handle = TextView(this)
            handle.text = "≡"
            handle.textSize = 28f
            handle.setPadding(dp(14), dp(8), dp(14), dp(8))
            val name = TextView(this)
            name.text = OPTS.firstOrNull { it.first == id }?.second ?: id
            name.textSize = 16f
            val on = Switch(this)
            on.isChecked = prefs.opt("tb", id)
            on.setOnCheckedChangeListener { _, c -> prefs.put("tb_$id", c) }
            row.addView(handle)
            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(on)
            var startY = 0f
            handle.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { startY = e.rawY; sv.requestDisallowInterceptTouchEvent(true); row.elevation = dp(6).toFloat() }
                    MotionEvent.ACTION_MOVE -> {
                        var dy = e.rawY - startY
                        val idx = orderBox.indexOfChild(row)
                        val hh = row.height
                        if (dy > hh * 0.6f && idx < orderBox.childCount - 1) {
                            orderBox.removeViewAt(idx); orderBox.addView(row, idx + 1); startY += hh; dy -= hh
                        } else if (dy < -hh * 0.6f && idx > 0) {
                            orderBox.removeViewAt(idx); orderBox.addView(row, idx - 1); startY -= hh; dy += hh
                        }
                        row.translationY = dy
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        row.translationY = 0f
                        row.elevation = 0f
                        sv.requestDisallowInterceptTouchEvent(false)
                        saveOrder()
                    }
                }
                true
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, dp(2), 0, dp(2))
            orderBox.addView(row, lp)
        }

        title("Items inside the menu")
        OPTS.forEach { (id, name) -> swOpt("mn", id, name) }

        title("Permissions")
        s4 = TextView(this); col.addView(s4)
        btn("Allow screenshots in clipboard") { requestPerm(mediaPerm()) }

        title("Backup (learned words, pinned text, links to pinned pictures)")
        s5 = TextView(this); col.addView(s5)
        btn("Allow file access (turns on automatic backup)") {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else requestPerm(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        btn("Back up now") { backupNow() }
        btn("Restore from the automatic backup") {
            toast(Backup.restoreAuto(this) ?: "No automatic backup found. Allow file access first.")
        }
        btn("Other way: choose a backup file to save to") {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "anyboard_backup.txt"), 11
            )
        }
        btn("Other way: restore from a file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
        }

        title("Data")
        btn("Forget learned words") {
            Dict.get(this).clearLearned()
            toast("Done")
        }
        btn("Clear clipboard history (keeps pinned items)") {
            Store.write(this, Store.read(this).filter { it.pin })
            toast("Done")
        }
        setContentView(sv)
    }

    private fun mediaPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun requestPerm(p: String) {
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(p), 1)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun backupNow() {
        if (!Backup.ready(this)) { toast("Still loading, try again in a moment"); return }
        if (Backup.writeAuto(this)) { toast("Backed up to AnyBoard/anyboard_backup.txt"); return }
        val u = prefs.s("backup_uri", "")
        if (u.isEmpty()) { toast("Allow file access first (or choose a backup file)"); return }
        try {
            val os = try { contentResolver.openOutputStream(Uri.parse(u), "wt") } catch (e: Exception) { contentResolver.openOutputStream(Uri.parse(u), "w") }
            os?.use { Backup.write(this, it) }
            toast("Backed up")
        } catch (e: Exception) {
            toast("Backup failed. Choose the backup file again")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val u = data?.data
        if (resultCode != RESULT_OK || u == null) return
        try {
            if (requestCode == 11) {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                prefs.put("backup_uri", u.toString())
                backupNow()
            } else if (requestCode == 12) {
                toast(contentResolver.openInputStream(u)?.use { Backup.read(this, it) } ?: "Could not read the file")
            }
        } catch (e: Exception) {
            toast("That didn't work: " + (e.message ?: ""))
        }
        updateStatus()
    }

    private fun updateStatus() {
        s4.text = if (granted(mediaPerm())) "✓ Screenshots allowed" else "Screenshots not allowed yet"
        s5.text = when {
            Backup.canAuto(this) -> "✓ Automatic backup is on (AnyBoard/anyboard_backup.txt)"
            prefs.s("backup_uri", "").isNotEmpty() -> "✓ Backing up to the file you chose"
            else -> "Backup is off. Tap \"Allow file access\"."
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val en = imm.enabledInputMethodList.any { it.packageName == packageName }
        val cur = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        s1.text = if (en) "✓ Enabled" else "Not enabled yet"
        s2.text = if (cur.startsWith(packageName)) "✓ Selected" else "Not selected yet"
        Backup.restoreOnce(this)
        updateStatus()
    }
}
