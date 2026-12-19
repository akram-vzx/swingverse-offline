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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The start screen, drawn in code in a Spider-Verse sunset palette: a coral sky with fading
 * halftone dots, the supplied logo with a soft glow behind it, a low sun hidden behind layered New
 * York rooftops, and four salmon label boxes whose dots fade in a different direction each.
 *
 * Glitch effects: texts and boxes carry a permanent lavender/pink fringe. Every 3.4 s a short
 * burst tears the logo, one box and a few streaks sideways; every 1.5 s a smaller, weaker burst
 * does a part of the same.
 *
 * Everything is laid out in a virtual 672 x 1500 space, scaled to fit the screen and centred.
 * The still parts are painted once into a bitmap; only the logo and the boxes are drawn per
 * frame, and the view only redraws continuously while a burst or the update glow runs.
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

    /** When true the UPDATE GAME box glows and the white NEW UPDATE tag shows. */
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

    // ------------------------------------------------------------ palette

    private val salmon = col("#ED7F6E")
    private val lavender = col("#71649C")
    private val indigo = col("#404272")
    private val navy = col("#1E223B")
    private val pink = col("#BF6C98")
    private val rose = col("#A64863")
    private val coral = col("#DB5266")
    private val maroon = col("#4F0914")
    private val boxFace = col("#F7A98F") // a lighter tint of the salmon, so the boxes stand out
    private val glowOuter = col("#F29479") // the city's glow colours
    private val glowInner = col("#FFB596")

    private val btnPts = mapOf(
        Btn.ONLINE to floatArrayOf(92f, 548f, 470f, 542f, 460f, 623f, 101f, 635f),
        Btn.OFFLINE to floatArrayOf(200f, 716f, 597f, 713f, 588f, 799f, 209f, 806f),
        Btn.UPDATE to floatArrayOf(77f, 884f, 462f, 883f, 455f, 969f, 83f, 979f),
        Btn.RESET to floatArrayOf(222f, 1052f, 580f, 1052f, 572f, 1134f, 228f, 1145f),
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
        drawLogoGlow(c)
        drawSun(c)
        drawSkyline(c)
        return bmp
    }

    /** Rose at the top, coral in the middle, salmon at the horizon; maroon dots fade from two corners. */
    private fun drawSky(c: Canvas) {
        val p = Paint()
        p.shader = LinearGradient(
            0f, vy0, 0f, vy1,
            intArrayOf(rose, coral, col("#DF5C69"), col("#E8737A"), salmon, col("#F29479")),
            floatArrayOf(0f, 0.28f, 0.62f, 0.80f, 0.90f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(vx0, vy0, vx1, vy1, p)
        p.shader = null
        p.isAntiAlias = true
        p.color = withAlpha(maroon, 70)
        val diag = hypot(vx1 - vx0, vy1 - vy0)
        dots(c, p, vx0, vy0, vx1, vy1, 9f, 3.6f) { x, y ->
            val a = clamp01(1f - hypot(vx1 - x, y - vy0) / (diag * 0.42f))
            val b = clamp01(1f - hypot(x - vx0, vy1 - y) / (diag * 0.30f)) * 0.7f
            max(a, b)
        }
    }

    /** A soft light behind the logo, so its black letters read against the coral sky. */
    private fun drawLogoGlow(c: Canvas) {
        val peachLight = col("#FFD2B8")
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            0f, 0f, 380f,
            intArrayOf(withAlpha(peachLight, 110), withAlpha(peachLight, 73), withAlpha(peachLight, 42), withAlpha(peachLight, 16), withAlpha(peachLight, 0)),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), Shader.TileMode.CLAMP,
        )
        c.save()
        c.translate(336f, 318f)
        c.scale(1f, 150f / 380f) // a circle squashed into an ellipse that follows the logo
        c.drawCircle(0f, 0f, 380f, p)
        c.restore()
    }

    /** A low sun with a peach halo; the rooftops drawn next hide its lower part. */
    private fun drawSun(c: Canvas) {
        val cx = 336f
        val cy = vy1 - 205f
        val r = 165f
        val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        halo.maskFilter = BlurMaskFilter(40f, BlurMaskFilter.Blur.NORMAL)
        for ((rad, a) in listOf(300f to 14, 260f to 20, 230f to 28, 205f to 40, 185f to 56)) {
            halo.color = withAlpha(glowInner, a)
            c.drawCircle(cx, cy, rad, halo)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            cx, cy - 18f, r + 18f,
            intArrayOf(col("#FFF0E0"), col("#FFD3B8"), col("#FFB08F")),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.color = withAlpha(coral, 120)
        val disc = Path()
        disc.addCircle(cx, cy, r, Path.Direction.CW)
        c.save()
        c.clipPath(disc)
        dots(c, p, cx - r, cy - r * 0.4f, cx + r, cy + r, 8f, 3.4f) { _, y -> clamp01((y - (cy - r * 0.4f)) / (r * 1.4f)) }
        c.restore()
    }

    private fun heightAt(x: Float, lo: Float, hi: Float): Float {
        val t = clamp01(abs(x - 336f) / 340f)
        return lo + (hi - lo) * t * t
    }

    /**
     * One row of rooftops. Rows are taller toward the screen edges, so the sun stays visible in the
     * middle. The near row also gets a peach rim on its top edges and the two landmark towers.
     */
    private fun rooftops(
        c: Canvas, seed: Long, lo: Float, hi: Float, wMin: Float, wVar: Float,
        color: Int, lit: IntArray, dens: Float, windowSeed: Long, near: Boolean,
    ) {
        val base = vy1
        val shapes = ArrayList<Path>()
        val r = Lcg(seed)
        var x = vx0
        while (x < vx1) {
            val w = wMin + r.f() * wVar
            val top = base - (heightAt(x + w / 2f, lo, hi) + (r.f() - 0.5f) * 34f)
            val b = Path()
            b.addRect(x, top, x + w, base + 20f, Path.Direction.CW)
            shapes.add(b)
            x += w + 1f
        }
        if (near) {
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
        }

        val layer = c.saveLayer(RectF(vx0, base - 420f, vx1, base + 30f), null)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (near) {
            c.save()
            c.translate(0f, -2f)
            p.color = withAlpha(col("#F7A58A"), 235)
            for (sh in shapes) c.drawPath(sh, p)
            c.restore()
        }
        p.color = color
        for (sh in shapes) c.drawPath(sh, p)

        // lit windows, only where there is a building
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        val wr = Lcg(windowSeed)
        var y = base - 360f
        while (y < base) {
            var wx = vx0 + 2f
            while (wx < vx1) {
                if (wr.f() < dens) {
                    p.color = withAlpha(lit[(wr.f() * lit.size).toInt() % lit.size], 200)
                    c.drawRect(wx, y, wx + 2.8f, y + 4f, p)
                }
                wx += 7f
            }
            y += 9f
        }
        p.xfermode = null
        c.restoreToCount(layer)
    }

    /** Far lavender haze, mid indigo, near navy with the Empire State and One WTC: depth like the reference. */
    private fun drawSkyline(c: Canvas) {
        val base = vy1
        rooftops(c, 41, 105f, 265f, 30f, 44f, lavender, intArrayOf(pink, glowOuter), 0.06f, 3, false)
        val haze = Paint(Paint.ANTI_ALIAS_FLAG)
        haze.maskFilter = BlurMaskFilter(50f, BlurMaskFilter.Blur.NORMAL)
        haze.color = withAlpha(glowOuter, 70)
        c.drawRect(vx0, base - 220f, vx1, base + 30f, haze)
        rooftops(c, 17, 75f, 190f, 28f, 40f, indigo, intArrayOf(pink, salmon), 0.10f, 5, false)
        rooftops(c, 29, 45f, 120f, 26f, 44f, navy, intArrayOf(salmon, pink, coral), 0.17f, 8, true)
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

    /** The face of one box with its darker fading dots, painted once. */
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
        p.color = boxFace
        c.drawPath(path, p)
        c.save()
        c.clipPath(path)
        p.color = withAlpha(rose, 175)
        dots(c, p, x0, y0, x1, y1, 7f, 2.7f) { x, y -> fade(b, x, y, x0, y0, x1, y1) }
        c.restore()
        return Face(bmp, x0, y0, x1, y1)
    }

    // ------------------------------------------------------------ live layer

    private companion object {
        const val BIG_CYCLE = 3400L // the large burst: every 3.4 s, a quarter of a second long
        const val BIG_BURST = 230L
        const val MINI_CYCLE = 1500L // the small burst: every 1.5 s, a tenth of a second long
        const val MINI_BURST = 120L
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(navy)
        still?.let { canvas.drawBitmap(it, 0f, 0f, null) }

        val now = SystemClock.uptimeMillis()
        val bigCycle = now / BIG_CYCLE
        val bigPhase = now % BIG_CYCLE
        val miniCycle = now / MINI_CYCLE
        val miniPhase = now % MINI_CYCLE
        val big = bigPhase < BIG_BURST
        val mini = !big && miniPhase < MINI_BURST
        val level = if (big) 2 else if (mini) 1 else 0
        // A fresh random pattern every 60 ms inside a large burst and every 40 ms inside a small one.
        val rnd = if (big) Lcg(bigCycle * 7919L + (bigPhase / 60L) * 131L + 13L) else Lcg(miniCycle * 104729L + (miniPhase / 40L) * 977L + 29L)
        val victimSeed = if (big) bigCycle * 31L + 5L else miniCycle * 53L + 7L
        val victim = Btn.values()[(Lcg(victimSeed).f() * 4f).toInt() % 4]

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(s, s)
        if (level == 2) drawStreaks(canvas, rnd, 7, 80f, 220f, 3f, 9f, 120)
        if (level == 1) drawStreaks(canvas, rnd, 3, 40f, 80f, 2f, 3f, 90)
        drawLogo(canvas, level, rnd)
        val pulse = 0.55f + 0.45f * sin(now / 170.0).toFloat()
        for (b in Btn.values()) {
            if (level > 0 && b == victim) drawTorn(canvas, b, pulse, rnd, level) else drawButton(canvas, b, pulse)
        }
        if (updateAvailable) drawNewTag(canvas)
        canvas.restore()

        when {
            updateAvailable -> postInvalidateDelayed(33) // glow pulse, about 30 fps
            level > 0 -> postInvalidateOnAnimation()
            else -> postInvalidateDelayed(min(BIG_CYCLE - bigPhase, MINI_CYCLE - miniPhase)) // sleep until the next burst
        }
    }

    private fun drawStreaks(c: Canvas, r: Lcg, count: Int, wMin: Float, wVar: Float, hMin: Float, hVar: Float, alpha: Int) {
        val p = Paint()
        val tints = intArrayOf(lavender, pink, indigo)
        repeat(count) {
            val x = r.f() * 420f
            val y = 100f + r.f() * 1300f
            val w = wMin + r.f() * wVar
            val h = hMin + r.f() * hVar
            p.color = withAlpha(tints[(r.f() * 3f).toInt() % 3], alpha)
            c.drawRect(x, y, x + w, y + h, p)
        }
    }

    /**
     * The supplied logo. Level 2 (large burst): lavender and pink ghosts and sliced bands that slide
     * far. Level 1 (small burst): fainter ghosts and one band that slips a little.
     */
    private fun drawLogo(c: Canvas, level: Int, r: Lcg) {
        val bmp = logo ?: return
        val w = 600f
        val h = w * bmp.height / bmp.width
        val x0 = 336f - w / 2f
        val y0 = 318f - h / 2f
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (level == 0) {
            c.drawBitmap(bmp, null, RectF(x0, y0, x0 + w, y0 + h), p)
            return
        }
        val ghost = if (level == 2) 8f else 3f
        val ghostAlpha = if (level == 2) 170 else 110
        for ((dx, tint) in listOf(-ghost to withAlpha(lavender, ghostAlpha), ghost to withAlpha(pink, ghostAlpha))) {
            p.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
            c.drawBitmap(bmp, null, RectF(x0 + dx, y0, x0 + dx + w, y0 + h), p)
        }
        p.colorFilter = null
        val bands = 6
        val sh = bmp.height / bands
        val hot = (r.f() * bands).toInt().coerceAtMost(bands - 1)
        for (i in 0 until bands) {
            val shift = if (level == 2) {
                if (r.f() < 0.45f) 0f else (r.f() * 2f - 1f) * 16f
            } else if (i == hot) {
                (if (r.f() < 0.5f) -1f else 1f) * (3f + r.f() * 6f)
            } else {
                0f
            }
            val src = Rect(0, i * sh, bmp.width, if (i == bands - 1) bmp.height else (i + 1) * sh)
            val top = y0 + h * i / bands
            val bottom = if (i == bands - 1) y0 + h else y0 + h * (i + 1) / bands
            c.drawBitmap(bmp, src, RectF(x0 + shift, top, x0 + shift + w, bottom), p)
        }
    }

    /** A box in a burst, cut into bands that slide sideways (level 1: only one band, and less). */
    private fun drawTorn(c: Canvas, b: Btn, pulse: Float, r: Lcg, level: Int) {
        val bb = bounds(b)
        val bands = 5
        val bh = (bb[3] - bb[1]) / bands
        val hot = (r.f() * bands).toInt().coerceAtMost(bands - 1)
        for (i in 0 until bands) {
            val shift = if (level == 2) {
                if (r.f() < 0.4f) 0f else (r.f() * 2f - 1f) * 14f
            } else if (i == hot) {
                (if (r.f() < 0.5f) -1f else 1f) * (3f + r.f() * 5f)
            } else {
                0f
            }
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
            for ((i, ring) in rings.withIndex()) {
                p.strokeWidth = ring.first
                p.color = withAlpha(if (i < 5) glowOuter else glowInner, (ring.second * (0.4f + pulse)).toInt())
                c.drawPath(outline, p)
            }
        }

        // maroon drop shadow, then the lavender / pink fringe of the border
        p.style = Paint.Style.FILL
        p.color = maroon
        c.drawPath(offsetPath(pts, shadow, shadow + 1f), p)
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = 4f
        p.color = withAlpha(pink, 220)
        c.drawPath(offsetPath(pts, -3f, 2f), p)
        p.color = withAlpha(lavender, 220)
        c.drawPath(offsetPath(pts, 3f, -2f), p)

        val face = pathOf(pts)
        val f = faces[b]
        p.style = Paint.Style.FILL
        if (f != null) {
            c.drawBitmap(f.bmp, null, RectF(f.x0, f.y0, f.x1, f.y1), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            p.color = boxFace
            c.drawPath(face, p)
        }
        if (b == Btn.OFFLINE && dimOffline) {
            p.color = withAlpha(navy, 120)
            c.drawPath(face, p)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 5f
        p.color = navy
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
        tp.color = withAlpha(pink, 200)
        c.drawText(label, cx - 2.2f, base, tp)
        tp.color = withAlpha(lavender, 200)
        c.drawText(label, cx + 2.2f, base, tp)
        tp.color = navy
        c.drawText(label, cx, base, tp)
        c.restore()
        c.restore()
    }

    private fun offsetPath(pts: FloatArray, dx: Float, dy: Float): Path {
        val q = FloatArray(pts.size)
        for (i in pts.indices) q[i] = pts[i] + if (i % 2 == 0) dx else dy
        return pathOf(q)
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
        val base = 878f - (fm.ascent + fm.descent) / 2f
        c.save()
        c.rotate(9f, 412f, 878f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 12f
        p.color = navy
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
