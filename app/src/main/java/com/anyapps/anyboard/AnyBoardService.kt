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
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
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
    private var grip: View? = null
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
    private val clips = ArrayList<Clip>()
    private var viewMode = 0 // 0 keys, 1 clipboard, 2 menu, 3 text editing, 4 resize, 5 voice, 7 emoji
    private var selMode = false
    private var selAnchor = -1
    private var selA = 0
    private var selB = 0
    private var forceNum = false
    private var hasant = false          // Bijoy: the hasant key was just tapped (vowel keys show full vowels)
    private var fixPending = false      // the last thing typed was an auto-correction, Backspace undoes it
    private var fixOrig = ""
    private var fixNew = ""
    private var noFixWord = ""          // a word the user just restored: not corrected again
    private var clipSelMode = false
    private val clipSel = HashSet<Clip>()
    private var sentStart = false   // cursor is at the start of a sentence (field start, new line, after ". ")
    private var shotBusy = false
    private var lastSig = ""
    private var chipUsedTs = 0L
    private var chipShotUsed: String? = null
    private var shotAt = 0L
    private var shotUri: String? = null
    private val hiddenShots = HashSet<String>()
    private val thumbCache = HashMap<String, android.graphics.Bitmap>()
    private val backupRun = Runnable { autoBackup() }
    private var menu: PopupWindow? = null
    private val rh = Handler(Looper.getMainLooper())

    private val dm get() = resources.displayMetrics
    private fun dp(v: Number) = (v.toFloat() * dm.density).toInt()
    private fun ll(w: Int, h: Int, wt: Float = 0f) = LinearLayout.LayoutParams(w, h, wt)
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun rr(color: Int, r: Float = 12f): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = r * dm.density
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
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.addPrimaryClipChangedListener {
            try {
                syncClipboard()
                chipUsedTs = 0L
                refreshBar()
            } catch (e: Exception) {
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        dict.save()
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
        viewMode = 0
        selMode = false
        selAnchor = -1
        lock = false
        tapState = 0
        autoUp = false
        selA = info.initialSelStart
        selB = info.initialSelEnd
        hasant = false
        fixPending = false
        if (!modeVisible(mode)) { mode = 0; prefs.put("mode", 0) }
        dict.reloadUser()
        loadClips()   // Settings (restore / clear) may have changed the saved clips since this service started
        syncClipboard()
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val v = info.inputType and InputType.TYPE_MASK_VARIATION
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
        dict.save()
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
        if (extendFrom >= 0 && newSelStart == newSelEnd && newSelStart != extendBase) {   // the caret key has moved: stretch the selection
            val a = extendFrom
            extendFrom = -1
            currentInputConnection?.setSelection(a, newSelStart)
        }
        if (buf.isNotEmpty()) {
            if (candidatesStart == -1 || newSelStart != candidatesEnd) { buf.setLength(0); refreshSugg() }
            return
        }
        if (swipeBest != null) return
        refreshSugg()
    }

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
        val lvl = prefs.i("contrast", 1).coerceIn(0, 2)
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
            prefs.floating, prefs.oneHand, isAmoled(), prefs.i("contrast", 1), prefs.i("gapi", 1), prefs.height, numRowOn(),
            dm.widthPixels, dm.heightPixels,
            prefs.preview, prefs.vibrate, prefs.vibStrength, prefs.sound, prefs.soundStrength, night, prefs.s("tb_order", ""),
            prefs.barDp, prefs.followSystem, prefs.appTheme,
            OPTS.joinToString("") { (if (prefs.opt("tb", it.first)) "1" else "0") + (if (prefs.opt("mn", it.first)) "1" else "0") }
        ).joinToString("|")
    }

    private fun rowsCount() = if (numRowOn()) 5 else 4

    private fun landscape() = dm.heightPixels < dm.widthPixels

    // the floating keyboard remembers its own place and size for portrait and for landscape
    private fun fk(n: String) = if (landscape()) n + "_l" else n

    /** toolbar row, the bottom row of the regular keyboard and the grip row of the floating one: one shared height (Settings) */
    private fun barH() = dp(prefs.barDp)

    private val TB_W = 44   // dp: width of every toolbar button
    private val MENU_SCALE = 0.55f   // menu plate tiles: share of the old size

    // Floating keys keep the proportions of the regular portrait keyboard: only the width is chosen, the height follows.
    private fun shortSide() = minOf(dm.widthPixels, dm.heightPixels)

    private fun floatRatio() = rowsCount() * dp(50) * prefs.height / 100f / shortSide()

    // never bigger than the regular keyboard (the width of the portrait screen) and never smaller than 2/3 of it
    private fun floatMaxW(): Int {
        val room = dm.heightPixels - 2 * barH() - dp(8)          // what is left for the keys on this screen
        return minOf(shortSide(), (room / floatRatio()).toInt())
    }

    private fun floatMinW() = minOf(floatMaxW(), (shortSide() * 2f / 3f).toInt())

    private fun floatW() = prefs.i(fk("fw"), (shortSide() * 0.72f).toInt()).coerceIn(floatMinW(), floatMaxW())

    private fun floatKeysH(w: Int) = (w * floatRatio()).toInt()

    private fun floatH(): Int = floatKeysH(floatW())

    /** the toolbar and the grip row of the floating keyboard shrink with it, like the keys do */
    private fun fBar(w: Int) = maxOf(dp(16), (barH() * w.toFloat() / shortSide()).toInt())

    /** 1 for the regular keyboard; the floating one is between 2/3 and 1 */
    private fun barScale(): Float = if (prefs.floating) (floatW().toFloat() / shortSide()).coerceIn(0.5f, 1f) else 1f

    private fun floatTotalH(): Int { val w = floatW(); return 2 * fBar(w) + floatKeysH(w) }

    private fun bodyHeight(): Int {
        var rowH = dp(50) * prefs.height / 100f
        if (dm.heightPixels < dm.widthPixels) rowH *= 0.8f
        return (rowsCount() * rowH).toInt() + barH()   // keys + the bottom row
    }

    private fun build(): View {
        pal = makePal()
        lastSig = buildSig()
        val sw = dm.widthPixels
        val floating = prefs.floating
        val one = if (floating) 0 else prefs.oneHand
        val barPx = if (floating) fBar(floatW()) else barH()   // ONE value: the toolbar row and the row under the keys (or the grip row) can never differ
        val k = KeyboardView(this)
        k.listener = this
        k.pal = pal
        k.previewOn = prefs.preview
        k.vibrateOn = prefs.vibrate
        k.vibStrength = prefs.vibStrength
        k.soundOn = prefs.sound
        k.soundStrength = prefs.soundStrength
        k.bottomPad = if (floating) 0 else barPx   // floating: the grip row below is that row
        k.inset = floatArrayOf(2.4f, 3.2f, 4.4f)[prefs.i("gapi", 1).coerceIn(0, 2)]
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
        pn.addView(b, ll(-1, barPx))
        pn.addView(bd, ll(-1, if (floating) floatH() else bodyHeight()))
        if (floating) {   // grip bar: as high as the toolbar
            val g = floatBar()
            grip = g
            pn.addView(g, ll(-1, barPx))
        }
        // regular mode: the bottom strip lives inside the keyboard view (its upper half still acts as Space / Enter / ?123)
        val radius = dp(if (floating) 18 else 14).toFloat()
        pn.clipToOutline = true
        pn.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                if (floating) o.setRoundRect(0, 0, v.width, v.height, radius)
                else o.setRoundRect(0, 0, v.width, v.height + radius.toInt(), radius)
            }
        }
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
            r.addView(sideStrip(one), FrameLayout.LayoutParams(sw - w, bodyHeight() + barH(), Gravity.BOTTOM or sg))
        } else {
            r.addView(pn, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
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
                        val hb = fBar(nw)   // the toolbar and the grip row follow the size
                        for (v2 in listOf<View?>(bar, grip)) {
                            if (v2 == null) continue
                            val l2 = v2.layoutParams
                            l2.height = hb
                            v2.layoutParams = l2
                        }
                        lp.topMargin = lp.topMargin.coerceIn(0, maxOf(0, dm.heightPixels - (2 * hb + bl.height)))
                        pn.layoutParams = lp
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        prefs.put(fk("fw"), lp.width); prefs.put(fk("fx"), lp.leftMargin); prefs.put(fk("fy"), lp.topMargin)
                        refreshBar()   // the buttons and the text of the bar get the new size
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

    private fun renderBody() {
        closeMenu()
        val bd = body ?: return
        val k = kv ?: return
        bd.removeAllViews()
        val v: View = when (viewMode) {
            1 -> clipView()
            2 -> menuView()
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
    private fun freshText(): Clip? {
        val now = System.currentTimeMillis()
        return clips.firstOrNull { it.kind == 0 && now - it.ts <= 900000L && it.ts != chipUsedTs }   // 15 minutes
    }

    // the latest screenshot (last 15 minutes), looked up in the background so typing never waits for it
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
        return if (u != null && u != chipShotUsed) u else null
    }

    private fun runOpt(id: String) {
        when (id) {
            "edit" -> { selMode = false; selAnchor = -1; viewMode = 3; renderBody() }
            "voice" -> startVoice()
            "clip" -> { clipSelMode = false; clipSel.clear(); clipScrollY = 0; viewMode = 1; renderBody() }
            "float" -> toggleFloat()
            "onehand" -> cycleOne()
            "theme" -> { prefs.put("amoled", !prefs.amoled); setInputView(build()) }
            "resize" -> { viewMode = 4; renderBody() }
            "emoji" -> { viewMode = 7; renderBody() }
            "keymap" -> startActivity(Intent(this, KeyMapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "settings" -> openSettings()
        }
    }

    // The bar shows ONE of: suggestions (middle = best guess) / clipboard chips (only at a sentence start) / tool icons.
    private fun refreshBar() {
        val b = bar ?: return
        b.removeAllViews()
        // keys: opens the menu | menu: closes it | any other plate: back to the keys
        val sc = barScale()   // floating keyboard: the bar's buttons and texts follow its size
        val tbw = (dp(TB_W) * sc).toInt()
        val menuBtn = pill(Icons.GRID)   // always the same 4-square icon, on every plate
        menuBtn.setOnClickListener {
            selMode = false; selAnchor = -1
            viewMode = if (viewMode == 0) 2 else 0
            renderBody()
        }
        b.addView(menuBtn, mgn(ll(tbw, -1), 2))
        if (sugg.size == 3 && viewMode == 0) {   // the suggestion bar is always on
            sugg.forEachIndexed { i, s ->
                val tv = TextView(this)
                tv.text = s
                tv.setTextColor(pal.text)
                tv.textSize = (15f * sc).coerceAtLeast(11f)
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                if (i == 1) tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
                if (s.isNotEmpty()) {
                    tv.setOnClickListener { pick(s) }
                    tv.setOnLongClickListener {
                        if (dict.forget(s, typedWord())) { toast("Forgot \"$s\""); sugg = emptyList(); refreshSugg() }
                        true
                    }
                }
                b.addView(tv, ll(0, -1, 1f))
            }
            return
        }
        var chips = 0
        if (viewMode == 0 && sentStart) {
            val panelW = if (prefs.floating) floatW() else if (prefs.oneHand != 0) (dm.widthPixels * 0.82f).toInt() else dm.widthPixels
            val area = (panelW * 0.45f).toInt()                 // chips together never take more than ~45% of the keyboard width
            val su = freshShot()
            val shotW = if (su != null) dp(40) else 0
            val ct = freshText()
            if (su != null || ct != null) b.addView(View(this), ll(0, -1, 1f))   // chips sit in the middle of the bar
            if (ct != null) {
                val tv = TextView(this)
                val one = ct.data.replace('\n', ' ')
                tv.text = one.take(60)
                tv.textSize = (13f * sc).coerceAtLeast(10f)
                tv.setTextColor(pal.text)
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                tv.ellipsize = TextUtils.TruncateAt.END
                tv.maxWidth = (area - shotW - dp(12)).coerceAtLeast(dp(60))
                tv.background = rr(pal.key, 16f)
                tv.setPadding(dp(10), 0, dp(10), 0)
                tv.setOnClickListener { chipUsedTs = ct.ts; typeRaw(ct.data) }
                val lp = ll(-2, -1)
                lp.setMargins(dp(3), dp(3), dp(3), dp(3))
                b.addView(tv, lp)
                chips++
            }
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
            if (chips > 0) b.addView(View(this), ll(0, -1, 1f))
        }
        if (chips == 0) {
            val shown = prefs.order().filter { id -> prefs.opt("tb", id) && !(id == "resize" && prefs.floating) }
            // every button has the same precise width; the width that is left over is shared evenly:
            // before the first button, between the buttons and after the last one
            val room = panelW() - tbw - dp(4)
            val pw = if (shown.isEmpty()) tbw else minOf(tbw, room / shown.size - dp(4)).coerceAtLeast(dp(20))
            shown.forEach { id ->
                b.addView(View(this), ll(0, -1, 1f))
                val v = pill(ICON[id] ?: Icons.GRID)
                v.setOnClickListener { runOpt(id) }
                b.addView(v, mgn(ll(pw, -1), 2))
            }
            if (shown.isNotEmpty()) b.addView(View(this), ll(0, -1, 1f))
        }
    }

    // a toolbar button: rounded key-coloured pill with the icon in the middle
    private fun pill(icon: Int): FrameLayout {
        val f = FrameLayout(this)
        f.background = rr(pal.key, 12f)
        f.addView(IconView(this, icon, pal.text, 0, 0.3f), FrameLayout.LayoutParams(-1, -1))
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

    // space hold: only the three keyboards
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
        col.background = rr(pal.pop, 18f)
        col.setPadding(dp(4), dp(4), dp(4), dp(4))
        fun item(t: String, on: Boolean, a: () -> Unit) {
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
        tv.textSize = 11f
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
    }

    // one step on press; hold for the long jump
    private fun arrowTile(icon: Int, step: () -> Unit, jump: () -> Unit): FrameLayout {
        val f = iconOnly(icon)
        val r = Runnable { jump() }
        f.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { flushAvro(); step(); rh.postDelayed(r, 450) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> rh.removeCallbacks(r)
            }
            true
        }
        return f
    }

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
        val cellW = minOf(dp(110), maxW, maxH * 4 / 3).coerceAtLeast(dp(56))
        val tileW = (cellW * MENU_SCALE).toInt()
        val tileH = tileW * 3 / 4
        val slot = minOf(cellW, maxOf(tileW + dp(12), dp(84)))   // one item = tile + name, no wider than the tile needs (the name still fits)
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
                val t = menuTile(ICON[id] ?: Icons.GRID, label, tileW, tileH, slot)
                t.setOnClickListener { runOpt(id) }
                row.addView(t, mgn(ll(slot, -2), 2))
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

    private fun moveBy(dir: Int, select: Boolean) {
        val ic = currentInputConnection ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (now - curAt > 600L) {   // a new swipe starts from the real caret
                if (select) { curAnchor = selA; curPos = selB }
                else {
                    val had = selA != selB
                    curPos = if (dir < 0) minOf(selA, selB) else maxOf(selA, selB)
                    curAnchor = curPos
                    if (had) { ic.setSelection(curPos, curPos); curAt = now; return }
                }
            }
            curAt = now
            if (select) ic.setSelection(curPos, curPos)   // collapse so the text window is read at the right place
            val step = graphemeStep(ic, dir)
            if (step == 0) { if (select) ic.setSelection(curAnchor, curPos); return }
            curPos = maxOf(0, curPos + dir * step)
            if (select) ic.setSelection(curAnchor, curPos) else { curAnchor = curPos; ic.setSelection(curPos, curPos) }
        } catch (e: Exception) {
        }
    }

    // A key that moves the caret by the editor's own rules (Up, Down, Home, End). When selecting, the caret is put at the
    // moving end first, the key is sent, and the selection is stretched from the anchor to wherever the caret lands.
    private var extendFrom = -1
    private var extendBase = -1

    private fun moveByKey(code: Int, select: Boolean) {
        val ic = currentInputConnection ?: return
        if (select) {
            val anchor = if (selAnchor >= 0) selAnchor else minOf(selA, selB)
            val ext = if (selA == anchor) selB else selA
            extendFrom = anchor
            extendBase = ext
            ic.setSelection(ext, ext)
            rh.postDelayed({ extendFrom = -1 }, 500)
        } else if (selA != selB) {
            val p = if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_MOVE_HOME) minOf(selA, selB) else maxOf(selA, selB)
            ic.setSelection(p, p)
        }
        sendKey(code)
    }

    private fun isMulti(): Boolean {
        val it = currentInputEditorInfo?.inputType ?: return false
        return (it and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
    }

    // Up / Down follow the editor's own visual lines (so word wrap is right) by sending its Up / Down keys.
    // In a single-line field, or within the first / last line of the text, it jumps to the start / end instead,
    // so the focus never leaves the field.
    private fun moveLine(dir: Int, select: Boolean) {
        val ic = currentInputConnection ?: return
        try {
            if (!select && selA != selB) {
                val p = if (dir < 0) minOf(selA, selB) else maxOf(selA, selB)
                ic.setSelection(p, p)
            }
            val before = ic.getTextBeforeCursor(60, 0)?.toString() ?: ""
            val after = ic.getTextAfterCursor(60, 0)?.toString() ?: ""
            val nearEdge = if (dir < 0) !before.contains('\n') && before.length < 28 else !after.contains('\n') && after.length < 28
            if (!isMulti() || nearEdge) {
                val target = if (dir < 0) 0 else docEnd()
                val anchor = if (selAnchor >= 0) selAnchor else minOf(selA, selB)
                ic.setSelection(if (select) anchor else target, target)
                return
            }
            moveByKey(if (dir < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, select)
        } catch (e: Exception) {
        }
    }

    // hold Left / Right: start / end of the visual line (Home / End keys); plain text positions in single-line fields
    private fun lineJump(end: Boolean) {
        flushAvro()
        if (isMulti()) moveByKey(if (end) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME, selMode)
        else moveTo(if (end) lineEnd() else lineStart())
    }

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
            if (selMode) ic.setSelection(if (selAnchor >= 0) selAnchor else minOf(selA, selB), p) else ic.setSelection(p, p)
        } catch (e: Exception) {
        }
    }

    private fun lineStart(): Int {
        val before = currentInputConnection?.getTextBeforeCursor(5000, 0)?.toString() ?: ""
        val i = before.lastIndexOf('\n')
        return minOf(selA, selB) - (before.length - (i + 1))
    }

    private fun lineEnd(): Int {
        val after = currentInputConnection?.getTextAfterCursor(5000, 0)?.toString() ?: ""
        val i = after.indexOf('\n')
        return maxOf(selA, selB) + (if (i < 0) after.length else i)
    }

    private fun docEnd(): Int {
        val ic = currentInputConnection ?: return 0
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (et != null && et.text != null) return et.startOffset + et.text.length
        return maxOf(selA, selB) + (ic.getTextAfterCursor(200000, 0)?.length ?: 0)
    }

    // Joystick: four equal arrow buttons around the Select button, then one column of equal buttons.
    // Hold an arrow: Left / Right = start / end of the line, Up / Down = start / end of the text.
    private fun editView(): View {
        val main = LinearLayout(this)
        main.orientation = LinearLayout.HORIZONTAL
        main.setBackgroundColor(pal.bg)
        main.setPadding(dp(14), dp(3), dp(14), dp(3))

        fun round(v: View, c: Int = pal.key): View { v.background = rr(c, 28f); return v }
        val left = round(arrowTile(Icons.LEFT, { moveBy(-1, selMode) }) { lineJump(false) })
        val right = round(arrowTile(Icons.RIGHT, { moveBy(1, selMode) }) { lineJump(true) })
        val up = round(arrowTile(Icons.UP, { moveLine(-1, selMode) }) { moveTo(0) })
        val down = round(arrowTile(Icons.DOWN, { moveLine(1, selMode) }) { moveTo(docEnd()) })
        val sel = textTile("Select", if (selMode) pal.accent else pal.key, if (selMode) onColor(pal.accent) else pal.text)
        sel.background = rr(if (selMode) pal.accent else pal.key, 28f)
        sel.setOnClickListener {
            selMode = !selMode
            selAnchor = if (selMode) minOf(selA, selB) else -1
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
        val bk = iconOnly(Icons.DEL, pal.special, pal.specialFg); rep(bk) { onDelete() }
        // right column, top to bottom: Backspace, Cut, Copy, Paste, Select all. Their backgrounds are 4/5 of the cell; the touch area stays full.
        fun shrink(v: View, c: Int): View { v.background = FracBg(c, 12f * dm.density, 0.1f, 0.1f); return v }
        val items = listOf(bk, cut, cp, ps, sa).map { shrink(it, pal.special) }
        val bodyH = body?.layoutParams?.height ?: bodyHeight()
        val cramped = bodyH / 5 < dp(38)        // too tight for one column: two columns of equal buttons
        val cols = LinearLayout(this)
        cols.orientation = LinearLayout.HORIZONTAL
        val per = if (cramped) 3 else 5
        for (c in 0 until (items.size + per - 1) / per) {
            val colV = LinearLayout(this)
            colV.orientation = LinearLayout.VERTICAL
            for (r in 0 until per) colV.addView(items.getOrNull(c * per + r) ?: View(this), mgn(ll(-1, 0, 1f), 2))
            cols.addView(colV, ll(0, -1, 1f))
        }
        // the whole joystick is 4/5 of its old size, centred in its place
        val padBox = LinearLayout(this)
        padBox.orientation = LinearLayout.HORIZONTAL
        padBox.addView(View(this), ll(0, -1, 0.1f)); padBox.addView(pad, ll(0, -1, 0.8f)); padBox.addView(View(this), ll(0, -1, 0.1f))
        val joy = LinearLayout(this)
        joy.orientation = LinearLayout.VERTICAL
        joy.addView(View(this), ll(-1, 0, 0.1f)); joy.addView(padBox, ll(-1, 0, 0.8f)); joy.addView(View(this), ll(-1, 0, 0.1f))
        main.addView(joy, ll(0, -1, 3f))
        val colLp = ll(0, -1, if (cramped) 2.4f else 1.5f)
        colLp.leftMargin = dp(8)
        main.addView(cols, colLp)
        return main
    }

    // ---- emoji: one plain plate (no names); its cross is Backspace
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
        val list = Emoji.all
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

    // ---- hold actions on z x c v y a (only after Shift was tapped) and Enter
    override fun onHold(action: Int) {
        swipeBest = null
        flushAvro()
        if (currentInputConnection == null) return
        when (action) {
            1 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)   // the app's own editor keeps the undo / redo steps (as many as it has)
            2 -> doCopy(false)
            3 -> doPaste()
            4 -> doCopy(true)
            7 -> selectAll()
            5 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            6 -> { viewMode = 7; renderBody() }   // long-press Enter
        }
        tapState = 0
        syncShift()
        refreshSugg()
    }

    // ================================================================ clipboard
    private fun sixHours() = 6L * 3600L * 1000L

    private fun loadClips() {
        clips.clear()
        val now = System.currentTimeMillis()
        Store.dedupe(Store.read(this)).forEach { if (it.pin || now - it.ts <= sixHours()) clips.add(it) }
    }

    private fun pruneClips() {
        val now = System.currentTimeMillis()
        clips.removeAll { !it.pin && now - it.ts > sixHours() }
    }

    private fun saveClips() {
        Store.write(this, clips)
        scheduleBackup()
    }

    private fun clipSig(t: String) = "${t.length}:${t.hashCode()}"

    // read what is on the system clipboard right now (also catches copies the listener missed)
    private fun syncClipboard() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val d = cm.primaryClipDescription ?: return
            if (!d.hasMimeType("text/*")) return
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
            if (t.isNotBlank() && prefs.s("lastclip", "") != clipSig(t)) addClip(t)
        } catch (e: Exception) {
        }
    }

    // no practical length limit: the whole text is always kept
    private fun addClip(t: String) {
        if (t.isBlank() || t.length > 50_000_000) return
        prefs.put("lastclip", clipSig(t))
        val old = clips.firstOrNull { it.kind == 0 && it.data == t }
        val pin = old?.pin ?: false
        if (old != null) clips.remove(old)
        clips.add(0, Clip(System.currentTimeMillis(), pin, 0, t))
        val now = System.currentTimeMillis()
        clips.removeAll { !it.pin && now - it.ts > sixHours() }
        while (clips.count { !it.pin } > 40) {
            val last = clips.lastOrNull { !it.pin } ?: break
            clips.remove(last)
        }
        saveClips()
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
            } catch (e: Throwable) { }
        }.start()
    }

    // ---- copy / cut / paste go straight to the system clipboard. (The old context-menu copy silently did nothing in many apps.)
    private fun writeSystemClip(t: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("AnyBoard", t))
        } catch (e: Exception) {
        }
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
        } catch (e: Exception) {
        }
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
        } catch (e: Throwable) {
        }
        startActivity(Intent(this, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun commitVoice(t: String) {
        if (t.isNotEmpty()) typeRaw(t)
    }

    private fun mediaPerm() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasMediaPerm() = checkSelfPermission(mediaPerm()) == PackageManager.PERMISSION_GRANTED

    private fun recentShots(minutes: Int, limit: Int): List<String> {
        val out = ArrayList<String>()
        try {
            val since = System.currentTimeMillis() / 1000 - minutes * 60L
            val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            var sel = "${MediaStore.Images.Media.DATE_ADDED} >= ? AND (${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?"
            val args = arrayListOf(since.toString(), "screenshot%")
            if (Build.VERSION.SDK_INT >= 29) {
                sel += " OR ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
                args.add("%Screenshots/%")
            }
            sel += ")"
            contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID), sel, args.toTypedArray(), "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
                var n = 0
                while (c.moveToNext() && n < limit) {
                    out.add(ContentUris.withAppendedId(uri, c.getLong(0)).toString())
                    n++
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun pathOf(uriStr: String): String? {
        try {
            contentResolver.query(Uri.parse(uriStr), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val p = c.getString(0)
                    if (!p.isNullOrEmpty()) return p
                }
            }
        } catch (e: Exception) {
        }
        return null
    }

    private fun openSrc(src: String, isFile: Boolean): java.io.InputStream? =
        if (isFile) java.io.FileInputStream(java.io.File(src)) else contentResolver.openInputStream(Uri.parse(src))

    private fun loadThumb(src: String, isFile: Boolean, iv: ImageView) {
        val cached = thumbCache[src]
        if (cached != null) { iv.setImageBitmap(cached); return }
        Thread {
            try {
                val o = BitmapFactory.Options()
                o.inJustDecodeBounds = true
                openSrc(src, isFile)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (o.outWidth / (s * 2) >= 240 && o.outHeight / (s * 2) >= 240) s *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = s
                val bm = openSrc(src, isFile)?.use { BitmapFactory.decodeStream(it, null, o2) }
                if (bm != null) iv.post {
                    if (thumbCache.size > 14) thumbCache.clear()
                    thumbCache[src] = bm
                    iv.setImageBitmap(bm)
                }
            } catch (t: Throwable) {
            }
        }.start()
    }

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
        } catch (e: Exception) {
        }
        if (!ok) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newUri(contentResolver, "image", uri))
                Toast.makeText(this, "This app can't take images from the keyboard. Image copied: long-press the field and paste.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
            }
        }
    }

    // pin a screenshot = remember the path of the picture file (nothing is copied)
    private fun pinShot(u: String) {
        val path = pathOf(u)
        if (path == null) { toast("Couldn't find that picture file"); return }
        val old = clips.firstOrNull { it.kind == 1 && it.data == path }
        if (old != null) old.pin = true   // already in the list: the same picture is never added a second time
        else clips.add(0, Clip(System.currentTimeMillis(), true, 1, path))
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
        if (c.kind == 1) { v.background = rr(if (on) pal.hi else pal.accent, 10f); return }
        v.background = rr(if (on) pal.hi else pal.key)
        (v.tag as? TextView)?.setTextColor(if (on) onColor(pal.hi) else pal.text)
    }

    // Small popup BESIDE the pressed item: Paste / Pin / Delete / Select. It holds no text of its own.
    private fun itemMenu(anchor: View, pinned: Boolean, onPaste: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit, onSelect: (() -> Unit)?): PopupWindow? {
        closeMenu()
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val roomRight = dm.widthPixels - (loc[0] + anchor.width)
        val roomLeft = loc[0]
        val right = roomRight >= roomLeft
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = rr(pal.pop, 14f)
        col.setPadding(dp(3), dp(3), dp(3), dp(3))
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
        try { menu?.dismiss() } catch (e: Exception) { }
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
        clipCount?.text = "${clipSel.size} selected"
    }

    private fun startSel(c: Clip) {
        clipSelMode = true
        clipSel.clear()
        clipSel.add(c)
        renderBody()
    }

    // c != null -> pinned image (src = file path); c == null -> live screenshot (src = uri)
    private fun thumbCell(c: Clip?, src: String): View {
        val pinned = c != null
        val f = FrameLayout(this)
        f.background = rr(if (pinned) pal.accent else pal.key, 10f)
        val iv = ImageView(this)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setPadding(dp(2), dp(2), dp(2), dp(2))
        loadThumb(src, pinned, iv)
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        if (c != null) {
            val pin = IconView(this, Icons.PIN_ON, pal.accent, pal.pop, 0.34f)
            val pl = FrameLayout.LayoutParams(dp(28), dp(28))
            pl.gravity = Gravity.TOP or Gravity.END
            f.addView(pin, pl)
            clipViews[c] = f
            paintClip(c)
        }
        val paste = { viewMode = 0; renderBody(); insertImage(src, pinned) }
        f.setOnClickListener { if (clipSelMode && c != null) toggleSel(c) else if (!clipSelMode) paste() }
        f.setOnLongClickListener {
            if (!clipSelMode) itemMenu(f, pinned, onPaste = { paste() }, onPin = {
                if (c != null) { deleteClip(c); renderBody() } else pinShot(src)
            }, onDelete = {
                if (c != null) deleteClip(c) else hiddenShots.add(src)
                renderBody()
            }, onSelect = if (c != null) ({ startSel(c) }) else null)
            true
        }
        return f
    }

    // Cards are at most two thirds of the plate high. A long press opens the popup and makes this card's text scrollable.
    private fun card(c: Clip): View {
        val f = LinearLayout(this)
        f.orientation = LinearLayout.HORIZONTAL
        val tv = TextView(this)
        tv.text = c.data.take(1500)
        tv.maxHeight = (body?.layoutParams?.height ?: bodyHeight()) * 2 / 3
        tv.textSize = 13f
        tv.setTextColor(pal.text)
        tv.setPadding(dp(6), dp(4), dp(4), dp(4))
        f.addView(tv, ll(0, -2, 1f))
        if (c.pin) f.addView(IconView(this, Icons.PIN_ON, pal.accent, 0, 0.34f), ll(dp(22), dp(22)))
        f.tag = tv
        clipViews[c] = f
        paintClip(c)
        val paste = { viewMode = 0; renderBody(); typeRaw(c.data) }
        f.setOnClickListener { if (clipSelMode) toggleSel(c) else if (activeCard !== f) paste() }
        f.setOnLongClickListener {
            if (!clipSelMode) {
                val p = itemMenu(f, c.pin, onPaste = { paste() },
                    onPin = { c.pin = !c.pin; saveClips(); renderBody() },
                    onDelete = { deleteClip(c); renderBody() }, onSelect = { startSel(c) })
                if (p != null) activateCard(f, tv, c)
            }
            true
        }
        return f
    }

    // shown only while marking items
    private fun clipBar(texts: List<Clip>): View {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        val n = TextView(this)
        n.text = "${clipSel.size} selected"
        n.textSize = 13f
        n.setTextColor(pal.text)
        n.setPadding(dp(8), 0, dp(2), 0)
        clipCount = n
        r.addView(n, ll(0, -2, 1f))
        fun act(t: String, bg: Int = pal.special, fg: Int = pal.specialFg, a: () -> Unit) {
            val b = textTile(t, bg, fg)
            b.textSize = 12f
            b.setOnClickListener { a() }
            r.addView(b, mgn(ll(dp(52), dp(28)), 2))
        }
        val all = clips.filter { it.kind == 1 || it in texts }
        act("All") { clipSel.clear(); clipSel.addAll(all); renderBody() }
        act("Pin") { clipSel.forEach { it.pin = true }; saveClips(); renderBody() }
        act("Unpin") { clipSel.forEach { it.pin = false }; clips.removeAll { it.kind == 1 && !it.pin }; saveClips(); renderBody() }
        act("Delete") { clips.removeAll(clipSel); clipSel.clear(); saveClips(); renderBody() }
        act("Done", pal.accent, onColor(pal.accent)) { clipSelMode = false; clipSel.clear(); renderBody() }
        return r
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
        // newest first for everything; a pin does not move an item
        val texts = clips.filter { it.kind == 0 }.sortedByDescending { it.ts }
        if (clipSelMode) col.addView(clipBar(texts), ll(-1, dp(34)))   // no Clear button: wiping everything in one tap is too risky

        val pinnedImgs = clips.filter { it.kind == 1 }
        // a screenshot that is pinned is shown once, as the pinned one
        val pinnedPaths = pinnedImgs.map { it.data }.toSet()
        val live = if (hasMediaPerm()) recentShots(360, 8).filter { it !in hiddenShots && (pinnedPaths.isEmpty() || (pathOf(it) ?: "") !in pinnedPaths) }.take(4) else emptyList()
        if (pinnedImgs.isNotEmpty() || live.isNotEmpty()) {
            val hs = HorizontalScrollView(this)
            hs.isHorizontalScrollBarEnabled = false
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            hs.addView(row)
            pinnedImgs.forEach { row.addView(thumbCell(it, it.data), mgn(ll(dp(84), dp(84)), 2)) }
            if (!clipSelMode) live.forEach { row.addView(thumbCell(null, it), mgn(ll(dp(84), dp(84)), 2)) }
            col.addView(hs, ll(-1, -2))
        }
        if (!hasMediaPerm()) {
            val a = textTile("Tap to allow screenshots here", pal.key)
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
        var i = 0
        while (i < texts.size) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (j in 0..1) {
                if (i + j < texts.size) r.addView(card(texts[i + j]), mgn(ll(0, -2, 1f), 2))
                else r.addView(View(this), mgn(ll(0, 1, 1f), 2))
            }
            col.addView(r, ll(-1, -2))
            i += 2
        }
        sv.setOnScrollChangeListener { _, _, y, _, _ -> clipScrollY = y }
        sv.post { sv.scrollTo(0, clipScrollY) }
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

    private fun learnPrev() {
        if (mode == Layouts.AVRO) return
        val w = wordBefore()
        if (w.length >= 3) dict.learn(w)
    }

    private fun flushAvro() {
        if (buf.isEmpty()) return
        val w = Avro.convert(buf.toString())
        buf.setLength(0)
        currentInputConnection?.commitText(w, 1)
        dict.learn(w)
    }

    private fun afterType(auto: Boolean) {
        fixPending = false
        if (tapState != 0 || autoUp) { tapState = 0; autoUp = false }
        if (auto) autoCaps() else syncShift()
        refreshSugg()
    }

    override fun onKey(k: Key, text: String) {
        swipeBest = null
        if (k.type == T_SPACE) {
            typeSpace()
        } else typeText(text)
    }

    override fun onAlt(text: String) {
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
        if (mode == Layouts.AVRO && page == 0 && (t == "," || t == "'") && avroHasant(ic, t)) { afterType(true); return }
        if (t.isNotEmpty() && !isWordChar(t[0])) learnPrev()
        if (mode == Layouts.BIJOY && page == 0) {
            // after the hasant key a vowel key gives the full vowel: the hasant that was just typed is taken back
            if (hasant && t.isNotEmpty() && isVowelChar(t[0]) && ic.getTextBeforeCursor(1, 0)?.toString() == "\u09CD") ic.deleteSurroundingText(1, 0)
            val was = hasant
            hasant = t == "\u09CD"
            if (was != hasant) { ic.commitText(t, 1); afterType(true); applyLayout(); return }
        }
        ic.commitText(t, 1)
        afterType(true)
    }

    private fun isBnConsonant(c: Char) = c in '\u0995'..'\u09B9' || c in '\u09DC'..'\u09DF'

    // Avro key map: the hasant (্) is typed as  ,,  or  '  right after a consonant
    private fun avroHasant(ic: android.view.inputmethod.InputConnection, t: String): Boolean {
        if (t == "'") {
            val b = ic.getTextBeforeCursor(1, 0)?.toString() ?: return false
            if (b.isEmpty() || !isBnConsonant(b[0])) return false
            ic.commitText("\u09CD", 1)
            return true
        }
        val b = ic.getTextBeforeCursor(2, 0)?.toString() ?: return false
        if (b.length == 2 && b[1] == ',' && isBnConsonant(b[0])) {
            ic.deleteSurroundingText(1, 0)
            ic.commitText("\u09CD", 1)
            return true
        }
        return false
    }

    private fun isVowelChar(c: Char) = c in '\u0985'..'\u0994' || c in '\u09BE'..'\u09CC' || c == '\u09D7'

    // Auto-correct (when switched on): the word before the cursor is replaced when Space is pressed, using the dictionary
    // files (typed = corrected). Backspace right afterwards puts back what was typed.
    private fun autoFix(w: String): String? {
        if (!prefs.autoCorrect || !suggestOk || w.isEmpty() || w == noFixWord) return null
        val f = dict.correct(w, mode)
        return if (f != null && f != w) f else null
    }

    private fun typeSpace() {
        val ic = currentInputConnection ?: return
        var fixed: String? = null
        var orig = ""
        if (mode == Layouts.AVRO && buf.isNotEmpty()) {
            val w = Avro.convert(buf.toString())
            buf.setLength(0)
            fixed = autoFix(w)
            orig = w
            ic.commitText((fixed ?: w) + " ", 1)
            if (fixed == null) dict.learn(w)
        } else {
            val w = wordBefore()
            fixed = if (w.isNotEmpty()) autoFix(w) else null
            orig = w
            if (fixed != null) {
                ic.deleteSurroundingText(w.length, 0)
                ic.commitText("$fixed ", 1)
            } else {
                learnPrev()
                ic.commitText(" ", 1)
            }
        }
        afterType(true)
        if (fixed != null) { fixPending = true; fixOrig = orig; fixNew = fixed }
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
        autoCaps()
        refreshSugg()
        return true
    }

    override fun onAction(k: Key) {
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
        learnPrev()
        val act = ei.imeOptions and EditorInfo.IME_MASK_ACTION
        if ((ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
            act != EditorInfo.IME_ACTION_NONE && act != EditorInfo.IME_ACTION_UNSPECIFIED
        ) ic.performEditorAction(act)
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        autoCaps()
        refreshSugg()
    }

    override fun onDelete() {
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
    override fun onCursor(dir: Int, select: Boolean) {
        flushAvro()
        moveBy(dir, select)
        refreshSugg()
    }

    override fun onSwipe(seq: String) {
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
    // the word being typed: in Avro the Bangla the letters make so far, otherwise the word before the cursor
    private fun typedWord(): String = if (mode == Layouts.AVRO) (if (buf.isEmpty()) "" else Avro.convert(buf.toString())) else wordBefore()

    private fun refreshSugg() {
        var n: List<String> = emptyList()
        if (suggestOk && page == 0) {
            val w = typedWord()
            if (w.isNotEmpty() && w.any { it.isLetter() }) {
                n = dict.slots(w, mode != Layouts.EN, mode)
                if (mode == Layouts.AVRO) {
                    // Avro: the English letters as typed come first (left); then the Bangla guess (middle) and another one
                    val bn = (if (n.size == 3) listOf(n[1], n[0], n[2]) else listOf(w)).filter { it.isNotEmpty() }.distinct()
                    n = listOf(buf.toString(), bn.getOrElse(0) { "" }, bn.getOrElse(1) { "" })
                }
            }
        }
        if (n != sugg) { sugg = n; refreshBar() }
    }

    private fun pick(s: String) {
        val ic = currentInputConnection ?: return
        val sb = swipeBest
        var typed = ""
        if (sb != null) {
            ic.deleteSurroundingText(sb.length + 1, 0)
            swipeBest = null
            ic.commitText("$s ", 1)
        } else if (mode == Layouts.AVRO) {
            typed = typedWord()
            buf.setLength(0)
            ic.commitText("$s ", 1)
        } else {
            val w = wordBefore()
            typed = w
            if (w.isNotEmpty()) ic.deleteSurroundingText(w.length, 0)
            ic.commitText("$s ", 1)
        }
        // learned on the go: your own unknown word is kept; a mistake (or a short form of consonants) you fixed from the bar is remembered
        if (typed.isNotEmpty()) { if (s == typed) dict.keep(s) else dict.learnFix(typed, s) }
        dict.learn(s)
        fixPending = false
        noFixWord = ""
        tapState = 0
        autoUp = false
        autoCaps()
        sugg = emptyList()
        refreshBar()
    }
}
