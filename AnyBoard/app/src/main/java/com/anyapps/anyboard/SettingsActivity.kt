package com.anyapps.anyboard

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Vibrator
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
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

    // CHANGE [16 Dec 2026] WHAT: radio() can report a change (onChange) and can stack its options (vertical). WHY: the picture-folder choice
    // ("all folders except ... / only ...") has two long texts that do not fit side by side, and it must swap the list box when changed.
    // WHEN: only the new section 10 uses them; every other radio is called as before.
    private fun radio(label: String, key: String, opts: List<String>, def: Int, vertical: Boolean = false, onChange: ((Int) -> Unit)? = null) {
        sub(label)
        val g = RadioGroup(this)
        g.orientation = if (vertical) RadioGroup.VERTICAL else RadioGroup.HORIZONTAL
        opts.forEachIndexed { i, o ->
            val rb = RadioButton(this)
            rb.text = o
            rb.id = 1000 + i
            g.addView(rb)
        }
        g.check(1000 + prefs.i(key, def).coerceIn(0, opts.size - 1))
        g.setOnCheckedChangeListener { _, id -> prefs.put(key, id - 1000); onChange?.invoke(id - 1000) }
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

        // CHANGE [17 Dec 2026, owner: "the heading covers some part of the top ... add some padding before the setup texts"]
        //  WHAT: the page starts with extra empty space above the heading (dp 22 on top of the 10 dp of the page) and the heading has a
        //        little space below it. WHY: even with the fixed title bar gone (R23) the owner wants the first lines to sit clearly lower,
        //        never close to the top edge or the status bar. WHEN: always, at the top of this page.
        val h = TextView(this)
        h.text = "Any Board"   // [R24] shown name; code / folders stay AnyBoard (OLD: "AnyBoard")
        h.textSize = 28f
        h.setPadding(dp(4), dp(22), 0, dp(6))
        root.addView(h)

        section("1 · Set up")
        s1 = TextView(this); card?.addView(s1)
        btn("Enable Any Board") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        s2 = TextView(this); card?.addView(s2)
        btn("Select Any Board as keyboard") { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() }
        btn("Key map: Avro and Bijoy tricky letters (যুক্তাক্ষর)") { startActivity(Intent(this, KeyMapActivity::class.java)) }
        val et = EditText(this)
        et.hint = "Type here to try the keyboard"
        card?.addView(et, lp(8, 0))

        section("2 · Typing")
        sw("Auto-correct", "autocorrect", true, "Fixes a word when you press Space, using your learned-words file and the built-in word list. Names (a Capitalised word in the middle of a sentence) and ALL-CAPS words are left alone. Backspace right after a fix puts back what you typed and teaches the keyboard that word. You can also switch this on or off from the menu that opens when you hold the Space bar. The suggestion bar is always on.")
        sw("Swipe typing (English)", "swipe", true)
        // NEW [16 Dec 2026, R22] switch for the emoji hints in the suggestion bar (on by default: owner request)
        sw("Emoji suggestions", "emoji_sugg", true, "A word like happy, funny, love or sad shows matching emojis from the keyboard's emoji list next to the suggestions. Tap one to add it after the word.")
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
        // OWNER CHOICE [15 Dec 2026]: there is NO "Also save them in a place I choose" button (learned words). One file is enough:
        // AnyApps/AnyBoard/anyboard_learned.txt. (Deleted, not commented out.)
        btn("Add learned words from a file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 14)
        }

        section("4 · Feedback")
        sw("Vibration", "vibrate", true)
        slider("Vibration strength", "vib_str", 0, 100, DEF_VIBRATION_STRENGTH, { "$it %" }) {
            Haptics.pulse(getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator, it)   // feel it right away
        }
        sw("Key sound", "sound", DEF_SOUND, "Uses the phone's touch sounds.")
        slider("Sound strength", "snd_str", 0, 100, DEF_SOUND_STRENGTH, { "$it %" })

        section("5 · Look")
        sw("Follow the phone's colours and dark mode", "follow", true, "Off = use the theme chosen below, inside the app.")
        radio("In-app theme (used when the switch above is off)", "app_theme", listOf("Light", "Dark", "AMOLED"), 1)
        sw("Pure black (AMOLED) in dark mode", "amoled", false, "Only when following the phone.")
        radio("Contrast of Shift, Backspace, Enter and ?123", "contrast", listOf("Low", "High", "Max"), DEF_CONTRAST)
        radio("Space between keys", "gapi", listOf("Normal", "Wide", "Wider"), DEF_KEY_GAP)

        section("6 · Size and spacing")
        slider("Keyboard height", "height", 70, 130, DEF_HEIGHT_PERCENT, { "$it %  (a key row ≈ ${dp(50) * it / 100} px)" })
        slider("Bar height", "bar", 20, 48, DEF_BAR_DP, { "$it dp  (≈ ${dp(it)} px)" })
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
        btn("Allow recent pictures in the clipboard") { requestPerms(Media.wanted()) }   // [16 Dec 2026] was: screenshots, one permission name
        s5 = TextView(this); card?.addView(s5)
        btn("Allow file access (saves the files in AnyApps/AnyBoard/ on the phone)") {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else requestPerms(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE))   // Android 6-10
        }
        // OWNER CHOICE [15 Dec 2026]: there is NO "Also save it in a place I choose" button (pins file). One file is enough:
        // AnyApps/AnyBoard/anyboard_pins.txt. (Deleted, not commented out.)
        btn("Save the file now") { backupNow() }
        btn("Restore pins from a file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 12)
        }
        note("Any Board keeps what you copy (a website, any app) even while the keyboard is hidden, as long as it is your active keyboard and Android keeps it running. If copies are missed, let it run in the background:")
        btn("Battery: let Any Board run in the background") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e: Exception) { toast("Open the battery settings of your phone") }
        }
        // OWNER CHOICE [14 Dec 2026]: there is NO "Clear clipboard history" button in Settings. The user must not wipe the clipboard
        // history explicitly here; unpinned items leave by themselves after 6 hours, pinned items stay until they are unpinned.
        // NEW [16 Dec 2026, owner request] OWNER REQUIREMENT [R18] (README): recent pictures from ANY folder in the clipboard plate, and the
        // owner decides which folders count. Section 10 holds the controls; the permission button stays in section 9 (unchanged place).
        //  WHAT: (1) how long a picture stays; (2) a CHOICE of how folders are picked: "all folders except the ones I list" (default) or
        //        "only the folders I list"; (3) one list box (each mode keeps its own list); (4) a button that shows the folders that really
        //        have pictures, with tick boxes, so nothing has to be typed.
        //  WHY:  the owner may have many folders he wants hidden, or many he wants hidden except a few; he picks the shorter list.
        //  WHEN: the rule is read every time the clipboard plate is drawn (Media.filter), so a change counts at once.
        section("10 · Pictures in the clipboard", "The clipboard plate shows up to 10 pictures created in the last 6 hours (the same time as copied text), from the folders you choose: screenshots, camera photos, downloads, chat apps ... Pinned pictures stay until you unpin them.")
        // CHANGE [17 Dec 2026, owner request] the "Keep a picture in the tray for" choice is gone: pictures stay for 6 hours, like copied text.
        // (OLD: radio 15 min / 1 hour / 6 hours / 24 hours.) Only pictures CREATED in the last 6 hours show, never older ones to fill up to 10.
        var picMode = Media.mode(prefs)
        val listLabel = TextView(this)
        val skipBox = EditText(this)
        var loading = false   // true while the box is being filled by the program (the watcher must not save that)
        fun labelFor(m: Int) = if (m == 1) "Show pictures ONLY from these folders (one per line)" else "Leave out these folders (one per line)"
        radio("Pictures from", Media.MODE_KEY, listOf("All folders, except the ones I list", "Only the folders I list"), 0, true) { m ->
            picMode = m
            listLabel.text = labelFor(m)
            loading = true
            skipBox.setText(Media.listText(prefs, m))   // each mode keeps its own list
            loading = false
        }
        listLabel.text = labelFor(picMode)
        listLabel.textSize = 14f
        listLabel.setTextColor(0xFF444444.toInt())
        listLabel.setPadding(0, dp(8), 0, dp(1))
        card?.addView(listLabel)
        skipBox.setText(Media.listText(prefs, picMode))
        skipBox.hint = "for example:\nDCIM/Camera\nDownload\nWhatsApp Images"
        skipBox.textSize = 14f
        skipBox.minLines = 3
        skipBox.gravity = Gravity.TOP or Gravity.START
        skipBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        skipBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { if (!loading) Media.setListText(prefs, picMode, e?.toString() ?: "") }   // saved with every letter
        })
        card?.addView(skipBox, lp(2, 4))
        btn("Choose from the folders that have pictures ...") { chooseFolders(picMode) { loading = true; skipBox.setText(Media.listText(prefs, picMode)); loading = false } }
        // NEW [17 Dec 2026] a test button: it runs the same lookup as the clipboard plate and says what it finds (or why it finds nothing).
        val checkOut = TextView(this)
        checkOut.textSize = 13f
        btn("Check now: which pictures would show?") {
            checkOut.text = "Looking ..."
            Thread {
                val list = Media.recent(this, Media.lifeMinutes(prefs), 10, false, Media.filter(prefs))
                val msg = StringBuilder()
                if (!Media.hasAny(this)) msg.append("Pictures are not allowed yet (the button in section 9). ")
                else if (Media.isPartial(this)) msg.append("Android shares only the photos you picked, so new pictures cannot be seen. ")
                msg.append("${list.size} picture(s) created in the last 6 hours")
                if (list.isNotEmpty()) msg.append(" in: " + list.map { it.folder.ifEmpty { "(no folder)" } }.distinct().joinToString(", "))
                if (Media.lastNote.isNotEmpty()) msg.append("\n").append(Media.lastNote)
                runOnUiThread { checkOut.text = msg.toString() }
            }.start()
        }
        card?.addView(checkOut, lp(4, 2))
        note("A name without a slash (WhatsApp Images) matches every folder with that name. With slashes (Download/WhatsApp) it matches that folder and the folders inside it. \"Only the folders I list\" with an empty list shows no pictures. You can also long-press a picture in the clipboard plate and choose Hide folder (or Remove folder). Delete a line to undo it.")
        setContentView(sv)
        padForSystemBars(sv)   // targetSdk 36: screens are drawn edge to edge, keep the content clear of the navigation bar
    }

    /**
     * NEW [16 Dec 2026] The "Choose from the folders that have pictures" dialog. It lists every folder the gallery knows (with its picture
     * count, biggest first) with tick boxes; the ticked ones are the lines of the list of the current [mode]. Folders that the typed lines
     * already match start ticked. Unticking a folder removes the line that matched it (and re-adds the other folders that line covered, so
     * nothing else changes). [done] refreshes the text box afterwards.
     */
    private fun chooseFolders(mode: Int, done: () -> Unit) {
        if (!Media.hasAny(this)) { Toast.makeText(this, "Allow pictures first (the button in section 9).", Toast.LENGTH_LONG).show(); return }
        Thread {
            val found = Media.folders(this)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (found.isEmpty()) { Toast.makeText(this, "No pictures found.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val lines = Media.lines(Media.listText(prefs, mode))
                val was = BooleanArray(found.size) { Media.matchesAny(found[it].path, lines) }
                val now = was.copyOf()
                val names = Array(found.size) { "${found[it].path}   (${found[it].count})" }
                AlertDialog.Builder(this)
                    .setTitle(if (mode == 1) "Show pictures only from" else "Leave out pictures from")
                    .setMultiChoiceItems(names, now) { _, i, on -> now[i] = on }
                    .setPositiveButton("OK") { _, _ ->
                        val lost = found.indices.filter { was[it] && !now[it] }
                        val keep = lines.filter { line -> lost.none { Media.matchesAny(found[it].path, listOf(line)) } }
                        val added = found.indices.filter { now[it] && keep.none { l -> Media.matchesAny(found[it].path, listOf(l)) } }
                            .map { Media.norm(found[it].path) }
                        Media.setListText(prefs, mode, (keep + added).joinToString("\n"))
                        done()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }.start()
    }

    // CHANGE [16 Dec 2026, Android 6 - latest] WHAT: one request for a whole list of permissions (the photo permission has two names on
    // Android 14+, see Media.wanted()). minSdk is 23, so requestPermissions always exists (OLD: requestPerm(p) with an "if SDK >= 23" test).
    private fun requestPerms(p: Array<String>) { requestPermissions(p, 1) }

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
            // OWNER CHOICE [15 Dec 2026]: request codes 11 (pins: save in a place I choose) and 13 (learned words: same) are gone with their buttons.
            if (requestCode == 12) {
                toast(contentResolver.openInputStream(u)?.use { Backup.read(this, it) } ?: "Could not read the file")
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
        s4.text = when {
            Media.hasFull(this) -> "✓ Pictures allowed"
            Media.isPartial(this) -> "Android shares only the photos you picked (Android 14+). Tap the button and choose Allow all, or pictures from other folders cannot show."
            else -> "Pictures not allowed yet"
        }
        // OWNER CHOICE [15 Dec 2026]: the status lines no longer mention "the place you chose" (that extra saving is gone).
        s5.text = if (Backup.canAuto(this)) "✓ File saved automatically at AnyApps/AnyBoard/anyboard_pins.txt"
                  else "Not safe from uninstall yet: allow file access."
        s7.text = "File: " + Dict.get(this).learnedPath() +
            (if (!Backup.canAuto(this)) "\nNot safe from uninstall: allow file access (section 9)." else "")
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

/**
 * Android 15 and newer draw every screen edge to edge for an app that targets API 35 or higher (this app targets 36), so the
 * content would run under the navigation bar and display cutouts. This adds the missing padding on the left, right and bottom
 * (the top is handled below: from Android 15 on it adds the status-bar height, since the screens have no action bar any more, R23) and does nothing where the system reports no bars. Same look as before.
 */
@Suppress("DEPRECATION")
internal fun padForSystemBars(v: android.view.View) {
    val l = v.paddingLeft
    val r = v.paddingRight
    val t = v.paddingTop      // CHANGE [16 Dec 2026, R23]: the top is now handled here too (there is no action bar any more)
    val b = v.paddingBottom
    (v as? android.view.ViewGroup)?.clipToPadding = false
    v.setOnApplyWindowInsetsListener { view, ins ->
        val il: Int
        val ir: Int
        val ib: Int
        var it = 0   // top: the status bar (and a camera cut-out). Needed from Android 15 (API 35) only: since then every window is drawn edge to
                     // edge, below that the system itself keeps the page under the status bar.
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val x = ins.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            il = x.left; ir = x.right; ib = x.bottom
            if (android.os.Build.VERSION.SDK_INT >= 35) it = x.top
        } else {
            il = ins.systemWindowInsetLeft; ir = ins.systemWindowInsetRight; ib = ins.systemWindowInsetBottom
        }
        view.setPadding(l + il, t + it, r + ir, b + ib)
        ins
    }
}
