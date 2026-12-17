package com.swingverse.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The start screen, drawn in code in the game's own palette: an ink-to-coral sky with fading
 * halftone dots, a big sun behind the SWINGVERSE logo, the New York skyline, and four sun-coloured
 * label buttons whose dots fade in a different direction each.
 *
 * Glitch effects: texts and boxes carry a permanent cyan/magenta fringe, and every few seconds a
 * short burst tears the logo, one box and a few streaks sideways.
 *
 * Everything is laid out in a virtual 672 x 1500 space, scaled to fit the screen and centred.
 * The still parts are painted once into a bitmap; only the logo and the buttons are drawn per
 * frame, and the view only redraws continuously while a glitch burst or the update glow runs.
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

    private val ui: Typeface = Typeface.createFromAsset(context.assets, "fonts/ui.ttf")
    private val logo: Bitmap? = BitmapFactory.decodeResource(
        context.resources, R.drawable.menu_logo, BitmapFactory.Options().apply { inScaled = false },
    )

    private var still: Bitmap? = null
    private val faces = HashMap<Btn, Face>()
    private var s = 1f
    private var ox = 0f
    private var oy = 0f
    private var vx0 = 0f
    private var vy0 = 0f
    private var vx1 = 672f
    private var vy1 = 1500f
    private var pressed: Btn? = null

    private class Face(val bmp: Bitmap, val x0: Float, val y0: Float, val x1: Float, val y1: Float)

    // ------------------------------------------------------------ palette (the game's own)

    private val ink = col("#18152F")
    private val ink2 = col("#201B34")
    private val plum = col("#473150")
    private val maroon = col("#73444B")
    private val pop = col("#EF6161")
    private val sun = col("#FFBD75")
    private val sunLight = col("#FFCE94")
    private val peach = col("#FF9F74")
    private val sheet = col("#FFEDCF")
    private val cyan = col("#33E6FF")
    private val magenta = col("#FF2E93")

    private val btnPts = mapOf(
        Btn.ONLINE to floatArrayOf(92f, 628f, 470f, 622f, 460f, 703f, 101f, 715f),
        Btn.OFFLINE to floatArrayOf(200f, 813f, 597f, 810f, 588f, 896f, 209f, 903f),
        Btn.UPDATE to floatArrayOf(77f, 998f, 462f, 997f, 455f, 1083f, 83f, 1093f),
        Btn.RESET to floatArrayOf(222f, 1186f, 580f, 1186f, 572f, 1268f, 228f, 1279f),
    )
    private val btnLabel = mapOf(
        Btn.ONLINE to "ONLINE MODE",
        Btn.OFFLINE to "OFFLINE MODE",
        Btn.UPDATE to "UPDATE GAME",
        Btn.RESET to "RESET GAME",
    )

    private class Lcg(var seed: Long) {
        fun f(): Float {
            seed = (seed * 1103515245L + 12345L) and 0x7fffffffL
            return (seed / 2147483648.0).toFloat()
        }
    }

    private fun col(hex: String, a: Int = 255): Int = (Color.parseColor(hex) and 0x00FFFFFF) or (a shl 24)
    private fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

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
        vx0 = -ox / s
        vy0 = -oy / s
        vx1 = (w - ox) / s
        vy1 = (h - oy) / s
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
        c.translate(ox, oy)
        c.scale(s, s)
        drawSky(c)
        drawSun(c)
        drawSkyline(c)
        drawTears(c)
        return bmp
    }

    /** Ink at the top to coral at the horizon, with plum dots fading from two corners. */
    private fun drawSky(c: Canvas) {
        val p = Paint()
        p.shader = LinearGradient(
            0f, vy0, 0f, vy1,
            intArrayOf(ink, col("#2A2146"), plum, maroon, pop, peach),
            floatArrayOf(0f, 0.34f, 0.55f, 0.72f, 0.86f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(vx0, vy0, vx1, vy1, p)
        p.shader = null
        p.isAntiAlias = true
        p.color = col("#5A3340", 150)
        val diag = hypot(vx1 - vx0, vy1 - vy0)
        dots(c, p, vx0, vy0, vx1, vy1, 9f, 3.6f) { x, y ->
            val a = clamp01(1f - hypot(vx1 - x, y - vy0) / (diag * 0.42f))
            val b = clamp01(1f - hypot(x - vx0, vy1 - y) / (diag * 0.36f)) * 0.8f
            max(a, b)
        }
    }

    /** A big sun with a coral halo and dots that grow toward its lower edge. */
    private fun drawSun(c: Canvas) {
        val cx = 336f
        val cy = 300f
        val r = 300f
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        glow.maskFilter = BlurMaskFilter(30f, BlurMaskFilter.Blur.NORMAL)
        for ((rad, a) in listOf(420f to 10, 380f to 14, 350f to 20, 325f to 28, 310f to 40)) {
            glow.color = withAlpha(pop, a)
            c.drawCircle(cx, cy, rad, glow)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            cx, cy - 30f, r + 30f,
            intArrayOf(col("#FFF3D8"), sunLight, sun, peach),
            floatArrayOf(0f, 0.4f, 0.78f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.color = withAlpha(pop, 150)
        val disc = Path()
        disc.addCircle(cx, cy, r, Path.Direction.CW)
        c.save()
        c.clipPath(disc)
        dots(c, p, cx - r, cy - 20f, cx + r, cy + r, 9f, 3.8f) { _, y -> clamp01((y - (cy - 20f)) / (r + 20f)) }
        c.restore()
    }

    /** Rooftops along the bottom of the screen, with the Empire State and One WTC on either side. */
    private fun drawSkyline(c: Canvas) {
        val base = vy1
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        glow.maskFilter = BlurMaskFilter(40f, BlurMaskFilter.Blur.NORMAL)
        glow.color = withAlpha(peach, 70)
        c.drawRect(vx0, base - 230f, vx1, base + 20f, glow)

        val shapes = ArrayList<Path>()
        val r = Lcg(41)
        var x = vx0
        while (x < vx1) {
            val w = 26f + r.f() * 44f
            val top = base - 70f - r.f() * 80f
            val b = Path()
            b.addRect(x, top, x + w, base + 20f, Path.Direction.CW)
            shapes.add(b)
            x += w + 1f
        }
        val esb = floatArrayOf(
            56f, 0f, 56f, -170f, 64f, -170f, 64f, -196f, 72f, -196f, 72f, -220f, 79f, -220f, 79f, -236f,
            83f, -236f, 83f, -262f, 86f, -300f, 88f, -310f, 90f, -300f, 93f, -262f, 93f, -236f, 97f, -236f,
            97f, -220f, 104f, -220f, 104f, -196f, 112f, -196f, 112f, -170f, 120f, -170f, 120f, 0f,
        )
        val wtc = floatArrayOf(536f, 0f, 536f, -150f, 546f, -150f, 546f, -162f, 554f, -300f, 578f, -300f, 586f, -162f, 586f, -150f, 596f, -150f, 596f, 0f)
        val spire = floatArrayOf(565f, -300f, 566f, -352f, 567f, -300f)
        for (rel in listOf(esb, wtc, spire)) {
            val q = FloatArray(rel.size)
            for (i in rel.indices) q[i] = rel[i] + if (i % 2 == 1) base else 0f
            shapes.add(pathOf(q))
        }

        val layer = c.saveLayer(RectF(vx0, base - 420f, vx1, base + 30f), null)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.save()
        c.translate(0f, -2f) // a peach rim on every top edge
        p.color = withAlpha(peach, 230)
        for (sh in shapes) c.drawPath(sh, p)
        c.restore()
        p.color = ink
        for (sh in shapes) c.drawPath(sh, p)

        // lit windows, only where there is a building
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        val wr = Lcg(8)
        val tint = intArrayOf(sunLight, peach, sheet)
        var y = base - 300f
        while (y < base) {
            var wx = vx0 + 2f
            while (wx < vx1) {
                if (wr.f() < 0.16f) {
                    p.color = withAlpha(tint[(wr.f() * 3f).toInt() % 3], 220)
                    c.drawRect(wx, y, wx + 2.8f, y + 4f, p)
                }
                wx += 7f
            }
            y += 9f
        }
        p.xfermode = null
        c.restoreToCount(layer)
    }

    /** Thin cyan, magenta and cream tears on the screen edges: a glitch that is always there. */
    private fun drawTears(c: Canvas) {
        val p = Paint()
        val r = Lcg(77)
        val tints = intArrayOf(cyan, magenta, sheet)
        repeat(14) {
            val y = 60f + r.f() * 1380f
            val left = r.f() < 0.5f
            val w = 24f + r.f() * 90f
            val h = 2f + r.f() * 4f
            p.color = withAlpha(tints[(r.f() * 3f).toInt() % 3], 150)
            val x = if (left) vx0 else vx1 - w
            c.drawRect(x, y, x + w, y + h, p)
        }
    }

    /** Where the dots of each box are densest: every box fades its own way. */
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

    private fun bounds(b: Btn): FloatArray {
        val pts = btnPts.getValue(b)
        var x0 = 99999f
        var y0 = 99999f
        var x1 = 0f
        var y1 = 0f
        var i = 0
        while (i < pts.size) {
            x0 = min(x0, pts[i]); x1 = max(x1, pts[i])
            y0 = min(y0, pts[i + 1]); y1 = max(y1, pts[i + 1])
            i += 2
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** The sun-coloured face of one box with its darker fading dots, painted once. */
    private fun renderFace(b: Btn): Face {
        val bb = bounds(b)
        val x0 = bb[0]
        val y0 = bb[1]
        val x1 = bb[2]
        val y1 = bb[3]
        val bw = ceil((x1 - x0) * s).toInt().coerceAtLeast(1)
        val bh = ceil((y1 - y0) * s).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(bw / (x1 - x0), bh / (y1 - y0))
        c.translate(-x0, -y0)
        val path = pathOf(btnPts.getValue(b))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = sun
        c.drawPath(path, p)
        c.save()
        c.clipPath(path)
        p.color = col("#E9774A", 200)
        dots(c, p, x0, y0, x1, y1, 7f, 2.7f) { x, y -> fade(b, x, y, x0, y0, x1, y1) }
        c.restore()
        return Face(bmp, x0, y0, x1, y1)
    }

    // ------------------------------------------------------------ live layer

    private companion object {
        const val CYCLE = 3400L // one glitch burst every 3.4 s
        const val BURST = 230L // lasting a quarter of a second
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(ink)
        still?.let { canvas.drawBitmap(it, 0f, 0f, null) }

        val now = SystemClock.uptimeMillis()
        val cycle = now / CYCLE
        val phase = now % CYCLE
        val glitching = phase < BURST
        // A fresh random pattern every 60 ms inside the burst.
        val rnd = Lcg(cycle * 7919L + (phase / 60L) * 131L + 13L)
        val victim = Btn.values()[(Lcg(cycle * 31L + 5L).f() * 4f).toInt() % 4]

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(s, s)
        if (glitching) drawStreaks(canvas, rnd)
        drawLogo(canvas, glitching, rnd)
        val pulse = 0.55f + 0.45f * sin(now / 170.0).toFloat()
        for (b in Btn.values()) {
            if (glitching && b == victim) drawTorn(canvas, b, pulse, rnd) else drawButton(canvas, b, pulse)
        }
        if (updateAvailable) {
            drawBolts(canvas, pulse)
            drawNewTag(canvas)
        }
        canvas.restore()

        when {
            updateAvailable -> postInvalidateDelayed(33) // glow pulse, about 30 fps
            glitching -> postInvalidateOnAnimation()
            else -> postInvalidateDelayed(CYCLE - phase) // sleep until the next burst
        }
    }

    private fun drawStreaks(c: Canvas, r: Lcg) {
        val p = Paint()
        val tints = intArrayOf(cyan, magenta, sheet)
        repeat(7) {
            val x = r.f() * 420f
            val y = 100f + r.f() * 1300f
            val w = 80f + r.f() * 220f
            val h = 3f + r.f() * 9f
            p.color = withAlpha(tints[(r.f() * 3f).toInt() % 3], 120)
            c.drawRect(x, y, x + w, y + h, p)
        }
    }

    /** The supplied logo; in a burst it splits into cyan and magenta ghosts and sliced bands. */
    private fun drawLogo(c: Canvas, glitching: Boolean, r: Lcg) {
        val bmp = logo ?: return
        val w = 600f
        val h = w * bmp.height / bmp.width
        val x0 = 336f - w / 2f
        val y0 = 318f - h / 2f
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (!glitching) {
            c.drawBitmap(bmp, null, RectF(x0, y0, x0 + w, y0 + h), p)
            return
        }
        for ((dx, tint) in listOf(-8f to withAlpha(cyan, 170), 8f to withAlpha(magenta, 170))) {
            p.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
            c.drawBitmap(bmp, null, RectF(x0 + dx, y0, x0 + dx + w, y0 + h), p)
        }
        p.colorFilter = null
        val bands = 6
        val sh = bmp.height / bands
        for (i in 0 until bands) {
            val shift = if (r.f() < 0.45f) 0f else (r.f() * 2f - 1f) * 16f
            val src = Rect(0, i * sh, bmp.width, if (i == bands - 1) bmp.height else (i + 1) * sh)
            val top = y0 + h * i / bands
            val bottom = if (i == bands - 1) y0 + h else y0 + h * (i + 1) / bands
            c.drawBitmap(bmp, src, RectF(x0 + shift, top, x0 + shift + w, bottom), p)
        }
    }

    /** A box in a burst: cut into bands that slide sideways. */
    private fun drawTorn(c: Canvas, b: Btn, pulse: Float, r: Lcg) {
        val bb = bounds(b)
        val bands = 5
        val bh = (bb[3] - bb[1]) / bands
        for (i in 0 until bands) {
            val shift = if (r.f() < 0.4f) 0f else (r.f() * 2f - 1f) * 14f
            // the first band also takes the glow above the box, the last one the shadow below it
            val top = if (i == 0) bb[1] - 40f else bb[1] + bh * i
            val bottom = if (i == bands - 1) bb[3] + 40f else bb[1] + bh * (i + 1)
            c.save()
            c.clipRect(bb[0] - 40f, top, bb[2] + 40f, bottom)
            c.translate(shift, 0f)
            drawButton(c, b, pulse)
            c.restore()
        }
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
                88f to 16, 76f to 22, 64f to 28, 52f to 38, 42f to 50,
                32f to 66, 24f to 86, 16f to 114, 10f to 150, 5f to 200,
            )
            for ((w, a) in rings) {
                p.strokeWidth = w
                p.color = withAlpha(sunLight, (a * (0.4f + pulse)).toInt())
                c.drawPath(outline, p)
            }
        }

        // coral drop shadow, then the cyan / magenta fringe of the border
        p.style = Paint.Style.FILL
        p.color = pop
        c.drawPath(offsetPath(pts, shadow, shadow + 1f), p)
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = 4f
        p.color = withAlpha(magenta, 210)
        c.drawPath(offsetPath(pts, -3f, 2f), p)
        p.color = withAlpha(cyan, 210)
        c.drawPath(offsetPath(pts, 3f, -2f), p)

        val face = pathOf(pts)
        val f = faces[b]
        p.style = Paint.Style.FILL
        if (f != null) {
            c.drawBitmap(f.bmp, null, RectF(f.x0, f.y0, f.x1, f.y1), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            p.color = sun
            c.drawPath(face, p)
        }
        if (b == Btn.OFFLINE && dimOffline) {
            p.color = Color.argb(120, 24, 21, 47)
            c.drawPath(face, p)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 5f
        p.color = ink2
        c.drawPath(face, p)

        // label (font 2, spaced out) with a glitch fringe, tilted along the top edge of the box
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
        val cx = (pts[0] + pts[2] + pts[4] + pts[6]) / 4f
        val cy = (pts[1] + pts[3] + pts[5] + pts[7]) / 4f
        val ang = Math.toDegrees(atan2((pts[3] - pts[1]).toDouble(), (pts[2] - pts[0]).toDouble())).toFloat()
        val fm = tp.fontMetrics
        val base = cy - (fm.ascent + fm.descent) / 2f
        c.save()
        c.rotate(ang, cx, cy)
        tp.color = withAlpha(magenta, 200)
        c.drawText(label, cx - 2.2f, base, tp)
        tp.color = withAlpha(cyan, 200)
        c.drawText(label, cx + 2.2f, base, tp)
        tp.color = ink2
        c.drawText(label, cx, base, tp)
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
        for ((x, y) in listOf(100f to 976f, 430f to 968f, 462f to 1106f, 150f to 1114f)) {
            val bolt = Path()
            bolt.moveTo(x, y)
            bolt.lineTo(x + 9f, y + 12f)
            bolt.lineTo(x + 2f, y + 14f)
            bolt.lineTo(x + 13f, y + 30f)
            p.strokeWidth = 4f
            p.color = withAlpha(sunLight, a)
            c.drawPath(bolt, p)
            p.strokeWidth = 1.6f
            p.color = withAlpha(Color.WHITE, a)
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
        val base = 991f - (fm.ascent + fm.descent) / 2f
        c.save()
        c.rotate(9f, 412f, 991f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 12f
        p.color = ink2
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
