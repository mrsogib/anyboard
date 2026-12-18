package com.anyapps.anyboard

import android.util.Log
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.abs

object Haptics {
    /**
     * strength 0..100 -> 27..95 ms and amplitude 120..255 (50 % = 60 ms, amplitude 232): about twice the feel of the first version.
     * Phones without amplitude control get a slightly longer pulse. false = no vibrator.
     */
    // CHANGE [18 Dec 2026, owner request: "fix the deprecation warnings"] Vibrator.vibrate(long) is deprecated since API 26. It is called only in the
    //  `else` branch for Android 6 - 7 (minSdk 23), where the new VibrationEffect does not exist, so the call is correct and the warning is silenced here.
    @Suppress("DEPRECATION")
    fun pulse(v: Vibrator?, strength: Int): Boolean {
        if (v == null || !v.hasVibrator()) return false
        val ms = (18L + strength * 45L / 100L) * 3L / 2L
        val amp = ((90 + strength * 165 / 100) * 135 / 100).coerceIn(1, 255)
        return try {
            if (Build.VERSION.SDK_INT >= 26) {
                if (v.hasAmplitudeControl()) v.vibrate(VibrationEffect.createOneShot(ms, amp))
                else v.vibrate(VibrationEffect.createOneShot(ms + 20L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else v.vibrate(ms + 20L)
            true
        } catch (e: Exception) {
            false
        }
    }
}

/** hi = the clear highlight colour used by the Shift key states. */
class Pal(
    val bg: Int, val key: Int, val special: Int, val specialFg: Int, val text: Int,
    val accent: Int, val press: Int, val pop: Int, val hi: Int
)

/** Readable text colour (dark or white) on top of a background colour. */
fun onColor(bg: Int): Int {
    val l = (0.299 * ((bg shr 16) and 0xFF) + 0.587 * ((bg shr 8) and 0xFF) + 0.114 * (bg and 0xFF)) / 255.0
    return if (l > 0.55) 0xFF1B1B1B.toInt() else 0xFFFFFFFF.toInt()
}

class KeyboardView(ctx: Context) : View(ctx) {
    interface Listener {
        fun onKey(k: Key, text: String)
        fun onAction(k: Key)
        fun onDelete()
        fun onCursor(dir: Int, select: Boolean)
        // NEW [18 Dec 2026, owner request, R26] a fast tick of the Space selection slide while the finger is PAST the Space key: [words] whole words
        // in direction [dir] (the one-character tick is onCursor). Default = nothing, so a listener that does not know it keeps working.
        fun onCursorWords(dir: Int, words: Int) {}
        // Called when a Space press ends or a new Space press starts, so the service can forget the drag of the last one.
        fun onCursorEnd() {}
        fun onSpaceHold()
        fun onShiftHold()
        fun onSwipe(seq: String)
        fun onAlt(text: String)
        fun onHold(action: Int)
    }

    var listener: Listener? = null
    var pal = Pal(0, 0, 0, 0, 0, 0, 0, 0, 0)

    // shift state, set by the service
    var upper = false   // letters are capital right now
    /**
     * "Power" mode: Shift was TAPPED on purpose (a capital from auto-caps or Shift lock does not count). In it:
     * the long-press ACTIONS of z x c v y a work (undo, cut, copy, paste, redo, select all; each key shows its word), the
     * number row shows its symbols, and Space is labelled "Clipboard" (long-press it to open the clipboard).
     * It ends after the next key, or when Shift is tapped again.
     */
    var power = false
    var lock = false    // continuous caps
    var sym = false     // number row shows its symbols

    var previewOn = true
    var swipeOn = false
    var vibrateOn = true
    var soundOn = false
    var vibStrength = 50    // 0..100
    var soundStrength = 50  // 0..100
    var hasant = false      // Bijoy: the hasant key was tapped, vowel keys show full vowels
    var bottomPad = 0       // px under the last row; the lower half of it still counts as Space / Enter / ?123
    var inset = 3.2f    // dp on each side of a key

    private val keys = ArrayList<Key>()
    private val rects = ArrayList<RectF>()
    private var rowsData: List<List<Key>> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val kr = RectF()
    private val kr2 = RectF()
    private val d = resources.displayMetrics.density
    private val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var pid = -1
    private var down = -1
    private var pressed = -1
    private var downX = 0f
    private var spX = 0f
    private var consumed = false
    private var spaceSwiped = false
    private var swiping = false
    private var dblDrag = false
    private var lastSpaceUp = 0L
    private val path = StringBuilder()

    // NEW [18 Dec 2026, owner request, R26] Space selection slide PAST the key (double tap, then hold and slide): while the finger is left or right of the
    // Space key the selection keeps growing by itself, and the speed depends on how far the finger is from the key towards the end of the keyboard:
    //   first third  = one character per tick (70 ms)      middle third = one word per tick (180 ms)      last third (near the keyboard end) = three words per tick (190 ms)
    // The tick repeats while the finger rests there; back over the key, the normal distance stepping goes on from that point.
    private var edgeActive = false
    private var edgeDir = 0
    private var edgeLevel = 1
    private val edgeRun = object : Runnable {
        override fun run() {
            if (!edgeActive) return
            try {
                when (edgeLevel) {
                    1 -> listener?.onCursor(edgeDir, true)
                    2 -> listener?.onCursorWords(edgeDir, 1)
                    else -> listener?.onCursorWords(edgeDir, 3)
                }
            } catch (t: Throwable) { Log.w("AnyBoard", "edge slide failed", t) }
            handler.postDelayed(this, when (edgeLevel) { 1 -> 70L; 2 -> 180L; else -> 190L })
        }
    }

    private fun stopEdge() {
        edgeActive = false
        handler.removeCallbacks(edgeRun)
    }

    /** The finger is [x] px from the left, outside the Space key [r]: pick direction and speed level, and start the repeat if it is not running. */
    private fun edgeSlide(x: Float, r: RectF) {
        val dir = if (x > r.right) 1 else -1
        val over = if (dir > 0) x - r.right else r.left - x
        val room = if (dir > 0) width - r.right else r.left            // from the key edge to the end of the keyboard
        val frac = if (room <= 1f) 1f else (over / room).coerceIn(0f, 1f)
        edgeDir = dir
        edgeLevel = if (frac < 0.34f) 1 else if (frac < 0.67f) 2 else 3
        if (!edgeActive) {
            edgeActive = true
            handler.removeCallbacks(edgeRun)
            handler.post(edgeRun)
        }
    }

    // long-press popup (grid of alternates)
    private var altPop: PopupWindow? = null
    private var altItems: List<String> = emptyList()
    private var altCells = ArrayList<TextView?>()
    private var altSel = 0
    private var altCols = 1
    private var altRows = 1
    private var altLeft = 0
    private var altTop = 0
    private var altLocX = 0
    private var altLocY = 0
    private val altW = (42 * d).toInt()
    private val altH = (48 * d).toInt()
    private val altPad = (6 * d).toInt()
    private var pv: PopupWindow? = null
    private var pvText: TextView? = null

    private val longRun = Runnable { try { onLong() } catch (e: Throwable) { Log.w("AnyBoard", "onHold failed", e) } }
    private val delRun = object : Runnable {
        override fun run() {
            try { listener?.onDelete() } catch (e: Throwable) { Log.w("AnyBoard", "run failed", e) }
            handler.postDelayed(this, 55)
        }
    }

    fun setRows(r: List<List<Key>>) {
        rowsData = r
        relayout()
        invalidate()
    }

    private fun relayout() {
        keys.clear()
        rects.clear()
        if (width == 0 || rowsData.isEmpty()) return
        val rh = (height - bottomPad).coerceAtLeast(1) / rowsData.size.toFloat()
        rowsData.forEachIndexed { ri, row ->
            val tot = row.sumOf { it.w.toDouble() }.toFloat()
            var x = 0f
            row.forEach { k ->
                val w = k.w / tot * width
                keys.add(k)
                rects.add(RectF(x, ri * rh, x + w, (ri + 1) * rh))
                x += w
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { relayout() }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) cancelAll()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAll()
    }

    // z x c v y: edit powers only while Shift was tapped on purpose
    /** The long-press action that is live for this key right now: letters only, and only in power mode (Enter's is always live). */
    private fun effHold(k: Key): Int = if (k.type == T_CHAR && power) k.hold else 0

    private fun effAlts(k: Key): List<String> {
        if (k.type != T_CHAR) return emptyList()
        if (k.hold != 0 && power) return emptyList()
        if (k.isNum && sym) return k.shiftAltList
        if (!k.isNum && upper && k.shiftLabel != null) return k.shiftAltList
        return k.altList
    }

    /**
     * Which key a touch belongs to. Above the bottom strip: the NEAREST key (so a touch in a gap still types something).
     * In the strip under the last row (the empty bottom row): only its upper half counts, and only under keys marked `ext`
     * (Space, Enter, ?123 / ABC), so the bottom row can look like toolbar-height empty space and still be easy to hit.
     */
    private fun keyAt(x: Float, y: Float): Int {
        val rowsBottom = height - bottomPad
        if (y > rowsBottom) {
            // strip under the keys: only the upper half of it, and only under Space / Enter / ?123
            if (y > rowsBottom + bottomPad * 0.5f) return -1
            for (i in rects.indices) if (keys[i].ext && x >= rects[i].left && x <= rects[i].right && rects[i].bottom >= rowsBottom - 2f) return i
            return -1
        }
        var best = -1
        var bd = Float.MAX_VALUE
        for (i in rects.indices) {
            if (keys[i].type == T_PAD) continue
            val r = rects[i]
            val dx = if (x < r.left) r.left - x else if (x > r.right) x - r.right else 0f
            val dy = if (y < r.top) r.top - y else if (y > r.bottom) y - r.bottom else 0f
            val dd = dx * dx + dy * dy
            if (dd < bd) { bd = dd; best = i }
        }
        return best
    }

    private fun ltr(k: Key): Char? =
        if (k.type == T_CHAR && k.label.length == 1 && k.label[0] in 'a'..'z') k.label[0] else null

    private fun faded(c: Int) = (c and 0x00FFFFFF) or 0x99000000.toInt()

    override fun onDraw(c: Canvas) {
        c.drawColor(pal.bg)
        val ins = inset * d
        val rad = 10f * d
        val n = minOf(keys.size, rects.size)
        for (i in 0 until n) {
            val k = keys[i]
            if (k.type == T_PAD) continue
            val r = rects[i]
            kr.set(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins)
            val special = k.type != T_CHAR && k.type != T_SPACE
            val isShift = k.type == T_SHIFT
            fill.color = when {
                i == pressed -> pal.press
                isShift && power -> pal.hi
                hasant && k.label == "\u09CD" -> pal.hi
                special -> pal.special
                else -> pal.key
            }
            val rr = if (isShift || k.type == T_DEL) kr.height() / 2f else rad
            c.drawRoundRect(kr, rr, rr, fill)
            val fg = if (special) pal.specialFg else pal.text
            if (isShift) {
                // OFF: hollow arrow | AUTO (next letter capital): filled arrow in highlight colour
                // TAPPED (on purpose): whole key in highlight colour | LOCK: filled arrow + bar + ring
                val col = if (power) onColor(pal.hi) else if (upper) pal.hi else fg
                val sz = minOf(kr.height(), kr.width()) * 0.27f
                val cy = kr.centerY() - (if (lock) 2f * d else 0f)
                Icons.draw(c, if (upper) Icons.SHIFT_ON else Icons.SHIFT, kr.centerX(), cy, sz, col)
                if (lock) {
                    fill.color = col
                    c.drawRect(kr.centerX() - 8f * d, kr.centerY() + sz * 0.95f, kr.centerX() + 8f * d, kr.centerY() + sz * 0.95f + 2.2f * d, fill)
                    if (!power) {
                        ring.color = pal.hi
                        ring.strokeWidth = 2.2f * d
                        kr2.set(kr.left + 1.5f * d, kr.top + 1.5f * d, kr.right - 1.5f * d, kr.bottom - 1.5f * d)
                        c.drawRoundRect(kr2, rr, rr, ring)
                    }
                }
            } else if (k.icon >= 0) {
                Icons.draw(c, k.icon, kr.centerX(), kr.centerY(), minOf(kr.height(), kr.width()) * 0.27f, fg)
            } else {
                val lab = if (k.type == T_CHAR) k.shown(upper, sym) else if (k.type == T_SPACE && power) "Clipboard" else k.label
                tp.color = fg
                tp.textSize = (if (k.type == T_SPACE) 13f else if (lab.length > 2) 14f else 21f) * d
                val fm = tp.fontMetrics
                c.drawText(lab, kr.centerX(), kr.centerY() - (fm.ascent + fm.descent) / 2, tp)
            }
            val eh = effHold(k)
            if (eh != 0) {
                tp.textSize = 9f * d
                tp.color = faded(pal.text)
                // the little word above a key in "power" mode names its long-press action (see Key.hold)
                c.drawText(when (eh) { 1 -> "undo"; 2 -> "copy"; 3 -> "paste"; 5 -> "redo"; 7 -> "all"; 8 -> "cut"; else -> "" }, kr.centerX(), kr.top + 11f * d, tp)
            } else {
                val h = effAlts(k).firstOrNull()
                if (h != null && h != k.shown(upper, sym)) {
                    tp.textSize = 10f * d
                    tp.color = faded(pal.text)
                    c.drawText(h, kr.right - 8f * d, kr.top + 12f * d, tp)
                }
            }
        }
    }

    private fun buzz() {
        if (vibrateOn && vibStrength > 0 && !Haptics.pulse(vib, vibStrength)) {
            try { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING) } catch (e: Exception) { Log.w("AnyBoard", "buzz failed", e) }
        }
        if (soundOn && soundStrength > 0) try { am.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, soundStrength / 100f) } catch (e: Exception) { Log.w("AnyBoard", "buzz failed", e) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        try {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> begin(e, 0)
                MotionEvent.ACTION_POINTER_DOWN -> { finish(); begin(e, e.actionIndex) }
                MotionEvent.ACTION_MOVE -> {
                    val i = e.findPointerIndex(pid)
                    if (i >= 0) move(e.getX(i), e.getY(i))
                }
                MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == pid) finish()
                MotionEvent.ACTION_UP -> if (e.getPointerId(0) == pid) finish() else reset()
                MotionEvent.ACTION_CANCEL -> cancelAll()
            }
        } catch (t: Throwable) {
            // never let one bad touch close the keyboard
            try { cancelAll() } catch (x: Throwable) { Log.w("AnyBoard", "onTouchEvent failed", x) }
        }
        return true
    }

    private fun begin(e: MotionEvent, i: Int) {
        pid = e.getPointerId(i)
        val x = e.getX(i)
        val y = e.getY(i)
        val ki = keyAt(x, y)
        if (ki < 0 || ki >= keys.size) return
        down = ki; pressed = ki; downX = x; spX = x
        consumed = false; spaceSwiped = false; swiping = false
        path.setLength(0)
        val k = keys[ki]
        buzz()
        val l = ltr(k)
        if (l != null) path.append(l)
        // A new Space press always ends the previous slide first (its anchor must not leak into this press).
        if (k.type == T_SPACE) listener?.onCursorEnd()
        if (k.type == T_SPACE) dblDrag = SystemClock.uptimeMillis() - lastSpaceUp < 320
        if (k.type == T_DEL) {
            listener?.onDelete()
            handler.postDelayed(delRun, 400)
        } else if (k.type == T_CHAR && previewOn) showPreview(ki)
        if (k.type == T_SPACE) handler.postDelayed(longRun, 650)
        else if (k.type == T_ENTER) handler.postDelayed(longRun, 450)
        else if (k.type == T_SHIFT) handler.postDelayed(longRun, 450)
        else if (k.type == T_CHAR && (effHold(k) != 0 || effAlts(k).isNotEmpty())) handler.postDelayed(longRun, 400)
        invalidate()
    }

    private fun move(x: Float, y: Float) {
        if (down < 0 || down >= keys.size) return
        if (altPop != null) { updateAlt(x, y); return }
        val k = keys[down]
        if (k.type == T_SPACE) {
            if (consumed) return
            if (!spaceSwiped) {
                if (abs(x - downX) < 26f * d) return   // small finger drift never cancels a space
                spaceSwiped = true
                spX = downX
                handler.removeCallbacks(longRun)
            }
            // NEW [18 Dec 2026, R26] only the double-tap slide (it selects) goes on by itself past the Space key; the plain cursor slide is unchanged.
            if (dblDrag) {
                val sr = rects[down]
                if (x < sr.left || x > sr.right) { edgeSlide(x, sr); spX = x; return }
                if (edgeActive) { stopEdge(); spX = x }   // back over the key: stepping by distance continues from here
            }
            val step = 14f * d
            while (abs(x - spX) >= step) {
                val dir = if (x > spX) 1 else -1
                spX += dir * step
                listener?.onCursor(dir, dblDrag)
            }
            return
        }
        if (k.type == T_CHAR && !swiping) {
            val ki = keyAt(x, y)
            if (ki >= 0 && ki < keys.size && keys[ki].type == T_CHAR && ki != pressed) {
                pressed = ki
                handler.removeCallbacks(longRun)
                if (previewOn) showPreview(ki)
                invalidate()
            }
            if (swipeOn && ki >= 0 && ki < keys.size) {
                val c = ltr(keys[ki])
                if (c != null && (path.isEmpty() || path[path.length - 1] != c)) path.append(c)
                if (path.length >= 3) {
                    swiping = true
                    handler.removeCallbacks(longRun)
                    hidePreview()
                    pressed = -1
                    invalidate()
                }
            }
        }
    }

    private fun onLong() {
        if (down < 0 || down >= keys.size) return
        val k = keys[down]
        val eh = effHold(k)
        if (k.type == T_SPACE) {
            consumed = true
            buzz()
            listener?.onSpaceHold()
        } else if (k.type == T_ENTER) {
            consumed = true
            buzz()
            listener?.onHold(k.hold)
        } else if (k.type == T_SHIFT) {
            consumed = true
            buzz()
            listener?.onShiftHold()
        } else if (eh != 0) {
            consumed = true
            hidePreview()
            buzz()
            listener?.onHold(eh)
        } else if (k.type == T_CHAR && effAlts(k).isNotEmpty()) {
            buzz()
            showAlts(if (pressed in keys.indices) pressed else down)
        }
    }

    private fun finish() {
        handler.removeCallbacks(longRun)
        handler.removeCallbacks(delRun)
        stopEdge()   // [R26]
        hidePreview()
        if (down in keys.indices) {
            val k = keys[down]
            if (altPop != null) {
                val t = altItems.getOrNull(altSel)
                dismissAlt()
                if (!t.isNullOrEmpty()) listener?.onAlt(t)
            } else if (!consumed) {
                when (k.type) {
                    T_SPACE -> if (!spaceSwiped) {
                        lastSpaceUp = SystemClock.uptimeMillis()
                        listener?.onKey(k, " ")
                    } else listener?.onCursorEnd()   // the slide is over: the next double tap starts a new drag
                    T_CHAR -> if (swiping && swipeOn && path.length >= 3) listener?.onSwipe(path.toString())
                    else {
                        val kk = if (pressed in keys.indices) keys[pressed] else k
                        listener?.onKey(kk, kk.shown(upper, sym))
                    }
                    T_DEL -> {}
                    else -> listener?.onAction(k)
                }
            }
        }
        reset()
    }

    private fun reset() {
        stopEdge()   // [R26]
        down = -1; pressed = -1; pid = -1
        consumed = false; spaceSwiped = false; swiping = false
        path.setLength(0)
        dismissAlt()
        invalidate()
    }

    private fun cancelAll() {
        handler.removeCallbacks(longRun)
        handler.removeCallbacks(delRun)
        stopEdge()   // [R26]
        hidePreview()
        reset()
    }

    // OLD (replaced): a private pill(color, radius) lived here. It did the same job as the service's rr(), so both now use
    // the shared top-level roundedBg() at the end of this file. Kept as a call so the code below reads the same.
    private fun pill(color: Int, radius: Float): GradientDrawable = roundedBg(color, radius)

    private fun selectAlt(i: Int) {
        altCells.getOrNull(altSel)?.let { it.background = null; it.setTextColor(pal.text) }
        altCells.getOrNull(i)?.let {
            val g = GradientDrawable()
            g.shape = GradientDrawable.OVAL
            g.setColor(pal.accent)
            it.background = g
            it.setTextColor(onColor(pal.accent))
        }
        altSel = i
    }

    private fun showAlts(ki: Int) {
        if (ki !in keys.indices || ki !in rects.indices) return
        hidePreview()
        val k = keys[ki]
        val items = if (k.cross) listOf("←", "↓", "→", "", "↑", "")
        else effAlts(k).map { if (upper && !k.isNum) it.uppercase() else it }
        if (items.isEmpty()) return
        altItems = items
        val n = items.size
        altCols = if (k.cross) 3 else if (n <= 6) n else (n + 1) / 2
        altRows = (n + altCols - 1) / altCols
        val box = LinearLayout(context)
        box.orientation = LinearLayout.VERTICAL
        box.background = pill(pal.pop, 24 * d)
        box.setPadding(altPad, altPad, altPad, altPad)
        altCells = ArrayList()
        for (i in 0 until n) altCells.add(null)
        for (vr in 0 until altRows) {
            val row = LinearLayout(context)
            row.orientation = LinearLayout.HORIZONTAL
            for (cc in 0 until altCols) {
                val idx = (altRows - 1 - vr) * altCols + cc
                val tv = TextView(context)
                tv.gravity = Gravity.CENTER
                tv.textSize = 22f
                tv.setTextColor(pal.text)
                if (idx < n && items[idx].isNotEmpty()) { tv.text = items[idx]; altCells[idx] = tv }
                row.addView(tv, LinearLayout.LayoutParams(altW, altH))
            }
            box.addView(row)
        }
        val pw = altCols * altW + 2 * altPad
        val ph = altRows * altH + 2 * altPad
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val r = rects[ki]
        val maxX = maxOf(0, resources.displayMetrics.widthPixels - pw)
        altLeft = (loc[0] + r.centerX() - pw / 2f).toInt().coerceIn(0, maxX)
        altTop = (loc[1] + r.top - ph - 6 * d).toInt()
        altLocX = loc[0]
        altLocY = loc[1]
        val p = PopupWindow(box, pw, ph)
        p.isClippingEnabled = false
        p.isTouchable = false
        try {
            p.showAtLocation(this, Gravity.NO_GRAVITY, altLeft, altTop)
        } catch (e: Exception) {
            return
        }
        altPop = p
        altSel = 0
        selectAlt(0)
    }

    private fun updateAlt(x: Float, y: Float) {
        val col = ((x + altLocX - altLeft - altPad) / altW).toInt().coerceIn(0, altCols - 1)
        val vr = ((y + altLocY - altTop - altPad) / altH).toInt().coerceIn(0, altRows - 1)
        val idx = (altRows - 1 - vr) * altCols + col
        if (idx < altItems.size && altItems[idx].isNotEmpty() && idx != altSel) selectAlt(idx)
    }

    private fun dismissAlt() {
        try { altPop?.dismiss() } catch (e: Exception) { Log.w("AnyBoard", "dismissAlt failed", e) }
        altPop = null
    }

    private fun showPreview(ki: Int) {
        if (ki !in keys.indices || ki !in rects.indices) return
        val k = keys[ki]
        if (!previewOn || k.type != T_CHAR) return
        val r = rects[ki]
        val w = (r.width() * 1.25f).toInt().coerceAtLeast((44 * d).toInt())
        val h = (r.height() * 1.3f).toInt()
        val tv = pvText ?: TextView(context).also { it.gravity = Gravity.CENTER; it.textSize = 26f; pvText = it }
        tv.setTextColor(pal.text)
        tv.background = pill(pal.pop, h / 2f)
        tv.text = k.shown(upper, sym)
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val maxX = maxOf(0, resources.displayMetrics.widthPixels - w)
        val x = (loc[0] + r.centerX() - w / 2f).toInt().coerceIn(0, maxX)
        val y = (loc[1] + r.top - h - 2 * d).toInt()
        try {
            val p = pv ?: PopupWindow(tv, w, h).also { it.isClippingEnabled = false; it.isTouchable = false; pv = it }
            if (p.isShowing) p.update(x, y, w, h) else p.showAtLocation(this, Gravity.NO_GRAVITY, x, y)
        } catch (e: Exception) {
            pv = null
        }
    }

    private fun hidePreview() {
        try { pv?.dismiss() } catch (e: Exception) { Log.w("AnyBoard", "hidePreview failed", e) }
    }
}

/** Rounded-rectangle background (radius in pixels). Shared by the keyboard view and the service. */
fun roundedBg(color: Int, radiusPx: Float): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadius = radiusPx
    return g
}

/** Reports where a touch starts (screen position) before the children see it. */
class GateLayout(ctx: Context) : FrameLayout(ctx) {
    var onDown: ((Float, Float) -> Unit)? = null
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) onDown?.invoke(e.rawX, e.rawY)
        return super.dispatchTouchEvent(e)
    }
}

/** Resize grip for a bottom corner of the floating keyboard: three short diagonal lines. */
class CornerView(ctx: Context, private val left: Boolean, private val col: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    override fun onDraw(c: Canvas) {
        p.color = col
        val d = resources.displayMetrics.density
        p.strokeWidth = 1.8f * d
        val w = width.toFloat()
        val h = height.toFloat()
        // always the same size (16 dp), centred in the row, whatever the row height is
        val s = minOf(16f * d, h - 4f * d, w - 4f * d)
        if (s <= 0f) return
        val m = 8f * d
        val top = (h - s) / 2f
        for (i in 1..3) {
            val t = s * i / 3f
            if (left) c.drawLine(m, top + s - t, m + t, top + s, p)
            else c.drawLine(w - m, top + s - t, w - m - t, top + s, p)
        }
    }
}
