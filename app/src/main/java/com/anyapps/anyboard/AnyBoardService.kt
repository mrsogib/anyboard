package com.anyapps.anyboard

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
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.method.ScrollingMovementMethod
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
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        try { menu?.dismiss() } catch (e: Exception) { }
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selA = newSelStart
        selB = newSelEnd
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
            prefs.preview, prefs.vibrate, prefs.vibStrength, prefs.sound, prefs.soundStrength, night, prefs.s("tb_order", ""),
            prefs.bottomDp, prefs.floatMarginDp, prefs.followSystem, prefs.appTheme,
            OPTS.joinToString("") { (if (prefs.opt("tb", it.first)) "1" else "0") + (if (prefs.opt("mn", it.first)) "1" else "0") }
        ).joinToString("|")
    }

    private fun rowsCount() = if (numRowOn()) 5 else 4

    private fun floatW() = prefs.i("fw", (dm.widthPixels * 0.72f).toInt())
        .coerceIn((dm.widthPixels * 0.45f).toInt(), dm.widthPixels)

    private fun floatH(): Int {
        val def = (rowsCount() * dp(50) * 0.75f).toInt() + dp(prefs.bottomDp)
        return prefs.i("fh", def).coerceIn(dp(120), (dm.heightPixels * 0.6f).toInt())
    }

    private fun bodyHeight(): Int {
        var rowH = dp(50) * prefs.height / 100f
        if (dm.heightPixels < dm.widthPixels) rowH *= 0.8f
        return (rowsCount() * rowH).toInt() + dp(prefs.bottomDp)   // keys + the shared bottom strip
    }

    private fun build(): View {
        pal = makePal()
        lastSig = buildSig()
        val sw = dm.widthPixels
        val floating = prefs.floating
        val one = if (floating) 0 else prefs.oneHand
        val k = KeyboardView(this)
        k.listener = this
        k.pal = pal
        k.previewOn = prefs.preview
        k.vibrateOn = prefs.vibrate
        k.vibStrength = prefs.vibStrength
        k.soundOn = prefs.sound
        k.soundStrength = prefs.soundStrength
        k.bottomPad = dp(prefs.bottomDp)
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
        pn.addView(b, ll(-1, dp(44)))
        pn.addView(bd, ll(-1, if (floating) floatH() else bodyHeight()))
        if (floating) pn.addView(floatBar(), ll(-1, dp(prefs.floatMarginDp)))   // grip bar; its height is a setting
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
            lp.leftMargin = prefs.i("fx", (sw - w) / 2).coerceIn(0, maxOf(0, sw - w))
            lp.topMargin = prefs.i("fy", dm.heightPixels / 2).coerceIn(0, maxOf(0, dm.heightPixels - dp(200)))
            r.addView(pn, lp)
        } else if (one != 0) {
            val w = (sw * 0.82f).toInt()
            val g = if (one == 1) Gravity.START else Gravity.END
            r.addView(pn, FrameLayout.LayoutParams(w, -2, Gravity.BOTTOM or g))
            val sg = if (one == 1) Gravity.END else Gravity.START
            r.addView(sideStrip(one), FrameLayout.LayoutParams(sw - w, bodyHeight() + dp(44), Gravity.BOTTOM or sg))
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
                    MotionEvent.ACTION_UP -> { prefs.put("fx", lp.leftMargin); prefs.put("fy", lp.topMargin) }
                }
            }
            true
        }
        attachResize(l, true)
        attachResize(r, false)
        return h
    }

    private fun attachResize(v: View, leftCorner: Boolean) {
        var rx = 0f; var ry = 0f; var w0 = 0; var h0 = 0; var l0 = 0
        v.setOnTouchListener { _, e ->
            val pn = panel
            val bd = body
            if (pn != null && bd != null) {
                val lp = pn.layoutParams as FrameLayout.LayoutParams
                val minW = (dm.widthPixels * 0.45f).toInt()
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { rx = e.rawX; ry = e.rawY; w0 = lp.width; h0 = bd.layoutParams.height; l0 = lp.leftMargin }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - rx
                        val dy = e.rawY - ry
                        if (leftCorner) {
                            val nw = (w0 - dx).toInt().coerceIn(minW, dm.widthPixels)
                            lp.width = nw
                            lp.leftMargin = (l0 + w0 - nw).coerceIn(0, maxOf(0, dm.widthPixels - nw))
                        } else {
                            lp.width = (w0 + dx).toInt().coerceIn(minW, maxOf(minW, dm.widthPixels - lp.leftMargin))
                        }
                        val bl = bd.layoutParams
                        bl.height = (h0 + dy).toInt().coerceIn(dp(120), (dm.heightPixels * 0.6f).toInt())
                        bd.layoutParams = bl
                        pn.layoutParams = lp
                    }
                    MotionEvent.ACTION_UP -> {
                        prefs.put("fw", lp.width); prefs.put("fx", lp.leftMargin); prefs.put("fh", bd.layoutParams.height)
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
            lp.setMargins(dp(6), dp(6), dp(6), dp(6))
            s.addView(f, lp)
        }
        btn(if (one == 1) Icons.RIGHT else Icons.LEFT) { prefs.put("onehand", if (one == 1) 2 else 1); setInputView(build()) }
        btn(Icons.RESIZE) { prefs.put("onehand", 0); setInputView(build()) }
        return s
    }

    private fun renderBody() {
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
        k.sym = tapState == 1 && page == 0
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
            "clip" -> { clipSelMode = false; clipSel.clear(); viewMode = 1; renderBody() }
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
        val menuBtn = IconView(this, if (viewMode == 0) Icons.GRID else Icons.KBD, pal.text, 0, 0.26f)
        menuBtn.setOnClickListener {
            selMode = false; selAnchor = -1
            viewMode = if (viewMode == 0) 2 else 0
            renderBody()
        }
        b.addView(menuBtn, ll(dp(52), -1))
        if (sugg.size == 3 && viewMode == 0) {   // the suggestion bar is always on
            sugg.forEachIndexed { i, s ->
                val tv = TextView(this)
                tv.text = s
                tv.setTextColor(pal.text)
                tv.textSize = 16f
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                if (i == 1) tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
                if (s.isNotEmpty()) {
                    tv.setOnClickListener { pick(s) }
                    tv.setOnLongClickListener {
                        if (dict.forget(s)) { toast("Forgot \"$s\""); sugg = emptyList(); refreshSugg() }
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
            val shotW = if (su != null) dp(52) else 0
            val ct = freshText()
            if (su != null || ct != null) b.addView(View(this), ll(0, -1, 1f))   // chips sit in the middle of the bar
            if (ct != null) {
                val tv = TextView(this)
                val one = ct.data.replace('\n', ' ')
                tv.text = one.take(60)
                tv.textSize = 13f
                tv.setTextColor(pal.text)
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                tv.ellipsize = TextUtils.TruncateAt.END
                tv.maxWidth = (area - shotW - dp(12)).coerceAtLeast(dp(60))
                tv.background = rr(pal.key, 16f)
                tv.setPadding(dp(10), 0, dp(10), 0)
                tv.setOnClickListener { chipUsedTs = ct.ts; typeRaw(ct.data) }
                val lp = ll(-2, -1)
                lp.setMargins(dp(3), dp(6), dp(3), dp(6))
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
                val lp = ll(dp(48), -1)
                lp.setMargins(dp(3), dp(4), dp(3), dp(4))
                b.addView(iv, lp)
                chips++
            }
            if (chips > 0) b.addView(View(this), ll(0, -1, 1f))
        }
        if (chips == 0) {
            prefs.order().forEach { id ->
                if (prefs.opt("tb", id) && !(id == "resize" && prefs.floating)) {
                    val v = IconView(this, ICON[id] ?: Icons.GRID, pal.text, 0, 0.27f)
                    v.setOnClickListener { runOpt(id) }
                    b.addView(v, ll(0, -1, 1f))
                }
            }
        }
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
        menu?.dismiss()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = rr(pal.pop, 18f)
        col.setPadding(dp(6), dp(6), dp(6), dp(6))
        fun item(t: String, on: Boolean, a: () -> Unit) {
            val tv = TextView(this)
            tv.text = (if (on) "✓  " else "     ") + t
            tv.textSize = 16f
            tv.setTextColor(pal.text)
            tv.setPadding(dp(16), dp(12), dp(16), dp(12))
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
    private fun mgn(l: LinearLayout.LayoutParams, m: Int = 3): LinearLayout.LayoutParams {
        l.setMargins(dp(m), dp(m), dp(m), dp(m))
        return l
    }

    private val SHORT = mapOf(
        "voice" to "Voice", "edit" to "Select", "clip" to "Clipboard", "float" to "Floating", "onehand" to "One-hand",
        "theme" to "Theme", "resize" to "Resize", "emoji" to "Emoji", "keymap" to "Key map", "settings" to "Settings"
    )

    private fun iconTile(icon: Int, label: String, bg: Int = pal.key, tint: Int = pal.text): LinearLayout {
        val t = LinearLayout(this)
        t.orientation = LinearLayout.VERTICAL
        t.gravity = Gravity.CENTER
        t.background = rr(bg)
        t.addView(IconView(this, icon, tint, 0, 0.3f), ll(dp(34), dp(26)))
        val tv = TextView(this)
        tv.text = label
        tv.textSize = 10.5f
        tv.setTextColor(tint)
        tv.gravity = Gravity.CENTER
        tv.setSingleLine()
        t.addView(tv, ll(-2, -2))
        return t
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
        col.setPadding(dp(24), dp(6), dp(24), dp(6))
        val ids = OPTS.map { it.first }.filter { prefs.opt("mn", it) && !(it == "resize" && prefs.floating) }
        val n = ids.size
        val rows = if (n <= 3) 1 else if (n <= 8) 2 else 3
        val per = if (n == 0) 1 else (n + rows - 1) / rows
        val tileW = ((panelW() - dp(48)) / per - dp(10)).coerceIn(dp(60), dp(104))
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
                val t = iconTile(ICON[id] ?: Icons.GRID, label)
                t.setOnClickListener { runOpt(id) }
                row.addView(t, mgn(ll(tileW, -1), 4))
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

    // up / down by logical line; on the first or last line it goes to the start or end of the text
    private fun moveLine(dir: Int, select: Boolean) {
        val ic = currentInputConnection ?: return
        try {
            val anchor0 = selA
            val pos0 = if (select) selB else if (selA != selB) (if (dir < 0) minOf(selA, selB) else maxOf(selA, selB)) else selA
            ic.setSelection(pos0, pos0)
            val before = ic.getTextBeforeCursor(5000, 0)?.toString() ?: return
            val after = ic.getTextAfterCursor(5000, 0)?.toString() ?: return
            val ls = before.lastIndexOf('\n') + 1
            val col = before.length - ls
            val base = pos0 - before.length
            val newPos: Int
            if (dir < 0) {
                if (ls == 0) newPos = base
                else {
                    val pe = ls - 1
                    val ps = before.lastIndexOf('\n', pe - 1) + 1
                    newPos = base + ps + minOf(col, pe - ps)
                }
            } else {
                val nl = after.indexOf('\n')
                if (nl < 0) newPos = pos0 + after.length
                else {
                    val ns = nl + 1
                    val ne = after.indexOf('\n', ns).let { if (it < 0) after.length else it }
                    newPos = pos0 + ns + minOf(col, ne - ns)
                }
            }
            val p = maxOf(0, newPos)
            ic.setSelection(if (select) anchor0 else p, p)
        } catch (e: Exception) {
        }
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

    private fun editView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        val tip = TextView(this)
        tip.text = "Hold an arrow to jump:  ← line start   → line end   ↑ text start   ↓ text end"
        tip.textSize = 11f
        tip.setTextColor(pal.text)
        tip.setPadding(dp(14), dp(4), dp(14), dp(2))
        col.addView(tip, ll(-1, -2))

        val left = arrowTile(Icons.LEFT, { moveBy(-1, selMode) }) { moveTo(lineStart()) }
        val right = arrowTile(Icons.RIGHT, { moveBy(1, selMode) }) { moveTo(lineEnd()) }
        val up = arrowTile(Icons.UP, { moveLine(-1, selMode) }) { moveTo(0) }
        val down = arrowTile(Icons.DOWN, { moveLine(1, selMode) }) { moveTo(docEnd()) }
        val sel = if (selMode) textTile("Select", pal.accent, onColor(pal.accent)) else textTile("Select")
        sel.setOnClickListener {
            selMode = !selMode
            selAnchor = if (selMode) minOf(selA, selB) else -1
            renderBody()
        }
        val mid = LinearLayout(this)
        mid.orientation = LinearLayout.VERTICAL
        mid.addView(up, mgn(ll(-1, 0, 1f))); mid.addView(sel, mgn(ll(-1, 0, 1f))); mid.addView(down, mgn(ll(-1, 0, 1f)))

        val ra = LinearLayout(this)
        ra.orientation = LinearLayout.VERTICAL
        fun line(vararg v: Pair<View, Float>) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            v.forEach { r.addView(it.first, mgn(ll(0, -1, it.second))) }
            ra.addView(r, ll(-1, 0, 1f))
        }
        val sa = textTile("Select all", pal.special, pal.specialFg); sa.setOnClickListener { selectAll() }
        val cp = textTile("Copy", pal.special, pal.specialFg); cp.setOnClickListener { doCopy(false) }
        val ct = textTile("Cut", pal.special, pal.specialFg); ct.setOnClickListener { doCopy(true) }
        val ps = textTile("Paste", pal.special, pal.specialFg); ps.setOnClickListener { doPaste() }
        val bk = iconOnly(Icons.DEL, pal.special, pal.specialFg); rep(bk) { onDelete() }
        line(Pair(sa, 1f), Pair(bk, 0.55f))
        line(Pair(cp, 1f), Pair(ct, 1f))
        line(Pair(ps, 1f))

        val main = LinearLayout(this)
        main.orientation = LinearLayout.HORIZONTAL
        main.addView(left, mgn(ll(0, -1, 1f))); main.addView(mid, ll(0, -1, 1f)); main.addView(right, mgn(ll(0, -1, 1f)))
        main.addView(ra, ll(0, -1, 1.5f))
        col.addView(main, ll(-1, 0, 1f))
        return col
    }

    // ---- emoji: one plain plate (no names) with a cross to close it
    private fun emojiView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.addView(View(this), ll(0, -1, 1f))
        val x = IconView(this, Icons.CLOSE, pal.text, 0, 0.3f)
        x.setOnClickListener { viewMode = 0; renderBody() }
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

    // ---- hold actions on z x c v y (only after Shift was tapped) and the 0 key
    override fun onHold(action: Int) {
        swipeBest = null
        flushAvro()
        val ic = currentInputConnection ?: return
        when (action) {
            1 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            2 -> doCopy(false)
            3 -> doPaste()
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
        Store.read(this).forEach { if (it.pin || now - it.ts <= sixHours()) clips.add(it) }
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
    private fun scheduleBackup() {
        rh.removeCallbacks(backupRun)
        rh.postDelayed(backupRun, 800)
    }

    private fun autoBackup() {
        Thread { try { Backup.sync(this) } catch (e: Throwable) { } }.start()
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
        clips.add(0, Clip(System.currentTimeMillis(), true, 1, path))
        saveClips()
        renderBody()
    }

    // popup menu BESIDE the pressed item (never on top of it): Paste / Pin / Delete / Select
    private fun itemMenu(anchor: View, pinned: Boolean, onPaste: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit, onSelect: (() -> Unit)?) {
        try { menu?.dismiss() } catch (e: Exception) { }
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val roomRight = dm.widthPixels - (loc[0] + anchor.width)
        val roomLeft = loc[0]
        val right = roomRight >= roomLeft
        val w = ((if (right) roomRight else roomLeft) - dp(6)).coerceIn(dp(130), dp(180))
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = rr(pal.pop, 18f)
        col.setPadding(dp(8), dp(8), dp(8), dp(8))
        fun item(t: String, a: () -> Unit) {
            val tv = TextView(this)
            tv.text = t
            tv.textSize = 16f
            tv.setTextColor(pal.text)
            tv.setPadding(dp(16), dp(10), dp(16), dp(10))
            tv.setOnClickListener { try { menu?.dismiss() } catch (e: Exception) { }; a() }
            col.addView(tv, ll(-1, -2))
        }
        item("Paste") { onPaste() }
        item(if (pinned) "Unpin" else "Pin") { onPin() }
        item("Delete") { onDelete() }
        if (onSelect != null) item("Select") { onSelect() }
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.AT_MOST))
        val h = col.measuredHeight
        val x = if (right) loc[0] + anchor.width + dp(4) else (loc[0] - w - dp(4)).coerceAtLeast(0)
        val y = (loc[1] + anchor.height / 2 - h / 2).coerceAtLeast(0)
        val p = PopupWindow(col, w, h)
        p.isOutsideTouchable = true
        p.setBackgroundDrawable(ColorDrawable(0))
        try { p.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y) } catch (e: Exception) { return }
        menu = p
    }

    private fun toggleSel(c: Clip) {
        if (!clipSel.remove(c)) clipSel.add(c)
        renderBody()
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
        val marked = c != null && c in clipSel
        val f = FrameLayout(this)
        f.background = rr(if (marked) pal.hi else if (pinned) pal.accent else pal.key, 10f)
        val iv = ImageView(this)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setPadding(dp(2), dp(2), dp(2), dp(2))
        loadThumb(src, pinned, iv)
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        if (pinned) {
            val pin = IconView(this, Icons.PIN_ON, pal.accent, pal.pop, 0.34f)
            val pl = FrameLayout.LayoutParams(dp(28), dp(28))
            pl.gravity = Gravity.TOP or Gravity.END
            f.addView(pin, pl)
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

    // the text of a card scrolls inside the card itself; a drag never counts as a tap
    private fun card(c: Clip): View {
        val marked = c in clipSel
        val f = LinearLayout(this)
        f.orientation = LinearLayout.HORIZONTAL
        f.background = rr(if (marked) pal.hi else if (c.pin) pal.special else pal.key)
        val fg = if (marked) onColor(pal.hi) else if (c.pin) pal.specialFg else pal.text
        val tv = TextView(this)
        tv.text = c.data.take(20000)
        tv.maxLines = 3
        tv.textSize = 13f
        tv.setTextColor(fg)
        tv.setPadding(dp(10), dp(8), dp(8), dp(8))
        tv.movementMethod = ScrollingMovementMethod.getInstance()
        tv.isVerticalScrollBarEnabled = true
        f.addView(tv, ll(0, -2, 1f))
        if (c.pin) f.addView(IconView(this, Icons.PIN_ON, fg, 0, 0.34f), ll(dp(30), dp(30)))
        val paste = { viewMode = 0; renderBody(); typeRaw(c.data) }
        var moved = false
        var downY = 0f
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        tv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moved = false; downY = e.y
                    if (v.canScrollVertically(1) || v.canScrollVertically(-1)) v.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (Math.abs(e.y - downY) > slop) moved = true
            }
            false
        }
        val tap = { if (!moved) { if (clipSelMode) toggleSel(c) else paste() } }
        val hold = {
            if (!moved && !clipSelMode) itemMenu(f, c.pin, onPaste = { paste() }, onPin = { c.pin = !c.pin; saveClips(); renderBody() },
                onDelete = { deleteClip(c); renderBody() }, onSelect = { startSel(c) })
            true
        }
        f.setOnClickListener { tap() }
        f.setOnLongClickListener { hold() }
        tv.setOnClickListener { tap() }
        tv.setOnLongClickListener { hold() }
        return f
    }

    private fun clipBar(texts: List<Clip>): View {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        if (!clipSelMode) {
            r.addView(View(this), ll(0, -1, 1f))
            val b = textTile("Select", pal.key, pal.accent)
            b.setOnClickListener { clipSelMode = true; clipSel.clear(); renderBody() }
            r.addView(b, mgn(ll(dp(84), dp(34)), 4))
            return r
        }
        val n = TextView(this)
        n.text = "${clipSel.size} selected"
        n.textSize = 13f
        n.setTextColor(pal.text)
        n.setPadding(dp(10), 0, dp(4), 0)
        r.addView(n, ll(0, -2, 1f))
        fun act(t: String, bg: Int = pal.special, fg: Int = pal.specialFg, a: () -> Unit) {
            val b = textTile(t, bg, fg)
            b.textSize = 12f
            b.setOnClickListener { a() }
            r.addView(b, mgn(ll(dp(56), dp(34)), 2))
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
        val sv = ScrollView(this)
        sv.setBackgroundColor(pal.bg)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        sv.addView(col)
        val texts = clips.filter { it.kind == 0 }.sortedWith(compareByDescending<Clip> { it.pin }.thenByDescending { it.ts })
        col.addView(clipBar(texts), ll(-1, dp(40)))   // no Clear button: wiping everything in one tap is too risky

        val pinnedImgs = clips.filter { it.kind == 1 }
        val live = if (hasMediaPerm()) recentShots(360, 4).filter { it !in hiddenShots } else emptyList()
        if (pinnedImgs.isNotEmpty() || live.isNotEmpty()) {
            val hs = HorizontalScrollView(this)
            hs.isHorizontalScrollBarEnabled = false
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            hs.addView(row)
            pinnedImgs.forEach { row.addView(thumbCell(it, it.data), mgn(ll(dp(92), dp(92)), 4)) }
            if (!clipSelMode) live.forEach { row.addView(thumbCell(null, it), mgn(ll(dp(92), dp(92)), 4)) }
            col.addView(hs, ll(-1, -2))
        }
        if (!hasMediaPerm()) {
            val a = textTile("Tap to allow screenshots here", pal.key)
            a.setPadding(dp(10), dp(10), dp(10), dp(10))
            a.setOnClickListener {
                startActivity(Intent(this, PermActivity::class.java).putExtra("kind", "media").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            col.addView(a, mgn(ll(-1, dp(44)), 4))
        }
        if (texts.isEmpty()) {
            val e = TextView(this)
            e.text = "Copied text from the last 6 hours shows here. Hold an item for more, or tap Select."
            e.textSize = 13f
            e.setTextColor(pal.text)
            e.setPadding(dp(14), dp(14), dp(14), dp(14))
            col.addView(e)
        }
        var i = 0
        while (i < texts.size) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (j in 0..1) {
                if (i + j < texts.size) r.addView(card(texts[i + j]), mgn(ll(0, -2, 1f), 4))
                else r.addView(View(this), mgn(ll(0, 1, 1f), 4))
            }
            col.addView(r, ll(-1, -2))
            i += 2
        }
        return sv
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
        if (w.length >= 3) dict.learn(w, mode)
    }

    private fun flushAvro() {
        if (buf.isEmpty()) return
        val w = Avro.convert(buf.toString())
        buf.setLength(0)
        currentInputConnection?.commitText(w, 1)
        dict.learn(w, mode)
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
            // Shift tapped on purpose + space = open the clipboard
            if (tapState != 0 && page == 0) { tapState = 0; syncShift(); viewMode = 1; renderBody() } else typeSpace()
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
            if (fixed == null) dict.learn(w, mode)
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
    private fun refreshSugg() {
        var n: List<String> = emptyList()
        if (suggestOk && page == 0) {
            val w = if (mode == Layouts.AVRO) (if (buf.isEmpty()) "" else Avro.convert(buf.toString())) else wordBefore()
            if (w.isNotEmpty() && w.any { it.isLetter() }) n = dict.slots(w, mode != Layouts.EN, mode)
        }
        if (n != sugg) { sugg = n; refreshBar() }
    }

    private fun pick(s: String) {
        val ic = currentInputConnection ?: return
        val sb = swipeBest
        if (sb != null) {
            ic.deleteSurroundingText(sb.length + 1, 0)
            swipeBest = null
            ic.commitText("$s ", 1)
        } else if (mode == Layouts.AVRO) {
            buf.setLength(0)
            ic.commitText("$s ", 1)
        } else {
            val w = wordBefore()
            if (w.isNotEmpty()) ic.deleteSurroundingText(w.length, 0)
            ic.commitText("$s ", 1)
        }
        dict.learn(s, mode)
        fixPending = false
        noFixWord = ""
        tapState = 0
        autoUp = false
        autoCaps()
        sugg = emptyList()
        refreshBar()
    }
}
