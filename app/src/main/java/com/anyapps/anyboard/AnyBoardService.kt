package com.anyapps.anyboard

import android.text.method.ScrollingMovementMethod

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class AnyBoardService : InputMethodService(), KeyboardView.Listener {
    companion object {
        @Volatile var instance: AnyBoardService? = null
    }

    private lateinit var prefs: Prefs
    private lateinit var dict: Dict
    private lateinit var pal: Pal
    private var kv: KeyboardView? = null
    private var root: FrameLayout? = null
    private var panel: LinearLayout? = null
    private var body: FrameLayout? = null
    private var bar: LinearLayout? = null
    private var mode = 0
    private var page = 0

    // Shift model: lock = continuous caps, autoUp = capital for the next key (line start / after a period),
    // tapState = Shift was tapped on purpose (1 = to upper, 2 = to lower). Only a tap gives z x c v y powers.
    private var lock = false
    private var autoUp = false
    private var tapState = 0

    private val buf = StringBuilder()
    private var sugg: List<String> = emptyList()   // exactly 3 slots (left, MIDDLE = best guess, right) or empty
    private var swipeBest: String? = null
    private var suggestOk = true
    // NEW [16 Dec 2026, R22] the emojis (at most 3) that match the word being typed / just finished; filled by refreshSugg, drawn by refreshBar
    private var emojiHint: List<String> = emptyList()
    private val clips = ArrayList<Clip>()
    private var viewMode = 0 // 0 keys, 1 clipboard, 2 menu, 3 text editing, 4 resize, 5 voice, 7 emoji
    private var selMode = false
    // Double-tap slide on Space: the fixed end (anchor) of the selection being dragged, -1 when no drag is running.
    private var dragAnchor = -1
    // true right after a plain space was typed; a double-tap slide may take that space back (see undoFirstSpace).
    // Any other key clears it, so the undo can only ever remove the space that the first tap typed.
    private var spaceUndoable = false
    // SELECTION ANCHOR STATE [14 Dec 2026, see the block "Where did the selection start?" below]. ONE place for every way of
    // selecting (Select plate arrows, Space double-tap slide, Up / Down / Home / End): selAnchor = the fixed end of the selection,
    // selEnd = the moving end WE last wrote with setSelection (-1 = unknown, e.g. after the editor moved it with a key).
    private var selAnchor = -1
    private var selEnd = -1
    // NEW [18 Dec 2026, R25] does THIS editor accept a REVERSED selection, setSelection(anchor, end) with anchor > end (selecting backwards)?
    //  revChecked = the first backward write of this field was tested; revBad = the editor did not keep it (some web / custom editors
    //  ignore or normalise a reversed range), so from then on the range is always written in plain order (see writeSel). Reset for every field.
    private var revChecked = false
    private var revBad = false
    private var selA = 0
    private var selB = 0
    private var forceNum = false
    private var hasant = false          // Bijoy: the hasant key was just tapped (vowel keys show full vowels)
    private var fixPending = false      // the last thing typed was an auto-correction, Backspace undoes it
    private var fixOrig = ""
    private var fixNew = ""
    private var noFixWord = ""          // a word the user just restored: not corrected again
    private var clipSelMode = false
    // NEW [18 Dec 2026, R27 / R29 / R30] arrangeMode = the pinned items are being dragged into a new order; clipToPinned = the next time the clipboard plate is
    // drawn it scrolls to the pinned section (Form mode); clipHint = a clipboard text that starts with what is being typed (offered in the bar);
    // hintOk = clipboard hints are allowed in this field (never in password fields).
    private var arrangeMode = false
    private var clipToPinned = false
    private var clipHint: Clip? = null
    private var hintOk = true
    private val clipSel = HashSet<Clip>()
    private var sentStart = false   // cursor is at the start of a sentence (field start, new line, after ". ")
    private var shotBusy = false
    private var lastSig = ""
    private var chipUsedTs = 0L
    private var chipShotUsed: String? = null
    private var shotAt = 0L
    private var shotUri: String? = null
    private val hiddenShots = HashSet<String>()
    // Decoded picture thumbnails (about 240 px each). Least-recently-used ones are dropped one by one, never the whole cache.
    // Only the thumbnails that are on screen in the image tray are ever decoded (see loadVisibleThumbs), so 12 is plenty.
    private val thumbCache = object : LinkedHashMap<String, android.graphics.Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, android.graphics.Bitmap>?) = size > 12
    }
    private val thumbPool = java.util.concurrent.Executors.newFixedThreadPool(2)   // decoding never happens on the keyboard thread
    private var liveShots: List<String> = emptyList()   // the latest screenshots (uri strings), looked up in the background
    private var liveShotsAt = 0L
    private var liveBusy = false
    private val shotPaths = HashMap<String, String>()   // screenshot uri -> file path (to spot the ones already pinned)
    private val backupRun = Runnable { autoBackup() }
    private var menu: PopupWindow? = null
    private val rh = Handler(Looper.getMainLooper())

    private val dm get() = resources.displayMetrics
    private fun dp(v: Number) = (v.toFloat() * dm.density).toInt()
    private fun ll(w: Int, h: Int, wt: Float = 0f) = LinearLayout.LayoutParams(w, h, wt)
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    /** Rounded-rectangle background; the radius is in dp. (One shared helper: [roundedBg] also serves the key view.) */
    private fun rr(color: Int, r: Float = 12f): GradientDrawable = roundedBg(color, r * dm.density)

    /**
     * NEW [16 Dec 2026] OWNER REQUIREMENT [R21] (README): the pop-up menus (language selection on long-press Space, and the Paste / Pin /
     * Delete menu on a clipboard item) have a clear 2 dp border in the accent colour around their normal pop-up colour, so they stand
     * out from the keys and the plate behind them in every theme. Before, they had only a fill that was almost the keyboard colour.
     * Do not remove the border or make it fainter without asking the owner.
     */
    private fun popupBg(radius: Float): GradientDrawable {
        val g = roundedBg(pal.pop, radius * dm.density)
        g.setStroke(maxOf(2, dp(2)), pal.accent)
        return g
    }

    private val ICON = mapOf(
        "edit" to Icons.IBEAM, "clip" to Icons.CLIP, "float" to Icons.FLOAT,
        "voice" to Icons.MIC, "onehand" to Icons.ONEHAND, "theme" to Icons.PALETTE, "resize" to Icons.RESIZE, "emoji" to Icons.SMILE,
        "keymap" to Icons.LIST, "settings" to Icons.GEAR
    )

    // ================================================================ lifecycle
    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        dict = Dict.get(this)
        mode = prefs.i("mode", 0)
        if (!modeVisible(mode)) mode = 0
        Backup.restoreOnce(this)
        loadClips()
        scheduleBackup()   // creates the pins file the first time
        syncClipboard()    // the keyboard (re)started: take what was copied meanwhile
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            try {
                syncClipboard()
                // Any new copy (also one made with Copy / Cut inside AnyBoard) makes the clipboard chip available again at the
                // next sentence start, even if the previous chip was already pasted.
                chipUsedTs = 0L
                refreshBar()
            } catch (e: Exception) { Log.w("AnyBoard", "onCreate failed", e) }
        }
        clipListener = l
        cm.addPrimaryClipChangedListener(l)
    }

    // kept so it can be removed: an old listener must never keep writing with a stale clip list
    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    override fun onDestroy() {
        super.onDestroy()
        try { clipListener?.let { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(it) } } catch (e: Exception) { Log.w("AnyBoard", "onDestroy failed", e) }
        clipListener = null
        dict.flush()
        if (instance === this) instance = null
    }

    override fun onCreateInputView(): View = build()

    override fun onEvaluateFullscreenMode() = false

    // turning the phone: the floating keyboard must be laid out again with this orientation's size and place
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (root != null && lastSig != buildSig()) setInputView(build())
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        buf.setLength(0)
        swipeBest = null
        // CHANGE [18 Dec 2026, owner request, R29] Form mode ON = the keyboard opens on the clipboard plate, scrolled to the pinned items, every time it
        //  is opened; OFF = the keys, as before. WHY: filling a form means pasting the same pinned items (name, e-mail, address ...) again and again.
        //  (OLD: viewMode = 0 always.)
        arrangeMode = false; clipSelMode = false; clipSel.clear()
        if (prefs.formMode) { viewMode = 1; clipToPinned = true } else viewMode = 0
        selMode = false
        selAnchor = -1; selEnd = -1
        revChecked = false; revBad = false   // [R25] every new field is a new editor: test its backward-selection support again
        lock = false
        tapState = 0
        autoUp = false
        selA = info.initialSelStart
        selB = info.initialSelEnd
        hasant = false
        fixPending = false
        if (!modeVisible(mode)) { mode = 0; prefs.put("mode", 0) }
        dict.reloadFiles()   // picks up edits made to the learned-words file; the file wins over memory
        loadClips()   // Settings (restore / clear) may have changed the saved clips since this service started
        syncClipboard()
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val v = info.inputType and InputType.TYPE_MASK_VARIATION
        hintOk = !(cls == InputType.TYPE_CLASS_TEXT && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))   // [R30] no clipboard hints in password fields
        clipHint = null
        suggestOk = cls == InputType.TYPE_CLASS_TEXT &&
            v != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
            v != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
            v != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD &&
            v != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
            v != InputType.TYPE_TEXT_VARIATION_URI
        // number / phone / date fields: same normal keyboard (never a dialpad), number row always on
        page = 0
        forceNum = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        shotAt = 0L
        if (kv == null || root == null || lastSig != buildSig()) setInputView(build()) else { renderBody(); applyLayout() }
        autoCaps()
        sugg = emptyList()
        refreshBar()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        buf.setLength(0)
        dict.flush()   // writes the "typed N times" word counts (learning on the go)
        flushBackup()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        closeMenu()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selA = newSelStart
        selB = newSelEnd
        // OLD (commented out, not deleted): stretched the selection after a caret key. Select-plate Up/Down/Home/End now send
        // Shift + key instead (see moveByKey), so nothing sets extendFrom any more. Kept until the new version is confirmed.
        // if (extendFrom >= 0 && newSelStart == newSelEnd && newSelStart != extendBase) {
        //     val a = extendFrom
        //     extendFrom = -1
        //     currentInputConnection?.setSelection(a, newSelStart)
        // }
        if (buf.isNotEmpty()) {
            // CHANGE [14 Dec 2026, Avro broken] WHAT: (a) an editor that does not report its composing region (candidatesStart == -1) no longer
            //  wipes the Avro letters: it is enough that our converted word still stands right before the caret; (b) when the letters
            //  ARE dropped (the caret really moved) the old composing text is finished first.
            //  WHY: (a) in such apps every keystroke wiped the buffer, so the next letter replaced the previous one; (b) the old
            //  composing region stayed alive in the editor and the next Avro letters overwrote the word that stood there.
            //  WHEN: on every selection update while Avro letters are being typed. (OLD: only the clear + refreshSugg line.)
            if (candidatesStart == -1 && newSelStart == newSelEnd) {
                val shown = Avro.convert(buf.toString())
                val tb = currentInputConnection?.getTextBeforeCursor(shown.length, 0)?.toString()
                if (tb == shown) return
            }
            if (candidatesStart == -1 || newSelStart != candidatesEnd) { buf.setLength(0); currentInputConnection?.finishComposingText(); refreshSugg() }
            return
        }
        if (swipeBest != null) return
        // CHANGE [14 Dec 2026, selection highlight flicker]
        //  WHAT: no suggestion work for every single selection step. While text is selected the bar is cleared once and nothing
        //        is read from the editor; otherwise the refresh waits 60 ms and several quick steps make ONE refresh.
        //  WHY:  every select path (Select plate, Space double-tap slide, Space swipe) ends in setSelection, and every
        //        setSelection comes back here as onUpdateSelection. The old code then asked the editor for text twice
        //        (refreshSugg -> wordBefore / wordAfter) and rebuilt the bar views on each step. Reading the editor and
        //        re-laying out the keyboard in the middle of a selection change is the one thing all selection ways share,
        //        and in some editors it makes the highlight repaint (flicker). Suggestions mean nothing for a selection anyway.
        //  WHEN: on every onUpdateSelection that is not typing (typing refreshes the bar itself, unchanged).
        //  (OLD: refreshSugg() right here, on every selection update.)
        if (selA != selB) {
            rh.removeCallbacks(suggRun)
            if (sugg.isNotEmpty()) { sugg = emptyList(); refreshBar() }
            return
        }
        rh.removeCallbacks(suggRun)
        rh.postDelayed(suggRun, 60)
    }

    private val suggRun = Runnable { try { refreshSugg() } catch (e: Exception) { Log.w("AnyBoard", "suggRun failed", e) } }

    // Floating mode: only the keyboard rectangle is touchable, the app is not resized.
    override fun onComputeInsets(outInsets: InputMethodService.Insets?) {
        super.onComputeInsets(outInsets)
        val o = outInsets ?: return
        val p = panel
        val r = root
        if (prefs.floating && p != null && r != null && r.height > 0) {
            val rect = Rect()
            p.getHitRect(rect)
            o.contentTopInsets = r.height
            o.visibleTopInsets = r.height
            o.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
            o.touchableRegion.set(rect)
        }
    }

    // ================================================================ colours (phone theme + special key contrast)
    private fun sys(id: Int, fb: Int): Int =
        if (prefs.followSystem && Build.VERSION.SDK_INT >= 31) try { getColor(id) } catch (e: Exception) { fb } else fb

    // follow the phone (its colours and dark mode) or use the theme picked inside the app
    private fun isNight(): Boolean =
        if (prefs.followSystem) (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        else prefs.appTheme >= 1

    private fun isAmoled(): Boolean = if (prefs.followSystem) prefs.amoled else prefs.appTheme == 2

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(Color.red(a), Color.red(b)) shl 16) or (ch(Color.green(a), Color.green(b)) shl 8) or ch(Color.blue(a), Color.blue(b))
    }

    private fun makePal(): Pal {
        val night = isNight()
        val lvl = prefs.i("contrast", DEF_CONTRAST).coerceIn(0, 2)
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val bg: Int
        val key: Int
        val text: Int
        val accent: Int
        val press: Int
        val pop: Int
        val spec: Int
        if (night && isAmoled()) {
            bg = black; key = 0xFF1B1B1B.toInt(); text = 0xFFEDEDED.toInt()
            accent = sys(android.R.color.system_accent1_200, 0xFF8AB4F8.toInt())
            press = 0xFF3A3A3A.toInt(); pop = 0xFF2A2A2A.toInt()
            spec = mix(sys(android.R.color.system_accent1_900, 0xFF0D2A57.toInt()), black, floatArrayOf(0.2f, 0.55f, 0.8f)[lvl])
        } else if (night) {
            bg = sys(android.R.color.system_neutral1_900, 0xFF202124.toInt())
            key = sys(android.R.color.system_neutral1_800, 0xFF3C4043.toInt())
            text = sys(android.R.color.system_neutral1_100, 0xFFE8EAED.toInt())
            accent = sys(android.R.color.system_accent1_200, 0xFF8AB4F8.toInt())
            press = sys(android.R.color.system_neutral1_600, 0xFF5F6368.toInt())
            pop = sys(android.R.color.system_neutral1_700, 0xFF4A4D51.toInt())
            spec = mix(sys(android.R.color.system_accent1_900, 0xFF0D2A57.toInt()), black, floatArrayOf(0f, 0.45f, 0.75f)[lvl])
        } else {
            bg = sys(android.R.color.system_neutral1_100, 0xFFECEFF1.toInt())
            key = sys(android.R.color.system_neutral1_10, white)
            text = sys(android.R.color.system_neutral1_900, 0xFF202124.toInt())
            accent = sys(android.R.color.system_accent1_600, 0xFF1A73E8.toInt())
            press = sys(android.R.color.system_neutral1_200, 0xFFC8CDD3.toInt())
            pop = sys(android.R.color.system_neutral1_0, 0xFFF5F5F5.toInt())
            spec = mix(sys(android.R.color.system_accent1_700, 0xFF1558B0.toInt()), white, floatArrayOf(0.65f, 0.35f, 0f)[lvl])
        }
        val hi = if (night) 0xFFFFC043.toInt() else 0xFFEF8F00.toInt()   // clear highlight for the Shift states
        return Pal(bg, key, spec, onColor(spec), text, accent, press, pop, hi)
    }

    // ================================================================ view building
    private fun numRowOn() = prefs.numRow || forceNum

    // anything that needs a rebuild of the keyboard view when it changes
    private fun buildSig(): String {
        val night = isNight()
        return listOf(
            prefs.floating, prefs.oneHand, isAmoled(), prefs.i("contrast", DEF_CONTRAST), prefs.i("gapi", DEF_KEY_GAP), prefs.height, numRowOn(),
            dm.widthPixels, dm.heightPixels,
            prefs.preview, prefs.vibrate, prefs.vibStrength, prefs.sound, prefs.soundStrength, night, prefs.s("tb_order", ""),
            prefs.barDp, prefs.bottomRow, prefs.toolPct, prefs.followSystem, prefs.appTheme,
            OPTS.joinToString("") { (if (prefs.opt("tb", it.first)) "1" else "0") + (if (prefs.opt("mn", it.first)) "1" else "0") }
        ).joinToString("|")
    }

    private fun rowsCount() = if (numRowOn()) 5 else 4

    private fun landscape() = dm.heightPixels < dm.widthPixels

    // the floating keyboard remembers its own place and size for portrait and for landscape
    private fun fk(n: String) = if (landscape()) n + "_l" else n

    /** the grip row under the floating keys: as high as the toolbar and the regular bottom row */
    private fun floatBarH() = barH()

    /** the bar height set in Settings (at the normal keyboard size) */
    private fun barBase() = dp(prefs.barDp)

    // The bars follow the real size of the keyboard: Keyboard height % (and landscape) in regular mode,
    // the width in floating mode (floatWidth > 0). At the normal size they are exactly the Settings value.
    private fun barScaleFor(floatWidth: Int): Float =
        if (floatWidth > 0) floatWidth.toFloat() / shortSide() * prefs.height / 100f
        else prefs.height / 100f * (if (landscape()) 0.8f else 1f)

    private fun barHFor(floatWidth: Int): Int = maxOf(minOf(barBase(), dp(22)), (barBase() * barScaleFor(floatWidth)).toInt())

    private fun barScale(): Float = barScaleFor(if (prefs.floating) floatW() else 0)

    /** toolbar row, the bottom row of the regular keyboard and the grip row of the floating one: one shared height */
    private fun barH() = barHFor(if (prefs.floating) floatW() else 0)

    /**
     * The TOOLBAR (top row) is 10% taller than the bottom row: 1.1 x the bar height. The bottom row of the regular
     * keyboard and the grip row of the floating one keep exactly [barH]. Both still follow the Settings slider and the
     * keyboard size, so they always keep this 1.1 : 1 ratio.
     */
    // CHANGE [27 Dec 2026, owner request] WHAT: the toolbar / suggestion row is 1.15 x the height of ONE KEY ROW (the owner asked for "the same or 10 - 20 % more");
    //  it follows the keyboard height setting and the floating size with the keys. WHY: it was 1.1 x the Bar height slider, which is not related to the key rows, so
    //  it could be much taller or shorter than them. The Bar height slider now sets the bottom row and the floating grip row only.
    //  (OLD: TOOLBAR_RATIO = 1.1f and toolHFor = barHFor(floatWidth) * TOOLBAR_RATIO.)
    // CHANGE [27 Dec 2026, owner request] the ratio is the owner's slider (Settings > Toolbar height, 50 - 150 %, default 100 %). (OLD: fixed 1.15f.)
    private val TOOLBAR_RATIO get() = prefs.toolPct / 100f
    private fun keyRowH(floatWidth: Int): Float =
        if (floatWidth > 0) floatKeysH(floatWidth) / rowsCount().toFloat()
        else dp(50) * prefs.height / 100f * (if (landscape()) 0.8f else 1f)
    // CHANGE [27 Dec 2026, owner: "it looks 1.5 times high"] WHAT: the ratio is taken against the VISIBLE key (the row minus the gap above and below each key), not the
    //  whole row slot. WHY: a key is drawn 2 x inset smaller than its row slot, so 1.15 x the slot looked about 1.3 - 1.5 x a key. (OLD: keyRowH(floatWidth) * TOOLBAR_RATIO.)
    private fun toolHFor(floatWidth: Int): Int {
        val gap = 2f * dp(1) * floatArrayOf(2.4f, 3.2f, 4.4f)[prefs.i("gapi", DEF_KEY_GAP).coerceIn(0, 2)]
        return ((keyRowH(floatWidth) - gap).coerceAtLeast(dp(20).toFloat()) * TOOLBAR_RATIO).toInt().coerceAtLeast(dp(24))
    }

    /** NEW [27 Dec 2026] height of the row under the keys of the regular keyboard: the Bar height, or 0 when the owner switched it off in Settings. */
    private fun bottomRowH(): Int = if (prefs.bottomRow) barH() else 0
    private fun toolH(): Int = toolHFor(if (prefs.floating) floatW() else 0)

    /** after the keyboard size changed: the toolbar and the bottom row get the new height */
    private fun applyBarHeights() {
        val b = bar ?: return
        val lp = b.layoutParams
        lp.height = toolH()
        b.layoutParams = lp
        kv?.bottomPad = if (prefs.floating) 0 else bottomRowH()   // CHANGE [27 Dec 2026] (OLD: barH())
        kv?.requestLayout()
        refreshBar()
    }

    private val TB_W = 44   // dp: width of every toolbar button
    // OWNER REQUIREMENT [R9]: main menu plate tiles are 25 % bigger than before (0.55 x 1.25 = 0.6875). Do not shrink them back.
    private val MENU_SCALE = 0.6875f   // menu plate tiles: share of the old size

    // Floating keys keep the proportions of the regular portrait keyboard: only the width is chosen, the height follows.
    private fun shortSide() = minOf(dm.widthPixels, dm.heightPixels)

    private fun floatRatio() = rowsCount() * dp(50) * prefs.height / 100f / shortSide()

    // never wider than the normal (portrait) keyboard, never narrower than 2/3 of it
    private fun floatMaxW(): Int {
        // CHANGE [27 Dec 2026] the toolbar is 1.15 x a key row now, so it grows with the keys: keys + toolbar = keys x (1 + 1.15 / rows); the grip row is taken off first.
        //  (OLD: room = height - barBase x (1 + 1.1) - 8 dp;  width = room / ratio.)
        val room = dm.heightPixels - barBase() - dp(8)
        return minOf(shortSide(), (room / (floatRatio() * (1f + TOOLBAR_RATIO / rowsCount()))).toInt())
    }

    private fun floatMinW() = minOf(floatMaxW(), (shortSide() * 2f / 3f).toInt())

    private fun floatW() = prefs.i(fk("fw"), (shortSide() * 0.72f).toInt()).coerceIn(floatMinW(), floatMaxW())

    private fun floatKeysH(w: Int) = (w * floatRatio()).toInt()

    private fun floatH(): Int = floatKeysH(floatW())

    private fun floatTotalH() = toolH() + floatH() + floatBarH()

    private fun bodyHeight(): Int {
        var rowH = dp(50) * prefs.height / 100f
        if (dm.heightPixels < dm.widthPixels) rowH *= 0.8f
        return (rowsCount() * rowH).toInt() + bottomRowH()   // keys + the bottom row (CHANGE [27 Dec 2026]: 0 when the owner switched it off; OLD: + barH())
    }

    private fun build(): View {
        pal = makePal()
        lastSig = buildSig()
        val sw = dm.widthPixels
        val floating = prefs.floating
        val one = if (floating) 0 else prefs.oneHand
        val barPx = if (floating) barH() else bottomRowH()   // the row under the keys (bottom row / grip row); the toolbar above is 1.15 x a key row, see [toolH]
        val k = KeyboardView(this)
        k.listener = this
        k.pal = pal
        k.previewOn = prefs.preview
        k.vibrateOn = prefs.vibrate
        k.vibStrength = prefs.vibStrength
        k.soundOn = prefs.sound
        k.soundStrength = prefs.soundStrength
        k.bottomPad = if (floating) 0 else barPx   // floating: the grip row below is that row
        k.inset = floatArrayOf(2.4f, 3.2f, 4.4f)[prefs.i("gapi", DEF_KEY_GAP).coerceIn(0, 2)]
        kv = k
        val b = LinearLayout(this)
        b.orientation = LinearLayout.HORIZONTAL
        b.gravity = Gravity.CENTER_VERTICAL
        b.setBackgroundColor(pal.bg)
        bar = b
        val bd = FrameLayout(this)
        body = bd
        val pn = LinearLayout(this)
        pn.orientation = LinearLayout.VERTICAL
        pn.setBackgroundColor(pal.bg)
        panel = pn
        pn.addView(b, ll(-1, toolH()))
        pn.addView(bd, ll(-1, if (floating) floatH() else bodyHeight()))
        if (floating) pn.addView(floatBar(), ll(-1, floatBarH()))   // grip bar; its height is a setting
        // regular mode: the bottom strip lives inside the keyboard view (its upper half still acts as Space / Enter / ?123)
        val radius = dp(if (floating) 18 else 14).toFloat()
        pn.clipToOutline = true
        pn.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                if (floating) o.setRoundRect(0, 0, v.width, v.height, radius)
                else o.setRoundRect(0, 0, v.width, v.height + radius.toInt(), radius)
            }
        }
        // CHANGE [18 Dec 2026, owner request, R33] WHAT: in ONE-HANDED mode the panel has 8 dp of its own colour at its left and right end, so the rounded corners
        //  are the ends of the PLATE and the keys no longer sit right in the curve. WHY: the keys ran to the very edge of the 82 % wide panel and the corner radius
        //  cut into them. The floating and the full-width keyboards are NOT changed (an earlier version of this change wrongly padded the floating panel).
        //  (OLD: no padding.)
        if (!floating && one != 0) pn.setPadding(dp(8), 0, dp(8), 0)
        if (floating) pn.elevation = dp(8).toFloat()
        val r = FrameLayout(this)
        root = r
        if (floating) {
            r.minimumHeight = dm.heightPixels
            val w = floatW()
            val lp = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = prefs.i(fk("fx"), (sw - w) / 2).coerceIn(0, maxOf(0, sw - w))
            lp.topMargin = prefs.i(fk("fy"), (dm.heightPixels - floatTotalH()) / 2).coerceIn(0, maxOf(0, dm.heightPixels - floatTotalH()))
            r.addView(pn, lp)
        } else if (one != 0) {
            val w = (sw * 0.82f).toInt()
            val g = if (one == 1) Gravity.START else Gravity.END
            r.addView(pn, FrameLayout.LayoutParams(w, -2, Gravity.BOTTOM or g))
            val sg = if (one == 1) Gravity.END else Gravity.START
            r.addView(sideStrip(one), FrameLayout.LayoutParams(sw - w, bodyHeight() + toolH(), Gravity.BOTTOM or sg))
        } else {
            r.addView(pn, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        // CHANGE [15 Dec 2026, keyboard sank under the navigation bar]
        //  WHAT: on Android 15 and newer the keyboard is lifted by the height of the navigation bar (only while it is shown with buttons), and a strip in the keyboard colour
        //        fills the space under it (regular and one-hand keyboard; the floating keyboard is positioned freely and is left alone).
        //  WHY:  my change of targetSdk from 34 to 36 (14 Dec 2026, for the AAB / Play rules) made Android draw EVERY window edge to edge
        //        for this app, the keyboard window too. Nobody moved the keys up, so the bottom row (?123, comma, space, dot, Enter)
        //        ended up under the navigation bar. That was my mistake: I handled the Settings screens but forgot the keyboard itself.
        //  WHEN: every time the keyboard view is built and whenever Android reports new insets (rotation, 3-button / gesture
        //        navigation change). Below Android 15 nothing changes (no enforcement there, so no extra space is added).
        //  (OLD: nothing here, the panel sat at the very bottom of the window.)
        if (!floating && Build.VERSION.SDK_INT >= 35) {
            val navFill = View(this)
            navFill.setBackgroundColor(pal.bg)
            r.addView(navFill, FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM))
            r.setOnApplyWindowInsetsListener { v, ins ->
                // CHANGE [15 Dec 2026, dynamic] WHAT: the lift follows what is TAPPABLE at the bottom right now: the full bar height with
                // the 3-button bar, 0 with gesture navigation and 0 while the bar is hidden (down arrow of the bar), and it changes
                // again the moment the bar is shown or hidden. WHY: navigationBars() also reports the thin gesture strip, so gesture
                // phones got a useless gap. getInsets() only counts bars that are visible, tappableElement() only counts bars with
                // buttons. WHEN: Android sends new insets on every such change, and this listener runs each time.
                // OLD: ins.getInsets(android.view.WindowInsets.Type.navigationBars())
                val nb = ins.getInsets(android.view.WindowInsets.Type.tappableElement())
                for (i in 0 until r.childCount) {
                    val c = r.getChildAt(i)
                    val lp = c.layoutParams as FrameLayout.LayoutParams
                    if (c === navFill) { lp.height = nb.bottom } else { lp.bottomMargin = nb.bottom }
                    c.layoutParams = lp
                }
                v.setPadding(nb.left, 0, nb.right, 0)
                ins
            }
            r.requestApplyInsets()
        }
        renderBody()
        applyLayout()
        refreshBar()
        return r
    }

    // ---- floating mode: a bar under the keys (about one row high). Grips at both corners resize, the middle drags.
    private fun floatBar(): View {
        val h = LinearLayout(this)
        h.orientation = LinearLayout.HORIZONTAL
        h.setBackgroundColor(pal.bg)
        val c = (pal.text and 0x00FFFFFF) or 0x88000000.toInt()
        val l = CornerView(this, true, c)
        val r = CornerView(this, false, c)
        val mid = View(this)
        h.addView(l, ll(dp(46), -1))
        h.addView(mid, ll(0, -1, 1f))
        h.addView(r, ll(dp(46), -1))
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        mid.setOnTouchListener { _, e ->
            val pn = panel
            if (pn != null) {
                val lp = pn.layoutParams as FrameLayout.LayoutParams
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.leftMargin; oy = lp.topMargin }
                    MotionEvent.ACTION_MOVE -> {
                        lp.leftMargin = (ox + e.rawX - sx).toInt().coerceIn(0, maxOf(0, dm.widthPixels - pn.width))
                        lp.topMargin = (oy + e.rawY - sy).toInt().coerceIn(0, maxOf(0, dm.heightPixels - pn.height))
                        pn.layoutParams = lp
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { prefs.put(fk("fx"), lp.leftMargin); prefs.put(fk("fy"), lp.topMargin) }
                }
            }
            true
        }
        attachResize(l, true)
        attachResize(r, false)
        return h
    }

    // the corners change the width only; the keys' height follows so the proportions never change
    private fun attachResize(v: View, leftCorner: Boolean) {
        var rx = 0f; var w0 = 0; var l0 = 0
        v.setOnTouchListener { _, e ->
            val pn = panel
            val bd = body
            if (pn != null && bd != null) {
                val lp = pn.layoutParams as FrameLayout.LayoutParams
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { rx = e.rawX; w0 = lp.width; l0 = lp.leftMargin }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - rx
                        val maxW = minOf(floatMaxW(), if (leftCorner) l0 + w0 else dm.widthPixels - l0)
                        val nw = (if (leftCorner) w0 - dx else w0 + dx).toInt().coerceIn(minOf(floatMinW(), maxW), maxW)
                        lp.width = nw
                        if (leftCorner) lp.leftMargin = (l0 + w0 - nw).coerceIn(0, maxOf(0, dm.widthPixels - nw))
                        val bl = bd.layoutParams
                        bl.height = floatKeysH(nw)
                        bd.layoutParams = bl
                        val bh = barHFor(nw)      // grip row
                        val th = toolHFor(nw)     // toolbar (1.1 x): both shrink / grow with the keys
                        pn.getChildAt(0)?.let { c -> val q = c.layoutParams; q.height = th; c.layoutParams = q }
                        pn.getChildAt(2)?.let { c -> val q = c.layoutParams; q.height = bh; c.layoutParams = q }
                        lp.topMargin = lp.topMargin.coerceIn(0, maxOf(0, dm.heightPixels - (th + bl.height + bh)))
                        pn.layoutParams = lp
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        prefs.put(fk("fw"), lp.width); prefs.put(fk("fx"), lp.leftMargin); prefs.put(fk("fy"), lp.topMargin)
                        refreshBar()
                    }
                }
            }
            true
        }
    }

    private fun sideStrip(one: Int): View {
        val s = LinearLayout(this)
        s.orientation = LinearLayout.VERTICAL
        s.setBackgroundColor(pal.bg)
        s.gravity = Gravity.CENTER
        fun btn(icon: Int, a: () -> Unit) {
            val f = FrameLayout(this)
            f.background = rr(pal.key)
            f.addView(IconView(this, icon, pal.text, 0, 0.3f), FrameLayout.LayoutParams(-1, -1))
            f.setOnClickListener { a() }
            val lp = ll(-1, dp(56))
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            s.addView(f, lp)
        }
        btn(if (one == 1) Icons.RIGHT else Icons.LEFT) { prefs.put("onehand", if (one == 1) 2 else 1); setInputView(build()) }
        btn(Icons.RESIZE) { prefs.put("onehand", 0); setInputView(build()) }
        return s
    }

    /**
     * The word the suggestions are about. OWNER REQUIREMENT [R17] (README, "Protected requirements"): when the cursor is
     * INSIDE a word, the whole word counts (letters left of the cursor + the letters right of it), like Gboard, so the bar
     * never judges a half word. The cursor must be after at least one letter of the word (Avro: of the typed letters).
     */
    private fun curWord(): String {
        val left = if (mode == Layouts.AVRO) (if (buf.isEmpty()) "" else Avro.convert(buf.toString())) else wordBefore()
        return if (left.isEmpty()) "" else left + wordAfter()
    }

    /** Up to 10 more matches for the arrow list. Empty when there is nothing to show. */
    private fun moreWords(): List<String> {
        if (!suggestOk || page != 0) return emptyList()
        val w = curWord()
        if (w.isEmpty() || !w.any { it.isLetter() }) return emptyList()
        return dict.more(w, mode != Layouts.EN, mode, 10)
    }

    /** Height of one key row of the keyboard (the row pitch), for the regular and the floating keyboard alike. */
    private fun keyRowH(): Int =
        if (prefs.floating) floatH() / rowsCount()
        else (dp(50) * prefs.height / 100f * (if (landscape()) 0.8f else 1f)).toInt()

    /**
     * The list behind the arrow: a two-column grid of the matches (viewMode 8). Tapping one works like tapping the bar.
     *
     * OWNER REQUIREMENT [R8] (see README, "Protected requirements"): every tile row is exactly as high as a key row of the
     * keyboard ([keyRowH]), whatever the number of words. Do NOT let the rows stretch to fill the plate (a few words then
     * made huge boxes). Taller lists scroll instead.
     */
    private fun moreView(): View {
        val words = moreWords()
        val rowH = keyRowH()
        val g = LinearLayout(this)
        g.orientation = LinearLayout.VERTICAL
        g.setPadding(dp(6), dp(3), dp(6), dp(3))
        var row: LinearLayout? = null
        words.forEachIndexed { i, w ->
            if (i % 2 == 0) {
                row = LinearLayout(this)
                g.addView(row, ll(-1, rowH))
            }
            val tv = textTile(w)
            tv.setSingleLine()
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setOnClickListener { pick(w) }
            row?.addView(tv, mgn(ll(0, -1, 1f), 3))
        }
        if (words.size % 2 == 1) row?.addView(View(this), ll(0, -1, 1f))
        val sv = ScrollView(this)
        sv.setBackgroundColor(pal.bg)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(g, FrameLayout.LayoutParams(-1, -2))
        return sv
    }

    private fun renderBody() {
        closeMenu()
        val bd = body ?: return
        val k = kv ?: return
        bd.removeAllViews()
        val v: View = when (viewMode) {
            1 -> if (arrangeMode) arrangeView() else clipView()
            2 -> menuView()
            8 -> moreView()
            3 -> editView()
            4 -> resizeView()
            7 -> emojiView()
            else -> k
        }
        bd.addView(v, FrameLayout.LayoutParams(-1, -1))
        refreshBar()
    }

    private fun applyLayout() {
        val k = kv ?: return
        k.swipeOn = prefs.swipe && mode == Layouts.EN && page == 0
        k.hasant = hasant && mode == Layouts.BIJOY
        k.setRows(Layouts.build(mode, page, numRowOn(), k.hasant))
        syncShift()
    }

    // ================================================================ shift
    private fun upper(): Boolean = when (tapState) { 1 -> true; 2 -> false; else -> lock || autoUp }

    private fun syncShift() {
        val k = kv ?: return
        k.upper = upper() && page == 0
        k.power = tapState != 0 && page == 0
        k.lock = lock
        k.sym = tapState != 0 && page == 0   // a tap on Shift always shows the symbols, even when a capital was already waiting
        k.invalidate()
    }

    override fun onShiftHold() {
        lock = !lock
        tapState = 0
        syncShift()
    }

    // true at the start of a field, on a new line, and after ". " / "! " / "? " / "। "
    private fun atSentenceStart(): Boolean {
        val ic = currentInputConnection ?: return false
        val b = ic.getTextBeforeCursor(40, 0)?.toString() ?: return false
        var i = b.length
        while (i > 0 && b[i - 1] == ' ') i--
        if (i == 0) return true
        val c = b[i - 1]
        if (c == '\n') return true
        return i < b.length && (c == '.' || c == '!' || c == '?' || c == '।')
    }

    private fun wantCaps(): Boolean {
        if (!suggestOk) {
            val ic = currentInputConnection ?: return false
            val ei = currentInputEditorInfo ?: return false
            return ic.getCursorCapsMode(ei.inputType) != 0
        }
        return atSentenceStart()
    }

    private fun autoCaps() {
        val was = sentStart
        sentStart = atSentenceStart() && buf.isEmpty()
        autoUp = if (mode != Layouts.EN || page != 0) false else wantCaps()
        syncShift()
        if (was != sentStart) refreshBar()
    }

    // ================================================================ toolbar / suggestion bar
    /**
     * The newest copied text from the last 15 minutes that has not been pasted from the bar yet. It is offered as a chip
     * only where a new sentence starts (empty field, new line, after ". ") and only while no suggestions are showing.
     */
    private fun freshText(): Clip? {
        val now = System.currentTimeMillis()
        return clips.firstOrNull { it.kind == 0 && now - it.ts <= 900000L && it.ts != chipUsedTs }   // 15 minutes
    }

    // The latest screenshot (last 15 minutes) as a small chip next to the text chip. Looked up in the background at most every
    // 20 s so typing never waits for it; it needs the photo permission (without it no chip is shown).
    private fun freshShot(): String? {
        if (!hasMediaPerm()) return null
        val now = SystemClock.uptimeMillis()
        if (now - shotAt > 20000L && !shotBusy) {
            shotBusy = true
            shotAt = now
            Thread {
                val u = try { recentShots(15, 1).firstOrNull() } catch (t: Throwable) { null }
                rh.post {
                    shotBusy = false
                    if (u != shotUri) { shotUri = u; refreshBar() }
                }
            }.start()
        }
        val u = shotUri
        // CHANGE [14 Dec 2026, stale chip] WHAT: a chip older than 15 minutes is not shown even if no new lookup ran yet. WHY: the
        // remembered address was only replaced by the next lookup (at most every 20 s, and only when the bar was redrawn), so an
        // expired screenshot could still be offered. (OLD: return u without an age check.)
        val age = u?.let { synchronized(shotTimes) { shotTimes[it] } }
        if (age != null && System.currentTimeMillis() / 1000 - age > 15 * 60L) return null
        return if (u != null && u != chipShotUsed) u else null
    }

    private fun runOpt(id: String) {
        when (id) {
            // a toolbar icon that opens a plate also closes it again
            "edit" -> if (viewMode == 3) { viewMode = 0; renderBody() }
            else { selMode = false; selAnchor = -1; selEnd = -1; viewMode = 3; renderBody() }
            "voice" -> startVoice()
            "clip" -> if (viewMode == 1) { viewMode = 0; renderBody() }   // the clipboard icon opens and closes the plate
            else { clipSelMode = false; arrangeMode = false; clipSel.clear(); clipScrollY = 0; viewMode = 1; renderBody() }
            "float" -> toggleFloat()
            "onehand" -> cycleOne()
            "theme" -> { prefs.put("amoled", !prefs.amoled); setInputView(build()) }
            "resize" -> { viewMode = if (viewMode == 4) 0 else 4; renderBody() }
            "emoji" -> { viewMode = if (viewMode == 7) 0 else 7; renderBody() }
            "keymap" -> startActivity(Intent(this, KeyMapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "settings" -> openSettings()
        }
    }

    // The bar shows ONE of: suggestions (middle = best guess) / clipboard chips (only at a sentence start) / tool icons.
    private var suggDownAt = 0L     // time a finger went down on a suggestion cell (0 = none); see refreshBar
    private var barDirty = false    // the bar was due a rebuild while a finger was down on a suggestion cell
    private fun refreshBar() {
        val b = bar ?: return
        // CHANGE [14 Dec 2026] no rebuild while a finger is down on a suggestion cell (it would remove the cell and lose the tap);
        // it is done when the finger is lifted. The 1.5 s limit stops a missed finger-up from blocking the bar for good.
        if (suggDownAt != 0L && SystemClock.uptimeMillis() - suggDownAt < 1500L) { barDirty = true; return }
        barDirty = false; suggDownAt = 0L
        b.removeAllViews()
        // keys: opens the menu | menu: closes it | any other plate: back to the keys
        val tbw = maxOf(dp(30), (dp(TB_W) * minOf(1f, barScale())).toInt())   // button width: follows a smaller keyboard
        val menuBtn = pill(Icons.GRID, viewMode == 2)   // always the same 4-square icon, on every plate
        menuBtn.setOnClickListener {
            selMode = false; selAnchor = -1; selEnd = -1
            arrangeMode = false; clipSelMode = false   // [R27] leaving the clipboard plate ends arranging / marking
            viewMode = if (viewMode == 0) 2 else 0
            renderBody()
        }
        b.addView(menuBtn, mgn(ll(tbw, -1), 2))
        // NEW [18 Dec 2026, owner request, R28] while items are marked in the clipboard (or pinned items are arranged) the TOOLBAR carries the count and the
        // buttons (All / Pin / Unpin / Delete / Done); the plate keeps all its room for the items. (OLD: a 34 dp row on top of the plate, clipBar.)
        if (viewMode == 1 && (clipSelMode || arrangeMode)) { clipToolbar(b); return }
        if (sugg.size == 3 && (viewMode == 0 || viewMode == 8)) {   // the suggestion bar is always on
            sugg.forEachIndexed { i, s ->
                val tv = TextView(this)
                tv.text = s
                tv.setTextColor(pal.text)
                tv.textSize = 15f
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                if (i == 1) tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
                // CHANGE [14 Dec 2026, suggestion tap sometimes did nothing]
                //  WHAT: the cell picks the word when the finger LIFTS on it, and the bar is not rebuilt while a finger is down on it.
                //        The long-press "forget this word" on a suggestion is removed (owner: no forgetting a learned word with one action).
                //  WHY:  (1) the bar is rebuilt (removeAllViews) whenever the suggestions change; a rebuild between finger-down and
                //        finger-up removed the touched cell, so no click ever came. Late selection updates, the 60 ms refresh and fast
                //        typing all cause such rebuilds. (2) a press a little longer than a tap fired the long-press (forget) and the
                //        click was cancelled, so nothing was pasted.
                //  WHEN: every touch on a suggestion cell, in English, Avro and Bijoy.
                //  (OLD: tv.setOnClickListener { pick(s) } and tv.setOnLongClickListener { forgetLearned ... })
                if (s.isNotEmpty()) {
                    tv.setOnTouchListener { v, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_DOWN -> { suggDownAt = SystemClock.uptimeMillis(); v.isPressed = true }
                            MotionEvent.ACTION_UP -> {
                                v.isPressed = false
                                val inside = e.x >= 0f && e.x <= v.width && e.y >= 0f && e.y <= v.height
                                suggDownAt = 0L
                                if (inside) pick(s) else if (barDirty) refreshBar()
                            }
                            MotionEvent.ACTION_CANCEL -> { v.isPressed = false; suggDownAt = 0L; if (barDirty) refreshBar() }
                        }
                        true
                    }
                }
                b.addView(tv, ll(0, -1, 1f))
            }
            // NEW [18 Dec 2026, R30] a clipboard text that starts with what is typed (pinned ones first) sits after the three words
            clipHint?.let { b.addView(clipChip(it, panelW() / 4), mgn(ll(-2, -1), 2)) }
            // NEW [16 Dec 2026, R22] emoji hints sit after the three word suggestions (they never take a word's place)
            emojiHint.forEach { b.addView(emojiChip(it), mgn(ll(dp(36), -1), 2)) }
            // Gboard-style arrow: opens a list of 5-10 more matches for the word being typed (only when there are some)
            if (viewMode == 8 || (suggestOk && page == 0 && sugg[1].isNotEmpty())) {   // cheap check: the list itself is built only when opened
                val arrow = FrameLayout(this)
                arrow.addView(IconView(this, if (viewMode == 8) Icons.UP else Icons.DOWN, pal.text, 0, 0.3f), FrameLayout.LayoutParams(-1, -1))
                arrow.setOnClickListener { viewMode = if (viewMode == 8) 0 else 8; renderBody() }
                b.addView(arrow, mgn(ll(maxOf(dp(30), tbw * 3 / 4), -1), 2))
            }
            return
        }
        // NEW [18 Dec 2026, R30] no word suggestions (e-mail / web / number field ...) but a clipboard text matches what is typed: offer it alone
        val ch0 = clipHint
        if (ch0 != null && viewMode == 0) {
            b.addView(View(this), ll(0, -1, 1f))
            b.addView(clipChip(ch0, panelW() * 6 / 10), mgn(ll(-2, -1), 2))
            b.addView(View(this), ll(0, -1, 1f))
            return
        }
        var chips = 0
        if (viewMode == 0 && sentStart) {
            // CHANGE [18 Dec 2026, owner request, R30] the order left to right is: recent picture, copied text, clipboard icon (OLD: text, then picture,
            //  no icon). The icon opens the clipboard plate at once, because the newest item is not always the one wanted.
            val area = (panelW() * 0.45f).toInt() + tbw   // the chips keep the old width; the icon button comes on top
            val su = freshShot()
            val shotW = if (su != null) dp(40) else 0
            val ct = freshText()
            if (su != null || ct != null) b.addView(View(this), ll(0, -1, 1f))   // chips sit in the middle of the bar
            if (su != null) {
                val iv = ImageView(this)
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                iv.background = rr(pal.key, 8f)
                iv.setPadding(dp(2), dp(2), dp(2), dp(2))
                loadThumb(su, false, iv)
                iv.setOnClickListener { chipShotUsed = su; insertImage(su, false); refreshBar() }
                val lp = ll(dp(36), -1)
                lp.setMargins(dp(3), dp(2), dp(3), dp(2))
                b.addView(iv, lp)
                chips++
            }
            if (ct != null) {
                val tv = TextView(this)
                val one = ct.data.replace('\n', ' ')
                tv.text = one.take(60)
                tv.textSize = 13f
                tv.setTextColor(pal.text)
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                tv.ellipsize = TextUtils.TruncateAt.END
                tv.maxWidth = (area - shotW - tbw - dp(12)).coerceAtLeast(dp(60))
                tv.background = rr(pal.key, 16f)
                tv.setPadding(dp(10), 0, dp(10), 0)
                tv.setOnClickListener { chipUsedTs = ct.ts; typeRaw(ct.data) }
                val lp = ll(-2, -1)
                lp.setMargins(dp(3), dp(3), dp(3), dp(3))
                b.addView(tv, lp)
                chips++
            }
            if (su != null || ct != null) {
                val ci = pill(Icons.CLIP, false)
                ci.setOnClickListener { runOpt("clip") }
                b.addView(ci, mgn(ll(tbw, -1), 2))
            }
            if (chips > 0) b.addView(View(this), ll(0, -1, 1f))
        }
        // NEW [16 Dec 2026, R22] right after a finished word that has emoji hints, the hints take the place of the toolbar icons until the
        // next letter is typed (the icons come back then). Only on the keys plate (viewMode 0) and when no clipboard chip is shown.
        if (chips == 0 && viewMode == 0 && emojiHint.isNotEmpty()) {
            b.addView(View(this), ll(0, -1, 1f))
            emojiHint.forEach { b.addView(emojiChip(it), mgn(ll(dp(44), -1), 2)) }
            b.addView(View(this), ll(0, -1, 1f))
            chips = emojiHint.size
        }
        if (chips == 0) {
            val shown = prefs.order().filter { id -> prefs.opt("tb", id) && !(id == "resize" && prefs.floating) }
            // every button has the same precise width; the free width is shared out evenly between them
            // NEW [18 Dec 2026, R29] the right end of the toolbar is a fixed slot for the Form button; the slot is ALWAYS reserved (a plain empty view while the
            // button is hidden), so the tool icons never move when the button appears on the clipboard plate.
            val room = panelW() - tbw - dp(4) - tbw
            val pw = if (shown.isEmpty()) tbw else minOf(tbw, room / shown.size - dp(8)).coerceAtLeast(dp(20))
            shown.forEach { id ->
                b.addView(View(this), ll(0, -1, 1f))
                val v = pill(ICON[id] ?: Icons.GRID, toolActive(id))
                v.setOnClickListener { runOpt(id) }
                b.addView(v, mgn(ll(pw, -1), 2))
            }
            b.addView(View(this), ll(0, -1, 1f))
            b.addView(if (viewMode == 1) formButton() else View(this), ll(tbw, -1))
        }
    }

    /**
     * NEW [18 Dec 2026, owner request] OWNER REQUIREMENT [R29] (README): the "Form" toggle, far right of the toolbar, visible on the clipboard plate only.
     * Icon with the small word "Form" under it; ON = green, OFF = the app's accent colour. ON makes the keyboard open on the clipboard plate scrolled to
     * the pinned items every time it is opened (onStartInputView); OFF opens on the keys.
     */
    private fun formButton(): View {
        val on = prefs.formMode
        val c = if (on) (if (isNight()) 0xFF4CD27A.toInt() else 0xFF1E9E4F.toInt()) else pal.accent
        val f = LinearLayout(this)
        f.orientation = LinearLayout.VERTICAL
        f.gravity = Gravity.CENTER
        // CHANGE [19 Dec 2026, owner request] WHAT: a small switch (pill track, round knob: knob right = on, left = off) instead of the list icon, 28 x 16 dp so it is
        //  no taller than the other toolbar icons; the word "Form" stays under it. Track: green = on, accent colour = off. (OLD: Icons.LIST at 0.38 scale, too tall.)
        val sw = object : View(this) {
            private val pt = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(cv: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                pt.style = Paint.Style.FILL
                pt.color = c
                cv.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, pt)
                pt.color = Color.WHITE
                cv.drawCircle(if (on) w - h / 2f else h / 2f, h / 2f, h / 2f - dp(2), pt)
            }
        }
        f.addView(sw, ll(dp(28), dp(16)))
        val t = TextView(this)
        t.text = "Form"
        t.textSize = 9f
        t.setTextColor(c)
        t.gravity = Gravity.CENTER
        t.setSingleLine()
        t.setPadding(0, 0, 0, dp(2))
        f.addView(t, ll(-1, -2))
        f.setOnClickListener { prefs.put("form_mode", !prefs.formMode); refreshBar() }
        return f
    }

    /** NEW [18 Dec 2026, R30] a clipboard text offered in the bar while typing; a tap replaces what was typed with the whole text. */
    private fun clipChip(c: Clip, maxW: Int): TextView {
        val tv = TextView(this)
        tv.text = c.data.replace('\n', ' ').take(40)
        tv.textSize = 13f
        tv.setTextColor(pal.text)
        tv.gravity = Gravity.CENTER
        tv.setSingleLine()
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.maxWidth = maxW
        tv.background = rr(pal.key, 16f)
        tv.setPadding(dp(10), 0, dp(10), 0)
        suggTap(tv) { pickClip(c) }
        return tv
    }

    /** The text typed so far in this word / token: everything after the last white space before the cursor (at most 60 characters). */
    private fun tokenBefore(): String {
        val t = currentInputConnection?.getTextBeforeCursor(60, 0)?.toString() ?: return ""
        return t.takeLastWhile { !it.isWhitespace() }
    }

    /** NEW [18 Dec 2026, R30] the first clipboard text (pinned first, then the newest) that starts with the 2+ characters typed; null if none. */
    private fun clipHintNow(): Clip? {
        if (!hintOk || page != 0 || selA != selB) return null
        val tok = if (mode == Layouts.AVRO && buf.isNotEmpty()) Avro.convert(buf.toString()) else tokenBefore()
        if (tok.length < 2 || tok.length > 40) return null
        val pins = clips.filter { it.kind == 0 && it.pin }
        val rec = clips.filter { it.kind == 0 && !it.pin }.sortedByDescending { it.ts }
        return (pins + rec).firstOrNull { val x = it.data.trim(); x.length > tok.length && x.startsWith(tok, ignoreCase = true) }
    }

    private fun pickClip(c: Clip) {
        val ic = currentInputConnection ?: return
        val tok: String
        if (mode == Layouts.AVRO && buf.isNotEmpty()) { tok = Avro.convert(buf.toString()); buf.setLength(0) } else tok = tokenBefore()
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            if (tok.isNotEmpty()) ic.deleteSurroundingText(tok.length, 0)
            ic.commitText(c.data, 1)
        } finally { ic.endBatchEdit() }
        swipeBest = null
        clipHint = null
        sugg = emptyList()
        afterType(true)
        refreshBar()
    }

    /** Is the plate / mode behind this toolbar icon switched on right now? (Its button then keeps a background.) */
    private fun toolActive(id: String) = when (id) {
        "edit" -> viewMode == 3
        "clip" -> viewMode == 1
        "resize" -> viewMode == 4
        "emoji" -> viewMode == 7
        "float" -> prefs.floating
        "onehand" -> prefs.oneHand != 0
        "theme" -> prefs.amoled
        else -> false   // voice, key map and settings just do something once: they never stay "on"
    }

    /**
     * A toolbar button: the icon in the middle. It has a rounded key-coloured background ONLY while its item is on
     * ([active]: plate open, floating on...) and while a finger is on it; the background goes away again when the item
     * is toggled back. (Before: every button always had the background.)
     */
    private fun pill(icon: Int, active: Boolean = false): FrameLayout {
        val f = FrameLayout(this)
        f.background = if (active) rr(pal.key, 12f) else null
        f.addView(IconView(this, icon, pal.text, 0, 0.3f), FrameLayout.LayoutParams(-1, -1))
        f.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.background = rr(pal.press, 12f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.background = if (active) rr(pal.key, 12f) else null
            }
            false   // never consume: the click still reaches the listener
        }
        return f
    }

    private fun toggleFloat() {
        prefs.put("float", !prefs.floating)
        viewMode = 0
        setInputView(build())
    }

    private fun cycleOne() {
        prefs.put("float", false)
        prefs.put("onehand", (prefs.oneHand + 1) % 3)
        setInputView(build())
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun modeVisible(m: Int) = m == Layouts.EN || (m == Layouts.AVRO && prefs.showAvro) || (m == Layouts.BIJOY && prefs.showBijoy)

    private fun setMode(m: Int) {
        flushAvro()
        hasant = false
        mode = m
        prefs.put("mode", m)
        page = 0
        lock = false
        tapState = 0
        applyLayout()
        autoCaps()
        refreshSugg()
    }

    /**
     * Long-press Space.
     *  - After a Shift tap ("power" mode): opens the clipboard (the same as the toolbar icon).
     *  - Otherwise: the language menu. It lists only the keyboards switched on in Settings (English is always there) and
     *    has a quick Auto-correct on/off switch. (A second "English without auto-correct" keyboard was not added on purpose.)
     */
    override fun onSpaceHold() {
        val k = kv ?: return
        if (tapState != 0 && page == 0) {   // Shift + long press on Space opens the clipboard
            tapState = 0
            syncShift()
            runOpt("clip")
            return
        }
        menu?.dismiss()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = popupBg(18f)   // [R21] visible border (OLD: rr(pal.pop, 18f))
        col.setPadding(dp(5), dp(5), dp(5), dp(5))
        // OWNER REQUIREMENT [R10]: a thin divider line between the options of this popup (not before the first one).
        fun item(t: String, on: Boolean, a: () -> Unit) {
            if (col.childCount > 0) {
                val d = View(this)
                d.setBackgroundColor((pal.text and 0x00FFFFFF) or 0x33000000)
                val dl = ll(-1, maxOf(1, dp(1)))
                dl.setMargins(dp(12), 0, dp(12), 0)
                col.addView(d, dl)
            }
            val tv = TextView(this)
            tv.text = (if (on) "✓  " else "     ") + t
            tv.textSize = 16f
            tv.setTextColor(pal.text)
            tv.setPadding(dp(14), dp(9), dp(14), dp(9))
            tv.setOnClickListener { menu?.dismiss(); a() }
            col.addView(tv, ll(-1, -2))
        }
        item("English", mode == 0) { setMode(0) }
        if (prefs.showAvro) item("Avro", mode == Layouts.AVRO) { setMode(Layouts.AVRO) }
        if (prefs.showBijoy) item("Bijoy", mode == Layouts.BIJOY) { setMode(Layouts.BIJOY) }
        // Quick switch instead of a second "English without auto-correct" keyboard: same setting as in Settings.
        item("Auto-correct", prefs.autoCorrect) { prefs.put("autocorrect", !prefs.autoCorrect); toast("Auto-correct " + (if (prefs.autoCorrect) "on" else "off")) }
        val w = dp(250)
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val h = col.measuredHeight
        val loc = IntArray(2)
        k.getLocationInWindow(loc)
        val p = PopupWindow(col, w, h)
        p.isOutsideTouchable = true
        p.setBackgroundDrawable(ColorDrawable(0))
        try { p.showAtLocation(k, Gravity.NO_GRAVITY, (dm.widthPixels - w) / 2, loc[1] - h - dp(6)) } catch (e: Exception) { return }
        menu = p
    }

    // ================================================================ panels
    private fun mgn(l: LinearLayout.LayoutParams, m: Int = 2): LinearLayout.LayoutParams {
        l.setMargins(dp(m), dp(m), dp(m), dp(m))
        return l
    }

    private val SHORT = mapOf(
        "voice" to "Voice", "edit" to "Select", "clip" to "Clipboard", "float" to "Floating", "onehand" to "One-hand",
        "theme" to "Theme", "resize" to "Resize", "emoji" to "Emoji", "keymap" to "Key map", "settings" to "Settings"
    )

    // like Gboard: a rounded tile with the icon, the name under it
    private fun menuTile(icon: Int, label: String, w: Int, h: Int, cellW: Int = w): LinearLayout {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        val tile = FrameLayout(this)
        tile.background = rr(pal.key, 14f)
        tile.addView(IconView(this, icon, pal.text, 0, 0.3f), FrameLayout.LayoutParams(-1, -1))
        col.addView(tile, ll(w, h))
        val tv = TextView(this)
        tv.text = label
        tv.textSize = 10.5f
        tv.setTextColor(pal.text)
        tv.gravity = Gravity.CENTER
        tv.setSingleLine()
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.setPadding(0, dp(1), 0, 0)
        col.addView(tv, ll(cellW, -2))
        return col
    }

    private fun textTile(txt: String, bg: Int = pal.key, tint: Int = pal.text): TextView {
        val v = TextView(this)
        v.text = txt
        v.textSize = 14f
        v.setTextColor(tint)
        v.gravity = Gravity.CENTER
        v.background = rr(bg)
        return v
    }

    private fun iconOnly(icon: Int, bg: Int = pal.key, tint: Int = pal.text): FrameLayout {
        val f = FrameLayout(this)
        f.background = rr(bg)
        f.addView(IconView(this, icon, tint, 0, 0.26f), FrameLayout.LayoutParams(-1, -1))
        return f
    }

    // fires on press and repeats while held
    private fun rep(v: View, a: () -> Unit) {
        val r = object : Runnable {
            override fun run() { a(); rh.postDelayed(this, 60) }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { a(); rh.postDelayed(r, 350) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> rh.removeCallbacks(r)
            }
            true
        }
        // if the plate is replaced while a finger is still down, no UP / CANCEL arrives: stop the repeat when the view goes
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) {}
            override fun onViewDetachedFromWindow(x: View) { rh.removeCallbacks(r) }
        })
    }

    // =====================================================================================================================
    // NEW [13 Dec 2026, joystick rewrite] - Select plate arrows (Up / Down / Left / Right).
    //
    // WHAT: one clear rule set for the four arrows (Select OFF = the caret moves, Select ON = the selection grows / shrinks
    //       from a fixed anchor; the same code path, only the last step differs, see joyGo):
    //         Up / Down   tap        = one VISUAL line up / down (word-wrap aware, the editor itself decides)
    //                     double tap = to the previous / next line break (paragraph start / end; see joyPara)
    //                     hold       = to the very first / very last character of the text
    //         Left / Right tap       = one character (a whole visible character, e.g. a Bangla joint letter, is one step)
    //                     double tap = to the end of the word (letters, digits and "_" are word characters; a space or any
    //                                  other symbol ends the word; see isWordCh / joyWord)
    //                     hold       = to the start / end of the VISUAL line (word-wrap aware, not the line break)
    // WHY:  Android has NO call that tells an input method where a wrapped line starts or ends (an InputConnection only gives
    //       text and caret numbers; only the editor's own layout knows the wrapping). Research (Android reference for
    //       ArrowKeyMovementMethod / BaseMovementMethod: up() "moves the cursor ... by one line", lineStart() / lineEnd()
    //       are the line-start / line-end actions; no ready-made snippet for an IME exists) gives the only reliable recipe:
    //         - for everything that depends on word wrap (visual line up / down, visual line start / end) send the editor its
    //           own DPAD_UP / DPAD_DOWN / MOVE_HOME / MOVE_END key (with META_SHIFT_ON when selecting) so ITS layout is used;
    //         - for everything that does not depend on wrapping (characters, words, line breaks, text start / end) compute the
    //           target here from the text and the editor's LIVE selection (readSel) and send ONE setSelection(anchor, end).
    //       The old code mixed cached caret numbers (selA / selB, remembered curPos) with these calls; the cached numbers were
    //       late or stale after a previous key, so every arrow could "do crazy stuff" separately (the owner saw it on all four).
    // WHEN: on every press of an arrow of the Select plate. Double tap window: JOY_DBL_MS. Hold: 550 ms.
    //       NOTE: this replaces owner requirement R5 ("no double tap on the Select plate") on the owner's own request.
    // The old versions are kept below as comments ("OLD (commented out ...)") and are no longer called.
    // =====================================================================================================================
    private val JOY_DBL_MS = 260L     // two presses closer than this = a double tap
    private val JOY_EDGE_CHARS = 28   // Up / Down: closer than this to the start / end of the text = already on the first / last line

    /** Word character: letter, digit, "_" (the one connector) and the marks that belong to a letter (Bangla vowel signs, ZWJ / ZWNJ). */
    private fun isWordCh(c: Char): Boolean {
        if (c == '_' || c.isLetterOrDigit()) return true
        val t = Character.getType(c)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt() ||
            t == Character.ENCLOSING_MARK.toInt() || c == '\u200C' || c == '\u200D'
    }

    /** The end that moves: the caret, or (selecting) the end of the selection that is not the anchor. */
    private fun joyFrom(sel: SelSnap, dir: Int): Int =
        if (selMode) movingEnd(sel, resolveAnchor(sel))   // OLD: anchorFor(sel, selAnchor) (see the anchor block)
        else if (sel.s == sel.e) sel.s else if (dir < 0) sel.s else sel.e   // a plain move first leaves a selection at its edge

    /** The ONE place that writes the result: Select on = anchor stays, moving end goes to [target]; Select off = caret at [target]. */
    private fun joyGo(ic: InputConnection, sel: SelSnap, target: Int) {
        val t = target.coerceIn(0, sel.base + sel.text.length)
        if (selMode) writeSel(ic, resolveAnchor(sel), t)   // OLD: anchorFor + a bare setSelection, nothing remembered
        else { ic.setSelection(t, t); selAnchor = t; selEnd = t }
    }

    /** Left / Right tap: one visible character. */
    private fun joyChar(dir: Int) {
        val ic = currentInputConnection ?: return
        try {
            val sel = readSel(ic)
            if (sel == null) { if (selMode) plateStep(dir) else moveBy(dir); return }   // editor does not report its selection: old way
            val from = joyFrom(sel, dir)
            if (!selMode && sel.s != sel.e) { ic.setSelection(from, from); return }     // plain move: collapse to the edge, like Gboard
            val n = graphemeAt(sel.text, from - sel.base, dir)
            if (n > 0) joyGo(ic, sel, from + dir * n)
        } catch (e: Exception) { Log.w("AnyBoard", "joyChar failed", e) }
    }

    /** Left / Right double tap: to the end (Right) / start (Left) of the word. At a space or symbol it first skips those. */
    private fun joyWord(dir: Int) {
        val ic = currentInputConnection ?: return
        try {
            val sel = readSel(ic) ?: return
            val t = sel.text
            var i = (joyFrom(sel, dir) - sel.base).coerceIn(0, t.length)
            if (dir > 0) { while (i < t.length && !isWordCh(t[i])) i++; while (i < t.length && isWordCh(t[i])) i++ }
            else { while (i > 0 && !isWordCh(t[i - 1])) i--; while (i > 0 && isWordCh(t[i - 1])) i-- }
            joyGo(ic, sel, sel.base + i)
        } catch (e: Exception) { Log.w("AnyBoard", "joyWord failed", e) }
    }

    /**
     * Up / Down double tap: to the previous / next LINE BREAK (a real new line typed with Enter, not a wrap).
     * Up: start of this paragraph; if already there, start of the previous one. Down: end of this paragraph; if already there,
     * end of the next one.
     */
    private fun joyPara(dir: Int) {
        val ic = currentInputConnection ?: return
        try {
            val sel = readSel(ic) ?: return
            val t = sel.text
            val i = (joyFrom(sel, dir) - sel.base).coerceIn(0, t.length)
            val j: Int
            if (dir < 0) {
                var ps = t.lastIndexOf('\n', i - 1) + 1
                if (ps == i && i > 0) ps = t.lastIndexOf('\n', i - 2) + 1
                j = ps
            } else {
                var pe = t.indexOf('\n', i); if (pe < 0) pe = t.length
                if (pe == i && i < t.length) { pe = t.indexOf('\n', i + 1); if (pe < 0) pe = t.length }
                j = pe
            }
            joyGo(ic, sel, sel.base + j)
        } catch (e: Exception) { Log.w("AnyBoard", "joyPara failed", e) }
    }

    /** Up / Down hold: the first / last character of the whole text. */
    private fun joyDoc(dir: Int) {
        val ic = currentInputConnection ?: return
        flushAvro()
        try {
            val sel = readSel(ic)
            val target = if (dir < 0) 0 else docEnd()
            if (sel == null) moveTo(target) else joyGo(ic, sel, target)
        } catch (e: Exception) { Log.w("AnyBoard", "joyDoc failed", e) }
    }

    /**
     * Up / Down tap: one VISUAL line. The editor's own DPAD_UP / DPAD_DOWN key does it (so word wrap is right; with Select on the
     * key carries Shift). Exception: in a single-line field, or when the caret is already on the first / last line, a key
     * could move the focus to another view (the cursor vanishes), so the caret goes to the start / end of the text instead.
     * "First / last line" is judged from the text: a line break is missing and fewer than JOY_EDGE_CHARS characters remain.
     */
    private fun joyLine(dir: Int) {
        val ic = currentInputConnection ?: return
        flushAvro()
        try {
            val before = ic.getTextBeforeCursor(60, 0)?.toString() ?: ""
            val after = ic.getTextAfterCursor(60, 0)?.toString() ?: ""
            val onEdge = if (dir < 0) !before.contains('\n') && before.length < JOY_EDGE_CHARS
                         else !after.contains('\n') && after.length < JOY_EDGE_CHARS
            if (!isMulti() || onEdge) { joyDoc(dir); return }
            moveByKey(if (dir < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, selMode)
        } catch (e: Exception) { Log.w("AnyBoard", "joyLine failed", e) }
    }

    /** Left / Right hold: start / end of the VISUAL line (word wrap), not of the paragraph. The editor's Home / End key does it. */
    private fun joyEdge(end: Boolean) {
        val ic = currentInputConnection ?: return
        flushAvro()
        try {
            if (isMulti()) { moveByKey(if (end) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME, selMode); return }
            val sel = readSel(ic)   // single-line field: the line is the whole text
            val target = if (end) lineEnd() else lineStart()
            if (sel == null) moveTo(target) else joyGo(ic, sel, target)
        } catch (e: Exception) { Log.w("AnyBoard", "joyEdge failed", e) }
    }

    /**
     * One arrow of the Select plate: tap = [step], a tap within JOY_DBL_MS of the previous one = [dbl], hold 550 ms = [jump].
     * CHANGE [14 Dec 2026, owner request]: tapping continuously is ONE [step] followed by several [dbl] (every further quick tap is
     * another double tap). OLD: the series alternated step, dbl, step, dbl, which made fast tapping move one character and
     * then a word in turn.
     * The first tap already did its [step] (no waiting, so single taps stay instant); [dbl] then works from where the caret is.
     */
    private fun arrowTile(icon: Int, step: () -> Unit, dbl: () -> Unit, jump: () -> Unit): FrameLayout {
        val f = iconOnly(icon)
        val r = Runnable { jump() }
        var lastDown = 0L
        f.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    flushAvro(); rh.removeCallbacks(r)
                    val now = SystemClock.uptimeMillis()
                    if (lastDown != 0L && now - lastDown <= JOY_DBL_MS) { lastDown = now; dbl() } else { lastDown = now; step() }   // lastDown = now (OLD: 0L): a quick series stays a series of double taps
                    rh.postDelayed(r, 550)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> rh.removeCallbacks(r)
            }
            true
        }
        f.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {   // same guard as in rep()
            override fun onViewAttachedToWindow(x: View) {}
            override fun onViewDetachedFromWindow(x: View) { rh.removeCallbacks(r) }
        })
        return f
    }

    // OLD (commented out, not deleted) - the arrowTile without double tap (owner requirement R5), replaced by the joystick block above:
    // /**
    //  * An arrow of the Select plate.
    //  *  - one tap: one [step]
    //  *  - hold: the long [jump] (start / end of the line or of the text)
    //  * OWNER REQUIREMENT [R5] (README, "Protected requirements"): there is NO double tap on the Select plate buttons, on purpose.
    //  * Do not add one back. With Select switched on, tap and hold extend the selection instead of moving the caret.
    //  */
    // // CHANGE [13 Dec 2026, fix 3d] WHAT: the hold time is 550 ms (was 450) and a pending hold is cancelled when a new press starts.
    // // WHY: a slightly slow tap counted as a hold and jumped to the line / text start or end, and a leftover hold from the
    // // previous press could fire during the next one. WHEN: every press on a Select plate arrow. The jump itself (R5) is unchanged.
    // private fun arrowTile(icon: Int, step: () -> Unit, jump: () -> Unit): FrameLayout {
    //     val f = iconOnly(icon)
    //     val r = Runnable { jump() }
    //     f.setOnTouchListener { _, e ->
    //         when (e.actionMasked) {
    //             MotionEvent.ACTION_DOWN -> { flushAvro(); rh.removeCallbacks(r); step(); rh.postDelayed(r, 550) }
    //             MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> rh.removeCallbacks(r)
    //         }
    //         true
    //     }
    //     f.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {   // same guard as in rep()
    //         override fun onViewAttachedToWindow(x: View) {}
    //         override fun onViewDetachedFromWindow(x: View) { rh.removeCallbacks(r) }
    //     })
    //     return f
    // }

    private fun panelW() = if (prefs.floating) floatW() else if (prefs.oneHand != 0) (dm.widthPixels * 0.82f).toInt() else dm.widthPixels

    // Menu items: up to 3 in one row, 4-8 in two rows, more in three. Evenly spread, centred, room left and right.
    private fun menuView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        col.setBackgroundColor(pal.bg)
        col.setPadding(dp(12), dp(2), dp(12), dp(2))
        val ids = OPTS.map { it.first }.filter { prefs.opt("mn", it) && !(it == "resize" && prefs.floating) }
        val n = ids.size
        val rows = if (n <= 3) 1 else if (n <= 8) 2 else 3
        val per = if (n == 0) 1 else (n + rows - 1) / rows
        // every tile is 4 wide : 3 high, as big as fits
        val bodyH = body?.layoutParams?.height ?: bodyHeight()
        val maxH = (bodyH - dp(6)) / rows - dp(6) - dp(15)    // the name sits under the tile
        val maxW = (panelW() - dp(24)) / per - dp(6)
        val big = minOf(dp(110), maxW, maxH * 4 / 3).coerceAtLeast(dp(56))
        val tileW = (big * MENU_SCALE).toInt()
        val tileH = tileW * 3 / 4
        val cellW = tileW + dp(20)   // the tiles sit close together; the name below may be a little wider than its tile
        var i = 0
        for (r in 0 until rows) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER
            val cnt = minOf(per, n - i)
            for (j in 0 until cnt) {
                val id = ids[i + j]
                val label = when (id) {
                    "onehand" -> "One-hand: " + listOf("off", "left", "right")[prefs.oneHand]
                    "theme" -> if (prefs.amoled) "AMOLED: on" else "AMOLED: off"
                    "float" -> if (prefs.floating) "Floating: on" else "Floating: off"
                    else -> SHORT[id] ?: id
                }
                val t = menuTile(ICON[id] ?: Icons.GRID, label, tileW, tileH, cellW)
                t.setOnClickListener { runOpt(id) }
                row.addView(t, mgn(ll(cellW, -2), 3))
            }
            i += cnt
            if (cnt > 0) col.addView(row, ll(-1, 0, 1f))
        }
        return col
    }

    private fun resizeView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        fun step(d: Int) {
            prefs.put("height", (prefs.height + d).coerceIn(70, 130))
            val bd = body ?: return
            val l = bd.layoutParams
            l.height = bodyHeight()
            bd.layoutParams = l
            applyBarHeights()
        }
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        val a = textTile("Shorter"); a.setOnClickListener { step(-5) }
        val b = textTile("Taller"); b.setOnClickListener { step(5) }
        val c = textTile("Done", pal.accent, onColor(pal.accent)); c.setOnClickListener { viewMode = 0; renderBody() }
        r.addView(a, mgn(ll(0, -1, 1f))); r.addView(b, mgn(ll(0, -1, 1f))); r.addView(c, mgn(ll(0, -1, 1f)))
        col.addView(r, ll(-1, 0, 1f))
        return col
    }

    // ---- cursor movement by exact position. Arrow-key events are NOT used: at the edge of a field they can move
    // the focus to another view, which made the cursor vanish and typing stop.
    private var curPos = 0
    private var curAnchor = 0
    private var curAt = 0L

    // number of chars of the one visible character next to the caret (0 at the edge of the text)
    private fun graphemeStep(ic: android.view.inputmethod.InputConnection, dir: Int): Int {
        val bi = java.text.BreakIterator.getCharacterInstance()
        if (dir < 0) {
            val t = ic.getTextBeforeCursor(12, 0)?.toString() ?: return 0
            if (t.isEmpty()) return 0
            bi.setText(t)
            val p = bi.preceding(t.length)
            return if (p == java.text.BreakIterator.DONE) 1 else t.length - p
        }
        val t = ic.getTextAfterCursor(12, 0)?.toString() ?: return 0
        if (t.isEmpty()) return 0
        bi.setText(t)
        val n = bi.following(0)
        return if (n == java.text.BreakIterator.DONE) 1 else n
    }

    // Plain cursor move (no selection): one grapheme per call, collapsing any selection to the edge in [dir].
    // Selection is no longer done here: Select plate arrows use extendBy / plateStep, the Space double-tap slide uses spaceDragStep.
    // OLD select-capable version (commented out, not deleted): it reset its anchor after 600 ms, collapsed the selection on every
    // step, and read stale selA / selB, which caused the blink and the wrong-way selection. Kept for reference until you confirm.
    // private fun moveBy(dir: Int, select: Boolean) {
    //     val ic = currentInputConnection ?: return
    //     try {
    //         val now = SystemClock.uptimeMillis()
    //         if (now - curAt > 600L) {   // a new swipe starts from the real caret
    //             if (select) { curAnchor = selA; curPos = selB }
    //             else {
    //                 val had = selA != selB
    //                 curPos = if (dir < 0) minOf(selA, selB) else maxOf(selA, selB)
    //                 curAnchor = curPos
    //                 if (had) { ic.setSelection(curPos, curPos); curAt = now; return }
    //             }
    //         }
    //         curAt = now
    //         if (select) ic.setSelection(curPos, curPos)   // collapse so the text window is read at the right place
    //         val step = graphemeStep(ic, dir)
    //         if (step == 0) { if (select) ic.setSelection(curAnchor, curPos); return }
    //         curPos = maxOf(0, curPos + dir * step)
    //         if (select) ic.setSelection(curAnchor, curPos) else { curAnchor = curPos; ic.setSelection(curPos, curPos) }
    //     } catch (e: Exception) { Log.w("AnyBoard", "moveBy failed", e) }
    // }
    // CHANGE [13 Dec 2026, fix 3a - Select plate Left / Right]
    //  WHAT: every step now starts from the editor's LIVE caret (readSel) instead of a remembered position.
    //  WHY:  for 600 ms the old code trusted its own curPos. After Up / Down, a hold-jump or typing inside that time the
    //        remembered position was stale, so the next Left jumped back to the old place ("acts abnormally from time to time").
    //  WHEN: on every tap of Left / Right while Select is off (with Select on, plateStep is used, unchanged).
    private fun moveBy(dir: Int) {
        val ic = currentInputConnection ?: return
        try {
            // Every step starts from the editor's LIVE caret. (OLD: for 600 ms it trusted its own remembered position, which went
            // stale after Up / Down / a hold-jump / typing, so the next Left jumped back to the old place.)
            val sel = readSel(ic)
            val a = sel?.s ?: minOf(selA, selB)
            val b = sel?.e ?: maxOf(selA, selB)
            if (a != b) { val p = if (dir < 0) a else b; ic.setSelection(p, p); curPos = p; curAnchor = p; return }
            val step = if (sel != null) graphemeAt(sel.text, a - sel.base, dir) else graphemeStep(ic, dir)
            if (step == 0) return
            curPos = maxOf(0, a + dir * step)
            curAnchor = curPos
            ic.setSelection(curPos, curPos)
        } catch (e: Exception) { Log.w("AnyBoard", "moveBy failed", e) }
    }

    // ---- Select plate and double-tap slide: one-call selection changes -------------------------------------------------
    // WHY (the flicker and the dead first press): the old code collapsed the selection and then re-selected it on every
    // press, and it took its anchor / caret from onUpdateSelection callbacks, which can arrive after the next press.
    // Now every press reads the editor's live selection once (getExtractedText is answered in order with the editor's own
    // state), moves the moving end by one character, and sends ONE setSelection(anchor, end). No collapse = no blink.

    /** The editor's selection, read from the editor itself. [base] is the document offset of [text]. s <= e. */
    // CHANGE [14 Dec 2026, anchor] SelSnap also carries the editor's RAW start / end (rs / re, not sorted). OLD: only the sorted s / e, which
    // threw away the one thing the editor knows for sure about a selection: which end is the base (where it started).
    private class SelSnap(val base: Int, val text: String, val s: Int, val e: Int, val rs: Int, val re: Int)

    private fun readSel(ic: InputConnection): SelSnap? {
        val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return null
        val t = et.text?.toString() ?: return null
        if (et.selectionStart < 0 || et.selectionEnd < 0) return null   // the editor does not say where the selection is
        val a = et.startOffset + et.selectionStart
        val b = et.startOffset + et.selectionEnd
        return SelSnap(et.startOffset, t, minOf(a, b), maxOf(a, b), a, b)
    }

    // =====================================================================================================================
    // NEW [14 Dec 2026, "Where did the selection start?"] - the anchor mechanism for EVERY way of selecting.
    //
    // THE PROBLEM: a selection has two ends, the ANCHOR (where it started, never moves) and the MOVING END. The keyboard cannot
    //   ask Android "which end is the anchor", so it has to remember it, and the remembering was weak:
    //   (1) it was set from late, cached numbers (selA / selB) when Select was switched on;
    //   (2) the Space slide and the Select plate each kept their own anchor, so a selection started by one and continued by the
    //       other (or by Up / Down / Home / End, where the EDITOR extends from ITS own base) had two different starting points;
    //   (3) the check "is the remembered anchor still one end of the selection?" can be true by accident, and it threw away the
    //       direction the editor itself reports;
    //   (4) a key press that moved the selection in the editor left the remembered state wrong without anything noticing.
    //   Result: after some random arrow press the selection "forgot" where it began and jumped to the wrong side.
    //
    // THE RULES (one function, resolveAnchor, applies them every time the selection is touched, always on a LIVE read):
    //   R-A  Collapsed (no selection): the caret is the anchor (a new selection starts here).
    //   R-B  The selection is exactly what WE last wrote (selAnchor .. selEnd): our remembered anchor is right. This also works
    //        in editors that report the two ends sorted.
    //   R-C  The editor reports its ends reversed (raw start > raw end): it is telling us the base itself, so the raw start IS
    //        the anchor (EditText keeps the direction of the last setSelection(base, extent)).
    //   R-D  Something else changed the selection (a key, a finger, the app) but our anchor is still one of its two ends: keep it.
    //   R-E  Otherwise: a selection we know nothing about: it starts at its raw start.
    //   And the editor's own key moves (Shift + Up / Down / Home / End) extend from the editor's base, so before sending such a
    //   key the editor's base is set to OUR anchor (moveByKey), and after it the exact end is marked unknown (selEnd = -1).
    // WHEN: every Select plate arrow, every step of the Space slide, every Up / Down / Home / End with Select on.
    // The old anchorFor() is kept below as a comment.
    // =====================================================================================================================
    // CHANGE [18 Dec 2026, owner request, R25] WHAT: the anchor rules are cut down to three, and the anchor is never "guessed" from an end that merely
    //  equals the old one. A: no selection = the caret is the anchor (the selection starts here, and stays here). B: the selection is exactly
    //  the one THIS keyboard wrote last (selAnchor .. selEnd, either order) = our remembered anchor is right, whatever the editor reports.
    //  C: any other selection (made by a finger, the app, Select all ...) = the editor's own start (rs): its real base when it keeps the
    //  direction, the left end when it reports the range in plain order.
    //  WHY: the old rules R-C / R-D / R-E trusted the editor's direction and an anchor that could still be one end "by accident". In an editor that
    //  normalises a backward range this flipped the anchor on the first Left / Up, and a selection started backwards then jumped or did nothing, while
    //  Right / Down (forward ranges, always in plain order) worked. The anchor now only changes when something ELSE changed the selection.
    //  WHEN: before every move of the moving end (Select plate arrows, Space slide, Up / Down / Home / End with Select on).
    //  (OLD: R-C `sel.rs > sel.re -> sel.rs`, R-D `selAnchor == sel.s || selAnchor == sel.e -> selAnchor`, R-E `else -> sel.rs`.)
    private fun resolveAnchor(sel: SelSnap): Int {
        if (sel.s == sel.e) { selAnchor = sel.s; selEnd = sel.s; return sel.s }                                  // rule A
        val a = if (selAnchor >= 0 && selEnd >= 0 && minOf(selAnchor, selEnd) == sel.s && maxOf(selAnchor, selEnd) == sel.e) selAnchor   // rule B
                else sel.rs                                                                                       // rule C
        if (a != selAnchor) selEnd = -1   // a selection we did not write: the moving end is not ours to remember yet
        selAnchor = a
        return a
    }

    /** The end that moves, given the anchor: the caret when nothing is selected, else the end that is not the anchor. */
    private fun movingEnd(sel: SelSnap, anchor: Int): Int = if (sel.s == sel.e) sel.s else if (anchor == sel.s) sel.e else sel.s

    /** The ONE way this keyboard writes a selection: anchor first, moving end second, and both remembered (see R-B). */
    // CHANGE [18 Dec 2026, owner request, R25] WHAT: a selection that grows to the LEFT (end < anchor) is written reversed, setSelection(anchor, end), the
    //  first time in a field; the keyboard then reads the selection back once. If the editor did not keep exactly that range (it ignored or
    //  changed the reversed range), the field is marked revBad and from then on EVERY write is in plain order, setSelection(min, max). The
    //  direction is not lost by that: the anchor and the moving end are remembered here (selAnchor / selEnd) and nothing depends on the editor.
    //  WHY: Right / Down always write a forward range, which every editor understands. Left / Up write a backward range, and several editors
    //  (web fields, custom editors) mishandle it: the selection did not start, jumped, or the next step measured from the wrong end. That is exactly
    //  the "starting a selection with Left / Up is buggy, shrinking it is fine" the owner reported.
    //  WHEN: every write of a selection by the Select plate, the Space slide and the Up / Down / Home / End keys. A plain caret move is not touched.
    //  (OLD: ic.setSelection(anchor, end) always, reversed or not.)
    private fun writeSel(ic: InputConnection, anchor: Int, end: Int) {
        if (anchor <= end || revBad) {
            ic.setSelection(minOf(anchor, end), maxOf(anchor, end))
        } else {
            ic.setSelection(anchor, end)
            if (!revChecked) {
                revChecked = true
                val back = readSel(ic)   // answered after the write, in order (an editor that answers late fails the test, which is the safe side)
                if (back == null || back.s != end || back.e != anchor) { revBad = true; ic.setSelection(end, anchor) }
            }
        }
        selAnchor = anchor
        selEnd = end
    }

    // OLD (commented out, not deleted) - anchorFor: only rules R-A and R-D, no memory of what was written, no editor direction.
    // /** The fixed end of the selection: the anchor we kept if it is still one of its ends, else the start. */
    // private fun anchorFor(sel: SelSnap, anchor0: Int): Int = when {
    //     sel.s == sel.e -> sel.s                    // collapsed: the caret is the anchor
    //     anchor0 == sel.s || anchor0 == sel.e -> anchor0
    //     else -> sel.s                              // the selection was changed by something else: start over from its start
    // }

    /** Number of chars of the one visible character before (dir < 0) or after (dir > 0) index [i] of [text]. 0 at the edge. */
    private fun graphemeAt(text: String, i: Int, dir: Int): Int {
        if (i < 0 || i > text.length) return 0
        val bi = java.text.BreakIterator.getCharacterInstance()
        bi.setText(text)
        if (dir < 0) {
            if (i == 0) return 0
            val p = bi.preceding(i)
            return if (p == java.text.BreakIterator.DONE) 1 else i - p
        }
        if (i == text.length) return 0
        val n = bi.following(i)
        return if (n == java.text.BreakIterator.DONE) 1 else n - i
    }

    /**
     * Moves the MOVING END of the selection one character in [dir], keeping the ANCHOR fixed (see the anchor block). Going back
     * past the anchor shrinks the selection and going further selects the other side.
     * CHANGE [14 Dec 2026, anchor] WHAT: the anchor comes from resolveAnchor (shared by every way of selecting) and the result goes
     * through writeSel; an editor that does not report its selection gets the editor's own Shift + Left / Right key.
     * OLD: the caller passed its own anchor in and out (extendBy(ic, dir, anchor0)); the Space slide and the Select plate kept
     * separate anchors, and with no extracted text nothing happened at all.
     */
    private fun extendBy(ic: InputConnection, dir: Int) {
        moveFocus(dir, 0)   // CHANGE [18 Dec 2026, R25] one shared function for characters and words (OLD: the same steps written out here)
    }

    /**
     * NEW [18 Dec 2026, owner request, R25] THE ONE WAY THE MOVING END OF A SELECTION MOVES (Select plate Left / Right, Space slide).
     * The ANCHOR (the string position where the selection started) never changes; only the moving end goes [dir] (-1 back, +1 forward) by one
     * character ([words] == 0) or by [words] whole words. Going back over the anchor shrinks the selection to nothing and then selects the
     * other side, so the first Left from a caret and the first Right behave the same, mirrored. The editor's selection is read live (readSel),
     * the anchor comes from resolveAnchor, and ONE writeSel sets the result. An editor that gives no text gets its own Shift (+ Ctrl for
     * words) + arrow key instead.
     */
    private fun moveFocus(dir: Int, words: Int) {
        val ic = currentInputConnection ?: return
        try {
            val sel = readSel(ic)
            if (sel == null) {
                val code = if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                repeat(maxOf(1, words)) { sendKey(code, KeyEvent.META_SHIFT_ON or (if (words > 0) KeyEvent.META_CTRL_ON else 0)) }
                return
            }
            val anchor = resolveAnchor(sel)
            var rel = movingEnd(sel, anchor) - sel.base
            if (words == 0) {
                val n = graphemeAt(sel.text, rel, dir)
                if (n == 0) return   // already at the start / end of the text
                rel += dir * n
            } else {
                repeat(words) { rel = wordEdge(sel.text, rel, dir) }
            }
            writeSel(ic, anchor, maxOf(0, sel.base + rel))
        } catch (e: Exception) { Log.w("AnyBoard", "moveFocus failed", e) }
    }

    /** Index in [t] after moving from [i] one word in [dir]: forward = end of the next word, back = start of the previous word (spaces and symbols are skipped first). */
    private fun wordEdge(t: String, i0: Int, dir: Int): Int {
        var i = i0.coerceIn(0, t.length)
        if (dir > 0) { while (i < t.length && !isWordCh(t[i])) i++; while (i < t.length && isWordCh(t[i])) i++ }
        else { while (i > 0 && !isWordCh(t[i - 1])) i--; while (i > 0 && isWordCh(t[i - 1])) i-- }
        return i
    }

    // OLD (commented out, not deleted) - extendBy with a caller-owned anchor:
    // /**
    //  * Moves the MOVING END of the selection one character in [dir], keeping [anchor0] fixed. Going back past the anchor
    //  * shrinks the selection and going further selects the other side (the selection is always anchor..moving end).
    //  * Returns the anchor used, so the caller can keep it for the next step.
    //  */
    // private fun extendBy(ic: InputConnection, dir: Int, anchor0: Int): Int {
    //     val sel = readSel(ic) ?: return anchor0
    //     val anchor = anchorFor(sel, anchor0)
    //     val pos = if (sel.s == sel.e) sel.s else if (anchor == sel.s) sel.e else sel.s
    //     val n = graphemeAt(sel.text, pos - sel.base, dir)
    //     if (n > 0) ic.setSelection(anchor, maxOf(0, pos + dir * n))   // ONE call: anchor first, new end second
    //     return anchor
    // }

    /** Select plate arrow Left / Right while Select is on. */
    private fun plateStep(dir: Int) {
        val ic = currentInputConnection ?: return
        extendBy(ic, dir)   // OLD: selAnchor = extendBy(ic, dir, selAnchor)
    }

    /**
     * The first step of a double-tap slide on Space. The first tap of the double tap typed a space; the slide takes it back
     * (the user meant to select, not to type a space), then the selection starts at the caret.
     * Only that one space is removed, and only if the character before the caret really is a space.
     */
    private fun undoFirstSpace(ic: InputConnection) {
        if (!spaceUndoable) return
        spaceUndoable = false
        if (ic.getTextBeforeCursor(1, 0)?.toString() == " ") ic.deleteSurroundingText(1, 0)
    }

    /** Space double-tap slide: one step of a drag. [dragAnchor] stays fixed until the Space press ends (onCursorEnd). */
    private fun spaceDragStep(dir: Int) {
        spaceDragWords(dir, 0)   // CHANGE [18 Dec 2026, R26] one character = the same as a word step with 0 words (OLD: the body below was here)
    }

    /** NEW [18 Dec 2026, owner request, R26] one slide tick of [words] words (0 = one character); the start of a slide is handled once, here. */
    private fun spaceDragWords(dir: Int, words: Int) {
        val ic = currentInputConnection ?: return
        // CHANGE [14 Dec 2026, anchor] WHAT: the slide uses the shared anchor state like everything else; a new slide forgets the old
        // state once (selAnchor = -1) so the anchor is taken from the caret (rule R-A) after the first space is taken back.
        // OLD: dragAnchor = readSel(ic)?.s and dragAnchor = extendBy(ic, dir, dragAnchor), a private anchor nobody else knew.
        if (dragAnchor < 0) {          // first step of this slide
            undoFirstSpace(ic)
            dragAnchor = 0             // only a flag now: "a slide is running"; cleared in onCursorEnd
            selAnchor = -1; selEnd = -1
        }
        moveFocus(dir, words)   // select AND unselect: going back toward the anchor shrinks it (OLD: extendBy(ic, dir))
    }

    /**
     * Touch overlap for Backspace (top) and Select all (bottom) in the Select plate (R11 layout is unchanged).
     * The empty slot between them (the gap) passes its touches on: the upper half goes to Backspace, the lower half to Select
     * all, so each button's touch area reaches halfway into the gap. Nothing is drawn in the gap; the buttons look the same.
     * Backspace is a repeat button (rep), so its touch is forwarded as a real touch event. Select all only needs a tap.
     */
    private fun overlapTouch(gap: View, top: View, bottom: View) {
        var toTop = false
        gap.setOnTouchListener { _, e ->
            val a = e.actionMasked
            if (a == MotionEvent.ACTION_DOWN) toTop = e.y < gap.height / 2f
            if (toTop) {
                val ev = MotionEvent.obtain(e)
                ev.offsetLocation((gap.left - top.left).toFloat(), (gap.top - top.top).toFloat())
                top.dispatchTouchEvent(ev)
                ev.recycle()
            } else if (a == MotionEvent.ACTION_UP) bottom.performClick()
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) toTop = false
            true
        }
    }

    // A key that moves the caret by the editor's own rules (Up, Down, Home, End). When selecting, the caret is put at the
    // moving end first, the key is sent, and the selection is stretched from the anchor to wherever the caret lands.
    // [extendFrom] is that anchor, valid for 500 ms only: onUpdateSelection uses it to turn the caret jump into a selection.
    // (Android has no "extend selection" call for an app that is not the editor, hence this two-step trick.)
    private var extendFrom = -1
    private var extendBase = -1

    private fun moveByKey(code: Int, select: Boolean) {
        val ic = currentInputConnection ?: return
        // Selecting: Shift + the key. The editor extends its own selection from its anchor, so there is no collapse (no blink)
        // and the editor's own line wrapping is used. Works for Up / Down / Home / End.
        if (select) {
            // CHANGE [18 Dec 2026, owner request, R25] WHAT: the editor's own Shift + key is still used when the editor can be told "base = our anchor,
            //  extent = the moving end" (always for a forward selection, for a backward one only if the editor keeps reversed ranges: revBad). After the
            //  key the new end is read back and remembered, so the next step knows the exact range (rule B). When the editor cannot take a reversed
            //  base, the caret is put at the moving end inside ONE batch, the plain key moves it with the editor's own line layout, and the result is
            //  written as anchor .. new end.
            //  WHY: Shift + key extends from the EDITOR's base. With a backward selection in an editor that drops the direction that base was the
            //  wrong end, so Up grew the selection from the wrong side. The batch keeps the highlight from blinking in the middle of the two steps.
            //  (OLD: base fixed with ic.setSelection(a, m) only when different, then sendKey(code, SHIFT), and selEnd = -1 afterwards.)
            val sel = readSel(ic)
            if (sel == null) { sendKey(code, KeyEvent.META_SHIFT_ON); return }   // the editor tells nothing about its selection: leave it all to the editor
            val a = resolveAnchor(sel)
            val m = movingEnd(sel, a)
            if (a <= m || !revBad) {
                if (sel.rs != a || sel.re != m) writeSel(ic, a, m)   // make the editor's base our anchor
                sendKey(code, KeyEvent.META_SHIFT_ON)
                val after = readSel(ic)
                selAnchor = a
                selEnd = when {
                    after == null -> -1
                    after.s == after.e -> after.s
                    after.s == a -> after.e
                    after.e == a -> after.s
                    else -> -1   // the editor moved its base: we cannot tell the moving end
                }
            } else {
                ic.beginBatchEdit()
                try {
                    ic.setSelection(m, m)   // the caret goes to the moving end
                    sendKey(code)           // the editor moves it by its own layout
                    val to = readSel(ic)?.s ?: m
                    writeSel(ic, a, to)
                } finally { ic.endBatchEdit() }
            }
            return
        }
        // OLD (commented out, not deleted): collapsed the caret to the moving end, sent the key, then stretched the selection
        // from the anchor in onUpdateSelection. It blinked, and it depended on a late callback, so the first press could be lost.
        // if (select) {
        //     val anchor = if (selAnchor >= 0) selAnchor else minOf(selA, selB)
        //     val ext = if (selA == anchor) selB else selA
        //     extendFrom = anchor
        //     extendBase = ext
        //     ic.setSelection(ext, ext)
        //     rh.postDelayed({ extendFrom = -1 }, 500)
        // } else
        // CHANGE [13 Dec 2026, fix 3b] WHAT: collapse from the editor's LIVE selection. WHY: selA / selB come from onUpdateSelection and
        // can be late or stale, which moved the caret to the wrong end. WHEN: on Up / Down / Home / End without Select.
        val ls = readSel(ic)
        val la = ls?.s ?: minOf(selA, selB)
        val lb = ls?.e ?: maxOf(selA, selB)
        if (la != lb) {
            val p = if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_MOVE_HOME) la else lb
            ic.setSelection(p, p)
        }
        sendKey(code)
    }

    private fun isMulti(): Boolean {
        val it = currentInputEditorInfo?.inputType ?: return false
        return (it and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
    }

    // OLD (commented out, not deleted) - moveLine / lineJump, replaced by joyLine / joyEdge in the joystick block (13 Dec 2026):
    // // Up / Down follow the editor's own visual lines (so word wrap is right) by sending its Up / Down keys.
    // // In a single-line field, or within the first / last line of the text, it jumps to the start / end instead,
    // // so the focus never leaves the field.
    // private fun moveLine(dir: Int, select: Boolean) {
    //     val ic = currentInputConnection ?: return
    //     try {
    //         // CHANGE [13 Dec 2026, fix 3b] WHAT: collapse from the editor's LIVE selection. WHY: the cached selA / selB can be stale, so Up
    //         // / Down started from the wrong place. WHEN: on every Up / Down press of the Select plate.
    //         val ls = readSel(ic)
    //         val la = ls?.s ?: minOf(selA, selB)
    //         val lb = ls?.e ?: maxOf(selA, selB)
    //         if (!select && la != lb) {
    //             val p = if (dir < 0) la else lb
    //             ic.setSelection(p, p)
    //         }
    //         val before = ic.getTextBeforeCursor(60, 0)?.toString() ?: ""
    //         val after = ic.getTextAfterCursor(60, 0)?.toString() ?: ""
    //         val nearEdge = if (dir < 0) !before.contains('\n') && before.length < 28 else !after.contains('\n') && after.length < 28
    //         if (!isMulti() || nearEdge) {
    //             val target = if (dir < 0) 0 else docEnd()
    //             // the anchor comes from the editor's live selection (see anchorFor); the old read of selA / selB could be stale
    //             val anchor = readSel(ic)?.let { anchorFor(it, selAnchor) } ?: minOf(selA, selB)
    //             selAnchor = anchor
    //             ic.setSelection(if (select) anchor else target, target)
    //             return
    //         }
    //         moveByKey(if (dir < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, select)
    //     } catch (e: Exception) { Log.w("AnyBoard", "moveLine failed", e) }
    // }

    // // hold Left / Right: start / end of the visual line (Home / End keys); plain text positions in single-line fields
    // private fun lineJump(end: Boolean) {
    //     flushAvro()
    //     if (isMulti()) moveByKey(if (end) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME, selMode)
    //     else moveTo(if (end) lineEnd() else lineStart())
    // }

    private fun sendKey(code: Int, meta: Int = 0) {
        val ic = currentInputConnection ?: return
        val t = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
    }

    private fun moveTo(pos: Int) {
        val ic = currentInputConnection ?: return
        flushAvro()
        val p = maxOf(0, pos)
        try {
            // CHANGE [14 Dec 2026, anchor] WHAT: the fallback jump uses the shared anchor (resolveAnchor / writeSel) too.
            // OLD: ic.setSelection(if (selAnchor >= 0) selAnchor else minOf(selA, selB), p), which guessed from cached numbers.
            val sel = readSel(ic)
            if (selMode && sel != null) writeSel(ic, resolveAnchor(sel), p)
            else if (selMode) ic.setSelection(if (selAnchor >= 0) selAnchor else minOf(selA, selB), p)
            else { ic.setSelection(p, p); selAnchor = p; selEnd = p }
        } catch (e: Exception) { Log.w("AnyBoard", "moveTo failed", e) }
    }

    // lineStart / lineEnd read at most 5,000 characters around the caret, so in a single line longer than that Home / End stop
    // at 5,000 characters. Fine for normal text; a known limit, not a bug.
    // CHANGE [13 Dec 2026, fix 3c] lineStart / lineEnd: WHAT: the caret is read live. WHY: the cached selA / selB could be stale, so a
    // hold-jump to the line start / end landed on the wrong line. WHEN: on hold of Left / Right and in the single-line Home / End.
    private fun lineStart(): Int {
        val before = currentInputConnection?.getTextBeforeCursor(5000, 0)?.toString() ?: ""
        val i = before.lastIndexOf('\n')
        return (currentInputConnection?.let { readSel(it)?.s } ?: minOf(selA, selB)) - (before.length - (i + 1))
    }

    private fun lineEnd(): Int {
        val after = currentInputConnection?.getTextAfterCursor(5000, 0)?.toString() ?: ""
        val i = after.indexOf('\n')
        return (currentInputConnection?.let { readSel(it)?.e } ?: maxOf(selA, selB)) + (if (i < 0) after.length else i)
    }

    private fun docEnd(): Int {
        val ic = currentInputConnection ?: return 0
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (et != null && et.text != null) return et.startOffset + et.text.length
        return maxOf(selA, selB) + (ic.getTextAfterCursor(200000, 0)?.length ?: 0)
    }

    // Joystick: four equal arrow buttons around the Select button, then one column of equal buttons.
    // Tap: one step. Double tap: Left / Right = word, Up / Down = line break. Hold: Left / Right = visual line start / end, Up / Down = text start / end.
    // (OLD: "Tap: one step (no double tap)" - changed on the owner's request, 13 Dec 2026.)
    private fun editView(): View {
        val main = LinearLayout(this)
        main.orientation = LinearLayout.HORIZONTAL
        main.setBackgroundColor(pal.bg)
        main.setPadding(dp(14), dp(3), dp(14), dp(3))

        fun round(v: View, c: Int = pal.key): View { v.background = rr(c, 28f); return v }
        // Left / Right: while Select is on, plateStep (one setSelection, no blink, works from an empty selection too).
        // Without Select, moveBy as before. (OLD: moveBy(-1, selMode) / moveBy(1, selMode), whose select path collapsed
        // the selection and read stale callbacks; it is no longer called with select = true.)
        // NEW [13 Dec 2026, joystick rewrite]: tap / double tap / hold per arrow, see the joystick block (joyChar, joyWord, joyLine,
        // joyPara, joyDoc, joyEdge). Left / Right: char | word | visual line start / end. Up / Down: visual line | line break | text start / end.
        val left = round(arrowTile(Icons.LEFT, { joyChar(-1) }, { joyWord(-1) }) { joyEdge(false) })
        val right = round(arrowTile(Icons.RIGHT, { joyChar(1) }, { joyWord(1) }) { joyEdge(true) })
        val up = round(arrowTile(Icons.UP, { joyLine(-1) }, { joyPara(-1) }) { joyDoc(-1) })
        val down = round(arrowTile(Icons.DOWN, { joyLine(1) }, { joyPara(1) }) { joyDoc(1) })
        // OLD (commented out, not deleted):
        // val left = round(arrowTile(Icons.LEFT, { if (selMode) plateStep(-1) else moveBy(-1) }) { lineJump(false) })
        // val right = round(arrowTile(Icons.RIGHT, { if (selMode) plateStep(1) else moveBy(1) }) { lineJump(true) })
        // val up = round(arrowTile(Icons.UP, { moveLine(-1, selMode) }) { moveTo(0) })
        // val down = round(arrowTile(Icons.DOWN, { moveLine(1, selMode) }) { moveTo(docEnd()) })
        val sel = textTile("Select", if (selMode) pal.accent else pal.key, if (selMode) onColor(pal.accent) else pal.text)
        sel.background = rr(if (selMode) pal.accent else pal.key, 28f)
        sel.setOnClickListener {
            selMode = !selMode
            // CHANGE [14 Dec 2026, anchor] the anchor is no longer guessed from the cached selA / selB here; it is worked out from the LIVE
            // selection at the first step (resolveAnchor), and a selection made before (e.g. by the Space slide) keeps its direction.
            // OLD: selAnchor = if (selMode) minOf(selA, selB) else -1
            renderBody()
        }
        val pad = LinearLayout(this)
        pad.orientation = LinearLayout.VERTICAL
        fun row(a: View?, b: View?, c: View?) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (v in listOf(a, b, c)) r.addView(v ?: View(this), mgn(ll(0, -1, 1f), 2))
            pad.addView(r, ll(-1, 0, 1f))
        }
        row(null, up, null); row(left, sel, right); row(null, down, null)

        val cut = textTile("Cut", pal.special, pal.specialFg); cut.setOnClickListener { doCopy(true) }
        val cp = textTile("Copy", pal.special, pal.specialFg); cp.setOnClickListener { doCopy(false) }
        val ps = textTile("Paste", pal.special, pal.specialFg); ps.setOnClickListener { doPaste() }
        val sa = textTile("Select all", pal.special, pal.specialFg); sa.setOnClickListener { selectAll() }
        sa.textSize = 12f          // "Select all" is the longest label: one line, a little smaller, so it never wraps or runs off its key
        sa.setSingleLine()
        val bk = iconOnly(Icons.DEL, pal.special, pal.specialFg); rep(bk) { onDelete() }

        // OWNER REQUIREMENT [R11] (README, "Protected requirements"): the right-hand side of the Select plate is TWO columns of
        // buttons beside the joystick, always, never one column and never a wrapped second one:
        //   joystick | column A: Backspace (top), empty, Select all (bottom) | column B: Cut, Copy, Paste
        // Column A sits right next to column B (not at the far left). Both columns have three rows, so every button is a third of
        // the plate high and Backspace / Select all line up with Cut / Paste. Their backgrounds are 4/5 of the cell; the touch
        // area stays full.
        // Button shape: 0.9 of the cell wide (was 0.8) and 0.7 high (was 0.8). All five buttons use this same shape.
        fun shrink(v: View, c: Int): View { v.background = FracBg(c, 12f * dm.density, 0.05f, 0.15f); return v }
        fun column(top: View?, mid: View?, bottom: View?): LinearLayout {
            val colV = LinearLayout(this)
            colV.orientation = LinearLayout.VERTICAL
            for (v in listOf(top, mid, bottom)) colV.addView(if (v != null) shrink(v, pal.special) else View(this), mgn(ll(-1, 0, 1f), 2))
            return colV
        }
        val colA = column(bk, null, sa)
        overlapTouch(colA.getChildAt(1), bk, sa)   // the empty gap between them also reaches the nearer button (touch only)
        val colB = column(cut, cp, ps)

        // the joystick is 4/5 of its old height and 9/10 of its width, centred in its place: it gave up a little width so that
        // the two button columns are not squeezed too narrow
        val padBox = LinearLayout(this)
        padBox.orientation = LinearLayout.HORIZONTAL
        padBox.addView(View(this), ll(0, -1, 0.05f)); padBox.addView(pad, ll(0, -1, 0.9f)); padBox.addView(View(this), ll(0, -1, 0.05f))
        val joy = LinearLayout(this)
        joy.orientation = LinearLayout.VERTICAL
        joy.addView(View(this), ll(-1, 0, 0.1f)); joy.addView(padBox, ll(-1, 0, 0.8f)); joy.addView(View(this), ll(-1, 0, 0.1f))
        main.addView(joy, ll(0, -1, 3f))
        val lpA = ll(0, -1, 1.15f)
        lpA.leftMargin = dp(6)
        main.addView(colA, lpA)
        // colB gets the same 6 dp margin on its right as colA has on its left, so both columns are exactly the same width.
        val lpB = ll(0, -1, 1.15f)
        lpB.rightMargin = dp(6)
        main.addView(colB, lpB)
        return main
    }

    // ---- emoji: one plain plate (no names); its cross is Backspace
    // CHANGE [16 Dec 2026, Android 6 - latest] WHAT: only the emojis this phone can really draw are offered. WHY: the list holds emojis from
    //  Unicode 10 / 11 / 12 (for example the yawning face and the pinching hand); an Android 6 - 10 phone has no picture for them and shows an
    //  empty box instead. Paint.hasGlyph (API 23 = our minSdk) asks the system font. WHEN: the first time the emoji plate opens; the answer
    //  is kept. If the phone answers "none" the whole list is shown (OLD: Emoji.all, always).
    private val emojiShown: List<String> by lazy {
        val p = Paint()
        val ok = Emoji.all.filter { try { p.hasGlyph(it) } catch (t: Throwable) { true } }
        if (ok.isEmpty()) Emoji.all else ok
    }

    private fun emojiView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.addView(View(this), ll(0, -1, 1f))
        val x = IconView(this, Icons.CLOSE, pal.text, 0, 0.3f)   // the cross is Backspace (hold repeats); the bar's keyboard button closes the plate
        rep(x) { onDelete() }
        top.addView(x, ll(dp(48), dp(36)))
        col.addView(top, ll(-1, dp(36)))
        val sv = ScrollView(this)
        val grid = LinearLayout(this)
        grid.orientation = LinearLayout.VERTICAL
        sv.addView(grid)
        val list = emojiShown
        var i = 0
        while (i < list.size) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (j in 0 until 8) {
                if (i + j < list.size) {
                    val e = list[i + j]
                    val tv = TextView(this)
                    tv.text = e
                    tv.textSize = 24f
                    tv.gravity = Gravity.CENTER
                    tv.setOnClickListener { typeRaw(e) }
                    r.addView(tv, ll(0, dp(44), 1f))
                } else r.addView(View(this), ll(0, dp(44), 1f))
            }
            grid.addView(r, ll(-1, -2))
            i += 8
        }
        col.addView(sv, ll(-1, 0, 1f))
        return col
    }

    /**
     * Long-press ACTIONS of a key (see Key.hold). They work only in "power" mode, i.e. after Shift was TAPPED on purpose
     * (a capital that Shift/auto-caps gives by itself does not count), except Enter's.
     *
     * Peculiar on purpose, not a bug:
     *  - x = CUT and a = SELECT ALL. Their little hint words on the keys are "cut" and "all".
     *  - y = redo (Ctrl+Shift+Z), z = undo (Ctrl+Z): sent as real key events so the app's own undo stack is used.
     *  - long-press Enter opens the emoji plate (no Shift needed).
     * After an action Shift returns to normal (tapState = 0).
     */
    override fun onHold(action: Int) {
        swipeBest = null
        flushAvro()
        if (currentInputConnection == null) return
        when (action) {
            1 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            2 -> doCopy(false)
            3 -> doPaste()
            5 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            7 -> selectAll()
            8 -> doCopy(true)
            6 -> { viewMode = 7; renderBody() }   // long-press Enter
        }
        tapState = 0
        syncShift()
        refreshSugg()
    }

    // ================================================================ clipboard
    private fun sixHours() = 6L * 3600L * 1000L

    // CHANGE [14 Dec 2026, screenshots: 60 minutes, at most 5]
    //  WHAT: screenshots (the unpinned pictures in the image tray) are remembered for 60 minutes only (was 6 hours, owner
    //        requirements R7 / R13 changed on the owner's request) and at most 5 are shown (was 10 from the phone's gallery).
    //        Copied TEXT keeps its 6 hours. Pinned pictures stay until unpinned.
    //  WHY:  the owner wants the screenshot tray short and fresh.
    //  WHEN: when the keyboard loads / saves clips and every time the clipboard plate is drawn.
    // CHANGE [16 Dec 2026, owner request: recent pictures from ANY folder] (README R13 + R18)
    //  WHAT: the tray shows the newest pictures of every folder (screenshots, camera photos, downloads ...), at most 10 (was: only
    //        screenshots, at most 5). How long they stay is now a Settings choice (15 min / 1 hour / 6 hours / 24 hours), default
    //        1 hour = the old rule. Folders the owner does not allow (Settings > Pictures in the clipboard) are never shown.
    //  WHY:  the owner wants freshly downloaded and captured pictures in the clipboard plate too, whatever folder they are in.
    //  WHEN: every time the clipboard plate is drawn. The small chip above the keys is NOT changed: it still offers only a fresh
    //        screenshot (last 15 minutes). (OLD: shotLife() = 60 minutes fixed, SHOT_MAX = 5, screenshots only.)
    // CHANGE [17 Dec 2026, owner request] the picture time is fixed at 6 hours = the text time (no Settings choice any more). The tray is
    //  never padded with older pictures: only pictures CREATED in these 6 hours show (Media.recent), at most SHOT_MAX = 10, plus the pinned ones.
    //  (OLD: Media.lifeMinutes(prefs) from a Settings choice of 15 min / 1 hour / 6 hours / 24 hours.)
    private fun shotLife() = sixHours()
    private val SHOT_MAX = 10
    /** How long an UNPINNED item is kept: 6 hours, for text and for pictures. */
    private fun lifeOf(c: Clip) = sixHours()   // [17 Dec 2026] text and pictures alike (OLD: pictures used shotLife(), set in Settings)
    private val shotTimes = HashMap<String, Long>()   // picture uri -> time it was added (seconds since 1970), see recentShots
    private val shotFolders = java.util.concurrent.ConcurrentHashMap<String, String>()   // picture uri -> its folder ("DCIM/Camera"), for the folder rule of Settings
    private val shotTurn = java.util.concurrent.ConcurrentHashMap<String, Int>()          // picture uri -> degrees a camera photo must be turned

    private fun loadClips() {
        clips.clear()
        val now = System.currentTimeMillis()
        Store.read(this).forEach { if (it.pin || now - it.ts <= lifeOf(it)) clips.add(it) }   // OLD: sixHours() for every kind
    }

    private fun pruneClips() {
        val now = System.currentTimeMillis()
        clips.removeAll { !it.pin && now - it.ts > lifeOf(it) }   // OLD: sixHours() for every kind
    }

    private var saveFailToasted = false

    private fun saveClips() {
        if (!Store.write(this, clips) && !saveFailToasted) {
            saveFailToasted = true   // once per start: the old saved list is still there, nothing is lost yet
            toast("Couldn't save the clipboard (storage full?)")
        }
        scheduleBackup()
    }

    private fun clipSig(t: String) = "${t.length}:${t.hashCode()}"

    /**
     * Take what is on the system clipboard now (also catches copies the listener missed while the service was not running).
     * Not kept: anything a password manager marked as sensitive (Android 13+), and a text with the same length + hash as the
     * last one taken (pref "lastclip"). So after you delete an entry here, the same text still on the phone's clipboard is
     * not added back until you copy something different.
     */
    private fun syncClipboard() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val d = cm.primaryClipDescription ?: return
            if (!d.hasMimeType("text/*")) return
            // a password manager marks what it copies as sensitive: that is never kept
            if (Build.VERSION.SDK_INT >= 33 && d.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
            if (t.isNotBlank() && prefs.s("lastclip", "") != clipSig(t)) addClip(t)
        } catch (e: Exception) { Log.w("AnyBoard", "syncClipboard failed", e) }
    }

    // No practical length limit: the whole text is always kept and pasted in full. The card preview shows 1,500 characters and
    // the scrollable popup view 20,000; that is only what is DISPLAYED.
    private fun addClip(t: String) {
        if (t.isBlank() || t.length > 50_000_000) return
        prefs.put("lastclip", clipSig(t))
        val nt = Store.normText(t)
        val same = clips.filter { it.kind == 0 && Store.normText(it.data) == nt }
        val pin = same.any { it.pin }   // the same text copied again keeps its pin; it is never listed twice
        clips.removeAll(same.toSet())
        clips.add(0, Clip(System.currentTimeMillis(), pin, 0, t))
        val now = System.currentTimeMillis()
        clips.removeAll { !it.pin && now - it.ts > lifeOf(it) }   // OLD: sixHours() for every kind
        while (clips.count { !it.pin } > 40) {
            val last = clips.lastOrNull { !it.pin } ?: break
            clips.remove(last)
        }
        saveClips()
    }

    /**
     * ===================================================================================================================================
     * STRICT RULE [R7] (README, "Protected requirements") - OWNER REQUIREMENT, DO NOT CHANGE WITHOUT ASKING THE OWNER:
     *
     *   UNPINNING A PINNED ITEM = THE ITEM IS TREATED AS IF IT HAD BEEN COPIED AT THAT MOMENT.
     *
     * It applies to a pinned TEXT and to a pinned PICTURE, and to every way of unpinning (the long-press menu of a text card, the
     * long-press menu of a picture, and the Unpin button of the selection bar): all of them must call this function, nothing may
     * set `pin = false` by itself.
     *   - it gets a NEW time stamp (now), so it is the newest item and sits first in the list;
     *   - it then lives the normal 6 hours ([sixHours]), exactly like a fresh copy (texts and pictures alike), and is forgotten after that;
     *   - it does NOT keep its old time stamp (that would drop it at once, the pin may be days old) and it does NOT stay forever;
     *   - a picture stays linked by its file path (the file itself is never touched) and shows in the picture tray for those 6 hours;
     *   - the same text is never listed twice (an older copy of it is replaced).
     * Pinned items stay until they are unpinned or deleted; that is the only difference to a copy.
     * Returns the new clip. An item that is not pinned is left alone.
     * ===================================================================================================================================
     */
    private fun unpinClip(c: Clip): Clip? {
        if (!c.pin) return c
        val nt = Store.normText(c.data)
        clips.removeAll { it === c || (it.kind == c.kind && (if (c.kind == 0) Store.normText(it.data) == nt else it.data == c.data)) }
        val fresh = Clip(System.currentTimeMillis(), false, c.kind, c.data)
        clips.add(0, fresh)
        while (clips.count { !it.pin } > 40) {
            val last = clips.lastOrNull { !it.pin && it !== fresh } ?: break
            clips.remove(last)
        }
        return fresh
    }

    /**
     * NEW [18 Dec 2026, owner request, R27] pinning puts the item at the FRONT of the pinned items; the order of the pinned items is the order of the
     * pinned clips in [clips] (kept by the clips file and the pins file), and the owner can change it by dragging (arrangeView).
     */
    private fun pinClip(c: Clip) {
        if (c.pin) return
        clips.remove(c)
        val i = clips.indexOfFirst { it.pin }
        c.pin = true
        clips.add(if (i < 0) 0 else i, c)
    }

    private fun deleteClip(c: Clip) {
        clips.remove(c)   // an image pin only removes the link, the picture file itself is never touched
        saveClips()
    }

    // the pins file (pinned texts + paths of pinned pictures) is rewritten a moment after every pin / unpin
    private var backupDue = false

    private fun scheduleBackup() {
        backupDue = true
        rh.removeCallbacks(backupRun)
        rh.postDelayed(backupRun, 800)
    }

    // a pin / unpin that is still waiting for its 800 ms is written now (the keyboard is closing)
    private fun flushBackup() {
        if (backupDue) { rh.removeCallbacks(backupRun); autoBackup() }
    }

    private fun autoBackup() {
        backupDue = false
        Thread {
            try {
                val was = prefs.b("restored", false)
                Backup.sync(this)
                // the sync just took pins back from the old file: show them in the running keyboard too
                if (!was && prefs.b("restored", false)) rh.post { loadClips(); if (viewMode == 1) renderBody() }
            } catch (e: Throwable) { Log.w("AnyBoard", "autoBackup failed", e) }
        }.start()
    }

    // ---- copy / cut / paste go straight to the system clipboard. (The old context-menu copy silently did nothing in many apps.)
    private fun writeSystemClip(t: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("AnyBoard", t))
        } catch (e: Exception) { Log.w("AnyBoard", "writeSystemClip failed", e) }
        addClip(t)
    }

    private fun doCopy(cut: Boolean) {
        flushAvro()
        val ic = currentInputConnection ?: return
        val t = try { ic.getSelectedText(0)?.toString() } catch (e: Exception) { null }
        if (t.isNullOrEmpty()) { toast("Select some text first"); return }
        writeSystemClip(t)
        if (cut) ic.commitText("", 1)
        toast(if (cut) "Cut" else "Copied")
    }

    private fun doPaste() {
        flushAvro()
        val ic = currentInputConnection ?: return
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (!t.isNullOrEmpty()) { typeRaw(t); return }
        } catch (e: Exception) { Log.w("AnyBoard", "doPaste failed", e) }
        ic.performContextMenuAction(android.R.id.paste)
    }

    private fun selectAll() {
        flushAvro()
        val ic = currentInputConnection ?: return
        val e = docEnd()
        if (e > 0) ic.setSelection(0, e) else ic.performContextMenuAction(android.R.id.selectAll)
    }

    // ---- voice typing is handed to Google's voice typing
    private fun startVoice() {
        flushAvro()
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val g = imm.enabledInputMethodList.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
            if (g != null && Build.VERSION.SDK_INT >= 28) { switchInputMethod(g.id); return }
        } catch (e: Throwable) { Log.w("AnyBoard", "startVoice failed", e) }
        startActivity(Intent(this, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun commitVoice(t: String) {
        if (t.isNotEmpty()) typeRaw(t)
    }

    // CHANGE [16 Dec 2026, Android 6 - latest] WHAT: the photo permission question is answered by Media.kt (Android 6-12 READ_EXTERNAL_STORAGE,
    //        13 READ_MEDIA_IMAGES, 14+ also "selected photos only"). WHY: before, Android 14's "selected photos only" counted as "not
    //        allowed", so the tray said "allow" although the user had answered. (OLD: checkSelfPermission(READ_MEDIA_IMAGES or READ_EXTERNAL_STORAGE).)
    private fun hasMediaPerm() = Media.hasAny(this)

    /**
     * The newest pictures of the last [minutes] minutes as content:// addresses, newest first. [screenshotsOnly] = the little chip
     * above the keys; false = the tray of the clipboard plate: ANY folder except the ones the owner left out (OWNER REQUIREMENT
     * [R18], see Media.recent). Remembers each picture's time, folder and turn for the age check, the folder rule and the thumbnail.
     */
    private fun recentShots(minutes: Int, limit: Int, screenshotsOnly: Boolean = true): List<String> {
        val out = ArrayList<String>()
        for (p in Media.recent(this, minutes, limit, screenshotsOnly, if (screenshotsOnly) Media.chipFilter(prefs) else Media.filter(prefs))) {
            out.add(p.uri)
            synchronized(shotTimes) { shotTimes[p.uri] = p.added }
            shotFolders[p.uri] = p.folder
            shotTurn[p.uri] = p.rotation
        }
        return out
    }

    // CHANGE [18 Dec 2026, owner request: "fix the deprecation warnings"] MediaColumns.DATA is deprecated since API 29. It is still filled by the gallery on every
    //  Android version for files the app may read, and the pinned-picture feature links pictures BY FILE PATH (R7), so the column is the right tool; the warning is silenced.
    @Suppress("DEPRECATION")
    private fun pathOf(uriStr: String): String? {
        try {
            contentResolver.query(Uri.parse(uriStr), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val p = c.getString(0)
                    if (!p.isNullOrEmpty()) return p
                }
            }
        } catch (e: Exception) { Log.w("AnyBoard", "pathOf failed", e) }
        return null
    }

    private fun openSrc(src: String, isFile: Boolean): java.io.InputStream? =
        if (isFile) java.io.FileInputStream(java.io.File(src)) else contentResolver.openInputStream(Uri.parse(src))

    /** Show a thumbnail in [iv]: from the cache at once, else decoded on a background thread. The view's tag must stay [src]. */
    private fun loadThumb(src: String, isFile: Boolean, iv: ImageView) {
        iv.tag = src
        val cached = thumbCache[src]
        if (cached != null) { iv.setImageBitmap(cached); return }
        thumbPool.execute {
            try {
                if (iv.tag != src) return@execute   // the view was reused or left: nothing to do
                val o = BitmapFactory.Options()
                o.inJustDecodeBounds = true
                openSrc(src, isFile)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (o.outWidth / (s * 2) >= 240 && o.outHeight / (s * 2) >= 240) s *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = s
                val raw = openSrc(src, isFile)?.use { BitmapFactory.decodeStream(it, null, o2) }
                // CHANGE [16 Dec 2026, camera photos] WHAT: the thumbnail is turned upright. WHY: BitmapFactory ignores the turn stored in
                // a camera photo, so portrait photos showed sideways in the tray (screenshots have no turn, so this never showed before).
                // WHEN: every thumbnail. A gallery picture uses the turn the gallery reports (shotTurn); a pinned picture reads its own file.
                val bm = if (raw != null) turned(raw, if (isFile) exifDegrees(src) else (shotTurn[src] ?: 0)) else null
                if (bm != null) rh.post {
                    thumbCache[src] = bm
                    if (iv.tag == src) iv.setImageBitmap(bm)
                }
            } catch (t: Throwable) {
                Log.w("AnyBoard", "thumbnail failed for $src", t)
            }
        }
    }

    private fun turned(bm: Bitmap, deg: Int): Bitmap {
        if (deg % 360 == 0) return bm
        return try {
            val m = Matrix()
            m.postRotate(deg.toFloat())
            Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, m, true)
        } catch (t: Throwable) { bm }
    }

    // CHANGE [18 Dec 2026, owner request: "fix the deprecation warnings"] android.media.ExifInterface is deprecated since API 29 in favour of the AndroidX
    //  library, which the "no extra libraries" owner rule forbids; the platform class still works on every Android, so the warning is silenced.
    @Suppress("DEPRECATION")
    private fun exifDegrees(path: String): Int = try {
        when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (t: Throwable) { 0 }

    /** Decode only the image-tray cells that are on screen (plus one cell each side), so a long tray costs nothing extra. */
    private fun loadVisibleThumbs(hs: HorizontalScrollView, row: LinearLayout) {
        val from = hs.scrollX - dp(88)
        val to = hs.scrollX + hs.width + dp(88)
        for (i in 0 until row.childCount) {
            val cell = row.getChildAt(i)
            if (cell.right < from || cell.left > to) continue
            val iv = (cell as? FrameLayout)?.getChildAt(0) as? ImageView ?: continue
            val info = cell.tag as? Pair<*, *> ?: continue
            if (iv.drawable == null) loadThumb(info.first as String, info.second as Boolean, iv)
        }
    }

    // CHANGE [13 Dec 2026, fix 1 - picture paste]
    //  WHAT: when the target app refuses the picture (commitContent returns false) nothing is put on the clipboard any more;
    //        only a short message is shown.
    //  WHY:  the old fallback copied the picture's content:// address to the clipboard. Pasting in such an app then gave that
    //        address as plain text, which looked like random clipboard text.
    //  WHEN: only when the app does not accept pictures from a keyboard. Apps that accept them work as before.
    // isFile = a pinned image (linked by file path); otherwise a screenshot uri from the gallery
    private fun insertImage(src: String, isFile: Boolean) {
        val ic = currentInputConnection
        val uri = if (isFile) Uri.parse(
            "content://com.anyapps.anyboard.pins/" +
                Base64.encodeToString(src.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        ) else Uri.parse(src)
        var ok = false
        try {
            if (ic != null && Build.VERSION.SDK_INT >= 25) {
                val mime = contentResolver.getType(uri) ?: "image/png"
                val info = InputContentInfo(uri, ClipDescription("image", arrayOf(mime)), null)
                ok = ic.commitContent(info, android.view.inputmethod.InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
            }
        } catch (e: Exception) { Log.w("AnyBoard", "insertImage failed", e) }
        if (!ok) {
            // The app does not accept pictures from a keyboard. Nothing is put on the clipboard on purpose: a picture address
            // there came out as odd text when pasted into such an app. (OLD fallback: setPrimaryClip(ClipData.newUri(...)).)
            Toast.makeText(this, "This app can't take pictures from the keyboard", Toast.LENGTH_SHORT).show()
        }
    }

    // pin a screenshot = remember the path of the picture file (nothing is copied)
    private fun pinShot(u: String) {
        val path = pathOf(u)
        if (path == null) { toast("Couldn't find that picture file"); return }
        clips.add(0, Clip(System.currentTimeMillis(), true, 1, path))
        saveClips()
        renderBody()
    }

    // ---- clipboard list. Marking an item repaints only that item (no rebuild), and every rebuild keeps the scroll place.
    private val clipViews = HashMap<Clip, View>()
    private var clipScrollY = 0
    private var clipCount: TextView? = null

    private fun paintClip(c: Clip) {
        val v = clipViews[c] ?: return
        val on = c in clipSel
        if (c.kind == 1) { v.background = rr(if (on) pal.hi else if (c.pin) pal.accent else pal.key, 10f); return }
        v.background = rr(if (on) pal.hi else pal.key)
        (v.tag as? TextView)?.setTextColor(if (on) onColor(pal.hi) else pal.text)
    }

    // Small popup BESIDE the pressed item: Paste / Pin / Delete / Select. It holds no text of its own.
    private fun itemMenu(anchor: View, pinned: Boolean, onPaste: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit, onSelect: (() -> Unit)?, onArrange: (() -> Unit)? = null): PopupWindow? {
        closeMenu()
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val roomRight = dm.widthPixels - (loc[0] + anchor.width)
        val roomLeft = loc[0]
        val right = roomRight >= roomLeft
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = popupBg(14f)   // [R21] visible border (OLD: rr(pal.pop, 14f))
        col.setPadding(dp(4), dp(4), dp(4), dp(4))
        fun item(t: String, a: () -> Unit) {
            val tv = TextView(this)
            tv.text = t
            tv.textSize = 14f
            tv.setTextColor(pal.text)
            tv.setPadding(dp(12), dp(6), dp(12), dp(6))
            tv.setOnClickListener { closeMenu(); a() }
            col.addView(tv, ll(-1, -2))
        }
        item("Paste") { onPaste() }
        item(if (pinned) "Unpin" else "Pin") { onPin() }
        item("Delete") { onDelete() }
        if (onSelect != null) item("Select") { onSelect() }
        if (onArrange != null) item("Arrange") { onArrange() }   // NEW [18 Dec 2026, R27] pinned items only
        col.measure(View.MeasureSpec.makeMeasureSpec(dp(220), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.AT_MOST))
        val w = maxOf(col.measuredWidth, dp(96))
        val h = col.measuredHeight
        val x = if (right) loc[0] + anchor.width + dp(4) else (loc[0] - w - dp(4)).coerceAtLeast(0)
        val y = (loc[1] + anchor.height / 2 - h / 2).coerceAtLeast(0)
        val p = PopupWindow(col, w, h)
        p.isOutsideTouchable = false   // closed by our own touch check (see clipView), so the open card can still be scrolled
        p.setBackgroundDrawable(ColorDrawable(0))
        p.setOnDismissListener { deactivateCard(); if (menu === p) menu = null }
        try { p.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y) } catch (e: Exception) { return null }
        menu = p
        return p
    }

    private fun closeMenu() {
        try { menu?.dismiss() } catch (e: Exception) { Log.w("AnyBoard", "closeMenu failed", e) }
        menu = null
        deactivateCard()
    }

    // While the popup is open the card's own text can be scrolled; closing the popup turns that off again.
    private var activeTv: TextView? = null
    private var activeCard: View? = null
    private var activePreview: CharSequence = ""

    private fun activateCard(card: View, tv: TextView, c: Clip) {
        deactivateCard()
        activeTv = tv
        activeCard = card
        activePreview = tv.text
        tv.text = c.data.take(20000)
        tv.movementMethod = ScrollingMovementMethod.getInstance()
        tv.isVerticalScrollBarEnabled = true
        tv.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && (v.canScrollVertically(1) || v.canScrollVertically(-1))) {
                v.parent.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
    }

    private fun deactivateCard() {
        val tv = activeTv ?: return
        activeTv = null
        activeCard = null
        tv.setOnTouchListener(null)
        tv.movementMethod = null
        tv.isVerticalScrollBarEnabled = false
        tv.scrollTo(0, 0)
        tv.text = activePreview
    }

    // a touch anywhere except the popup and the open card closes the popup
    private fun gateTouch(x: Float, y: Float) {
        if (menu?.isShowing != true) return
        val a = activeCard
        if (a != null) {
            val loc = IntArray(2)
            a.getLocationOnScreen(loc)
            if (x >= loc[0] && x <= loc[0] + a.width && y >= loc[1] && y <= loc[1] + a.height) return
        }
        closeMenu()
    }

    private fun toggleSel(c: Clip) {
        if (!clipSel.remove(c)) clipSel.add(c)
        paintClip(c)
        clipCount?.text = if (panelW() < dp(340)) "${clipSel.size}" else "${clipSel.size} selected"
    }

    private fun startSel(c: Clip) {
        clipSelMode = true
        clipSel.clear()
        clipSel.add(c)
        renderBody()
    }

    // c != null -> pinned image (src = file path); c == null -> live screenshot (src = uri)
    /**
     * A cell of the picture tray. [c] is a clip we keep (a PINNED picture, or an UNPINNED one that is still inside its 6 hours),
     * null = a live screenshot from the gallery. Pictures of a clip are linked by file path (isFile), screenshots by uri.
     */
    private fun thumbCell(c: Clip?, src: String): View {
        val pinned = c?.pin == true
        val f = FrameLayout(this)
        f.background = rr(if (pinned) pal.accent else pal.key, 10f)
        // CHANGE [18 Dec 2026, owner request] WHAT: the cell clips its picture to the same rounded shape as its background (and the picture keeps the 2 dp
        //  frame). WHY: the picture was drawn with square corners over the rounded background, so it stuck out of its box. (OLD: no clipping.)
        f.clipToOutline = true
        f.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat()) }
        }
        val iv = ImageView(this)
        iv.cropToPadding = true
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setPadding(dp(2), dp(2), dp(2), dp(2))
        f.tag = Pair(src, c != null)   // (source, isFile): decoded later, only if the cell is on screen (loadVisibleThumbs)
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        if (c != null) {
            // OWNER REQUIREMENT [R6] + [R12]: a PINNED picture always shows the pin badge (small round chip, top-right corner).
            if (pinned) {
                val pin = IconView(this, Icons.PIN_ON, pal.accent, pal.pop, 0.38f)
                val pl = FrameLayout.LayoutParams(dp(20), dp(20))
                pl.gravity = Gravity.TOP or Gravity.END
                f.addView(pin, pl)
            }
            clipViews[c] = f
            paintClip(c)
        }
        val paste = { insertImage(src, c != null) }   // stays on the clipboard plate: paste as often as you like
        f.setOnClickListener { if (clipSelMode && c != null) toggleSel(c) else if (!clipSelMode) paste() }
        f.setOnLongClickListener {
            if (!clipSelMode) itemMenu(f, pinned, onPaste = { paste() }, onPin = {
                if (c != null) { if (c.pin) unpinClip(c) /* STRICT [R7]: as if copied now */ else pinClip(c); saveClips(); renderBody() } else pinShot(src)
            }, onDelete = {
                if (c != null) deleteClip(c) else hiddenShots.add(src)
                renderBody()
            }, onSelect = if (c != null) ({ startSel(c) }) else null,
                onArrange = if (pinned) ({ arrangeMode = true; renderBody() }) else null)
            true
        }
        return f
    }

    // CHANGE [17 Dec 2026, owner: "that remove folder option is weird, remove it from there"] WHAT: the long-press menu of a picture in the
    //  clipboard tray has only Paste / Pin / Delete (/ Select) again; the entry "Hide folder ..." / "Remove folder ... from the list" is gone.
    //  The folders are chosen in Settings > Pictures in the clipboard only. (OLD: hideFolderAction(), an extra menu entry.)

    // Cards are at most two thirds of the plate high. A long press opens the popup and makes this card's text scrollable.
    private fun card(c: Clip): View {
        val f = FrameLayout(this)
        val tv = TextView(this)
        tv.text = c.data.take(1500)
        tv.maxHeight = (body?.layoutParams?.height ?: bodyHeight()) * 2 / 3
        tv.textSize = 13f
        tv.setTextColor(pal.text)
        tv.setPadding(dp(6), dp(4), if (c.pin) dp(18) else dp(6), dp(4))   // room for the small pin badge
        // OWNER REQUIREMENT [R12] (README): every card fills its WHOLE column (half the plate), whether the text is one word or a
        // long paragraph. Do not go back to "as wide as its text". The height still follows the text.
        f.addView(tv, FrameLayout.LayoutParams(-1, -2))
        // OWNER REQUIREMENT [R6]: a pinned text always shows the pin badge in its top-right corner. It is an overlay on purpose:
        // when it sat beside the text, a long text pushed it out of the card and it vanished.
        if (c.pin) {
            val pl = FrameLayout.LayoutParams(dp(14), dp(14))   // [R12] the badge is small: about 2/3 of the first version
            pl.gravity = Gravity.TOP or Gravity.END
            pl.setMargins(0, dp(2), dp(2), 0)
            f.addView(IconView(this, Icons.PIN_ON, pal.accent, 0, 0.42f), pl)
        }
        f.tag = tv
        clipViews[c] = f
        paintClip(c)
        val paste = { typeRaw(c.data) }   // stays on the clipboard plate
        f.setOnClickListener { if (clipSelMode) toggleSel(c) else if (activeCard !== f) paste() }
        f.setOnLongClickListener {
            if (!clipSelMode) {
                val p = itemMenu(f, c.pin, onPaste = { paste() },
                    onPin = { if (c.pin) unpinClip(c) /* STRICT [R7]: as if copied now */ else pinClip(c); saveClips(); renderBody() },
                    onDelete = { deleteClip(c); renderBody() }, onSelect = { startSel(c) },
                    onArrange = if (c.pin) ({ arrangeMode = true; renderBody() }) else null)
                if (p != null) activateCard(f, tv, c)
            }
            true
        }
        return f
    }

    /** Rough height of a text card, to decide which column is shorter. (Measuring real views here would be slower.) */
    private fun estCardH(c: Clip, colW: Int): Int {
        val perLine = maxOf(8, (colW - dp(20)) / dp(7))   // about 7 dp per character at 13 sp
        var lines = 0
        for (ln in c.data.take(1500).split('\n')) lines += maxOf(1, (ln.length + perLine - 1) / perLine)
        val cap = (body?.layoutParams?.height ?: bodyHeight()) * 2 / 3   // same limit as card()
        return minOf(lines * dp(17) + dp(10), cap)
    }

    /**
     * NEW [18 Dec 2026, owner request, R28] the controls for marking clipboard items, and for arranging pinned items, live in the TOOLBAR (right of the menu
     * button): the count, then All / Pin / Unpin / Delete / Done; while arranging, a hint and Done. (OLD: clipBar, a 34 dp row inside the plate.) No Clear
     * button: wiping everything in one tap is too risky.
     */
    private fun clipToolbar(b: LinearLayout) {
        val narrow = panelW() < dp(340)
        fun act(t: String, bg: Int, fg: Int, a: () -> Unit) {
            val v = textTile(t, bg, fg)
            v.textSize = 11f
            v.setSingleLine()
            v.setOnClickListener { a() }
            val lp = ll(if (narrow) dp(40) else dp(46), dp(28))
            lp.setMargins(dp(2), 0, dp(2), 0)
            b.addView(v, lp)
        }
        val n = TextView(this)
        n.textSize = 13f
        n.setTextColor(pal.text)
        n.setSingleLine()
        n.ellipsize = TextUtils.TruncateAt.END
        n.gravity = Gravity.CENTER_VERTICAL
        n.setPadding(dp(8), 0, dp(2), 0)
        if (arrangeMode) {
            n.text = "Drag a pinned item to move it"
            b.addView(n, ll(0, -2, 1f))
            act("Done", pal.accent, onColor(pal.accent)) { arrangeMode = false; renderBody() }
            return
        }
        n.text = if (narrow) "${clipSel.size}" else "${clipSel.size} selected"
        clipCount = n
        b.addView(n, ll(0, -2, 1f))
        act("All", pal.special, pal.specialFg) { clipSel.addAll(clips); renderBody() }
        act("Pin", pal.special, pal.specialFg) {
            clips.filter { it in clipSel && !it.pin }.reversed().forEach { pinClip(it) }   // keeps their order, in front of the older pins
            saveClips(); clipSelMode = false; clipSel.clear(); renderBody()
        }
        act("Unpin", pal.special, pal.specialFg) {
            clipSel.toList().filter { it.pin }.forEach { unpinClip(it) }
            saveClips(); clipSelMode = false; clipSel.clear(); renderBody()
        }
        act("Delete", pal.special, pal.specialFg) {
            clipSel.toList().forEach { deleteClip(it) }
            clipSelMode = false; clipSel.clear(); renderBody()
        }
        act("Done", pal.accent, onColor(pal.accent)) { clipSelMode = false; clipSel.clear(); renderBody() }
    }

    /**
     * NEW [18 Dec 2026, owner request, R27] ARRANGE: the pinned items as one list; touch a row and drag it up or down, let go where it should be. The
     * order is stored in [clips] (the pinned clips swap places among the slots the pinned clips already occupy), so it is kept and backed up with them.
     */
    private fun arrangeView(): View {
        val sv = ScrollView(this)
        sv.setBackgroundColor(pal.bg)
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(6), dp(4), dp(6), dp(4))
        sv.addView(list, FrameLayout.LayoutParams(-1, -2))
        for (c in clips.filter { it.pin }) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = rr(pal.key, 10f)
            row.tag = c
            if (c.kind == 1) {
                val iv = ImageView(this)
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                row.addView(iv, mgn(ll(dp(36), dp(36)), 3))
                loadThumb(c.data, true, iv)
            }
            val t = TextView(this)
            t.text = if (c.kind == 1) "  Picture" else c.data.replace('\n', ' ')
            t.textSize = 14f
            t.setTextColor(pal.text)
            t.setSingleLine()
            t.ellipsize = TextUtils.TruncateAt.END
            t.setPadding(dp(4), 0, dp(8), 0)
            row.addView(t, ll(0, -2, 1f))
            // CHANGE [19 Dec 2026, owner request] WHAT: the drag handle is the "\u2261" bar at the END of the row (wider, 52 dp); only touching it drags. The rest of
            //  the row scrolls the list as usual. WHY: the whole row was the handle, so scrolling the list with a finger on a row moved the item instead.
            //  (OLD: the whole row had the touch listener, the bar was at the start and only decoration.)
            val grip = TextView(this)
            grip.text = "\u2261"
            grip.textSize = 24f
            grip.setTextColor(pal.text)
            grip.gravity = Gravity.CENTER
            row.addView(grip, ll(dp(52), -1))
            attachDrag(grip, row, list, sv)
            list.addView(row, mgn(ll(-1, dp(44)), 2))
        }
        return sv
    }

    private fun attachDrag(handle: View, row: View, list: LinearLayout, sv: ScrollView) {
        var downY = 0f
        var downScroll = 0
        handle.setOnTouchListener { _, e ->
            val v = row   // the handle is touched, the whole row moves
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY; downScroll = sv.scrollY
                    v.elevation = dp(8).toFloat(); v.alpha = 0.92f
                    sv.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    v.translationY = (e.rawY - downY) + (sv.scrollY - downScroll)
                    val loc = IntArray(2)
                    sv.getLocationOnScreen(loc)
                    if (e.rawY < loc[1] + dp(28)) sv.scrollBy(0, -dp(10))
                    else if (e.rawY > loc[1] + sv.height - dp(28)) sv.scrollBy(0, dp(10))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val centre = v.top + v.translationY + v.height / 2f
                    v.translationY = 0f; v.elevation = 0f; v.alpha = 1f
                    if (e.actionMasked == MotionEvent.ACTION_UP) dropRow(list, v, centre)
                }
            }
            true
        }
    }

    /** Puts [v] where its centre ([centre], in the list's coordinates) was let go, and stores the new order of the pinned clips. */
    private fun dropRow(list: LinearLayout, v: View, centre: Float) {
        var idx = list.childCount - 1
        for (i in 0 until list.childCount) {
            val ch = list.getChildAt(i)
            if (ch !== v && centre < ch.top + ch.height / 2f) { idx = if (i > list.indexOfChild(v)) i - 1 else i; break }
        }
        list.removeView(v)
        list.addView(v, idx.coerceIn(0, list.childCount), mgn(ll(-1, dp(44)), 2))
        val order = (0 until list.childCount).mapNotNull { list.getChildAt(it).tag as? Clip }
        val slots = clips.indices.filter { clips[it].pin }
        if (order.size == slots.size) {
            order.forEachIndexed { k, c -> clips[slots[k]] = c }
            saveClips()
        }
    }

    private fun clipView(): View {
        pruneClips()
        syncClipboard()
        clipSel.retainAll(clips.toSet())
        clipViews.clear()
        val sv = ScrollView(this)
        sv.setBackgroundColor(pal.bg)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        sv.addView(col)
        // CHANGE [18 Dec 2026, owner request, R27] WHAT: the plate has two parts. TOP = the normal (not pinned) items: the picture tray, then the copied texts,
        //  newest first. BELOW a thin line = the PINNED items: pinned pictures, then pinned texts, in the order the owner arranged (Arrange in the item menu).
        //  WHY: pinned things were mixed in with the ones just copied. (OLD: one tray with the pinned pictures first, one list of texts with pinned and
        //  not pinned together. The marking buttons were a row inside the plate; they are in the toolbar now [R28].)
        val texts = clips.filter { it.kind == 0 && !it.pin }.sortedByDescending { it.ts }
        val pinTexts = clips.filter { it.kind == 0 && it.pin }
        val pinImgs = clips.filter { it.kind == 1 && it.pin }
        var pinMark: View? = null                      // the line above the pinned part: where Form mode scrolls to
        var follow = clipToPinned                      // keep the pinned part in view until the owner scrolls (the picture tray may fill in later)
        clipToPinned = false

        // ---- image tray: pinned pictures first, then unpinned ones that are still inside their 6 hours, then up to 10 of the latest
        // screenshots. OWNER REQUIREMENT [R13] (README): screenshots show only for the SAME 6 hours as copied text; nothing older
        // is listed here (pinned pictures stay until unpinned). The tray appears at once with what we keep; the screenshots are
        // looked up on a background thread and added when ready (never blocks typing).
        // CHANGE [14 Dec 2026] unpinned pictures older than 60 minutes are not listed even if the keyboard has been running since
        // (OLD: no age check at draw time, only when the clips were loaded).
        val nowMs = System.currentTimeMillis()
        // CHANGE [18 Dec 2026, R27] the tray holds only NOT pinned pictures; pinned pictures are in the pinned part below. (OLD: pinned first, here.)
        val pinnedImgs = clips.filter { it.kind == 1 && !it.pin && nowMs - it.ts <= shotLife() }.sortedByDescending { it.ts }
        val unpinnedImgs = pinnedImgs.size
        val pinnedPaths = (pinnedImgs + pinImgs).map { it.data }.toSet()   // a live screenshot that is already kept (pinned or not) is not shown twice
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        hs.addView(row)
        pinnedImgs.forEach { row.addView(thumbCell(it, it.data), mgn(ll(dp(84), dp(84)), 2)) }
        fun fillLive(list: List<String>) {
            if (clipSelMode) return
            list.forEach { u -> if (u !in hiddenShots) row.addView(thumbCell(null, u), mgn(ll(dp(84), dp(84)), 2)) }
        }
        // CHANGE [14 Dec 2026, screenshots: 60 minutes, at most 5, no stale ones]
        //  WHAT: the live list is cut by age (60 min) at the moment it is drawn, and to at most SHOT_MAX - (unpinned pictures already shown).
        //  WHY:  the list was remembered in memory and drawn as it was, so screenshots that had passed their time still showed until
        //        the background lookup came back (and a lookup that found nothing never removed them).
        val folderRule = Media.filter(prefs)   // [R18] a change of the folder rule in Settings counts at once, also without a new lookup
        fun freshLive(l: List<String>): List<String> {
            val nowS = System.currentTimeMillis() / 1000
            return l.filter { it !in hiddenShots && !pinnedPaths.contains(shotPaths[it] ?: "") &&
                    folderRule.allows(shotFolders[it] ?: "") &&
                    (synchronized(shotTimes) { shotTimes[it] } ?: 0L) >= nowS - shotLife() / 1000 }.take((SHOT_MAX - unpinnedImgs).coerceAtLeast(0))
        }
        if (liveShots.isNotEmpty()) fillLive(freshLive(liveShots))   // OLD: fillLive(liveShots.filter { not hidden, not pinned })
        hs.visibility = if (row.childCount == 0) View.GONE else View.VISIBLE
        col.addView(hs, ll(-1, -2))
        hs.setOnScrollChangeListener { _, _, _, _, _ -> loadVisibleThumbs(hs, row) }
        hs.post { loadVisibleThumbs(hs, row) }
        if (hasMediaPerm() && !clipSelMode && !liveBusy && SystemClock.uptimeMillis() - liveShotsAt > 10000L) {   // CHANGE [17 Dec 2026, owner]: the picture list is looked up again at most every 10 seconds (OLD: 15 s; 2 s was tried and was too often)
            liveBusy = true
            Thread {
                val found = try { recentShots((shotLife() / 60000L).toInt(), SHOT_MAX, false) } catch (t: Throwable) { emptyList() }   // [R13] [R18] every folder, at most 10, the time of Settings (OLD: screenshots only, 60 min, 5)
                // the file path of each picture, to hide a screenshot that is already pinned
                val paths = HashMap<String, String>()
                found.forEach { u -> pathOf(u)?.let { paths[u] = it } }
                rh.post {
                    liveBusy = false
                    liveShotsAt = SystemClock.uptimeMillis()
                    shotPaths.putAll(paths)
                    val changed = found != liveShots
                    liveShots = found
                    // draw them into this tray only if this very plate is still open and has not got them yet
                    if (changed && viewMode == 1 && !arrangeMode && hs.isAttachedToWindow) {
                        val now = clips.filter { it.kind == 1 }.map { it.data }.toSet()
                        // CHANGE [14 Dec 2026]: first take away the live pictures drawn earlier, otherwise old ones stayed and the new
                        // ones were added after them (OLD: only fillLive, so expired screenshots were never removed).
                        if (row.childCount > pinnedImgs.size) row.removeViews(pinnedImgs.size, row.childCount - pinnedImgs.size)
                        fillLive(freshLive(found.filter { !now.contains(paths[it] ?: "") }))
                        hs.visibility = if (row.childCount == 0) View.GONE else View.VISIBLE
                        hs.post { loadVisibleThumbs(hs, row) }
                        // the tray grew or shrank above the pinned part: keep the pinned part where Form mode put it
                        if (follow) col.post { pinMark?.let { sv.scrollTo(0, it.top) } }
                    }
                }
            }.start()
        }
        // [R18] Android 14+ "selected photos only" lets the keyboard see just the photos that were picked, so "any folder" needs all photos
        if (!hasMediaPerm() || Media.isPartial(this)) {
            val a = textTile(if (hasMediaPerm()) "Android shares only the photos you picked. Tap to allow all photos" else "Tap to allow recent pictures here", pal.key)
            a.setPadding(dp(8), dp(6), dp(8), dp(6))
            a.setOnClickListener {
                startActivity(Intent(this, PermActivity::class.java).putExtra("kind", "media").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            col.addView(a, mgn(ll(-1, dp(38)), 2))
        }
        if (texts.isEmpty()) {
            val e = TextView(this)
            e.text = "Copied text from the last 6 hours shows here. Hold an item to read it all, or to Paste, Pin, Delete or Select."
            e.textSize = 13f
            e.setTextColor(pal.text)
            e.setPadding(dp(10), dp(8), dp(10), dp(8))
            col.addView(e)
        }
        // Two columns. Every card goes under whichever column is shorter right now, so a small card never leaves a gap
        // next to a tall one (the next cards slide up). Newest first: it fills left, right, left, right...
        // Each card fills its whole column [R12]; the height follows the text (see estCardH).
        val colA = LinearLayout(this)
        val colB = LinearLayout(this)
        colA.orientation = LinearLayout.VERTICAL
        colB.orientation = LinearLayout.VERTICAL
        var hA = 0
        var hB = 0
        val colW = (panelW() - dp(16)) / 2
        for (t in texts) {
            val h = estCardH(t, colW)
            if (hA <= hB) { colA.addView(card(t), mgn(ll(-1, -2), 3)); hA += h + dp(6) }
            else { colB.addView(card(t), mgn(ll(-1, -2), 3)); hB += h + dp(6) }
        }
        val cols = LinearLayout(this)
        cols.orientation = LinearLayout.HORIZONTAL
        cols.setPadding(dp(3), 0, dp(3), dp(3))
        cols.addView(colA, ll(0, -2, 1f))
        cols.addView(colB, ll(0, -2, 1f))
        col.addView(cols, ll(-1, -2))

        // ---- the pinned part [R27]: a thin line, the pinned pictures in a strip, the pinned texts two to a row in their arranged order
        if (pinImgs.isNotEmpty() || pinTexts.isNotEmpty()) {
            val m = View(this)
            m.setBackgroundColor((pal.text and 0x00FFFFFF) or 0x44000000)
            val ml = ll(-1, maxOf(1, dp(1)))
            ml.setMargins(dp(10), dp(6), dp(10), dp(6))
            col.addView(m, ml)
            pinMark = m
            if (pinImgs.isNotEmpty()) {
                val hp = HorizontalScrollView(this)
                hp.isHorizontalScrollBarEnabled = false
                val rp = LinearLayout(this)
                rp.orientation = LinearLayout.HORIZONTAL
                hp.addView(rp)
                pinImgs.forEach { rp.addView(thumbCell(it, it.data), mgn(ll(dp(84), dp(84)), 2)) }
                hp.setOnScrollChangeListener { _, _, _, _, _ -> loadVisibleThumbs(hp, rp) }
                hp.post { loadVisibleThumbs(hp, rp) }
                col.addView(hp, ll(-1, -2))
            }
            // CHANGE [19 Dec 2026, owner request] WHAT: the pinned texts use the same space-wise two-column placement as the normal copied texts (each card under the
            //  shorter column, cards fill their column [R12]). WHY: row by row left a gap under every short card. (OLD: two cards per row, row by row.)
            val pA = LinearLayout(this)
            val pB = LinearLayout(this)
            pA.orientation = LinearLayout.VERTICAL
            pB.orientation = LinearLayout.VERTICAL
            var pHA = 0
            var pHB = 0
            for (t in pinTexts) {
                val h = estCardH(t, colW)
                if (pHA <= pHB) { pA.addView(card(t), mgn(ll(-1, -2), 3)); pHA += h + dp(6) }
                else { pB.addView(card(t), mgn(ll(-1, -2), 3)); pHB += h + dp(6) }
            }
            val pCols = LinearLayout(this)
            pCols.orientation = LinearLayout.HORIZONTAL
            pCols.setPadding(dp(3), 0, dp(3), dp(3))
            pCols.addView(pA, ll(0, -2, 1f))
            pCols.addView(pB, ll(0, -2, 1f))
            col.addView(pCols, ll(-1, -2))
        }
        sv.setOnScrollChangeListener { _, _, y, _, _ -> clipScrollY = y }
        sv.setOnTouchListener { _, _ -> follow = false; false }   // the owner scrolls: stop following
        sv.post {
            val pm = pinMark
            if (follow && pm != null) sv.scrollTo(0, pm.top) else sv.scrollTo(0, clipScrollY)
        }
        val gate = GateLayout(this)
        gate.onDown = { x, y -> gateTouch(x, y) }
        gate.addView(sv, FrameLayout.LayoutParams(-1, -1))
        return gate
    }

    private fun typeRaw(t: String) {
        flushAvro()
        currentInputConnection?.commitText(t, 1)
        afterType(true)
    }

    // ================================================================ typing
    private fun isWordChar(c: Char): Boolean {
        if (Character.isLetterOrDigit(c)) return true
        val ty = Character.getType(c)
        return ty == Character.NON_SPACING_MARK.toInt() || ty == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun wordBefore(): String {
        val b = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString() ?: return ""
        var i = b.length
        while (i > 0 && isWordChar(b[i - 1])) i--
        return b.substring(i)
    }

    /** The letters of the same word that stand RIGHT of the cursor ("" at the end of a word, or while text is selected). */
    private fun wordAfter(): String {
        if (selA != selB) return ""   // a selection is not a word being typed
        val a = currentInputConnection?.getTextAfterCursor(40, 0)?.toString() ?: return ""
        var i = 0
        while (i < a.length && isWordChar(a[i])) i++
        return a.substring(0, i)
    }

    /**
     * The space (or nothing) that goes after a picked word, decided from what stood after the word BEFORE the edit began.
     * OWNER REQUIREMENT [R17] (README): tapping a suggestion must give "word " everywhere, also in browsers.
     *
     * HISTORY: [13 Dec 2026] the rule "a space only when NOTHING follows the cursor" failed in web fields and chat boxes, which report a hidden
     *  character after the cursor even at the end; it became "a space unless the next character is whitespace or a closing mark".
     * CHANGE [17 Dec 2026, owner: "Gboard adds the space in browsers, AnyBoard does not; apps that worked now show bugs"]
     *  WHAT: (1) [next] is the character right after the replaced word, read from ONE snapshot taken before anything is changed (null = the
     *        editor reports nothing there = end of the text). (2) Only a plain space or a closing / ending sign stops the space; a LINE
     *        BREAK, a non-breaking space or an invisible character does not (OLD: any whitespace stopped it). (3) The word and its space
     *        are committed as ONE text (see pick), not word first, space after.
     *  WHY:  OLD: the keyboard changed the text first and then asked "what is after the cursor?". A browser (and other editors that report
     *        their state a moment late) answered with the state from BEFORE the edit, or with a line break / placeholder after the last
     *        line, so the rule decided "no space"; in other apps the late answer produced doubled or missing spaces. Asking once before
     *        the edit, and committing "word " in one piece, cannot depend on a late answer. This is also what Gboard does (it commits the
     *        chosen word together with its space).
     *  WHEN: every tap on a suggestion (bar, "more" list) in English, Bijoy and Avro.
     */
    private fun tailAfterPick(next: Char?): String =
        if (next == null || !(next == ' ' || ".,;:!?)]}\"'\u201D\u2019\u2026\u00BB\u203A\u0964\u0965".indexOf(next) >= 0)) " " else ""

    private fun flushAvro() {
        if (buf.isEmpty()) return
        val w = Avro.convert(buf.toString())
        buf.setLength(0)
        currentInputConnection?.commitText(w, 1)
    }

    private fun afterType(auto: Boolean) {
        fixPending = false
        if (tapState != 0 || autoUp) { tapState = 0; autoUp = false }
        if (auto) autoCaps() else syncShift()
        refreshSugg()
    }

    override fun onKey(k: Key, text: String) {
        if (k.type != T_SPACE) spaceUndoable = false
        swipeBest = null
        if (k.type == T_SPACE) {
            typeSpace()
        } else typeText(text)
    }

    override fun onAlt(text: String) {
        spaceUndoable = false
        swipeBest = null
        typeText(text)
    }

    private fun typeText(t: String) {
        val ic = currentInputConnection ?: return
        val isLat = t.length == 1 && (t[0] in 'a'..'z' || t[0] in 'A'..'Z')
        if (mode == Layouts.AVRO && page == 0 && isLat) {
            buf.append(t)
            ic.setComposingText(Avro.convert(buf.toString()), 1)
            afterType(false)
            return
        }
        if (mode == Layouts.AVRO) flushAvro()
        if (mode == Layouts.BIJOY && page == 0) {
            // after the hasant key a vowel key gives the full vowel: the hasant that was just typed is taken back
            if (hasant && t.isNotEmpty() && isVowelChar(t[0]) && ic.getTextBeforeCursor(1, 0)?.toString() == "\u09CD") ic.deleteSurroundingText(1, 0)
            val was = hasant
            hasant = t == "\u09CD"
            if (was != hasant) { ic.commitText(t, 1); afterType(true); applyLayout(); return }
        }
        if (t == "," && suggestOk) {
            // " ," -> ", " in every keyboard mode (a space typed before a comma is moved behind it). Only after a word.
            val b = ic.getTextBeforeCursor(2, 0)?.toString()
            if (b != null && b.length == 2 && b[1] == ' ' && isWordChar(b[0])) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(", ", 1)
                afterType(true)
                return
            }
        }
        ic.commitText(t, 1)
        afterType(true)
    }

    private fun isVowelChar(c: Char) = c in '\u0985'..'\u0994' || c in '\u09BE'..'\u09CC' || c == '\u09D7'

    /**
     * Auto-correct (when switched on): the word before the cursor is replaced when Space is pressed. The learned-words file
     * decides first (typed = corrected); English also fixes an unknown word that is one letter off a common word.
     * A Capitalised word in mid-sentence (a name) or an ALL-CAPS word is never changed by that second rule.
     * Backspace right afterwards puts back what was typed (and teaches the keyboard that word, see [undoFix]).
     */
    private fun autoFix(w: String, sentenceStart: Boolean): String? {
        if (!prefs.autoCorrect || !suggestOk || w.isEmpty() || w == noFixWord) return null
        val f = dict.correct(w, mode, sentenceStart)
        return if (f != null && f != w) f else null
    }

    /** Does the word that ends at the cursor begin a sentence (field start, new line, after ". ! ? ।")? */
    private fun startsSentence(word: String): Boolean {
        val b = currentInputConnection?.getTextBeforeCursor(word.length + 40, 0)?.toString() ?: return true
        val head = if (b.endsWith(word)) b.substring(0, b.length - word.length) else b
        var i = head.length
        while (i > 0 && head[i - 1] == ' ') i--
        if (i == 0) return true
        val c = head[i - 1]
        return c == '\n' || (i < head.length && (c == '.' || c == '!' || c == '?' || c == '।'))
    }

    private fun typeSpace() {
        val ic = currentInputConnection ?: return
        spaceUndoable = false
        // Two spaces in a row after a word = ". " (like most keyboards). Not after punctuation or at the start of a line,
        // and never in password / e-mail / web-address fields.
        if (suggestOk && buf.isEmpty()) {
            val b = ic.getTextBeforeCursor(2, 0)?.toString()
            if (b != null && b.length == 2 && b[1] == ' ' && (isWordChar(b[0]) || b[0] in ")]}\"'”’")) {
                // CHANGE [18 Dec 2026, owner request, R32] in Avro and Bijoy a double space gives the Bangla full stop "। " (it was ". " in
                //  every mode). English keeps ". ". WHY: the owner types Bangla sentences and "।" is their full stop. WHEN: the second
                //  Space press right after a word in a normal text field. (OLD: ic.commitText(". ", 1))
                ic.deleteSurroundingText(1, 0)
                ic.commitText(if (mode == Layouts.EN) ". " else "\u0964 ", 1)
                afterType(true)
                return
            }
        }
        var fixed: String? = null
        var orig = ""
        if (mode == Layouts.AVRO && buf.isNotEmpty()) {
            val w = Avro.convert(buf.toString())
            buf.setLength(0)
            fixed = autoFix(w, true)
            orig = w
            ic.commitText((fixed ?: w) + " ", 1)
        } else {
            val w = wordBefore()
            fixed = if (w.isNotEmpty()) autoFix(w, startsSentence(w)) else null
            orig = w
            if (fixed != null) {
                // CHANGE [17 Dec 2026] the replaced word and its space go in as one batch (and one commit), like a tap on a suggestion
                ic.beginBatchEdit()
                try {
                    ic.deleteSurroundingText(w.length, 0)
                    ic.commitText("$fixed ", 1)
                } finally { ic.endBatchEdit() }
            } else {
                ic.commitText(" ", 1)
            }
        }
        // learning on the go: a finished word that was left as typed is counted; typed often enough, it is taught
        if (fixed == null && suggestOk && orig.isNotEmpty()) dict.learn(orig, mode)
        afterType(true)
        if (fixed != null) { fixPending = true; fixOrig = orig; fixNew = fixed }
        spaceUndoable = true   // a double-tap slide right now will take this space back (undoFirstSpace)
    }

    // Backspace straight after an auto-correction: back to the word as it was typed
    private fun undoFix(): Boolean {
        if (!fixPending) return false
        fixPending = false
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(fixNew.length + 1, 0)?.toString() ?: return false
        if (before != fixNew + " ") return false
        ic.deleteSurroundingText(fixNew.length + 1, 0)
        ic.commitText(fixOrig, 1)
        noFixWord = fixOrig
        // the user rejected the correction on purpose: this word is theirs, remember it (written as  word = word )
        if (suggestOk && dict.teach(fixOrig, mode)) toast("Learned: $fixOrig")
        autoCaps()
        refreshSugg()
        return true
    }

    override fun onAction(k: Key) {
        spaceUndoable = false
        swipeBest = null
        when (k.type) {
            T_SHIFT -> { tapState = if (tapState != 0) 0 else if (upper()) 2 else 1; syncShift() }
            T_SYM -> { flushAvro(); hasant = false; page = 1; applyLayout(); refreshSugg() }
            T_ABC -> { page = 0; applyLayout(); refreshSugg() }
            T_ENTER -> enter()
        }
    }

    private fun enter() {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo ?: return
        flushAvro()
        fixPending = false
        val act = ei.imeOptions and EditorInfo.IME_MASK_ACTION
        if ((ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
            act != EditorInfo.IME_ACTION_NONE && act != EditorInfo.IME_ACTION_UNSPECIFIED
        ) ic.performEditorAction(act)
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        autoCaps()
        refreshSugg()
    }

    override fun onDelete() {
        spaceUndoable = false
        swipeBest = null
        val ic = currentInputConnection ?: return
        if (undoFix()) return
        if (hasant) { hasant = false; applyLayout() }
        if (mode == Layouts.AVRO && buf.isNotEmpty()) {
            buf.setLength(buf.length - 1)
            if (buf.isEmpty()) {
                ic.setComposingText("", 1)
                ic.finishComposingText()
            } else {
                ic.setComposingText(Avro.convert(buf.toString()), 1)
            }
            refreshSugg()
            return
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        autoCaps()
        refreshSugg()
    }

    // space swipe moves the cursor; double-tap then drag selects. It never selects on its own.
    // OLD (commented out, not deleted): the drag used moveBy(dir, select), which kept its own 600 ms anchor reset. A pause longer
    // than that reset the anchor to the current selection's start, so pulling back past it selected the wrong way round.
    // override fun onCursor(dir: Int, select: Boolean) {
    //     flushAvro()
    //     moveBy(dir, select)
    //     refreshSugg()
    // }
    override fun onCursor(dir: Int, select: Boolean) {
        flushAvro()
        if (select) spaceDragStep(dir) else moveBy(dir)   // double-tap slide: select / unselect; plain slide: move
        refreshSugg()
    }

    /** NEW [18 Dec 2026, owner request, R26] a fast tick of the Space selection slide: [words] whole words at once (the finger is past the Space key). */
    override fun onCursorWords(dir: Int, words: Int) {
        flushAvro()
        spaceDragWords(dir, words)
        refreshSugg()
    }

    override fun onCursorEnd() { dragAnchor = -1 }

    override fun onSwipe(seq: String) {
        spaceUndoable = false
        val ic = currentInputConnection ?: return
        val c = dict.swipe(seq.lowercase())
        if (c.isEmpty()) return
        val cap = upper()
        fun cs(s: String) = if (cap) s.replaceFirstChar { it.uppercase() } else s
        val w = cs(c[0])
        val b = ic.getTextBeforeCursor(1, 0)
        val pre = if (!b.isNullOrEmpty() && (b[0].isLetterOrDigit() || ".,!?;:".indexOf(b[0]) >= 0)) " " else ""
        ic.commitText("$pre$w ", 1)
        swipeBest = w
        tapState = 0
        autoUp = false
        autoCaps()
        sugg = listOf(c.getOrNull(1)?.let { cs(it) } ?: "", w, c.getOrNull(2)?.let { cs(it) } ?: "")
        refreshBar()
    }

    // ================================================================ suggestions
    private fun refreshSugg() {
        var n: List<String> = emptyList()
        if (suggestOk && page == 0) {
            val w = curWord()
            if (w.isNotEmpty() && w.any { it.isLetter() }) {
                n = dict.slots(w, mode != Layouts.EN, mode)
                if (mode == Layouts.AVRO && n.size == 3) {
                    // Avro: the English letters as typed are the first (left) choice, the Bangla guesses follow
                    val lit = buf.toString()
                    val mid = n[1]
                    val other = if (n[0].isNotEmpty() && n[0] != mid) n[0] else n[2]
                    n = listOf(lit, mid, if (other == lit) "" else other)
                }
            }
        }
        // NEW [16 Dec 2026, R22] the emoji hint is worked out together with the suggestions (same 60 ms delay, same off-switches), and the bar
        // is rebuilt when EITHER of them changed.
        val hint = if (suggestOk && page == 0 && prefs.emojiSuggest) emojiHintsNow() else emptyList()
        // NEW [18 Dec 2026, R30] the clipboard hint is worked out here too, and the bar is rebuilt when it changed
        val ch = clipHintNow()
        if (n != sugg || hint != emojiHint || ch !== clipHint) { sugg = n; emojiHint = hint; clipHint = ch; refreshBar() }
    }

    /**
     * NEW [16 Dec 2026] OWNER REQUIREMENT [R22] (README): emojis that fit the word the user is typing, taken from the keyboard's own emoji
     * list (Emoji.suggest). Two moments:
     *   1. the cursor is at the END of a word being typed (happy|)   -> emojis for that word, shown next to the suggestions
     *   2. a space was just typed after a finished word (happy |)    -> emojis for that word, shown instead of the toolbar icons
     * Nothing is suggested when the cursor is in the middle of a word, in a password / number / web field (suggestOk), on the symbol plate,
     * or when the switch in Settings is off. Only emojis this phone can draw are offered (emojiShown, the same filter as the emoji plate).
     */
    private fun emojiHintsNow(): List<String> {
        val typing = curWord()
        val w: String
        val finished = typing.isEmpty()   // true = the word was finished by a space (only STRONG words suggest then, see Emoji.suggest)
        if (typing.isNotEmpty()) {
            if (wordAfter().isNotEmpty()) return emptyList()   // cursor inside a word: the word is not finished
            w = typing
        } else {
            if (mode == Layouts.AVRO && buf.isNotEmpty()) return emptyList()
            val t = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString() ?: return emptyList()
            val trimmed = t.trimEnd(' ')
            if (trimmed.length == t.length || trimmed.isEmpty()) return emptyList()   // only right after a space
            w = trimmed.takeLastWhile { isWordChar(it) }
        }
        if (w.isEmpty()) return emptyList()
        return Emoji.suggest(w, finished).filter { it in emojiShown }
    }

    /** A little rounded button with one emoji for the suggestion bar. */
    private fun emojiChip(e: String): TextView {
        val tv = TextView(this)
        tv.text = e
        tv.textSize = 20f
        tv.gravity = Gravity.CENTER
        tv.setSingleLine()
        tv.background = rr(pal.key, 14f)
        suggTap(tv) { pickEmoji(e) }
        return tv
    }

    /**
     * The same touch rule as the three suggestion cells (see refreshBar, CHANGE [14 Dec 2026]): the action runs when the finger LIFTS inside
     * the view, and the bar is not rebuilt while a finger is down on it, so a rebuild can never remove the touched button and lose the tap.
     */
    private fun suggTap(v: View, act: () -> Unit) {
        v.setOnTouchListener { x, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { suggDownAt = SystemClock.uptimeMillis(); x.isPressed = true }
                MotionEvent.ACTION_UP -> {
                    x.isPressed = false
                    val inside = e.x >= 0f && e.x <= x.width && e.y >= 0f && e.y <= x.height
                    suggDownAt = 0L
                    if (inside) act() else if (barDirty) refreshBar()
                }
                MotionEvent.ACTION_CANCEL -> { x.isPressed = false; suggDownAt = 0L; if (barDirty) refreshBar() }
            }
            true
        }
    }

    /** Tap on an emoji hint: the word stays, the emoji follows it after a space (and a space after the emoji), like Gboard. */
    private fun pickEmoji(e: String) {
        val ic = currentInputConnection ?: return
        flushAvro()   // Avro: the letters typed so far become the Bangla word first
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        val lead = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
        typeRaw("$lead$e ")
    }

    private fun pick(s: String) {
        val ic = currentInputConnection ?: return
        val sb = swipeBest
        var typed = ""
        if (sb != null) {
            ic.deleteSurroundingText(sb.length + 1, 0)
            swipeBest = null
            ic.commitText("$s ", 1)
        } else {
            // ONE snapshot of what is around the cursor, taken before anything is changed (see tailAfterPick for why)
            val after = if (selA == selB) (ic.getTextAfterCursor(40, 0)?.toString() ?: "") else ""
            val r = after.takeWhile { isWordChar(it) }          // [R17] the rest of the word right of the cursor is replaced too
            val tail = tailAfterPick(after.getOrNull(r.length))
            if (mode == Layouts.AVRO) {
                val lit = buf.toString()
                typed = if (s == lit) "" else Avro.convert(lit)   // the English letters as typed are never "learned"
                buf.setLength(0)
                // CHANGE [14 Dec 2026, Avro pick] WHAT: the word being typed is made plain text, taken out explicitly and the choice typed in,
                //  all in one batch. OLD: commitText(s, 1) only, which replaces the word ONLY if the editor still has it as composing text.
                //  WHY: when an app had dropped the composing region the chosen word was added after the typed one (a doubled word).
                // CHANGE [17 Dec 2026] the typed Bangla word is only taken out when it really stands before the cursor (checked BEFORE the
                //  edit); when it does not (an editor with a late state) the plain commit replaces the composing text, as in the old days.
                //  Word and space are ONE commit.
                val shown = Avro.convert(lit)
                val standsThere = shown.isNotEmpty() && ic.getTextBeforeCursor(shown.length, 0)?.toString() == shown
                ic.beginBatchEdit()
                try {
                    if (standsThere) {
                        ic.finishComposingText()
                        ic.deleteSurroundingText(shown.length, r.length)
                    } else if (r.isNotEmpty()) {
                        ic.deleteSurroundingText(0, r.length)
                    }
                    ic.commitText(s + tail, 1)
                } finally { ic.endBatchEdit() }
            } else {
                val w = (ic.getTextBeforeCursor(40, 0)?.toString() ?: "").takeLastWhile { isWordChar(it) }
                typed = w + r
                // CHANGE [14 Dec 2026, English / Bijoy pick] WHAT: delete + commit in one batch, after finishing any composing text. WHY: some
                //  apps keep their own composing region; a delete / commit in the middle of it could be thrown away or undone by the app.
                // CHANGE [17 Dec 2026] the word and its space are ONE commit, and w / r / the next character come from the snapshot above.
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    if (typed.isNotEmpty()) ic.deleteSurroundingText(w.length, r.length)
                    ic.commitText(s + tail, 1)
                } finally { ic.endBatchEdit() }
            }
        }
        // a mistake or short form that was fixed from the suggestion bar goes into the learned-words file;
        // tapping the typed word itself (the left slot) tells the keyboard "this word is right": it is taught as  word = word
        if (suggestOk && typed.isNotEmpty() && typed != s && dict.learnPair(typed, s, mode)) toast("Learned: $typed = $s")
        else if (suggestOk && typed.isNotEmpty() && typed == s && dict.teach(typed, mode)) toast("Learned: $typed")
        if (viewMode == 8) { viewMode = 0; renderBody() }
        fixPending = false
        noFixWord = ""
        tapState = 0
        autoUp = false
        autoCaps()
        sugg = emptyList()
        refreshBar()
    }
}
