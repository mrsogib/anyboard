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
    private var kmTab = 0
    private var kmTouched = false
    private var emoTab = 0
    private var kmPop: PopupWindow? = null
    private var chipUsedTs = 0L
    private var chipShotUsed: String? = null
    private var shotAt = 0L
    private var shotUri: String? = null
    private val hiddenShots = HashSet<String>()
    private val thumbCache = HashMap<String, android.graphics.Bitmap>()
    private val backupRun = Runnable { autoBackup() }
    private var menu: PopupWindow? = null
    private val rh = Handler(Looper.getMainLooper())

    // voice
    private var sr: SpeechRecognizer? = null
    private var listening = false
    private var voiceOffline = true
    private var voiceMsg = "Tap the mic and speak"
    private var voiceStatusView: TextView? = null
    private var pendingVoice: String? = null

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
        "edit" to Icons.IBEAM, "clip" to Icons.CLIP, "float" to Icons.FLOAT, "voice" to Icons.MIC,
        "onehand" to Icons.ONEHAND, "theme" to Icons.PALETTE, "resize" to Icons.RESIZE, "emoji" to Icons.SMILE,
        "keymap" to Icons.KBD, "settings" to Icons.GEAR
    )

    // ================================================================ lifecycle
    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        dict = Dict.get(this)
        dict.onSaved = { scheduleBackup() }
        mode = prefs.i("mode", 0)
        Backup.restoreOnce(this)
        loadClips()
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
        stopListening()
        dict.save()
        if (instance === this) instance = null
    }

    override fun onCreateInputView(): View = build()

    override fun onEvaluateFullscreenMode() = false

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        buf.setLength(0)
        swipeBest = null
        stopListening()
        viewMode = 0
        selMode = false
        selAnchor = -1
        lock = false
        tapState = 0
        autoUp = false
        selA = info.initialSelStart
        selB = info.initialSelEnd
        loadClips()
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
        val nf = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        val changed = nf != forceNum
        forceNum = nf
        shotAt = 0L
        if (!restarting || changed) setInputView(build()) else { renderBody(); applyLayout() }
        autoCaps()
        sugg = emptyList()
        refreshBar()
        flushPendingVoice()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopListening()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        buf.setLength(0)
        dict.save()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        menu?.dismiss()
        kmPop?.dismiss()
        kmPop = null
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
        if (Build.VERSION.SDK_INT >= 31) try { getColor(id) } catch (e: Exception) { fb } else fb

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(Color.red(a), Color.red(b)) shl 16) or (ch(Color.green(a), Color.green(b)) shl 8) or ch(Color.blue(a), Color.blue(b))
    }

    private fun makePal(): Pal {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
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
        if (night && prefs.amoled) {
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
        return Pal(bg, key, spec, onColor(spec), text, accent, press, pop)
    }

    // ================================================================ view building
    private fun numRowOn() = prefs.numRow || forceNum

    private fun rowsCount() = if (numRowOn()) 5 else 4

    private fun floatW() = prefs.i("fw", (dm.widthPixels * 0.72f).toInt())
        .coerceIn((dm.widthPixels * 0.45f).toInt(), dm.widthPixels)

    private fun floatH(): Int {
        val def = (rowsCount() * dp(50) * 0.75f).toInt()
        return prefs.i("fh", def).coerceIn(dp(120), (dm.heightPixels * 0.6f).toInt())
    }

    private fun bodyHeight(): Int {
        var rowH = dp(50) * prefs.height / 100f
        if (dm.heightPixels < dm.widthPixels) rowH *= 0.8f
        return (rowsCount() * rowH).toInt()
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
        if (floating) pn.addView(floatBar(), ll(-1, dp(22)))
        else pn.addView(View(this), ll(-1, dp(14)))   // a little room under the last row so the nav keys are not hit by mistake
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

    // ---- floating mode: a thin bar under the keys. Corners resize, the middle drags. Nothing else.
    private fun floatBar(): View {
        val h = LinearLayout(this)
        h.orientation = LinearLayout.HORIZONTAL
        h.setBackgroundColor(pal.bg)
        val c = (pal.text and 0x00FFFFFF) or 0x66000000.toInt()
        val l = CornerView(this, true, c)
        val r = CornerView(this, false, c)
        val mid = View(this)
        h.addView(l, ll(dp(34), -1))
        h.addView(mid, ll(0, -1, 1f))
        h.addView(r, ll(dp(34), -1))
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
            5 -> voiceView()
            7 -> emojiView()
            else -> k
        }
        bd.addView(v, FrameLayout.LayoutParams(-1, -1))
        refreshBar()
    }

    private fun applyLayout() {
        val k = kv ?: return
        k.swipeOn = prefs.swipe && mode == Layouts.EN && page == 0
        k.setRows(Layouts.build(mode, page, numRowOn()))
        syncShift()
    }

    // ================================================================ shift
    private fun upper(): Boolean = when (tapState) { 1 -> true; 2 -> false; else -> lock || autoUp }

    private fun syncShift() {
        val k = kv ?: return
        k.upper = upper()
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

    // Shift goes down at the start of a field, on a new line, and after ". " / "! " / "? "
    private fun wantCaps(): Boolean {
        val ic = currentInputConnection ?: return false
        if (!suggestOk) {
            val ei = currentInputEditorInfo ?: return false
            return ic.getCursorCapsMode(ei.inputType) != 0
        }
        val b = ic.getTextBeforeCursor(40, 0)?.toString() ?: return false
        var i = b.length
        while (i > 0 && b[i - 1] == ' ') i--
        if (i == 0) return true
        val c = b[i - 1]
        if (c == '\n') return true
        return i < b.length && (c == '.' || c == '!' || c == '?' || c == '।')
    }

    private fun autoCaps() {
        autoUp = if (mode != Layouts.EN || page != 0) false else wantCaps()
        syncShift()
    }

    // ================================================================ toolbar / suggestion bar
    private fun freshText(): Clip? {
        val now = System.currentTimeMillis()
        return clips.firstOrNull { it.kind == 0 && now - it.ts <= 900000L && it.ts != chipUsedTs }   // 15 minutes
    }

    private fun freshShot(): String? {
        if (!hasMediaPerm()) return null
        val now = SystemClock.uptimeMillis()
        if (now - shotAt > 20000L) { shotAt = now; shotUri = recentShots(15, 1).firstOrNull() }
        val u = shotUri
        return if (u != null && u != chipShotUsed) u else null
    }

    private fun runOpt(id: String) {
        when (id) {
            "edit" -> { selMode = false; selAnchor = -1; viewMode = 3; renderBody() }
            "clip" -> { viewMode = 1; renderBody() }
            "float" -> toggleFloat()
            "voice" -> startVoice()
            "onehand" -> cycleOne()
            "theme" -> { prefs.put("amoled", !prefs.amoled); setInputView(build()) }
            "resize" -> { viewMode = 4; renderBody() }
            "emoji" -> { viewMode = 7; renderBody() }
            "keymap" -> showKeymap()
            "settings" -> openSettings()
        }
    }

    // The bar shows ONE of: suggestions (middle = best guess) / clipboard chips / tool icons. Never mixed.
    private fun refreshBar() {
        val b = bar ?: return
        b.removeAllViews()
        val menuBtn = IconView(this, Icons.GRID, pal.text, 0, 0.26f)
        menuBtn.setOnClickListener { viewMode = if (viewMode == 2) 0 else 2; renderBody() }
        b.addView(menuBtn, ll(dp(52), -1))
        if (prefs.suggest && sugg.size == 3 && viewMode == 0) {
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
        if (viewMode == 0) {
            val ct = freshText()
            if (ct != null) {
                val tv = TextView(this)
                val one = ct.data.replace('\n', ' ')
                tv.text = if (one.length > 16) one.take(16) + "…" else one
                tv.textSize = 13f
                tv.setTextColor(pal.text)
                tv.gravity = Gravity.CENTER
                tv.setSingleLine()
                tv.background = rr(pal.key, 16f)
                tv.setPadding(dp(10), 0, dp(10), 0)
                tv.setOnClickListener { chipUsedTs = ct.ts; typeRaw(ct.data); refreshBar() }
                val lp = ll(0, -1, 1f)
                lp.setMargins(dp(3), dp(6), dp(3), dp(6))
                b.addView(tv, lp)
                chips++
            }
            val su = freshShot()
            if (su != null) {
                val iv = ImageView(this)
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                iv.background = rr(pal.key, 8f)
                iv.setPadding(dp(2), dp(2), dp(2), dp(2))
                loadThumb(su, false, iv)
                iv.setOnClickListener { chipShotUsed = su; insertImage(su, false); refreshBar() }
                val lp = ll(dp(56), -1)
                lp.setMargins(dp(3), dp(4), dp(3), dp(4))
                b.addView(iv, lp)
                chips++
            }
        }
        if (chips == 0) {
            OPTS.forEach { (id, _) ->
                if (prefs.opt("tb", id) && !(id == "resize" && prefs.floating)) {
                    val voice = id == "voice"
                    val v = IconView(this, ICON[id] ?: Icons.GRID, pal.text, if (voice) pal.key else 0, if (voice) 0.3f else 0.27f)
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

    private fun setMode(m: Int) {
        flushAvro()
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
        item("বাংলা · অভ্র (Avro)", mode == 2) { setMode(2) }
        item("বাংলা · বিজয় (Bijoy)", mode == 1) { setMode(1) }
        val w = dp(250)
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val h = col.measuredHeight
        val loc = IntArray(2)
        k.getLocationInWindow(loc)
        val p = PopupWindow(col, w, h)
        p.isOutsideTouchable = true
        p.setBackgroundDrawable(ColorDrawable(0))
        p.showAtLocation(k, Gravity.NO_GRAVITY, (dm.widthPixels - w) / 2, loc[1] - h - dp(6))
        menu = p
    }

    // ================================================================ panels
    private fun header(title: String, right: View? = null): LinearLayout {
        val h = LinearLayout(this)
        h.orientation = LinearLayout.HORIZONTAL
        h.gravity = Gravity.CENTER_VERTICAL
        val back = IconView(this, Icons.BACK, pal.text, 0, 0.3f)
        back.setOnClickListener { stopListening(); selMode = false; selAnchor = -1; viewMode = 0; renderBody() }
        h.addView(back, ll(dp(52), dp(44)))
        val t = TextView(this)
        t.text = title
        t.textSize = 16f
        t.setTextColor(pal.text)
        h.addView(t, ll(0, -2, 1f))
        if (right != null) h.addView(right, ll(-2, -2))
        return h
    }

    private fun mgn(l: LinearLayout.LayoutParams, m: Int = 3): LinearLayout.LayoutParams {
        l.setMargins(dp(m), dp(m), dp(m), dp(m))
        return l
    }

    private val SHORT = mapOf(
        "edit" to "Edit", "clip" to "Clipboard", "float" to "Floating", "voice" to "Voice", "onehand" to "One-hand",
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
    private fun arrowTile(icon: Int, code: Int, jump: () -> Unit): FrameLayout {
        val f = iconOnly(icon)
        val r = Runnable { jump() }
        f.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { flushAvro(); sendKey(code, if (selMode) KeyEvent.META_SHIFT_ON else 0); rh.postDelayed(r, 450) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> rh.removeCallbacks(r)
            }
            true
        }
        return f
    }

    private fun menuView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header("Menu"), ll(-1, dp(44)))
        val tiles = ArrayList<View>()
        OPTS.forEach { (id, _) ->
            if (!prefs.opt("mn", id) || (id == "resize" && prefs.floating)) return@forEach
            val label = when (id) {
                "onehand" -> "One-hand: " + listOf("off", "left", "right")[prefs.oneHand]
                "theme" -> if (prefs.amoled) "AMOLED: on" else "AMOLED: off"
                "float" -> if (prefs.floating) "Floating: on" else "Floating: off"
                else -> SHORT[id] ?: id
            }
            val t = iconTile(ICON[id] ?: Icons.GRID, label)
            t.setOnClickListener { runOpt(id) }
            tiles.add(t)
        }
        var i = 0
        while (i < tiles.size) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (j in i until minOf(i + 4, tiles.size)) r.addView(tiles[j], mgn(ll(0, -1, 1f)))
            col.addView(r, ll(-1, dp(64)))
            i += 4
        }
        return col
    }

    private fun resizeView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header("Resize"), ll(-1, dp(44)))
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

    // ---- text editing panel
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
        if (selMode) ic.setSelection(if (selAnchor >= 0) selAnchor else minOf(selA, selB), p) else ic.setSelection(p, p)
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
        col.addView(header("Text editing"), ll(-1, dp(44)))
        val tip = TextView(this)
        tip.text = "Hold an arrow to jump:  ← line start   → line end   ↑ text start   ↓ text end"
        tip.textSize = 11f
        tip.setTextColor(pal.text)
        tip.setPadding(dp(14), 0, dp(14), dp(2))
        col.addView(tip, ll(-1, -2))
        fun ctx(id: Int) { flushAvro(); currentInputConnection?.performContextMenuAction(id) }

        val left = arrowTile(Icons.LEFT, KeyEvent.KEYCODE_DPAD_LEFT) { moveTo(lineStart()) }
        val right = arrowTile(Icons.RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT) { moveTo(lineEnd()) }
        val up = arrowTile(Icons.UP, KeyEvent.KEYCODE_DPAD_UP) { moveTo(0) }
        val down = arrowTile(Icons.DOWN, KeyEvent.KEYCODE_DPAD_DOWN) { moveTo(docEnd()) }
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
        val sa = textTile("Select all", pal.special, pal.specialFg); sa.setOnClickListener { ctx(android.R.id.selectAll) }
        val cp = textTile("Copy", pal.special, pal.specialFg); cp.setOnClickListener { ctx(android.R.id.copy) }
        val ct = textTile("Cut", pal.special, pal.specialFg); ct.setOnClickListener { ctx(android.R.id.cut) }
        val ps = textTile("Paste", pal.special, pal.specialFg); ps.setOnClickListener { ctx(android.R.id.paste) }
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

    // ---- emoji: only common smileys and hand signs
    private fun emojiView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header("Emoji"), ll(-1, dp(44)))
        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        fun tab(t: String, i: Int) {
            val v = textTile(t, if (emoTab == i) pal.accent else pal.key, if (emoTab == i) onColor(pal.accent) else pal.text)
            v.setOnClickListener { emoTab = i; renderBody() }
            tabs.addView(v, mgn(ll(0, dp(38), 1f)))
        }
        tab("Smileys", 0)
        tab("Hands", 1)
        col.addView(tabs, ll(-1, -2))
        val sv = ScrollView(this)
        val grid = LinearLayout(this)
        grid.orientation = LinearLayout.VERTICAL
        sv.addView(grid)
        val list = if (emoTab == 0) Emoji.smileys else Emoji.hands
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

    // ---- key map: a pop-up above the keyboard (not inside it) with Avro / Bijoy tabs
    private fun showKeymap() {
        val old = kmPop
        if (old != null && old.isShowing) { old.dismiss(); kmPop = null; return }
        val k = kv ?: return
        if (!kmTouched) kmTab = if (mode == Layouts.BIJOY) 1 else 0
        val loc = IntArray(2)
        k.getLocationInWindow(loc)
        val scr = IntArray(2)
        k.getLocationOnScreen(scr)
        val w = dm.widthPixels - dp(16)
        val h = minOf((dm.heightPixels * 0.6f).toInt(), scr[1] - dp(110)).coerceAtLeast(dp(220))
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = rr(pal.bg, 16f)
        box.setPadding(dp(4), dp(4), dp(4), dp(4))
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(this)
        title.text = "Key map"
        title.textSize = 16f
        title.setTextColor(pal.text)
        title.setPadding(dp(12), 0, 0, 0)
        val close = IconView(this, Icons.CLOSE, pal.text, 0, 0.3f)
        close.setOnClickListener { kmPop?.dismiss(); kmPop = null }
        head.addView(title, ll(0, -2, 1f))
        head.addView(close, ll(dp(48), dp(40)))
        box.addView(head, ll(-1, dp(40)))
        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        fun tab(t: String, i: Int) {
            val v = textTile(t, if (kmTab == i) pal.accent else pal.key, if (kmTab == i) onColor(pal.accent) else pal.text)
            v.setOnClickListener { kmTab = i; kmTouched = true; kmPop?.dismiss(); kmPop = null; showKeymap() }
            tabs.addView(v, mgn(ll(0, dp(38), 1f)))
        }
        tab("Avro (অভ্র)", 0)
        tab("Bijoy (বিজয়)", 1)
        box.addView(tabs, ll(-1, -2))
        val sv = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        sv.addView(col)
        val tip = TextView(this)
        tip.text = if (kmTab == 0) KeyMap.avroTip else KeyMap.bijoyTip
        tip.textSize = 12f
        tip.setTextColor(pal.text)
        tip.setPadding(dp(12), dp(6), dp(12), dp(2))
        col.addView(tip)
        fun sec(t: String) {
            val v = TextView(this)
            v.text = t
            v.textSize = 13f
            v.setTextColor(pal.accent)
            v.setPadding(dp(12), dp(10), dp(12), dp(4))
            col.addView(v)
        }
        fun row(r: KmRow) {
            val hh = LinearLayout(this)
            hh.orientation = LinearLayout.HORIZONTAL
            hh.gravity = Gravity.CENTER_VERTICAL
            hh.background = rr(pal.key, 10f)
            val left = LinearLayout(this)
            left.orientation = LinearLayout.VERTICAL
            left.gravity = Gravity.CENTER
            val g = TextView(this)
            g.text = r.glyph
            g.textSize = 22f
            g.setTextColor(pal.text)
            g.gravity = Gravity.CENTER
            val ex = TextView(this)
            ex.text = r.example
            ex.textSize = 11f
            ex.setTextColor(pal.text)
            ex.gravity = Gravity.CENTER
            left.addView(g, ll(-2, -2))
            left.addView(ex, ll(-2, -2))
            val how = TextView(this)
            how.text = r.how
            how.textSize = 13f
            how.setTextColor(pal.text)
            how.setPadding(dp(6), dp(6), dp(10), dp(6))
            hh.addView(left, ll(dp(104), -2))
            hh.addView(how, ll(0, -2, 1f))
            col.addView(hh, mgn(ll(-1, -2), 3))
        }
        sec("Special marks and tricky letters")
        (if (kmTab == 0) KeyMap.avroMarks else KeyMap.bijoyMarks).forEach { row(it) }
        sec("Joint letters (যুক্তাক্ষর)")
        (if (kmTab == 0) KeyMap.avroJoint else KeyMap.bijoyJoint).forEach { row(it) }
        box.addView(sv, ll(-1, 0, 1f))
        val p = PopupWindow(box, w, h)
        p.isClippingEnabled = false
        p.elevation = dp(8).toFloat()
        p.showAtLocation(k, Gravity.NO_GRAVITY, dp(8), loc[1] - h - dp(50))
        kmPop = p
    }

    // ---- hold actions on z x c v y (only after Shift was tapped) and the 0 key
    override fun onHold(action: Int) {
        swipeBest = null
        flushAvro()
        val ic = currentInputConnection ?: return
        when (action) {
            1 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            2 -> ic.performContextMenuAction(android.R.id.copy)
            3 -> ic.performContextMenuAction(android.R.id.paste)
            4 -> { viewMode = 1; renderBody() }
            5 -> sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        }
        if (action != 4) { tapState = 0; syncShift() }
        refreshSugg()
    }

    // ================================================================ clipboard
    private fun sixHours() = 6L * 3600L * 1000L

    private fun loadClips() {
        clips.clear()
        val now = System.currentTimeMillis()
        Store.read(this).forEach { if (it.pin || now - it.ts <= sixHours()) clips.add(it) }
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

    private fun scheduleBackup() {
        if (!Backup.canAuto(this) && prefs.s("backup_uri", "").isEmpty()) return
        rh.removeCallbacks(backupRun)
        rh.postDelayed(backupRun, 5000)
    }

    private fun autoBackup() {
        Backup.restoreOnce(this)
        if (Backup.writeAuto(this)) return
        val u = prefs.s("backup_uri", "")
        if (u.isEmpty()) return
        try {
            val os = try { contentResolver.openOutputStream(Uri.parse(u), "wt") } catch (e: Exception) { contentResolver.openOutputStream(Uri.parse(u), "w") }
            os?.use { Backup.write(this, it) }
        } catch (e: Exception) {
        }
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
            val args = arrayListOf(since.toString(), "%screenshot%")
            if (Build.VERSION.SDK_INT >= 29) {
                sel += " OR ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
                args.add("%Screenshot%")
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
            } catch (e: Exception) {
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

    // small popup menu on long-press: Paste / Pin / Delete
    private fun itemMenu(anchor: View, pinned: Boolean, onPaste: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit) {
        menu?.dismiss()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = rr(pal.pop, 18f)
        col.setPadding(dp(6), dp(6), dp(6), dp(6))
        fun item(t: String, a: () -> Unit) {
            val tv = TextView(this)
            tv.text = t
            tv.textSize = 16f
            tv.setTextColor(pal.text)
            tv.setPadding(dp(22), dp(11), dp(22), dp(11))
            tv.setOnClickListener { menu?.dismiss(); a() }
            col.addView(tv, ll(-1, -2))
        }
        item("Paste") { onPaste() }
        item(if (pinned) "Unpin" else "Pin") { onPin() }
        item("Delete") { onDelete() }
        val w = dp(150)
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val h = col.measuredHeight
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val x = (loc[0] + anchor.width / 2 - w / 2).coerceIn(0, maxOf(0, dm.widthPixels - w))
        val y = loc[1] + anchor.height / 2 - h / 2
        val p = PopupWindow(col, w, h)
        p.isOutsideTouchable = true
        p.setBackgroundDrawable(ColorDrawable(0))
        p.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        menu = p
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
        if (pinned) {
            val pin = IconView(this, Icons.PIN_ON, pal.accent, pal.pop, 0.34f)
            val pl = FrameLayout.LayoutParams(dp(28), dp(28))
            pl.gravity = Gravity.TOP or Gravity.END
            f.addView(pin, pl)
        }
        val paste = { viewMode = 0; renderBody(); insertImage(src, pinned) }
        f.setOnClickListener { paste() }
        f.setOnLongClickListener {
            itemMenu(f, pinned, onPaste = { paste() }, onPin = {
                if (c != null) { deleteClip(c); renderBody() } else pinShot(src)
            }, onDelete = {
                if (c != null) deleteClip(c) else hiddenShots.add(src)
                renderBody()
            })
            true
        }
        return f
    }

    private fun card(c: Clip): View {
        val f = LinearLayout(this)
        f.orientation = LinearLayout.HORIZONTAL
        f.background = rr(if (c.pin) pal.special else pal.key)
        val fg = if (c.pin) pal.specialFg else pal.text
        val tv = TextView(this)
        tv.text = if (c.data.length > 400) c.data.take(400) + "…" else c.data
        tv.maxLines = 3
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.textSize = 13f
        tv.setTextColor(fg)
        tv.setPadding(dp(10), dp(8), dp(8), dp(8))
        f.addView(tv, ll(0, -2, 1f))
        if (c.pin) f.addView(IconView(this, Icons.PIN_ON, fg, 0, 0.34f), ll(dp(30), dp(30)))
        val paste = { viewMode = 0; renderBody(); typeRaw(c.data) }
        f.setOnClickListener { paste() }
        f.setOnLongClickListener {
            itemMenu(f, c.pin, onPaste = { paste() }, onPin = { c.pin = !c.pin; saveClips(); renderBody() }, onDelete = { deleteClip(c); renderBody() })
            true
        }
        return f
    }

    private fun clipView(): View {
        loadClips()
        syncClipboard()
        val sv = ScrollView(this)
        sv.setBackgroundColor(pal.bg)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        sv.addView(col)
        val clear = TextView(this)
        clear.text = "Clear"
        clear.textSize = 14f
        clear.setTextColor(pal.accent)
        clear.setPadding(dp(14), dp(12), dp(14), dp(12))
        clear.setOnClickListener { clips.removeAll { !it.pin }; saveClips(); renderBody() }
        col.addView(header("Clipboard", clear), ll(-1, dp(44)))

        val pinnedImgs = clips.filter { it.kind == 1 }
        val live = if (hasMediaPerm()) recentShots(360, 4).filter { it !in hiddenShots } else emptyList()
        if (pinnedImgs.isNotEmpty() || live.isNotEmpty()) {
            val hs = HorizontalScrollView(this)
            hs.isHorizontalScrollBarEnabled = false
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            hs.addView(row)
            pinnedImgs.forEach { row.addView(thumbCell(it, it.data), mgn(ll(dp(92), dp(92)), 4)) }
            live.forEach { row.addView(thumbCell(null, it), mgn(ll(dp(92), dp(92)), 4)) }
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

        val texts = clips.filter { it.kind == 0 }.sortedWith(compareByDescending<Clip> { it.pin }.thenByDescending { it.ts })
        if (texts.isEmpty()) {
            val e = TextView(this)
            e.text = "Copied text from the last 6 hours shows here. Hold an item to pin, delete or paste it."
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

    // ================================================================ voice (Google's speech service)
    private val helpGoogle = "Still failing? Settings → Apps → Google → Permissions → Microphone → Allow. Then tap the mic."

    private fun startVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, PermActivity::class.java).putExtra("kind", "mic").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            toast("Allow the microphone, then tap the mic again")
            return
        }
        voiceOffline = true
        voiceMsg = "Starting…"
        viewMode = 5
        renderBody()
        beginListening()
    }

    private fun langTag() = if (mode == Layouts.EN) "en-US" else "bn-BD"

    private fun setVoiceStatus(t: String) {
        voiceMsg = t
        voiceStatusView?.text = t
    }

    private fun voiceView(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(pal.bg)
        col.addView(header(if (mode == Layouts.EN) "Voice typing · English" else "Voice typing · বাংলা"), ll(-1, dp(44)))
        val mid = LinearLayout(this)
        mid.orientation = LinearLayout.VERTICAL
        mid.gravity = Gravity.CENTER
        val mic = IconView(this, Icons.MIC, onColor(pal.accent), pal.accent, 0.26f)
        mic.setOnClickListener { if (listening) { stopListening(); setVoiceStatus("Stopped. Tap the mic to speak") } else beginListening() }
        val st = TextView(this)
        st.text = voiceMsg
        st.textSize = 14f
        st.setTextColor(pal.text)
        st.gravity = Gravity.CENTER
        st.setPadding(dp(16), dp(6), dp(16), dp(4))
        voiceStatusView = st
        val alt = textTile("Open Google's voice screen instead", pal.key)
        alt.textSize = 12f
        alt.setOnClickListener { voicePopup() }
        mid.addView(mic, ll(dp(68), dp(68)))
        mid.addView(st, ll(-1, -2))
        mid.addView(alt, mgn(ll(-2, dp(34)), 2))
        col.addView(mid, ll(-1, 0, 1f))
        return col
    }

    private fun stopListening() {
        try { sr?.cancel(); sr?.destroy() } catch (e: Exception) { }
        sr = null
        listening = false
    }

    private fun beginListening() {
        stopListening()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setVoiceStatus("This phone has no speech service.\n$helpGoogle")
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        sr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { setVoiceStatus("Listening…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { setVoiceStatus("Processing…") }
            override fun onEvent(t: Int, b: Bundle?) {}
            override fun onPartialResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrEmpty()) setVoiceStatus(t)
            }
            override fun onResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                stopListening()
                if (!t.isNullOrEmpty()) commitVoice(t)
                setVoiceStatus("Listening again… tap the back arrow when done")
                rh.postDelayed({ if (viewMode == 5 && !listening) beginListening() }, 350)
            }
            override fun onError(e: Int) {
                stopListening()
                when (e) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        setVoiceStatus("Didn't hear anything. Tap the mic to try again")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        setVoiceStatus("Error 9: microphone permission is missing.\n$helpGoogle")
                        startActivity(Intent(this@AnyBoardService, PermActivity::class.java).putExtra("kind", "mic").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    12, 13 -> if (voiceOffline) { voiceOffline = false; beginListening() }
                    else setVoiceStatus("Error $e: Google's speech service doesn't have this language yet.\nOpen the Google app → Settings → Voice → Languages and add it.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        setVoiceStatus("Error $e: no internet and no offline pack.\nGoogle app → Settings → Voice → Offline speech recognition: download your language.")
                    SpeechRecognizer.ERROR_AUDIO ->
                        setVoiceStatus("Error 3: couldn't record. Another app may be using the mic.\n$helpGoogle")
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT ->
                        setVoiceStatus("Error $e: tap the mic to try again")
                    else -> setVoiceStatus("Error $e.\n$helpGoogle")
                }
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, voiceOffline)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag())
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        try {
            r.startListening(i)
            listening = true
            setVoiceStatus("Starting…")
        } catch (e: Exception) {
            setVoiceStatus("Couldn't start: ${e.message}\n$helpGoogle")
        }
    }

    // manual alternative: Google's own "Speak now" screen
    private fun voicePopup() {
        stopListening()
        viewMode = 0
        renderBody()
        startActivity(Intent(this, VoiceActivity::class.java).putExtra("lang", langTag()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun deliverVoice(t: String) {
        pendingVoice = t
        rh.postDelayed({ flushPendingVoice() }, 700)
    }

    private fun flushPendingVoice() {
        val t = pendingVoice ?: return
        if (currentInputConnection == null) return
        pendingVoice = null
        commitVoice(t)
    }

    private fun commitVoice(t: String) {
        val ic = currentInputConnection ?: return
        flushAvro()
        val b = ic.getTextBeforeCursor(1, 0)
        val pre = if (!b.isNullOrEmpty() && !b[0].isWhitespace()) " " else ""
        ic.commitText(pre + t, 1)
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
            T_SHIFT -> { tapState = if (tapState != 0) 0 else if (upper()) 2 else 1; syncShift() }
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

    // space swipe moves the cursor; double-tap then drag selects. It never selects on its own.
    override fun onCursor(dir: Int, select: Boolean) {
        flushAvro()
        sendKey(if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, if (select) KeyEvent.META_SHIFT_ON else 0)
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
        if (prefs.suggest && suggestOk && page == 0) {
            val w = if (mode == Layouts.AVRO) (if (buf.isEmpty()) "" else Avro.convert(buf.toString())) else wordBefore()
            if (w.isNotEmpty() && w.any { it.isLetter() }) n = dict.slots(w, mode != Layouts.EN)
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
        tapState = 0
        autoUp = false
        autoCaps()
        sugg = emptyList()
        refreshBar()
    }
}
