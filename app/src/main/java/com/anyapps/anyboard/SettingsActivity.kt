package com.anyapps.anyboard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Vibrator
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
    private lateinit var s7: TextView
    private lateinit var root: LinearLayout
    private var card: LinearLayout? = null
    private val d get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ---------- small building blocks (every section is a card, every setting has room around it)
    private fun lp(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(-1, -2).also { it.setMargins(0, dp(top), 0, dp(bottom)) }

    private fun section(title: String, hint: String? = null) {
        val t = TextView(this)
        t.text = title
        t.textSize = 13f
        t.isAllCaps = true
        t.setTextColor(0xFF1A73E8.toInt())
        t.setPadding(dp(4), dp(14), 0, dp(4))
        root.addView(t)
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable()
        bg.setColor(0xFFF6F7F9.toInt())
        bg.cornerRadius = dp(16).toFloat()
        c.background = bg
        c.setPadding(dp(12), dp(6), dp(12), dp(8))
        root.addView(c, lp())
        card = c
        if (hint != null) note(hint)
    }

    private fun sub(title: String) {
        val t = TextView(this)
        t.text = title
        t.textSize = 14f
        t.setTextColor(0xFF444444.toInt())
        t.setPadding(0, dp(8), 0, dp(1))
        card?.addView(t)
    }

    private fun note(t: String): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = 12f
        v.setTextColor(0xFF666666.toInt())
        v.setPadding(0, dp(1), 0, dp(3))
        card?.addView(v)
        return v
    }

    private fun btn(t: String, a: () -> Unit) {
        val v = Button(this)
        v.text = t
        v.isAllCaps = false
        v.setOnClickListener { a() }
        card?.addView(v, lp(4, 4))
    }

    private fun sw(t: String, key: String, def: Boolean, sub: String? = null, on: ((Boolean) -> Unit)? = null) {
        val v = Switch(this)
        v.text = t
        v.textSize = 16f
        v.isChecked = prefs.b(key, def)
        v.setOnCheckedChangeListener { _, c -> prefs.put(key, c); on?.invoke(c) }
        v.setPadding(0, dp(6), 0, dp(if (sub == null) 6 else 1))
        card?.addView(v)
        if (sub != null) note(sub)
    }

    private fun radio(label: String, key: String, opts: List<String>, def: Int) {
        sub(label)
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
        card?.addView(g)
    }

    /** A slider that always shows the value being applied (fmt gives the px / % text). */
    private fun slider(label: String, key: String, min: Int, max: Int, def: Int, fmt: (Int) -> String, onDone: ((Int) -> Unit)? = null) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(8), 0, 0)
        val l = TextView(this)
        l.text = label
        l.textSize = 16f
        val v = TextView(this)
        v.textSize = 14f
        v.setTextColor(0xFF1A73E8.toInt())
        v.gravity = Gravity.END
        row.addView(l, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(v, LinearLayout.LayoutParams(-2, -2))
        card?.addView(row)
        val sb = SeekBar(this)
        sb.max = max - min
        val cur = prefs.i(key, def).coerceIn(min, max)
        sb.progress = cur - min
        v.text = fmt(cur)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { prefs.put(key, p + min); v.text = fmt(p + min) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { onDone?.invoke(sb.progress + min) }
        })
        card?.addView(sb, lp(2, 4))
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        val sv = ScrollView(this)
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(10), dp(10), dp(10), dp(32))
        sv.addView(root)

        val h = TextView(this)
        h.text = "AnyBoard"
        h.textSize = 28f
        root.addView(h)

        section("1 · Set up")
        s1 = TextView(this); card?.addView(s1)
        btn("Enable AnyBoard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        s2 = TextView(this); card?.addView(s2)
        btn("Select AnyBoard as keyboard") { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() }
        btn("Key map: Avro and Bijoy tricky letters (যুক্তাক্ষর)") { startActivity(Intent(this, KeyMapActivity::class.java)) }
        val et = EditText(this)
        et.hint = "Type here to try the keyboard"
        card?.addView(et, lp(8, 0))

        section("2 · Typing")
        sw("Auto-correct", "autocorrect", true, "Fixes a word when you press Space, using your learned-words file and the built-in word list. Names (a Capitalised word in the middle of a sentence) and ALL-CAPS words are left alone. Backspace right after a fix puts back what you typed and teaches the keyboard that word. You can also switch this on or off from the menu that opens when you hold the Space bar. The suggestion bar is always on.")
        sw("Swipe typing (English)", "swipe", true)
        sw("Number row", "numrow", true)
        sw("Key preview popup", "preview", true)
        sub("Languages offered when you hold the Space bar")
        sw("Avro", "show_avro", true)
        sw("Bijoy", "show_bijoy", true)
        note("English is always there.")

        section("3 · Words and files")
        note("Which file is used for what:")
        note("1. anyboard_learned.txt = YOUR words and corrections. Sections: [English] for the English keyboard, [Bangla] for Bijoy and Avro together (both type the same Bangla words). A line  typed = right  replaces what you typed (teh = the, bngl = bangla). A word on its own line means \"this word is correct\": it is never changed and it is suggested. The top of the file explains this again.")
        note("It grows by itself when you fix a word from the suggestion bar, tap the typed (left) suggestion, press Backspace right after an auto-correction, or type the same new word a few times. Edit it here or with any file editor: it is read again every time the keyboard appears, and a line you delete is forgotten.")
        note("2. anyboard_pins.txt = your pinned texts and the places of your pinned pictures. It is rewritten every time you pin or unpin (see the backup part below).")
        note("3. The built-in lists are inside the app and cannot be edited: about 9,000 common English words with their forms, and the Bangla words. Anything missing there is yours to teach.")
        btn("Read the learned-words file again now") { Dict.get(this).loadLearned(); toast("Reloaded") }
        // OWNER CHOICE [14 Dec 2026]: there is NO one-tap "Forget words the keyboard learned" button. Learned words must not be
        // wiped by a single tap by accident. To drop a word, delete its line in "Edit learned words" below (a deliberate, visible act).

        sub("Learned words file")
        s7 = TextView(this)
        s7.textSize = 12f
        card?.addView(s7)
        btn("Edit learned words") { startActivity(Intent(this, LearnedActivity::class.java)) }
        btn("Save learned words now") { Dict.get(this).saveLearned(); toast("Saved"); updateStatus() }
        btn("Also save them in a place I choose") {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, LearnedFile.NAME), 13
            )
        }
        btn("Add learned words from a file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 14)
        }

        section("4 · Feedback")
        sw("Vibration", "vibrate", true)
        slider("Vibration strength", "vib_str", 0, 100, 50, { "$it %" }) {
            Haptics.pulse(getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator, it)   // feel it right away
        }
        sw("Key sound", "sound", false, "Uses the phone's touch sounds.")
        slider("Sound strength", "snd_str", 0, 100, 50, { "$it %" })

        section("5 · Look")
        sw("Follow the phone's colours and dark mode", "follow", true, "Off = use the theme chosen below, inside the app.")
        radio("In-app theme (used when the switch above is off)", "app_theme", listOf("Light", "Dark", "AMOLED"), 1)
        sw("Pure black (AMOLED) in dark mode", "amoled", false, "Only when following the phone.")
        radio("Contrast of Shift, Backspace, Enter and ?123", "contrast", listOf("Low", "High", "Max"), 1)
        radio("Space between keys", "gapi", listOf("Normal", "Wide", "Wider"), 1)

        section("6 · Size and spacing")
        slider("Keyboard height", "height", 70, 130, 100, { "$it %  (a key row ≈ ${dp(50) * it / 100} px)" })
        slider("Bar height", "bar", 20, 48, 32, { "$it dp  (≈ ${dp(it)} px)" })
        note("One height for the toolbar, the row under the keys (its upper half still works as Space, Enter and ?123) and the grip row of the floating keyboard.")
        note("The floating keyboard always keeps the proportions of the regular one: drag a corner to make it bigger or smaller.")

        section("7 · Toolbar and menu", "Drag ≡ to reorder the toolbar (up = further left). The switch shows or hides the item there.")
        val orderBox = LinearLayout(this)
        orderBox.orientation = LinearLayout.VERTICAL
        card?.addView(orderBox)
        fun saveOrder() {
            val ids = (0 until orderBox.childCount).map { orderBox.getChildAt(it).tag as String }
            prefs.put("tb_order", ids.joinToString(","))
        }
        prefs.order().forEach { id ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.tag = id
            row.setBackgroundColor(0xFFFFFFFF.toInt())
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
            orderBox.addView(row, lp(2, 2))
        }
        sub("Items inside the menu")
        OPTS.forEach { (id, name) ->
            val v = Switch(this)
            v.text = name
            v.isChecked = prefs.opt("mn", id)
            v.setOnCheckedChangeListener { _, c -> prefs.put("mn_$id", c) }
            v.setPadding(0, dp(5), 0, dp(5))
            card?.addView(v)
        }

        section("8 · Voice typing")
        note("The mic button hands over to Google voice typing, which turns on straight away. Text it types appears in the field and the keyboard comes back.")

        section("9 · Pinned items file", "Pinned texts (as they are) and the full path and file name of pinned pictures are saved to a file every time you pin or unpin. After a reinstall they come back from it.")
        s4 = TextView(this); card?.addView(s4)
        btn("Allow screenshots in clipboard") { requestPerm(mediaPerm()) }
        s5 = TextView(this); card?.addView(s5)
        btn("Allow file access (saves the file in AnyBoard/ on the phone)") {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else requestPerm(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        btn("Also save it in a place I choose") {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "anyboard_pins.txt"), 11
            )
        }
        btn("Save the file now") { backupNow() }
        btn("Restore pins from a file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
        }
        note("AnyBoard keeps what you copy (a website, any app) even while the keyboard is hidden, as long as it is your active keyboard and Android keeps it running. If copies are missed, let it run in the background:")
        btn("Battery: let AnyBoard run in the background") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e: Exception) { toast("Open the battery settings of your phone") }
        }
        // OWNER CHOICE [14 Dec 2026]: there is NO "Clear clipboard history" button in Settings. The user must not wipe the clipboard
        // history explicitly here; unpinned items leave by themselves after 6 hours, pinned items stay until they are unpinned.
        setContentView(sv)
    }

    private fun mediaPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun requestPerm(p: String) {
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(p), 1)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun backupNow() {
        val w = Backup.sync(this)
        toast(if (w != null) "Saved to $w" else "Could not save the file")
        updateStatus()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val u = data?.data
        if (resultCode != RESULT_OK || u == null) return
        try {
            if (requestCode == 11) {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                prefs.put("backup_uri", u.toString())
                Backup.restoreOnce(this)   // if the chosen file already holds pins, take them back before anything is written into it
                backupNow()
            } else if (requestCode == 12) {
                toast(contentResolver.openInputStream(u)?.use { Backup.read(this, it) } ?: "Could not read the file")
            } else if (requestCode == 13) {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                prefs.put("learned_uri", u.toString())
                val d = Dict.get(this)
                val had = contentResolver.openInputStream(u)?.use { it.bufferedReader(Charsets.UTF_8).readText() } ?: ""
                if (had.isNotBlank()) d.importLearned(had)   // words already in the chosen file are kept
                d.saveLearned()
                toast("Learned words are also saved in the place you chose")
            } else if (requestCode == 14) {
                val text = contentResolver.openInputStream(u)?.use { it.bufferedReader(Charsets.UTF_8).readText() } ?: ""
                toast("Added " + Dict.get(this).importLearned(text) + " learned words")
            }
        } catch (e: Exception) {
            toast("That didn't work: " + (e.message ?: ""))
        }
        updateStatus()
    }

    private fun updateStatus() {
        s4.text = if (granted(mediaPerm())) "✓ Screenshots allowed" else "Screenshots not allowed yet"
        val chosen = prefs.s("backup_uri", "").isNotEmpty()
        s5.text = when {
            Backup.canAuto(this) -> "✓ File saved automatically at AnyApps/AnyBoard/anyboard_pins.txt" + (if (chosen) " and in the place you chose" else "")
            chosen -> "✓ File saved in the place you chose. (Allow file access to also keep a copy in AnyBoard/)"
            else -> "Not safe from uninstall yet: allow file access, or choose a place."
        }
        val lc = prefs.s("learned_uri", "").isNotEmpty()
        s7.text = "File: " + Dict.get(this).learnedPath() + (if (lc) "\n✓ also saved in the place you chose" else "") +
            (if (!Backup.canAuto(this) && !lc) "\nNot safe from uninstall: allow file access (section 9) or choose a place." else "")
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
        Thread { Backup.sync(this) }.start()   // makes the pins file the first time the app is opened
        updateStatus()
    }
}
