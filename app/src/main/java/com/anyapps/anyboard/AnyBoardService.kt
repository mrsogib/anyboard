package com.anyapps.anyboard

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class AnyBoardService : InputMethodService(), KeyboardView.Listener {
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
    private var shift = 0
    private var lastShift = 0L
    private val buf = StringBuilder()
    private var sugg: List<String> = emptyList()
    private var swipeBest: String? = null
    private var suggestOk = true
    private val clips = ArrayList<String>()
    private var viewMode = 0 // 0 keys, 1 clipboard, 2 tray, 3 text editing, 4 resize
    private var selMode = false
    private val rh = android.os.Handler(android.os.Looper.getMainLooper())
    private var menu: PopupWindow? = null

    private val dm get() = resources.displayMetrics
    private fun dp(v: Number) = (v.toFloat() * dm.density).toInt()

    // ---------------------------------------------------------------- lifecycle
    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        dict = Dict.get(this)
        mode = prefs.i("mode", 0)
        loadClips()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.addPrimaryClipChangedListener {
            try {
                val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                if (t != null) addClip(t)
            } catch (e: Exception) {
            }
        }
    }

    override fun onCreateInputView(): View = build()

    override fun onEvaluateFullscreenMode() = false

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        buf.setLength(0)
        swipeBest = null
        viewMode = 0
        selMode = false
        shift = 0
        loadClips()
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val v = info.inputType and InputType.TYPE_MASK_VARIATION
        suggestOk = cls == InputType.TYPE_CLASS_TEXT &&
            v != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
            v != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
            v != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD &&
            v != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
            v != InputType.TYPE_TEXT_VARIATION_URI
        page = if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE) 1 else 0
        if (!restarting) setInputView(build()) else { renderBody(); applyLayout() }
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
        menu?.dismiss()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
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

    // ---------------------------------------------------------------- view building
    private fun makePal(): Pal {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return if (night && prefs.amoled)
            Pal(0xFF000000.toInt(), 0xFF1B1B1B.toInt(), 0xFF0E0E0E.toInt(), 0xFFEDEDED.toInt(), 0xFF8AB4F8.toInt(), 0xFF3A3A3A.toInt(), 0xFF2A2A2A.toInt())
        else if (night)
            Pal(0xFF202124.toInt(), 0xFF3C4043.toInt(), 0xFF2D2F31.toInt(), 0xFFE8EAED.toInt(), 0xFF8AB4F8.toInt(), 0xFF5F6368.toInt(), 0xFF4A4D51.toInt())
        else
            Pal(0xFFECEFF1.toInt(), 0xFFFFFFFF.toInt(), 0xFFD5DAE0.toInt(), 0xFF202124.toInt(), 0xFF1A73E8.toInt(), 0xFFC8CDD3.toInt(), 0xFFF5F5F5.toInt())
    }

    private fun floatW() = prefs.i("fw", (dm.widthPixels * 0.72f).toInt())
        .coerceIn((dm.widthPixels * 0.45f).toInt(), dm.widthPixels)

    private fun bodyHeight(wPx: Int?): Int {
        val rows = if (prefs.numRow) 5 else 4
        var rh = dp(50) * prefs.height / 100f
        if (dm.heightPixels < dm.widthPixels) rh *= 0.8f
        val scale = if (wPx == null) 1f else wPx.toFloat() / dm.widthPixels
        return (rows * rh * scale).toInt()
    }

    private fun build(): View {
        pal = makePal()
        val sw = dm.widthPixels
        val floating = prefs.floating
        val one = if (floating) 0 else prefs.oneHand
        val k = KeyboardView(this)
        k.listener = this
        k.pal = pal
        k.previewOn = prefs.preview
        k.vibrateOn = prefs.vibrate
        k.soundOn = prefs.sound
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
        if (floating) pn.addView(handleBar(), LinearLayout.LayoutParams(-1, dp(26)))
        pn.addView(b, LinearLayout.LayoutParams(-1, dp(42)))
        pn.addView(bd, LinearLayout.LayoutParams(-1, bodyHeight(if (floating) floatW() else null)))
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
            r.addView(sideStrip(one), FrameLayout.LayoutParams(sw - w, bodyHeight(null) + dp(42), Gravity.BOTTOM or sg))
        } else {
            r.addView(pn, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        renderBody()
        applyLayout()
        refreshBar()
        return r
    }

    private fun handleBar(): View {
        val h = LinearLayout(this)
        h.orientation = LinearLayout.HORIZONTAL
        h.setBackgroundColor(pal.special)
        h.gravity = Gravity.CENTER_VERTICAL
        fun tv(t: String, size: Float): TextView {
            val v = TextView(this)
            v.text = t
            v.setTextColor(pal.text)
            v.gravity = Gravity.CENTER
            v.textSize = size
            return v
        }
        val drag = tv("≡  AnyBoard", 12f)
        val rs = tv("⤢", 16f)
        val x = tv("✕", 14f)
        h.addView(drag, LinearLayout.LayoutParams(0, -1, 1f))
        h.addView(rs, LinearLayout.LayoutParams(dp(48), -1))
        h.addView(x, LinearLayout.LayoutParams(dp(48), -1))
        x.setOnClickListener { prefs.put("float", false); setInputView(build()) }

        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        drag.setOnTouchListener { _, e ->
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
        var rx = 0f; var w0 = 0
        rs.setOnTouchListener { _, e ->
            val pn = panel
            val bd = body
            if (pn != null && bd != null) {
                val lp = pn.layoutParams as FrameLayout.LayoutParams
                val minW = (dm.widthPixels * 0.45f).toInt()
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { rx = e.rawX; w0 = lp.width }
                    MotionEvent.ACTION_MOVE -> {
                        val nw = (w0 + e.rawX - rx).toInt().coerceIn(minW, maxOf(minW, dm.widthPixels - lp.leftMargin))
                        lp.width = nw
                        pn.layoutParams = lp
                        val bl = bd.layoutParams
                        bl.height = bodyHeight(nw)
                        bd.layoutParams = bl
                    }
                    MotionEvent.ACTION_UP -> prefs.put("fw", lp.width)
                }
            }
            true
        }
        return h
    }

    private fun sideStrip(one: Int): View {
        val s = LinearLayout(this)
        s.orientation = LinearLayout.VERTICAL
        s.setBackgroundColor(pal.bg)
        s.gravity = Gravity.CENTER
        fun btn(t: String, a: () -> Unit) {
            val v = TextView(this)
            v.text = t
            v.textSize = 20f
            v.setTextColor(pal.text)
            v.gravity = Gravity.CENTER
            v.setBackgroundColor(pal.key)
            v.setOnClickListener { a() }
            val lp = LinearLayout.LayoutParams(-1, dp(56))
            lp.setMargins(dp(6), dp(6), dp(6), dp(6))
            s.addView(v, lp)
        }
        btn(if (one == 1) "⇥" else "⇤") { prefs.put("onehand", if (one == 1) 2 else 1); setInputView(build()) }
        btn("⤢") { prefs.put("onehand", 0); setInputView(build()) }
        return s
    }

    private fun renderBody() {
        val bd = body ?: return
        val k = kv ?: return
        bd.removeAllViews()
        val v: View = when (viewMode) {
            1 -> clipView()
            2 -> trayView()
            3 -> editView()
            4 -> resizeView()
            else -> k
        }
        bd.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    private fun applyLayout() {
        val k = kv ?: return
        k.swipeOn = prefs.swipe && mode == Layouts.EN && page == 0
        k.shift = if (page == 0) shift else 0
        k.setRows(Layouts.build(mode, page, prefs.numRow))
    }

    private fun refreshBar() {
        val b = bar ?: return
        b.removeAllViews()
        fun cell(t: String, w: Float, a: () -> Unit) {
            val tv = TextView(this)
            tv.text = t
            tv.setTextColor(pal.text)
            tv.textSize = if (w == 0f) 20f else 15f
            tv.gravity = Gravity.CENTER
            tv.setSingleLine()
            tv.setOnClickListener { a() }
            b.addView(tv, LinearLayout.LayoutParams(if (w == 0f) dp(46) else 0, -1, w))
        }
        cell("≡", 0f) { viewMode = if (viewMode == 2) 0 else 2; renderBody() }
        if (prefs.suggest && sugg.isNotEmpty()) {
            sugg.take(3).forEach { s -> cell(s, 1f) { pick(s) } }
        } else {
            cell("Edit", 1f) { viewMode = 3; renderBody() }
            cell("Float", 1f) { toggleFloat() }
            cell("Clip", 1f) { toggleClip() }
            cell("Voice", 1f) { startVoice() }
        }
    }

    // ---------------------------------------------------------------- toolbar actions
    private fun toggleClip() { viewMode = if (viewMode == 1) 0 else 1; renderBody() }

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

    private fun startVoice() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val cands = ArrayList<Pair<InputMethodInfo, InputMethodSubtype>>()
            imm.shortcutInputMethodsAndSubtypes.forEach { (i, l) -> l.forEach { cands.add(Pair(i, it)) } }
            for (info in imm.enabledInputMethodList) {
                for (st in imm.getEnabledInputMethodSubtypeList(info, true)) cands.add(Pair(info, st))
            }
            val c = cands.firstOrNull { it.first.packageName != packageName && it.second.mode.equals("voice", true) }
            if (c != null) {
                if (Build.VERSION.SDK_INT >= 28) switchInputMethod(c.first.id, c.second)
                else imm.setInputMethodAndSubtype(window.window!!.attributes.token, c.first.id, c.second)
                return
            }
        } catch (e: Exception) {
        }
        Toast.makeText(this, "No voice typing keyboard found. Enable one in system keyboard settings.", Toast.LENGTH_LONG).show()
    }

    private fun setMode(m: Int) {
        flushAvro()
        mode = m
        prefs.put("mode", m)
        page = 0
        shift = 0
        applyLayout()
        autoCaps()
        refreshSugg()
    }

    override fun onSpaceHold() {
        val k = kv ?: return
        menu?.dismiss()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.pop)
        fun item(t: String, a: () -> Unit) {
            val tv = TextView(this)
            tv.text = t
            tv.textSize = 16f
            tv.setTextColor(pal.text)
            tv.setPadding(dp(18), dp(12), dp(18), dp(12))
            tv.setOnClickListener { menu?.dismiss(); a() }
            col.addView(tv, LinearLayout.LayoutParams(-1, -2))
        }
        fun mark(m: Int) = if (mode == m) "✓ " else "    "
        item(mark(0) + "English") { setMode(0) }
        item(mark(1) + "বাংলা · বিজয় (Bijoy)") { setMode(1) }
        item(mark(2) + "বাংলা · অভ্র (Avro)") { setMode(2) }
        item((if (prefs.floating) "✓ " else "    ") + "Floating keyboard") { toggleFloat() }
        item("    Clipboard") { viewMode = 1; renderBody() }
        item("    One-handed: " + listOf("off", "left", "right")[prefs.oneHand]) { cycleOne() }
        item("    Settings") { openSettings() }
        val w = dp(260)
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val h = col.measuredHeight
        val loc = IntArray(2)
        k.getLocationInWindow(loc)
        val p = PopupWindow(col, w, h)
        p.isOutsideTouchable = true
        p.setBackgroundDrawable(ColorDrawable(pal.pop))
        p.showAtLocation(k, Gravity.NO_GRAVITY, (dm.widthPixels - w) / 2, maxOf(0, loc[1] - h + dp(10)))
        menu = p
    }

    // ---------------------------------------------------------------- panels
    private fun sendKey(code: Int, meta: Int = 0) {
        val ic = currentInputConnection ?: return
        val t = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
    }

    override fun onHold(action: Int) {
        swipeBest = null
        flushAvro()
        val ic = currentInputConnection ?: return
        when (action) {
            1 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            2 -> ic.performContextMenuAction(android.R.id.copy)
            3 -> ic.performContextMenuAction(android.R.id.paste)
        }
        refreshSugg()
    }

    private fun header(title: String): LinearLayout {
        val h = LinearLayout(this)
        h.orientation = LinearLayout.HORIZONTAL
        h.gravity = Gravity.CENTER_VERTICAL
        val back = TextView(this)
        back.text = "◀"
        back.textSize = 18f
        back.setTextColor(pal.text)
        back.gravity = Gravity.CENTER
        back.setOnClickListener { viewMode = 0; renderBody() }
        h.addView(back, LinearLayout.LayoutParams(dp(52), -1))
        val t = TextView(this)
        t.text = title
        t.textSize = 16f
        t.setTextColor(pal.text)
        h.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        return h
    }

    private fun tile(txt: String, sub: String? = null, bg: Int = pal.key, on: (() -> Unit)? = null): TextView {
        val v = TextView(this)
        v.text = if (sub != null) "$txt\n$sub" else txt
        v.setTextColor(pal.text)
        v.textSize = 15f
        v.gravity = Gravity.CENTER
        v.setBackgroundColor(bg)
        if (on != null) v.setOnClickListener { on() }
        return v
    }

    private fun hlp(w: Float): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(0, -1, w)
        l.setMargins(dp(3), dp(3), dp(3), dp(3))
        return l
    }

    private fun vlp(): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(-1, 0, 1f)
        l.setMargins(dp(3), dp(3), dp(3), dp(3))
        return l
    }

    // button that fires on press and repeats while held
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

    private fun trayView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header("More"), LinearLayout.LayoutParams(-1, dp(40)))
        fun row(vararg ts: TextView) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            ts.forEach { r.addView(it, hlp(1f)) }
            col.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        row(
            tile("Theme", if (prefs.amoled) "AMOLED black" else "System") { prefs.put("amoled", !prefs.amoled); setInputView(build()) },
            tile("One-handed", listOf("off", "left", "right")[prefs.oneHand]) { cycleOne() }
        )
        row(
            tile("Resize", "keyboard height") { viewMode = 4; renderBody() },
            tile("Settings") { openSettings() }
        )
        return col
    }

    private fun resizeView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header("Resize"), LinearLayout.LayoutParams(-1, dp(40)))
        fun step(d: Int) {
            prefs.put("height", (prefs.height + d).coerceIn(70, 130))
            val bd = body ?: return
            val l = bd.layoutParams
            l.height = bodyHeight(if (prefs.floating) floatW() else null)
            bd.layoutParams = l
        }
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.addView(tile("Shorter") { step(-5) }, hlp(1f))
        r.addView(tile("Taller") { step(5) }, hlp(1f))
        val done = tile("Done", null, pal.accent) { viewMode = 0; renderBody() }
        done.setTextColor(pal.bg)
        r.addView(done, hlp(1f))
        col.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    private fun editView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header("Text editing"), LinearLayout.LayoutParams(-1, dp(40)))
        fun meta() = if (selMode) KeyEvent.META_SHIFT_ON else 0
        fun mv(code: Int, extra: Int = 0) { flushAvro(); sendKey(code, meta() or extra) }
        fun ctx(id: Int) { flushAvro(); currentInputConnection?.performContextMenuAction(id) }

        val main = LinearLayout(this)
        main.orientation = LinearLayout.HORIZONTAL
        val left = tile("←")
        rep(left) { mv(KeyEvent.KEYCODE_DPAD_LEFT) }
        val right = tile("→")
        rep(right) { mv(KeyEvent.KEYCODE_DPAD_RIGHT) }
        val up = tile("↑")
        rep(up) { mv(KeyEvent.KEYCODE_DPAD_UP) }
        val down = tile("↓")
        rep(down) { mv(KeyEvent.KEYCODE_DPAD_DOWN) }
        val sel = tile("Select", null, if (selMode) pal.accent else pal.key)
        if (selMode) sel.setTextColor(pal.bg)
        sel.setOnClickListener { selMode = !selMode; renderBody() }
        val mid = LinearLayout(this)
        mid.orientation = LinearLayout.VERTICAL
        mid.addView(up, vlp()); mid.addView(sel, vlp()); mid.addView(down, vlp())
        val acts = LinearLayout(this)
        acts.orientation = LinearLayout.VERTICAL
        acts.addView(tile("Select all", null, pal.special) { ctx(android.R.id.selectAll) }, vlp())
        acts.addView(tile("Copy", null, pal.special) { ctx(android.R.id.copy) }, vlp())
        acts.addView(tile("Paste", null, pal.special) { ctx(android.R.id.paste) }, vlp())
        main.addView(left, hlp(1f)); main.addView(mid, hlp(1f)); main.addView(right, hlp(1f)); main.addView(acts, hlp(1.2f))
        col.addView(main, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.HORIZONTAL
        val b1 = tile("|< Line"); b1.textSize = 12f
        b1.setOnClickListener { mv(KeyEvent.KEYCODE_MOVE_HOME) }
        val b2 = tile("Line >|"); b2.textSize = 12f
        b2.setOnClickListener { mv(KeyEvent.KEYCODE_MOVE_END) }
        val b3 = tile("|< All"); b3.textSize = 12f
        b3.setOnClickListener { mv(KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.META_CTRL_ON) }
        val b4 = tile("All >|"); b4.textSize = 12f
        b4.setOnClickListener { mv(KeyEvent.KEYCODE_MOVE_END, KeyEvent.META_CTRL_ON) }
        val bk = tile("⌫", null, pal.special)
        rep(bk) { onDelete() }
        bottom.addView(b1, hlp(1f)); bottom.addView(b2, hlp(1f)); bottom.addView(b3, hlp(1f)); bottom.addView(b4, hlp(1f)); bottom.addView(bk, hlp(1f))
        col.addView(bottom, LinearLayout.LayoutParams(-1, dp(46)))
        return col
    }

    // ---------------------------------------------------------------- clipboard
    private fun loadClips() {
        clips.clear()
        prefs.s("clips", "").split('\u0001').filter { it.isNotEmpty() }.forEach { clips.add(it) }
    }

    private fun saveClips() = prefs.put("clips", clips.joinToString("\u0001"))

    private fun addClip(t: String) {
        if (t.isBlank() || t.length > 2000) return
        clips.remove(t)
        clips.add(0, t)
        while (clips.size > 30) clips.removeAt(clips.size - 1)
        saveClips()
    }

    private fun clipView(): View {
        val sv = ScrollView(this)
        sv.setBackgroundColor(pal.bg)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        sv.addView(col)
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        fun t(txt: String, w: Float, a: () -> Unit): TextView {
            val tv = TextView(this)
            tv.text = txt
            tv.setTextColor(pal.text)
            tv.textSize = 15f
            tv.setPadding(dp(14), dp(12), dp(14), dp(12))
            tv.setOnClickListener { a() }
            head.addView(tv, LinearLayout.LayoutParams(-2, -2, w))
            return tv
        }
        t("◀ Back", 0f) { viewMode = 0; renderBody() }
        t("Clipboard", 1f) { }.gravity = Gravity.CENTER
        t("Clear all", 0f) { clips.clear(); saveClips(); renderBody() }
        col.addView(head)
        if (clips.isEmpty()) {
            val e = TextView(this)
            e.text = "Nothing copied yet"
            e.setTextColor(pal.text)
            e.setPadding(dp(14), dp(14), dp(14), dp(14))
            col.addView(e)
        }
        clips.toList().forEach { c ->
            val tv = TextView(this)
            tv.text = c
            tv.maxLines = 2
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setTextColor(pal.text)
            tv.setBackgroundColor(pal.key)
            tv.setPadding(dp(14), dp(10), dp(14), dp(10))
            tv.setOnClickListener { viewMode = 0; renderBody(); typeRaw(c) }
            tv.setOnLongClickListener { clips.remove(c); saveClips(); renderBody(); true }
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(8), dp(3), dp(8), dp(3))
            col.addView(tv, lp)
        }
        return sv
    }

    private fun typeRaw(t: String) {
        flushAvro()
        currentInputConnection?.commitText(t, 1)
        refreshSugg()
    }

    // ---------------------------------------------------------------- typing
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
        if (w.length >= 2) dict.learn(w)
    }

    private fun flushAvro() {
        if (buf.isEmpty()) return
        val w = Avro.convert(buf.toString())
        buf.setLength(0)
        currentInputConnection?.commitText(w, 1)
        dict.learn(w)
    }

    private fun afterType(auto: Boolean) {
        if (shift == 1) { shift = 0; kv?.shift = 0; kv?.invalidate() }
        if (auto) autoCaps()
        refreshSugg()
    }

    private fun autoCaps() {
        if (mode != Layouts.EN || page != 0 || shift == 2) return
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo ?: return
        val want = if (ic.getCursorCapsMode(ei.inputType) != 0) 1 else 0
        if (shift != want) { shift = want; kv?.shift = shift; kv?.invalidate() }
    }

    override fun onKey(k: Key, text: String) {
        swipeBest = null
        if (k.type == T_SPACE) typeSpace() else typeText(text)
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
        ic.commitText(t, 1)
        afterType(true)
    }

    private fun typeSpace() {
        val ic = currentInputConnection ?: return
        if (mode == Layouts.AVRO && buf.isNotEmpty()) {
            val w = Avro.convert(buf.toString())
            buf.setLength(0)
            ic.commitText("$w ", 1)
            dict.learn(w)
        } else {
            learnPrev()
            ic.commitText(" ", 1)
        }
        afterType(true)
    }

    override fun onAction(k: Key) {
        swipeBest = null
        when (k.type) {
            T_SHIFT -> {
                val now = SystemClock.uptimeMillis()
                shift = if (shift == 0) 1 else if (shift == 1 && now - lastShift < 350) 2 else 0
                lastShift = now
                kv?.shift = shift
                kv?.invalidate()
            }
            T_SYM -> { flushAvro(); page = 1; applyLayout(); refreshSugg() }
            T_ABC -> { page = 0; applyLayout(); refreshSugg() }
            T_PAGE -> { page = if (page == 1) 2 else 1; applyLayout() }
            T_ENTER -> enter()
        }
    }

    private fun enter() {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo ?: return
        flushAvro()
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

    override fun onCursor(dir: Int) {
        flushAvro()
        val ic = currentInputConnection ?: return
        val code = if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        val meta = if (shift != 0) KeyEvent.META_SHIFT_ON else 0
        val t = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
        refreshSugg()
    }

    override fun onSwipe(seq: String) {
        val ic = currentInputConnection ?: return
        val c = dict.swipe(seq.lowercase())
        if (c.isEmpty()) return
        val cap = shift != 0
        fun cs(s: String) = if (cap) s.replaceFirstChar { it.uppercase() } else s
        val w = cs(c[0])
        val b = ic.getTextBeforeCursor(1, 0)
        val pre = if (!b.isNullOrEmpty() && (b[0].isLetterOrDigit() || ".,!?;:".indexOf(b[0]) >= 0)) " " else ""
        ic.commitText("$pre$w ", 1)
        swipeBest = w
        if (shift == 1) { shift = 0; kv?.shift = 0; kv?.invalidate() }
        autoCaps()
        sugg = c.map { cs(it) }.take(3)
        refreshBar()
    }

    // ---------------------------------------------------------------- suggestions
    private fun refreshSugg() {
        var n: List<String> = emptyList()
        if (prefs.suggest && suggestOk && page == 0) {
            val w = if (mode == Layouts.AVRO) (if (buf.isEmpty()) "" else Avro.convert(buf.toString())) else wordBefore()
            if (w.isNotEmpty() && w.any { it.isLetter() }) {
                n = (listOf(w) + dict.suggest(w, mode != Layouts.EN)).take(3)
            }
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
        dict.learn(s)
        autoCaps()
        sugg = emptyList()
        refreshBar()
    }
}
