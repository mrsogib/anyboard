package com.anyapps.anyboard

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
    private lateinit var s3: TextView
    private lateinit var s4: TextView
    private lateinit var s5: TextView
    private lateinit var s5: TextView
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

        fun swOpt(pre: String, id: String, label: String) {
            val v = Switch(this)
            v.text = label
            v.isChecked = prefs.opt(pre, id)
            v.setOnCheckedChangeListener { _, c -> prefs.put(pre + "_" + id, c) }
            v.setPadding(0, dp(6), 0, dp(6))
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

        title("Toolbar buttons (the menu button is always there)")
        OPTS.forEach { (id, name) -> swOpt("tb", id, name) }
        title("Items inside the menu")
        OPTS.forEach { (id, name) -> swOpt("mn", id, name) }
        title("Permissions")
        s3 = TextView(this); col.addView(s3)
        btn("Allow microphone (voice typing)") { requestPerm(Manifest.permission.RECORD_AUDIO) }
        s4 = TextView(this); col.addView(s4)
        btn("Allow screenshots in clipboard") { requestPerm(mediaPerm()) }

        title("Backup (learned words, pinned text and images)")
        s5 = TextView(this); col.addView(s5)
        btn("Choose backup file (then it saves itself)") {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "anyboard_backup.txt"), 11
            )
        }
        btn("Back up now") { backupNow() }
        btn("Restore from a backup file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
        }

        title("Backup (learned words, pinned text and images)")
        s5 = TextView(this); col.addView(s5)
        btn("Choose backup file (it then auto-saves)") {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "anyboard_backup.txt"), 11
            )
        }
        btn("Back up now") { backupNow() }
        btn("Restore from a backup file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
        }

        title("Data")
        btn("Forget learned words") {
            Dict.get(this).clearLearned()
            Toast.makeText(this, "Done", Toast.LENGTH_SHORT).show()
        }
        btn("Clear clipboard history") {
            prefs.put("clips2", "")
            Toast.makeText(this, "Done", Toast.LENGTH_SHORT).show()
        }
        setContentView(sv)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun backupNow() {
        val u = prefs.s("backup_uri", "")
        if (u.isEmpty()) { toast("Choose a backup file first"); return }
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
                val msg = contentResolver.openInputStream(u)?.use { Backup.read(this, it) } ?: "Could not read the file"
                toast(msg)
            }
        } catch (e: Exception) {
            toast("That didn't work: " + (e.message ?: ""))
        }
        updateStatus()
    }

    private fun mediaPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun requestPerm(p: String) {
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(p), 1)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun backupNow() {
        val u = prefs.s("backup_uri", "")
        if (u.isEmpty()) { Toast.makeText(this, "Choose a backup file first", Toast.LENGTH_SHORT).show(); return }
        try {
            Dict.get(this).save()
            contentResolver.openOutputStream(Uri.parse(u), "wt")?.use { Backup.write(this, it) }
            Toast.makeText(this, "Backed up", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Backup failed. Choose the file again", Toast.LENGTH_LONG).show()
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
                val msg = contentResolver.openInputStream(u)?.use { Backup.read(this, it) } ?: "Could not read the file"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "That did not work: " + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
        updateStatus()
    }

    private fun updateStatus() {
        s5.text = if (prefs.s("backup_uri", "").isEmpty()) "No backup file chosen yet" else "✓ Backup file chosen, it saves itself"
        s3.text = if (granted(Manifest.permission.RECORD_AUDIO)) "✓ Microphone allowed" else "Microphone not allowed yet"
        s4.text = if (granted(mediaPerm())) "✓ Screenshots allowed" else "Screenshots not allowed yet"
        s5.text = if (prefs.s("backup_uri", "").isEmpty()) "No backup file chosen yet" else "✓ Auto-backup is on"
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
        updateStatus()
    }
}
