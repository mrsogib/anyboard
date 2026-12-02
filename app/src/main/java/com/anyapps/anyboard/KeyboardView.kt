package com.anyapps.anyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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
    val bg: Int, val key: Int, val special: Int, val text: Int,
    val accent: Int, val press: Int, val pop: Int
)

class KeyboardView(ctx: Context) : View(ctx) {
    interface Listener {
        fun onKey(k: Key, text: String)
        fun onAction(k: Key)
        fun onDelete()
        fun onCursor(dir: Int)
        fun onSpaceHold()
        fun onSwipe(seq: String)
        fun onAlt(text: String)
        fun onHold(action: Int)
    }

    var listener: Listener? = null
    var pal = Pal(0, 0, 0, 0, 0, 0, 0)
    var shift = 0
    var previewOn = true
    var swipeOn = false
    var vibrateOn = true
    var soundOn = false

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
    private val path = StringBuilder()

    private var altPop: PopupWindow? = null
    private var altRow: LinearLayout? = null
    private var altItems: List<String> = emptyList()
    private var altSel = 0
    private var altLeft = 0
    private var altW = 1
    private var altLoc0 = 0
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

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        relayout()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) cancelAll()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAll()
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

    override fun onDraw(c: Canvas) {
        c.drawColor(pal.bg)
        val ins = 2.5f * d
        val rad = 7f * d
        for (i in keys.indices) {
            val k = keys[i]
            if (k.type == T_PAD) continue
            val r = rects[i]
            val kr = RectF(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins)
            val special = k.type != T_CHAR && k.type != T_SPACE
            val shiftOn = k.type == T_SHIFT && shift != 0
            fill.color = when {
                i == pressed -> pal.press
                shiftOn -> pal.accent
                special -> pal.special
                else -> pal.key
            }
            c.drawRoundRect(kr, rad, rad, fill)
            val lab = if (k.type == T_CHAR) k.shown(shift != 0) else k.label
            tp.color = if (shiftOn) pal.bg else pal.text
            tp.textSize = (if (k.type == T_SPACE) 13f else if (lab.length > 2) 14f else 21f) * d
            val fm = tp.fontMetrics
            c.drawText(lab, kr.centerX(), kr.centerY() - (fm.ascent + fm.descent) / 2, tp)
            if (k.type == T_SHIFT && shift == 2) {
                c.drawRect(kr.centerX() - 8f * d, kr.bottom - 8f * d, kr.centerX() + 8f * d, kr.bottom - 6f * d, tp)
            }
            if (k.hold != 0) {
                tp.textSize = 9f * d
                tp.color = (pal.text and 0x00FFFFFF) or 0x99000000.toInt()
                c.drawText(when (k.hold) { 1 -> "undo"; 2 -> "copy"; else -> "paste" }, kr.centerX(), kr.top + 11f * d, tp)
            }
            if (k.type == T_CHAR && k.alts.isNotBlank()) {
                tp.textSize = 10f * d
                tp.color = (pal.text and 0x00FFFFFF) or 0x99000000.toInt()
                c.drawText(k.altList[0], kr.right - 8f * d, kr.top + 12f * d, tp)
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
            MotionEvent.ACTION_POINTER_DOWN -> { finish(lastX, lastY); begin(e, e.actionIndex) }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pid)
                if (i >= 0) move(e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_POINTER_UP ->
                if (e.getPointerId(e.actionIndex) == pid) finish(e.getX(e.actionIndex), e.getY(e.actionIndex))
            MotionEvent.ACTION_UP -> if (e.getPointerId(0) == pid) finish(e.x, e.y) else reset()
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
        if (k.type == T_DEL) {
            listener?.onDelete()
            handler.postDelayed(delRun, 400)
        } else if (k.type == T_CHAR && previewOn) showPreview(ki)
        if ((k.type == T_CHAR && (k.alts.isNotBlank() || k.hold != 0)) || k.type == T_SPACE) handler.postDelayed(longRun, 380)
        invalidate()
    }

    private fun move(x: Float, y: Float) {
        lastX = x; lastY = y
        if (down < 0) return
        if (altPop != null) { updateAlt(x); return }
        val k = keys[down]
        if (k.type == T_SPACE) {
            if (consumed) return
            val step = 14f * d
            if (abs(x - spX) >= step) {
                handler.removeCallbacks(longRun)
                val dir = if (x > spX) 1 else -1
                spX += dir * step
                spaceSwiped = true
                listener?.onCursor(dir)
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
        if (k.type == T_SPACE) {
            consumed = true
            buzz()
            listener?.onSpaceHold()
        } else if (k.type == T_CHAR && k.hold != 0) {
            consumed = true
            hidePreview()
            buzz()
            listener?.onHold(k.hold)
        } else if (k.type == T_CHAR && k.alts.isNotBlank()) {
            buzz()
            showAlts(pressed.coerceAtLeast(0))
        }
    }

    private fun finish(x: Float, y: Float) {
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
                    T_SPACE -> if (!spaceSwiped) listener?.onKey(k, " ")
                    T_CHAR -> if (swiping && swipeOn && path.length >= 3) listener?.onSwipe(path.toString())
                    else {
                        val kk = if (pressed >= 0) keys[pressed] else k
                        listener?.onKey(kk, kk.shown(shift != 0))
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

    private fun showAlts(ki: Int) {
        hidePreview()
        val items = keys[ki].altList
        if (items.isEmpty()) return
        altItems = items
        altSel = 0
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.setBackgroundColor(pal.pop)
        val iw = (44 * d).toInt()
        val ih = (52 * d).toInt()
        items.forEachIndexed { i, s ->
            val tv = TextView(context)
            tv.text = s
            tv.gravity = Gravity.CENTER
            tv.textSize = 22f
            tv.setTextColor(pal.text)
            tv.setBackgroundColor(if (i == 0) pal.accent else 0)
            row.addView(tv, LinearLayout.LayoutParams(iw, ih))
        }
        val w = iw * items.size
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val r = rects[ki]
        val maxX = maxOf(0, resources.displayMetrics.widthPixels - w)
        val x = (loc[0] + r.centerX() - w / 2f).toInt().coerceIn(0, maxX)
        val y = (loc[1] + r.top - ih - 4 * d).toInt()
        val p = PopupWindow(row, w, ih)
        p.isClippingEnabled = false
        p.isTouchable = false
        p.showAtLocation(this, Gravity.NO_GRAVITY, x, y)
        altPop = p; altRow = row; altLeft = x; altW = iw; altLoc0 = loc[0]
    }

    private fun updateAlt(x: Float) {
        val idx = ((x + altLoc0 - altLeft) / altW).toInt().coerceIn(0, altItems.size - 1)
        if (idx != altSel) {
            altRow?.getChildAt(altSel)?.setBackgroundColor(0)
            altRow?.getChildAt(idx)?.setBackgroundColor(pal.accent)
            altSel = idx
        }
    }

    private fun dismissAlt() {
        altPop?.dismiss()
        altPop = null
        altRow = null
    }

    private fun showPreview(ki: Int) {
        val k = keys[ki]
        if (!previewOn || k.type != T_CHAR) return
        val r = rects[ki]
        val w = (r.width() * 1.25f).toInt().coerceAtLeast((40 * d).toInt())
        val h = (r.height() * 1.35f).toInt()
        val tv = pvText ?: TextView(context).also { it.gravity = Gravity.CENTER; it.textSize = 26f; pvText = it }
        tv.setTextColor(pal.text)
        tv.setBackgroundColor(pal.pop)
        tv.text = k.shown(shift != 0)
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
