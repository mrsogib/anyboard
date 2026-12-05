package com.anyapps.anyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.abs

class Pal(
    val bg: Int, val key: Int, val special: Int, val specialFg: Int, val text: Int,
    val accent: Int, val press: Int, val pop: Int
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
        fun onSpaceHold()
        fun onShiftHold()
        fun onSwipe(seq: String)
        fun onAlt(text: String)
        fun onHold(action: Int)
    }

    var listener: Listener? = null
    var pal = Pal(0, 0, 0, 0, 0, 0, 0, 0)

    // shift state, set by the service
    var upper = false   // letters are capital right now
    var power = false   // Shift was tapped on purpose: z x c v y get edit powers, number row shows symbols, space = clipboard
    var lock = false    // continuous caps
    var sym = false     // number row shows its symbols

    var previewOn = true
    var swipeOn = false
    var vibrateOn = true
    var soundOn = false
    var inset = 3.2f    // dp on each side of a key

    private val keys = ArrayList<Key>()
    private val rects = ArrayList<RectF>()
    private var rowsData: List<List<Key>> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val d = resources.displayMetrics.density
    private val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var pid = -1
    private var down = -1
    private var pressed = -1
    private var downX = 0f
    private var spX = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var consumed = false
    private var spaceSwiped = false
    private var swiping = false
    private var dblDrag = false
    private var lastSpaceUp = 0L
    private val path = StringBuilder()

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

    private val longRun = Runnable { onLong() }
    private val delRun = object : Runnable {
        override fun run() {
            listener?.onDelete()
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
        val rh = height.toFloat() / rowsData.size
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
    private fun effHold(k: Key): Int {
        if (k.type != T_CHAR) return 0
        return when (k.hold) {
            0 -> 0
            4 -> if (sym) 0 else 4
            else -> if (power) k.hold else 0
        }
    }

    private fun effAlts(k: Key): List<String> {
        if (k.type != T_CHAR) return emptyList()
        if (k.hold in 1..3 && power) return emptyList()
        if (k.hold == 5 && power) return emptyList()
        if (k.isNum && sym) return emptyList()
        if (!k.isNum && upper && k.shiftLabel != null) return emptyList()
        return k.altList
    }

    private fun keyAt(x: Float, y: Float): Int {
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
        for (i in keys.indices) {
            val k = keys[i]
            if (k.type == T_PAD) continue
            val r = rects[i]
            val kr = RectF(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins)
            val special = k.type != T_CHAR && k.type != T_SPACE
            val isShift = k.type == T_SHIFT
            fill.color = when {
                i == pressed -> pal.press
                isShift && power -> pal.accent
                special -> pal.special
                else -> pal.key
            }
            val rr = if (isShift || k.type == T_DEL) kr.height() / 2f else rad
            c.drawRoundRect(kr, rr, rr, fill)
            val fg = if (special) pal.specialFg else pal.text
            if (k.icon >= 0) {
                if (isShift) {
                    val col = if (power) onColor(pal.accent) else if (upper) pal.accent else fg
                    val sz = minOf(kr.height(), kr.width()) * 0.27f
                    Icons.draw(c, if (upper) Icons.SHIFT_ON else Icons.SHIFT, kr.centerX(), kr.centerY() - (if (lock) 2f * d else 0f), sz, col)
                    if (lock) {
                        fill.color = col
                        c.drawRect(kr.centerX() - 8f * d, kr.centerY() + sz * 0.95f, kr.centerX() + 8f * d, kr.centerY() + sz * 0.95f + 2f * d, fill)
                    }
                } else {
                    Icons.draw(c, k.icon, kr.centerX(), kr.centerY(), minOf(kr.height(), kr.width()) * 0.27f, fg)
                }
            } else {
                val lab = if (k.type == T_CHAR) k.shown(upper, sym) else if (k.type == T_SPACE && power) "Clipboard" else k.label
                tp.color = fg
                tp.textSize = (if (k.type == T_SPACE) 13f else if (lab.length > 2) 14f else 21f) * d
                val fm = tp.fontMetrics
                c.drawText(lab, kr.centerX(), kr.centerY() - (fm.ascent + fm.descent) / 2, tp)
            }
            val eh = effHold(k)
            if (eh != 0 && eh != 4) {
                tp.textSize = 9f * d
                tp.color = faded(pal.text)
                c.drawText(when (eh) { 1 -> "undo"; 2 -> "copy"; 3 -> "paste"; else -> "redo" }, kr.centerX(), kr.top + 11f * d, tp)
            } else if (eh == 4) {
                tp.textSize = 9f * d
                tp.color = faded(pal.text)
                c.drawText("clip", kr.right - 12f * d, kr.top + 11f * d, tp)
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

    @Suppress("DEPRECATION")
    private fun buzz() {
        if (vibrateOn) {
            try {
                if (Build.VERSION.SDK_INT >= 26) vib?.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
                else vib?.vibrate(12)
            } catch (e: Exception) {
            }
        }
        if (soundOn) am.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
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
        return true
    }

    private fun begin(e: MotionEvent, i: Int) {
        pid = e.getPointerId(i)
        val x = e.getX(i)
        val y = e.getY(i)
        lastX = x; lastY = y
        val ki = keyAt(x, y)
        if (ki < 0) return
        down = ki; pressed = ki; downX = x; spX = x
        consumed = false; spaceSwiped = false; swiping = false
        path.setLength(0)
        val k = keys[ki]
        buzz()
        val l = ltr(k)
        if (l != null) path.append(l)
        if (k.type == T_SPACE) dblDrag = SystemClock.uptimeMillis() - lastSpaceUp < 320
        if (k.type == T_DEL) {
            listener?.onDelete()
            handler.postDelayed(delRun, 400)
        } else if (k.type == T_CHAR && previewOn) showPreview(ki)
        if (k.type == T_SPACE) handler.postDelayed(longRun, 650)
        else if (k.type == T_SHIFT) handler.postDelayed(longRun, 450)
        else if (k.type == T_CHAR && (effHold(k) != 0 || effAlts(k).isNotEmpty())) handler.postDelayed(longRun, 400)
        invalidate()
    }

    private fun move(x: Float, y: Float) {
        lastX = x; lastY = y
        if (down < 0) return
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
            if (ki >= 0 && keys[ki].type == T_CHAR && ki != pressed) {
                pressed = ki
                handler.removeCallbacks(longRun)
                if (previewOn) showPreview(ki)
                invalidate()
            }
            if (swipeOn && ki >= 0) {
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
        if (down < 0) return
        val k = keys[down]
        val eh = effHold(k)
        if (k.type == T_SPACE) {
            consumed = true
            buzz()
            listener?.onSpaceHold()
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
            showAlts(pressed.coerceAtLeast(0))
        }
    }

    private fun finish() {
        handler.removeCallbacks(longRun)
        handler.removeCallbacks(delRun)
        hidePreview()
        if (down >= 0) {
            val k = keys[down]
            if (altPop != null) {
                val t = altItems.getOrNull(altSel)
                dismissAlt()
                if (t != null) listener?.onAlt(t)
            } else if (!consumed) {
                when (k.type) {
                    T_SPACE -> if (!spaceSwiped) {
                        lastSpaceUp = SystemClock.uptimeMillis()
                        listener?.onKey(k, " ")
                    }
                    T_CHAR -> if (swiping && swipeOn && path.length >= 3) listener?.onSwipe(path.toString())
                    else {
                        val kk = if (pressed >= 0) keys[pressed] else k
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
        down = -1; pressed = -1; pid = -1
        consumed = false; spaceSwiped = false; swiping = false
        path.setLength(0)
        dismissAlt()
        invalidate()
    }

    private fun cancelAll() {
        handler.removeCallbacks(longRun)
        handler.removeCallbacks(delRun)
        hidePreview()
        reset()
    }

    private fun pill(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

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
        hidePreview()
        val k = keys[ki]
        val items = effAlts(k).map { if (upper && !k.isNum) it.uppercase() else it }
        if (items.isEmpty()) return
        altItems = items
        val n = items.size
        altCols = if (n <= 6) n else (n + 1) / 2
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
                if (idx < n) { tv.text = items[idx]; altCells[idx] = tv }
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
        p.showAtLocation(this, Gravity.NO_GRAVITY, altLeft, altTop)
        altPop = p
        altSel = 0
        selectAlt(0)
    }

    private fun updateAlt(x: Float, y: Float) {
        val col = ((x + altLocX - altLeft - altPad) / altW).toInt().coerceIn(0, altCols - 1)
        val vr = ((y + altLocY - altTop - altPad) / altH).toInt().coerceIn(0, altRows - 1)
        val idx = (altRows - 1 - vr) * altCols + col
        if (idx < altItems.size && idx != altSel) selectAlt(idx)
    }

    private fun dismissAlt() {
        altPop?.dismiss()
        altPop = null
    }

    private fun showPreview(ki: Int) {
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
        val p = pv ?: PopupWindow(tv, w, h).also { it.isClippingEnabled = false; it.isTouchable = false; pv = it }
        if (p.isShowing) p.update(x, y, w, h) else p.showAtLocation(this, Gravity.NO_GRAVITY, x, y)
    }

    private fun hidePreview() {
        pv?.dismiss()
    }
}

/** Triangle drawn in a bottom corner of the floating keyboard: drag it to resize. */
class CornerView(ctx: Context, private val left: Boolean, private val col: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    override fun onDraw(c: Canvas) {
        p.color = col
        val w = width.toFloat()
        val h = height.toFloat()
        path.reset()
        if (left) { path.moveTo(0f, 0f); path.lineTo(0f, h); path.lineTo(w, h) }
        else { path.moveTo(w, 0f); path.lineTo(w, h); path.lineTo(0f, h) }
        path.close()
        c.drawPath(path, p)
    }
}
