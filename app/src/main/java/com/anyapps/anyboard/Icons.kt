package com.anyapps.anyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** Vector-style icons drawn with Canvas (no image files, no dependencies). */
object Icons {
    const val GRID = 0
    const val IBEAM = 1
    const val KBD = 2
    const val CLIP = 3
    const val MIC = 4
    const val GEAR = 5
    const val PALETTE = 6
    const val ONEHAND = 7
    const val RESIZE = 8
    const val FLOAT = 9
    const val PIN = 10
    const val PIN_ON = 11
    const val BACK = 12
    const val CLOSE = 13
    const val SHIFT = 14
    const val SHIFT_ON = 15
    const val DEL = 16
    const val ENTER = 17
    const val LEFT = 18
    const val RIGHT = 19
    const val UP = 20
    const val DOWN = 21
    const val LSTART = 22
    const val LEND = 23
    const val TOP = 24
    const val BOTTOM = 25
    const val SMILE = 26
    const val LIST = 27

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rf = RectF()

    // ---- keyboard icon (from keyboard.svg, viewBox 24 x 24, stroke 1.5, round caps)
    // The drawing spans x 1.25..22.75 and y 4.25..19.75 (outline + half a stroke): 21.5 x 15.5 units, centre (12, 12).
    private const val KBD_W = 21.5f
    private const val KBD_H = 15.5f

    private val kbdOutline = Path().apply {
        moveTo(16f, 5f)
        cubicTo(18.8284f, 5f, 20.2426f, 5f, 21.1213f, 5.87868f)
        cubicTo(22f, 6.75736f, 22f, 8.17157f, 22f, 11f)
        lineTo(22f, 13f)
        cubicTo(22f, 15.8284f, 22f, 17.2426f, 21.1213f, 18.1213f)
        cubicTo(20.2426f, 19f, 18.8284f, 19f, 16f, 19f)
        lineTo(8f, 19f)
        cubicTo(5.17157f, 19f, 3.75736f, 19f, 2.87868f, 18.1213f)
        cubicTo(2f, 17.2426f, 2f, 15.8284f, 2f, 13f)
        lineTo(2f, 11f)
        cubicTo(2f, 8.17157f, 2f, 6.75736f, 2.87868f, 5.87868f)
        cubicTo(3.75736f, 5f, 5.17157f, 5f, 8f, 5f)
        lineTo(12f, 5f)   // the outline is open on the top edge between x = 12 and x = 16, as in the svg
    }

    private val kbdDots = floatArrayOf(
        6f, 9f, 6f, 12f, 9f, 9f, 9f, 12f, 12f, 9f, 12f, 12f, 15f, 9f, 15f, 12f, 18f, 9f, 18f, 12f
    )

    /** the keyboard icon with its centre at (cx, cy); k = screen pixels per svg unit */
    private fun kbd(c: Canvas, cx: Float, cy: Float, k: Float, color: Int) {
        c.save()
        c.translate(cx - 12f * k, cy - 12f * k)
        c.scale(k, k)
        p.color = color
        p.strokeWidth = 1.5f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.style = Paint.Style.STROKE
        c.drawPath(kbdOutline, p)
        c.drawLine(7f, 16f, 17f, 16f, p)   // space bar
        p.style = Paint.Style.FILL
        var i = 0
        while (i + 1 < kbdDots.size) { c.drawCircle(kbdDots[i], kbdDots[i + 1], 1f, p); i += 2 }
        c.restore()
    }

    /**
     * The keyboard icon as wide as `share` (0.70 = 70 %) of the background width w, its height following from the drawing
     * (21.5 : 15.5). If that would be taller than the background (h) the icon is made smaller until it fits.
     */
    fun drawKeyboardFit(c: Canvas, w: Float, h: Float, color: Int, share: Float = 0.70f) {
        val k = minOf(share * w / KBD_W, h / KBD_H)
        kbd(c, w / 2f, h / 2f, k, color)
    }

    fun draw(c: Canvas, id: Int, cx: Float, cy: Float, s: Float, color: Int) {
        p.color = color
        p.strokeWidth = s * 0.11f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.style = Paint.Style.STROKE
        fun fill() { p.style = Paint.Style.FILL }
        fun stroke() { p.style = Paint.Style.STROKE }
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            c.drawLine(cx + x1 * s, cy + y1 * s, cx + x2 * s, cy + y2 * s, p)
        }
        fun poly(close: Boolean, vararg v: Float) {
            path.reset()
            path.moveTo(cx + v[0] * s, cy + v[1] * s)
            var i = 2
            while (i + 1 < v.size) { path.lineTo(cx + v[i] * s, cy + v[i + 1] * s); i += 2 }
            if (close) path.close()
            c.drawPath(path, p)
        }
        fun rect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
            rf.set(cx + l * s, cy + t * s, cx + r * s, cy + b * s)
            c.drawRoundRect(rf, rad * s, rad * s, p)
        }
        when (id) {
            GRID -> {
                fill()
                for (dx in listOf(-0.5f, 0.5f)) for (dy in listOf(-0.5f, 0.5f)) rect(dx - 0.4f, dy - 0.4f, dx + 0.4f, dy + 0.4f, 0.15f)
            }
            // OWNER REQUIREMENT [R14] (README): the Select (I-beam) and Clipboard icons are drawn a bit WIDER than the others
            // (about 1.2 x). Like every icon they are sized from min(width, height) of their button, so they follow the toolbar
            // height (which follows the keyboard height setting); nothing is a fixed pixel size.
            IBEAM -> {
                line(0f, -0.9f, 0f, 0.9f); line(-0.38f, -0.9f, 0.38f, -0.9f); line(-0.38f, 0.9f, 0.38f, 0.9f)
                fill()
                poly(true, -1.1f, 0f, -0.6f, -0.45f, -0.6f, 0.45f)
                poly(true, 1.1f, 0f, 0.6f, -0.45f, 0.6f, 0.45f)
            }
            KBD -> kbd(c, cx, cy, 2f * s / KBD_W, color)   // here (not in an IconView) the icon is 2 units wide like the others
            // [R14]: wider board; the three text lines sit exactly in the middle of the free space between the clip and the bottom edge
            CLIP -> {
                rect(-1.0f, -0.7f, 1.0f, 0.9f, 0.16f)
                fill()
                rect(-0.5f, -0.9f, 0.5f, -0.5f, 0.12f)
                stroke()
                line(-0.6f, -0.1f, 0.6f, -0.1f); line(-0.6f, 0.2f, 0.6f, 0.2f); line(-0.6f, 0.5f, 0.2f, 0.5f)
            }
            MIC -> {
                fill()
                rect(-0.3f, -0.9f, 0.3f, 0.2f, 0.3f)
                stroke()
                rf.set(cx - 0.62f * s, cy - 0.5f * s, cx + 0.62f * s, cy + 0.5f * s)
                c.drawArc(rf, 0f, 180f, false, p)
                line(0f, 0.5f, 0f, 0.9f); line(-0.35f, 0.9f, 0.35f, 0.9f)
            }
            GEAR -> {
                c.drawCircle(cx, cy, s * 0.54f, p)
                c.drawCircle(cx, cy, s * 0.2f, p)
                fill()
                for (i in 0 until 8) {
                    c.save()
                    c.rotate(i * 45f, cx, cy)
                    rf.set(cx - 0.12f * s, cy - 0.9f * s, cx + 0.12f * s, cy - 0.6f * s)
                    c.drawRoundRect(rf, 0.05f * s, 0.05f * s, p)
                    c.restore()
                }
            }
            PALETTE -> {
                c.drawCircle(cx, cy, s * 0.9f, p)
                fill()
                c.drawCircle(cx - 0.35f * s, cy - 0.25f * s, s * 0.12f, p)
                c.drawCircle(cx + 0.05f * s, cy - 0.45f * s, s * 0.12f, p)
                c.drawCircle(cx + 0.45f * s, cy - 0.15f * s, s * 0.12f, p)
                c.drawCircle(cx - 0.2f * s, cy + 0.3f * s, s * 0.12f, p)
            }
            ONEHAND -> {
                rect(-0.5f, -0.9f, 0.5f, 0.9f, 0.15f)
                line(-0.2f, 0f, 0.2f, 0f)
                poly(false, 0.02f, -0.22f, 0.24f, 0f, 0.02f, 0.22f)
            }
            RESIZE -> {
                line(-0.9f, 0.9f, 0.9f, -0.9f)
                poly(false, 0.9f, -0.3f, 0.9f, -0.9f, 0.3f, -0.9f)
                poly(false, -0.9f, 0.3f, -0.9f, 0.9f, -0.3f, 0.9f)
            }
            FLOAT -> {
                rect(-1f, -0.9f, 1f, 0.3f, 0.18f)
                fill()
                for (r in 0..1) for (k in 0..3) c.drawCircle(cx + (-0.6f + k * 0.4f) * s, cy + (-0.6f + r * 0.3f) * s, s * 0.07f, p)
                stroke()
                line(-0.45f, 0.02f, 0.45f, 0.02f)
                line(-0.8f, 0.9f, 0.8f, 0.9f)
            }
            LIST -> {
                rect(-0.9f, -0.9f, 0.9f, 0.9f, 0.15f)
                fill()
                for (r in 0..2) {
                    c.drawCircle(cx - 0.5f * s, cy + (-0.45f + r * 0.45f) * s, s * 0.08f, p)
                }
                stroke()
                for (r in 0..2) line(-0.25f, -0.45f + r * 0.45f, 0.55f, -0.45f + r * 0.45f)
            }
            PIN, PIN_ON -> {
                c.save()
                c.rotate(40f, cx, cy)
                if (id == PIN_ON) fill() else stroke()
                rect(-0.3f, -0.9f, 0.3f, 0.05f, 0.12f)
                stroke()
                line(-0.55f, 0.05f, 0.55f, 0.05f)
                line(0f, 0.05f, 0f, 0.95f)
                c.restore()
            }
            BACK -> { line(0.8f, 0f, -0.8f, 0f); poly(false, -0.2f, -0.6f, -0.8f, 0f, -0.2f, 0.6f) }
            CLOSE -> { line(-0.6f, -0.6f, 0.6f, 0.6f); line(0.6f, -0.6f, -0.6f, 0.6f) }
            SHIFT, SHIFT_ON -> {
                if (id == SHIFT_ON) fill()
                poly(true, 0f, -0.9f, 0.85f, -0.05f, 0.4f, -0.05f, 0.4f, 0.8f, -0.4f, 0.8f, -0.4f, -0.05f, -0.85f, -0.05f)
            }
            DEL -> {
                poly(true, -0.95f, 0f, -0.4f, -0.7f, 0.9f, -0.7f, 0.9f, 0.7f, -0.4f, 0.7f)
                line(0f, -0.28f, 0.55f, 0.28f); line(0.55f, -0.28f, 0f, 0.28f)
            }
            ENTER -> {
                poly(false, 0.8f, -0.7f, 0.8f, 0.15f, -0.7f, 0.15f)
                poly(false, -0.2f, -0.45f, -0.7f, 0.15f, -0.2f, 0.75f)
            }
            LEFT -> poly(false, 0.35f, -0.8f, -0.4f, 0f, 0.35f, 0.8f)
            RIGHT -> poly(false, -0.35f, -0.8f, 0.4f, 0f, -0.35f, 0.8f)
            UP -> poly(false, -0.8f, 0.35f, 0f, -0.4f, 0.8f, 0.35f)
            DOWN -> poly(false, -0.8f, -0.35f, 0f, 0.4f, 0.8f, -0.35f)
            LSTART -> { line(-0.75f, -0.75f, -0.75f, 0.75f); poly(false, 0.5f, -0.65f, -0.15f, 0f, 0.5f, 0.65f) }
            LEND -> { line(0.75f, -0.75f, 0.75f, 0.75f); poly(false, -0.5f, -0.65f, 0.15f, 0f, -0.5f, 0.65f) }
            TOP -> { line(-0.75f, -0.75f, 0.75f, -0.75f); poly(false, -0.65f, 0.5f, 0f, -0.15f, 0.65f, 0.5f) }
            SMILE -> {
                c.drawCircle(cx, cy, s * 0.9f, p)
                fill()
                c.drawCircle(cx - 0.32f * s, cy - 0.25f * s, s * 0.1f, p)
                c.drawCircle(cx + 0.32f * s, cy - 0.25f * s, s * 0.1f, p)
                stroke()
                rf.set(cx - 0.5f * s, cy - 0.35f * s, cx + 0.5f * s, cy + 0.5f * s)
                c.drawArc(rf, 20f, 140f, false, p)
            }
            BOTTOM -> { line(-0.75f, 0.75f, 0.75f, 0.75f); poly(false, -0.65f, -0.5f, 0f, 0.15f, 0.65f, -0.5f) }
        }
    }
}

class IconView(ctx: Context, var iconId: Int, var color: Int, var bgColor: Int = 0, var scale: Float = 0.3f) : View(ctx) {
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (bgColor != 0) {
            bp.color = bgColor
            c.drawCircle(w / 2, h / 2, minOf(w, h) * 0.45f, bp)
        }
        if (iconId == Icons.KBD) {
            Icons.drawKeyboardFit(c, w, h, color, 0.70f)   // the keyboard icon covers 70 % of the background width
            return
        }
        Icons.draw(c, iconId, w / 2, h / 2, minOf(w, h) * scale, color)
    }
}

/** A rounded background painted smaller than its view: fx / fy = share of the width / height left free on each side. The view keeps its full touch area and its content is not squeezed. */
class FracBg(private val color: Int, private val radius: Float, private val fx: Float, private val fy: Float) : android.graphics.drawable.Drawable() {
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = this@FracBg.color }
    private val r = RectF()
    override fun draw(c: Canvas) {
        val b = bounds
        r.set(b.left + b.width() * fx, b.top + b.height() * fy, b.right - b.width() * fx, b.bottom - b.height() * fy)
        c.drawRoundRect(r, radius, radius, bp)
    }
    override fun setAlpha(a: Int) { bp.alpha = a; invalidateSelf() }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { bp.colorFilter = f; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
