package com.swingverse.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The start screen, drawn entirely in code in the style of the comic-panel mockup:
 * seven panels with speed lines and halftone dots, a night skyline, the logo, and four
 * yellow label buttons. Nothing here is an image file.
 *
 * Everything is laid out in a virtual 672 x 1500 space and scaled to fit the screen.
 * The still parts are painted once into a bitmap; only the buttons are drawn per frame,
 * so the UPDATE GAME glow can pulse cheaply.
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
    private var s = 1f
    private var ox = 0f
    private var oy = 0f
    private var pressed: Btn? = null

    // ------------------------------------------------------------ geometry

    private class Panel(
        val pts: FloatArray,
        val base: String,
        val light: String,
        val dark: String,
        val fx: Float,
        val fy: Float,
        val seed: Long,
    )

    private val panels = listOf(
        Panel(floatArrayOf(18f, 24f, 291f, 24f, 338f, 372f, 18f, 432f), "#1F4E9A", "#4FA0E6", "#10306E", 300f, 340f, 11),
        Panel(floatArrayOf(291f, 24f, 655f, 24f, 655f, 297f, 338f, 372f), "#C41E24", "#F0646C", "#8A0F16", 300f, 330f, 22),
        Panel(floatArrayOf(18f, 432f, 338f, 372f, 408f, 727f, 18f, 822f), "#C41E24", "#E85660", "#7E0E14", 380f, 560f, 33),
        Panel(floatArrayOf(338f, 372f, 655f, 297f, 655f, 666f, 408f, 727f), "#1D4C93", "#4A9BE0", "#10306E", 345f, 470f, 44),
        Panel(floatArrayOf(18f, 1212f, 333f, 1172f, 388f, 1478f, 18f, 1478f), "#C41E24", "#E85660", "#7E0E14", 330f, 1215f, 55),
        Panel(floatArrayOf(333f, 1172f, 655f, 1100f, 655f, 1478f, 388f, 1478f), "#6A2A8E", "#E8366E", "#3A1458", 340f, 1180f, 66),
    )
    private val cityPts = floatArrayOf(18f, 822f, 408f, 727f, 655f, 666f, 655f, 1100f, 333f, 1172f, 18f, 1212f)

    private val btnPts = mapOf(
        Btn.ONLINE to floatArrayOf(92f, 263f, 470f, 257f, 460f, 338f, 101f, 350f),
        Btn.OFFLINE to floatArrayOf(200f, 443f, 597f, 440f, 588f, 526f, 209f, 533f),
        Btn.UPDATE to floatArrayOf(77f, 992f, 462f, 991f, 455f, 1077f, 83f, 1087f),
        Btn.RESET to floatArrayOf(222f, 1210f, 580f, 1210f, 572f, 1292f, 228f, 1303f),
    )
    private val btnLabel = mapOf(
        Btn.ONLINE to "ONLINE MODE",
        Btn.OFFLINE to "OFFLINE MODE",
        Btn.UPDATE to "UPDATE GAME",
        Btn.RESET to "RESET GAME",
    )

    private val cream = col("#EFE3C8")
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

    // ------------------------------------------------------------ still layer

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        s = min(w / 672f, h / 1500f)
        ox = (w - 672f * s) / 2f
        oy = (h - 1500f * s) / 2f
        still = try {
            renderStill(w, h)
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    private fun renderStill(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(cream)
        c.translate(ox, oy)
        c.scale(s, s)
        for (pn in panels) drawPanel(c, pn)
        drawCity(c)
        drawGutters(c)
        drawTitle(c)
        drawMarks(c)
        return bmp
    }

    private fun drawPanel(c: Canvas, pn: Panel) {
        val path = pathOf(pn.pts)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = col(pn.base)
        c.drawPath(path, p)
        c.save()
        c.clipPath(path)
        rays(c, pn.fx, pn.fy, col(pn.light), col(pn.dark), pn.seed)
        var x0 = 9999f
        var y0 = 9999f
        var x1 = 0f
        var y1 = 0f
        var i = 0
        while (i < pn.pts.size) {
            x0 = min(x0, pn.pts[i]); x1 = maxOf(x1, pn.pts[i])
            y0 = min(y0, pn.pts[i + 1]); y1 = maxOf(y1, pn.pts[i + 1])
            i += 2
        }
        halftone(c, pn.fx, pn.fy, col(pn.dark, 120), x0, y0, x1, y1, 9f)
        c.restore()
    }

    /** Speed lines fanning out from a focal point, alternating light and dark. */
    private fun rays(c: Canvas, fx: Float, fy: Float, light: Int, dark: Int, seed: Long) {
        val r = Lcg(seed)
        var a = r.f() * 6.28f
        val r0 = 70f
        val rr = 2200f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val path = Path()
        while (a < 6.28f + 1.0f) {
            val w = Math.toRadians((0.3f + r.f() * 1.4f).toDouble()).toFloat()
            val useLight = r.f() < 0.5f
            val al = (95 + r.f() * 70).toInt()
            path.reset()
            path.moveTo(fx + r0 * cos(a), fy + r0 * sin(a))
            path.lineTo(fx + rr * cos(a), fy + rr * sin(a))
            path.lineTo(fx + rr * cos(a + w), fy + rr * sin(a + w))
            path.lineTo(fx + r0 * cos(a + w), fy + r0 * sin(a + w))
            path.close()
            p.color = ((if (useLight) light else dark) and 0x00FFFFFF) or (al shl 24)
            c.drawPath(path, p)
            a += Math.toRadians((1.2f + r.f() * 3.2f).toDouble()).toFloat()
        }
    }

    /** Printed-comic dots that grow with the distance from the focal point. */
    private fun halftone(
        c: Canvas, fx: Float, fy: Float, color: Int,
        x0: Float, y0: Float, x1: Float, y1: Float, spacing: Float,
    ) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = color
        var j = 0
        var y = y0
        while (y < y1) {
            var x = x0 + if (j % 2 == 1) spacing / 2f else 0f
            while (x < x1) {
                val dx = x - fx
                val dy = y - fy
                val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                val t = ((dist - 150f) / 420f).coerceIn(0f, 1f)
                val rad = 3.4f * t
                if (rad > 0.6f) c.drawCircle(x, y, rad, p)
                x += spacing
            }
            y += spacing * 0.866f
            j++
        }
    }

    private fun drawCity(c: Canvas) {
        val path = pathOf(cityPts)
        c.save()
        c.clipPath(path)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 670f, 0f, 1215f,
            intArrayOf(Color.rgb(11, 38, 56), Color.rgb(26, 98, 112), Color.rgb(74, 44, 122)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(18f, 670f, 655f, 1215f, p)
        p.shader = null

        val r = Lcg(77)
        p.color = col("#081024", 24)
        repeat(16) {
            val cx = 120f + r.f() * 440f
            val cy = 845f + r.f() * 120f
            val rr = 40f + r.f() * 70f
            c.drawOval(RectF(cx - rr * 1.6f, cy - rr * 0.6f, cx + rr * 1.6f, cy + rr * 0.6f), p)
        }
        halftone(c, 330f, 990f, col("#0A1C30", 120), 18f, 822f, 655f, 1100f, 8f)
        buildings(c)
        c.restore()
    }

    private fun windows(
        c: Canvas, x0: Float, x1: Float, top: Float, bot: Float,
        lit: List<String>, seed: Long, dens: Float = 0.32f,
    ) {
        val r = Lcg(seed)
        val p = Paint()
        var y = top + 8f
        while (y < bot - 6f) {
            var x = x0 + 5f
            while (x < x1 - 6f) {
                if (r.f() < dens) {
                    p.color = col(lit[(r.f() * lit.size).toInt() % lit.size], 230)
                    c.drawRect(x, y, x + 3.4f, y + 5.4f, p)
                }
                x += 7.2f
            }
            y += 9.5f
        }
    }

    private fun tower(c: Canvas, x0: Float, x1: Float, top: Float, color: String, lit: List<String>, seed: Long, bot: Float = 1215f) {
        val p = Paint()
        p.color = col(color)
        c.drawRect(x0, top, x1, bot, p)
        windows(c, x0, x1, top, bot, lit, seed)
    }

    private fun buildings(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // far layer
        tower(c, 40f, 92f, 985f, "#2A2358", listOf("#B07CFF", "#46D9E0"), 3)
        tower(c, 300f, 332f, 990f, "#26224F", listOf("#46D9E0"), 4)
        tower(c, 355f, 420f, 958f, "#25285A", listOf("#46D9E0", "#FF5A7A"), 5)
        tower(c, 430f, 478f, 1010f, "#2B2358", listOf("#B07CFF"), 6)

        // the tall pink-lit tower
        p.color = col("#FF5A8A", 22)
        c.drawRect(166f - 26f, 930f, 166f + 26f, 1215f, p)
        c.drawRect(166f - 16f, 940f, 166f + 16f, 1215f, p)
        p.color = col("#3A2060")
        c.drawPath(
            pathOf(floatArrayOf(135f, 1215f, 135f, 985f, 150f, 985f, 150f, 955f, 160f, 955f, 160f, 925f, 167f, 925f, 167f, 885f, 169f, 885f, 169f, 925f, 176f, 925f, 176f, 955f, 188f, 955f, 188f, 985f, 200f, 985f, 200f, 1215f)),
            p,
        )
        p.color = col("#C23A66", 200)
        c.drawPath(
            pathOf(floatArrayOf(150f, 985f, 150f, 955f, 160f, 955f, 160f, 925f, 167f, 925f, 167f, 885f, 169f, 885f, 169f, 925f, 176f, 925f, 176f, 955f, 188f, 955f, 188f, 985f)),
            p,
        )
        p.color = col("#FF9BB0", 190)
        for (i in 0 until 7) c.drawRect(156f, 940f + i * 7f, 182f, 942f + i * 7f, p)

        // teal skyscraper
        p.color = col("#1B5E7A")
        c.drawPath(pathOf(floatArrayOf(488f, 1215f, 488f, 925f, 500f, 905f, 540f, 918f, 548f, 1215f)), p)
        p.color = col("#2FA0B8", 120)
        c.drawPath(pathOf(floatArrayOf(500f, 905f, 540f, 918f, 548f, 1215f, 520f, 1215f, 520f, 912f)), p)
        windows(c, 488f, 548f, 925f, 1215f, listOf("#8CF3FF", "#46D9E0"), 8, 0.34f)

        // right edge and left edge
        tower(c, 588f, 655f, 896f, "#233B72", listOf("#8CF3FF", "#46D9E0"), 9)
        p.color = col("#233B72")
        c.drawRect(600f, 872f, 640f, 896f, p)
        tower(c, 618f, 655f, 868f, "#1C2F66", listOf("#8CF3FF"), 10)
        tower(c, 18f, 56f, 948f, "#1C2A5E", listOf("#FF6A8A", "#46D9E0"), 11)

        // dark foreground rooftops
        val r = Lcg(21)
        var x = 18f
        while (x < 655f) {
            val w = 22f + r.f() * 34f
            val top = 1085f + r.f() * 60f
            tower(c, x, x + w, top, "#0C1030", listOf("#FF4A5C", "#C08CFF"), (r.f() * 1000f).toLong(), 1215f)
            x += w + 2f
        }
    }

    /** Cream gutters with a thin black edge, a black frame, and nothing outside it. */
    private fun drawGutters(c: Canvas) {
        c.save()
        c.clipRect(18f, 24f, 655f, 1478f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        val outlines = ArrayList<Path>()
        for (pn in panels) outlines.add(pathOf(pn.pts))
        outlines.add(pathOf(cityPts))
        p.color = ink
        p.strokeWidth = 19f
        for (o in outlines) c.drawPath(o, p)
        p.color = cream
        p.strokeWidth = 14f
        for (o in outlines) c.drawPath(o, p)
        c.restore()

        p.style = Paint.Style.FILL
        p.color = cream
        c.drawRect(-400f, -400f, 1100f, 23f, p)
        c.drawRect(-400f, -400f, 17f, 1900f, p)
        c.drawRect(656f, -400f, 1100f, 1900f, p)
        c.drawRect(-400f, 1479f, 1100f, 1900f, p)
        p.style = Paint.Style.STROKE
        p.color = ink
        p.strokeWidth = 3f
        c.drawRect(18f, 24f, 655f, 1478f, p)
    }

    private fun drawTitle(c: Canvas) {
        val txt = "SWINGVERSE"
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = logo
        p.textSize = 112f
        p.textSize = 112f * 545f / p.measureText(txt)
        p.textAlign = Paint.Align.CENTER
        p.strokeJoin = Paint.Join.ROUND
        val fm = p.fontMetrics
        val base = 748f - (fm.ascent + fm.descent) / 2f

        c.save()
        c.rotate(-1.6f, 336f, 748f)
        p.style = Paint.Style.FILL_AND_STROKE
        for ((w, a) in listOf(34f to 28, 26f to 40, 18f to 60)) {
            p.strokeWidth = w
            p.color = col("#FF9A2E", a)
            c.drawText(txt, 336f, base, p)
        }
        p.strokeWidth = 14f
        p.color = ink
        c.drawText(txt, 340f, base + 5f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 7f
        p.color = ink
        c.drawText(txt, 336f, base, p)
        p.style = Paint.Style.FILL
        p.color = col("#CF222B")
        c.drawText(txt, 336f, base, p)
        c.restore()

        // blood-red drips under the letters
        p.style = Paint.Style.FILL
        p.color = col("#C41E24")
        for (d in listOf(floatArrayOf(90f, 812f, 34f), floatArrayOf(335f, 822f, 44f), floatArrayOf(590f, 806f, 30f), floatArrayOf(210f, 826f, 18f))) {
            c.drawRoundRect(RectF(d[0] - 4f, d[1], d[0] + 4f, d[1] + d[2]), 4f, 4f, p)
            c.drawCircle(d[0], d[1] + d[2], 6f, p)
        }
    }

    private fun drawMarks(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.color = ink
        p.strokeWidth = 6f
        c.drawLine(474f, 229f, 490f, 241f, p)
        c.drawLine(492f, 225f, 510f, 235f, p)
        c.drawLine(499f, 246f, 514f, 259f, p)
        p.strokeWidth = 5f
        c.drawLine(68f, 356f, 98f, 372f, p)
        c.drawLine(78f, 372f, 104f, 388f, p)
        c.drawLine(64f, 368f, 80f, 372f, p)
    }

    // ------------------------------------------------------------ live layer

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(cream)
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
            for ((w, a) in listOf(80f to 34, 62f to 46, 46f to 62, 32f to 84, 20f to 120, 10f to 170)) {
                p.strokeWidth = w
                p.color = col("#FFE45E", (a * pulse * 1.5f).toInt().coerceAtMost(255))
                c.drawPath(outline, p)
            }
        }

        p.style = Paint.Style.FILL
        p.color = ink
        c.drawPath(offsetPath(pts, shadow, shadow + 1f), p)
        p.color = yellow
        val face = pathOf(pts)
        c.drawPath(face, p)
        if (b == Btn.OFFLINE && dimOffline) {
            p.color = Color.argb(110, 40, 30, 60)
            c.drawPath(face, p)
        }
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = 5f
        p.color = ink
        c.drawPath(face, p)

        // label, tilted along the top edge of the box
        val label = btnLabel.getValue(b)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        tp.typeface = ui
        tp.textAlign = Paint.Align.CENTER
        tp.textSize = 46f
        val maxW = 0.74f * (pts[2] - pts[0])
        tp.textSize = min(60f, 46f * maxW / tp.measureText(label))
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
        for ((x, y) in listOf(100f to 970f, 430f to 962f, 462f to 1100f, 150f to 1108f)) {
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

    private fun drawNewTag(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = logo
        p.textSize = 46f
        p.textAlign = Paint.Align.CENTER
        p.strokeJoin = Paint.Join.ROUND
        val fm = p.fontMetrics
        val base = 985f - (fm.ascent + fm.descent) / 2f
        c.save()
        c.rotate(-9f, 412f, 985f)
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
