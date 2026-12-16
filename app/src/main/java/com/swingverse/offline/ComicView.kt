package com.swingverse.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The start screen, drawn entirely in code (no image files): a full-screen red comic background
 * with fading halftone dots, the curved SWINGVERSE logo with its own dots, and four yellow label
 * buttons whose dots fade in a different direction each.
 *
 * Everything is laid out in a virtual 672 x 1500 space, scaled to fit the screen and centred.
 * The still parts are painted once into a bitmap; only the buttons are drawn per frame so the
 * UPDATE GAME glow can pulse cheaply.
 */
class ComicView(context: Context) : View(context) {

    enum class Btn { ONLINE, OFFLINE, UPDATE, RESET }

    var onPress: ((Btn) -> Unit)? = null
    var busy = false

    /** Greys out OFFLINE MODE while the game is not on the device yet. */
    var dimOffline = false
        set(v) {
            field = v
            invalidate()
        }

    /** When true the UPDATE GAME box pulses and the white NEW UPDATE tag shows. */
    var updateAvailable = false
        set(v) {
            field = v
            invalidate()
        }

    private val logo: Typeface = Typeface.createFromAsset(context.assets, "fonts/logo.ttf")
    private val ui: Typeface = Typeface.createFromAsset(context.assets, "fonts/ui.ttf")

    private var still: Bitmap? = null
    private val faces = HashMap<Btn, Face>()
    private var s = 1f
    private var ox = 0f
    private var oy = 0f
    private var pressed: Btn? = null

    private class Face(val bmp: Bitmap, val x0: Float, val y0: Float, val x1: Float, val y1: Float)

    // ------------------------------------------------------------ geometry

    private val btnPts = mapOf(
        Btn.ONLINE to floatArrayOf(92f, 608f, 470f, 602f, 460f, 683f, 101f, 695f),
        Btn.OFFLINE to floatArrayOf(200f, 793f, 597f, 790f, 588f, 876f, 209f, 883f),
        Btn.UPDATE to floatArrayOf(77f, 978f, 462f, 977f, 455f, 1063f, 83f, 1073f),
        Btn.RESET to floatArrayOf(222f, 1166f, 580f, 1166f, 572f, 1248f, 228f, 1259f),
    )
    private val btnLabel = mapOf(
        Btn.ONLINE to "ONLINE MODE",
        Btn.OFFLINE to "OFFLINE MODE",
        Btn.UPDATE to "UPDATE GAME",
        Btn.RESET to "RESET GAME",
    )

    private val ink = col("#0A080C")
    private val yellow = col("#FFD21F")

    private class Lcg(var seed: Long) {
        fun f(): Float {
            seed = (seed * 1103515245L + 12345L) and 0x7fffffffL
            return (seed / 2147483648.0).toFloat()
        }
    }

    private fun col(hex: String, a: Int = 255): Int = (Color.parseColor(hex) and 0x00FFFFFF) or (a shl 24)

    private fun pathOf(p: FloatArray): Path {
        val path = Path()
        path.moveTo(p[0], p[1])
        var i = 2
        while (i < p.size) {
            path.lineTo(p[i], p[i + 1])
            i += 2
        }
        path.close()
        return path
    }

    private fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

    /**
     * Halftone dots on a hex lattice. The dot radius is maxR times strength(x, y), so the dots
     * shrink and vanish wherever the strength falls to zero.
     */
    private inline fun dots(
        c: Canvas, p: Paint, x0: Float, y0: Float, x1: Float, y1: Float,
        spacing: Float, maxR: Float, strength: (Float, Float) -> Float,
    ) {
        var j = 0
        var y = y0
        while (y < y1) {
            var x = x0 + if (j % 2 == 1) spacing / 2f else 0f
            while (x < x1) {
                val r = maxR * strength(x, y)
                if (r > 0.5f) c.drawCircle(x, y, r, p)
                x += spacing
            }
            y += spacing * 0.866f
            j++
        }
    }

    // ------------------------------------------------------------ still layer

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        s = min(w / 672f, h / 1500f)
        ox = (w - 672f * s) / 2f
        oy = (h - 1500f * s) / 2f
        try {
            still = renderStill(w, h)
            faces.clear()
            for (b in Btn.values()) faces[b] = renderFace(b)
        } catch (e: OutOfMemoryError) {
            still = null
        }
    }

    private fun renderStill(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(col("#C41E24"))
        c.translate(ox, oy)
        c.scale(s, s)
        drawBackgroundDots(c, w, h)
        drawTitle(c)
        drawMarks(c)
        return bmp
    }

    /** Dark-red dots, big at the top-left corner and softly at the bottom-right, fading out. */
    private fun drawBackgroundDots(c: Canvas, w: Int, h: Int) {
        val vx0 = -ox / s
        val vy0 = -oy / s
        val vx1 = (w - ox) / s
        val vy1 = (h - oy) / s
        val diag = hypot(vx1 - vx0, vy1 - vy0)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = col("#8A1017", 210)
        dots(c, p, vx0, vy0, vx1, vy1, 9f, 3.7f) { x, y ->
            val a = clamp01(1f - hypot(x - vx0, y - vy0) / (diag * 0.62f))
            val b = clamp01(1f - hypot(vx1 - x, vy1 - y) / (diag * 0.30f)) * 0.7f
            if (a > b) a else b
        }
    }

    /** Baseline of the logo: a smile, ends high and the middle low. x is in virtual units. */
    private fun curveY(x: Float): Float {
        val t = (x - 30f) / 612f
        val u = 1f - t
        return u * u * 265f + 2f * t * u * 445f + t * t * 265f
    }

    private fun drawTitle(c: Canvas) {
        val txt = "SWINGVERSE"
        val path = Path()
        path.moveTo(30f, 265f)
        path.quadTo(336f, 445f, 642f, 265f)
        val len = PathMeasure(path, false).length

        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = logo
        p.textSize = 100f
        p.textSize = 100f * (len * 0.92f) / p.measureText(txt)
        p.strokeJoin = Paint.Join.ROUND
        val off = (len - p.measureText(txt)) / 2f

        // black glow, then a hard black shadow
        p.style = Paint.Style.FILL_AND_STROKE
        for ((w, a) in listOf(34f to 28, 26f to 40, 18f to 60)) {
            p.strokeWidth = w
            p.color = col("#000000", a)
            c.drawTextOnPath(txt, path, off, 0f, p)
        }
        c.save()
        c.translate(4f, 5f)
        p.strokeWidth = 14f
        p.color = ink
        c.drawTextOnPath(txt, path, off, 0f, p)
        c.restore()

        // outline
        p.style = Paint.Style.STROKE
        p.strokeWidth = 7f
        p.color = ink
        c.drawTextOnPath(txt, path, off, 0f, p)

        // red letters with lighter dots that start at the tops and fade downward
        val cap = 0.72f * p.textSize
        val layer = c.saveLayer(RectF(0f, 40f, 672f, 560f), null)
        p.style = Paint.Style.FILL
        p.color = col("#D8242C")
        c.drawTextOnPath(txt, path, off, 0f, p)
        val dp = Paint(Paint.ANTI_ALIAS_FLAG)
        dp.color = col("#FF8A7C", 230)
        dp.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        dots(c, dp, 20f, 40f, 652f, 520f, 6f, 2.6f) { x, y ->
            clamp01(1f - (y - (curveY(x) - cap)) / (cap * 0.85f))
        }
        c.restoreToCount(layer)
    }

    private fun drawMarks(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.color = ink
        p.strokeWidth = 6f
        c.drawLine(474f, 574f, 490f, 586f, p)
        c.drawLine(492f, 570f, 510f, 580f, p)
        c.drawLine(499f, 591f, 514f, 604f, p)
        p.strokeWidth = 5f
        c.drawLine(68f, 701f, 98f, 717f, p)
        c.drawLine(78f, 717f, 104f, 733f, p)
        c.drawLine(64f, 713f, 80f, 717f, p)
    }

    /** Where the dots of each yellow box are densest: every box fades its own way. */
    private fun fade(b: Btn, x: Float, y: Float, x0: Float, y0: Float, x1: Float, y1: Float): Float {
        val w = x1 - x0
        val h = y1 - y0
        return when (b) {
            Btn.ONLINE -> clamp01(1f - (x - x0) / (w * 0.62f)) // dense at the left edge
            Btn.OFFLINE -> clamp01(1f - (x1 - x) / (w * 0.62f)) // dense at the right edge
            Btn.UPDATE -> clamp01(1f - (y1 - y) / (h * 0.95f)) // dense at the bottom edge
            Btn.RESET -> clamp01(1f - hypot(x - x1, y - y0) / (w * 0.7f)) // from the top-right corner
        }
    }

    /** The yellow face of one button with its darker fading dots, painted once. */
    private fun renderFace(b: Btn): Face {
        val pts = btnPts.getValue(b)
        var x0 = 99999f
        var y0 = 99999f
        var x1 = 0f
        var y1 = 0f
        var i = 0
        while (i < pts.size) {
            x0 = min(x0, pts[i]); x1 = maxOf(x1, pts[i])
            y0 = min(y0, pts[i + 1]); y1 = maxOf(y1, pts[i + 1])
            i += 2
        }
        val bw = ceil((x1 - x0) * s).toInt().coerceAtLeast(1)
        val bh = ceil((y1 - y0) * s).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(bw / (x1 - x0), bh / (y1 - y0))
        c.translate(-x0, -y0)
        val path = pathOf(pts)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = yellow
        c.drawPath(path, p)
        c.save()
        c.clipPath(path)
        p.color = col("#D79A00", 215)
        dots(c, p, x0, y0, x1, y1, 7f, 2.7f) { x, y -> fade(b, x, y, x0, y0, x1, y1) }
        c.restore()
        return Face(bmp, x0, y0, x1, y1)
    }

    // ------------------------------------------------------------ live layer

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(col("#C41E24"))
        still?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(s, s)
        val pulse = 0.55f + 0.45f * sin(SystemClock.uptimeMillis() / 170.0).toFloat()
        for (b in Btn.values()) drawButton(canvas, b, pulse)
        if (updateAvailable) {
            drawBolts(canvas, pulse)
            drawNewTag(canvas)
        }
        canvas.restore()
        if (updateAvailable) postInvalidateOnAnimation()
    }

    private fun drawButton(c: Canvas, b: Btn, pulse: Float) {
        val pts = btnPts.getValue(b)
        val down = pressed == b
        val dx = if (down) 4f else 0f
        val shadow = if (down) 4f else 8f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.save()
        c.translate(dx, dx)

        if (b == Btn.UPDATE && updateAvailable) {
            p.style = Paint.Style.STROKE
            p.strokeJoin = Paint.Join.ROUND
            val outline = pathOf(pts)
            val rings = listOf(
                88f to 18, 76f to 24, 64f to 30, 52f to 40, 42f to 52,
                32f to 68, 24f to 88, 16f to 116, 10f to 150, 5f to 200,
            )
            for ((w, a) in rings) {
                p.strokeWidth = w
                p.color = col("#FFE45E", (a * (0.4f + pulse)).toInt().coerceIn(0, 255))
                c.drawPath(outline, p)
            }
        }

        p.style = Paint.Style.FILL
        p.color = ink
        c.drawPath(offsetPath(pts, shadow, shadow + 1f), p)

        val face = pathOf(pts)
        val f = faces[b]
        if (f != null) {
            c.drawBitmap(f.bmp, null, RectF(f.x0, f.y0, f.x1, f.y1), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            p.color = yellow
            c.drawPath(face, p)
        }
        if (b == Btn.OFFLINE && dimOffline) {
            p.color = Color.argb(110, 40, 10, 20)
            c.drawPath(face, p)
        }
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = 5f
        p.color = ink
        c.drawPath(face, p)

        // label (font 2, spaced out), tilted along the top edge of the box
        val label = btnLabel.getValue(b)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        tp.typeface = ui
        tp.textAlign = Paint.Align.CENTER
        tp.letterSpacing = 0.14f
        tp.textSize = 46f
        val maxW = 0.78f * (pts[2] - pts[0])
        tp.textSize = min(58f, 46f * maxW / tp.measureText(label))
        tp.style = Paint.Style.FILL_AND_STROKE
        tp.strokeWidth = 3.2f
        tp.color = ink
        val cx = (pts[0] + pts[2] + pts[4] + pts[6]) / 4f
        val cy = (pts[1] + pts[3] + pts[5] + pts[7]) / 4f
        val ang = Math.toDegrees(atan2((pts[3] - pts[1]).toDouble(), (pts[2] - pts[0]).toDouble())).toFloat()
        val fm = tp.fontMetrics
        c.save()
        c.rotate(ang, cx, cy)
        c.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, tp)
        c.restore()
        c.restore()
    }

    private fun offsetPath(pts: FloatArray, dx: Float, dy: Float): Path {
        val q = FloatArray(pts.size)
        for (i in pts.indices) q[i] = pts[i] + if (i % 2 == 0) dx else dy
        return pathOf(q)
    }

    private fun drawBolts(c: Canvas, pulse: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        val a = (120 + 135 * pulse).toInt().coerceAtMost(255)
        for ((x, y) in listOf(100f to 956f, 430f to 948f, 462f to 1086f, 150f to 1094f)) {
            val bolt = Path()
            bolt.moveTo(x, y)
            bolt.lineTo(x + 9f, y + 12f)
            bolt.lineTo(x + 2f, y + 14f)
            bolt.lineTo(x + 13f, y + 30f)
            p.strokeWidth = 4f
            p.color = col("#FFF27A", a)
            c.drawPath(bolt, p)
            p.strokeWidth = 1.6f
            p.color = col("#FFFFFF", a)
            c.drawPath(bolt, p)
        }
    }

    /** White NEW UPDATE tag (font 2) on the top-right of the UPDATE GAME box, tilted clockwise. */
    private fun drawNewTag(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = ui
        p.textSize = 35f
        p.letterSpacing = 0.14f
        p.textAlign = Paint.Align.CENTER
        p.strokeJoin = Paint.Join.ROUND
        val fm = p.fontMetrics
        val base = 971f - (fm.ascent + fm.descent) / 2f
        c.save()
        c.rotate(9f, 412f, 971f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 12f
        p.color = ink
        c.drawText("NEW UPDATE", 412f, base, p)
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        c.drawText("NEW UPDATE", 412f, base, p)
        c.restore()
    }

    // ------------------------------------------------------------ touch

    private fun inside(p: FloatArray, x: Float, y: Float): Boolean {
        var hit = false
        val n = p.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = p[2 * i]
            val yi = p[2 * i + 1]
            val xj = p[2 * j]
            val yj = p[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) hit = !hit
            j = i
        }
        return hit
    }

    private fun buttonAt(x: Float, y: Float): Btn? {
        val vx = (x - ox) / s
        val vy = (y - oy) / s
        for (b in Btn.values().reversed()) if (inside(btnPts.getValue(b), vx, vy)) return b
        return null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (busy) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = buttonAt(e.x, e.y)
                invalidate()
                return pressed != null
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed != null && buttonAt(e.x, e.y) != pressed) {
                    pressed = null
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val b = pressed
                pressed = null
                invalidate()
                if (b != null && buttonAt(e.x, e.y) == b) {
                    performClick()
                    onPress?.invoke(b)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = null
                invalidate()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
