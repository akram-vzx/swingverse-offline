package com.swingverse.offline

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Start screen: play, download the game the first time, update it from the site. */
class LauncherActivity : Activity() {

    private lateinit var store: SiteStore
    private lateinit var sync: SiteSync
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var bar: ProgressBar
    private lateinit var play: Button
    private lateinit var update: Button
    private lateinit var wipe: TextView

    private val cancel = AtomicBoolean(false)
    private var syncing = false
    private var updateAvailable = false
    private var message: String? = null

    private val ink = Color.parseColor("#18152F")
    private val sand = Color.parseColor("#FFCE94")
    private val amber = Color.parseColor("#FFBD75")
    private val mist = Color.parseColor("#CFC8E8")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SiteStore(this)
        sync = SiteSync(store)
        build()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        checkInBackground()
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pill(text: String, fill: Int, textColor: Int): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(28).toFloat()
            }
            stateListAnimator = null
        }

    private fun build() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(36), dp(28), dp(36))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val title = label("SWINGVERSE", 34f, sand, bold = true).apply {
            letterSpacing = 0.08f
            setTypeface(typeface, Typeface.BOLD_ITALIC)
        }
        col.addView(title)
        col.addView(label("اللعبة بدون إنترنت", 15f, mist).apply { setPadding(0, dp(4), 0, dp(28)) })

        status = label("", 16f, Color.WHITE, bold = true)
        col.addView(status)
        detail = label("", 13f, mist).apply { setPadding(0, dp(6), 0, dp(14)) }
        col.addView(detail)

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = View.GONE
            max = 100
        }
        col.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)).apply { bottomMargin = dp(18) })

        fun wide() = LinearLayout.LayoutParams(dp(300), dp(54)).apply {
            bottomMargin = dp(12)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        play = pill("▶  العب", amber, ink)
        play.setOnClickListener { startActivity(Intent(this, GameActivity::class.java)) }
        col.addView(play, wide())

        update = pill("", Color.parseColor("#2A2250"), sand)
        update.setOnClickListener { if (syncing) cancel.set(true) else startSync() }
        col.addView(update, wide())

        wipe = label("حذف الملفات وإعادة التحميل", 13f, Color.parseColor("#ED8988")).apply {
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setOnClickListener { confirmWipe() }
        }
        col.addView(wipe)

        col.addView(
            label("أثناء اللعب: زر الرجوع = قائمة الإيقاف المؤقت، وضغطتان سريعتان = خروج", 12f, Color.parseColor("#8F88B5"))
                .apply { setPadding(0, dp(18), 0, 0) },
        )

        setContentView(ScrollView(this).apply {
            setBackgroundColor(ink)
            isFillViewport = true
            addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        })
    }

    private fun refresh() {
        val installed = store.installed()
        val canPlay = installed && !syncing
        play.isEnabled = canPlay
        play.alpha = if (canPlay) 1f else 0.4f
        update.text = when {
            syncing -> "إلغاء"
            !installed -> "⬇  تحميل اللعبة"
            updateAvailable -> "⟳  تحديث اللعبة (يوجد جديد)"
            else -> "⟳  تحديث اللعبة"
        }
        wipe.visibility = if (installed && !syncing) View.VISIBLE else View.GONE
        bar.visibility = if (syncing) View.VISIBLE else View.GONE

        if (!syncing) {
            status.text = message ?: if (installed) "جاهزة للعب بدون إنترنت ✓" else "اضغط «تحميل اللعبة» (يلزم إنترنت لمرة واحدة)"
            val meta = store.readMeta()
            detail.text = if (installed && meta != null) {
                val whenText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(meta.updatedAt))
                "آخر تحديث: $whenText   •   الحجم: ${mb(meta.bytes)}"
            } else {
                "سيتم تحميل ملفات اللعبة من موقعها وحفظها على الجهاز"
            }
        }
    }

    private fun mb(b: Long): String = String.format(Locale.US, "%.1f MB", b / 1048576.0)

    // ------------------------------------------------------------------ actions

    private fun startSync() {
        val firstTime = !store.installed()
        syncing = true
        message = null
        cancel.set(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bar.isIndeterminate = true
        status.text = "جاري التحضير…"
        detail.text = "ابقَ داخل التطبيق حتى ينتهي"
        refresh()

        thread {
            var result: SiteSync.SyncResult? = null
            var error: Throwable? = null
            try {
                result = sync.sync(cancel) { p -> runOnUiThread { showProgress(p) } }
            } catch (e: Throwable) {
                error = e
            }
            val err = error
            val res = result
            runOnUiThread {
                syncing = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                message = when {
                    err is SyncCancelled -> "تم الإلغاء — ما تم تحميله محفوظ ويمكن إكماله لاحقاً"
                    err != null -> "فشل: ${err.message ?: err.javaClass.simpleName}"
                    res != null && firstTime -> "تم تحميل اللعبة ✓ يمكنك اللعب الآن بدون إنترنت"
                    res != null && res.changed -> "تم تحديث اللعبة ✓"
                    else -> "أنت على آخر نسخة ✓"
                }
                if (err == null) updateAvailable = false
                refresh()
            }
        }
    }

    private fun showProgress(p: SiteSync.Progress) {
        if (!syncing) return
        if (p.total > 0) {
            bar.isIndeterminate = false
            bar.max = p.total
            bar.progress = p.done
            status.text = "${p.done} / ${p.total} ملف"
        } else {
            bar.isIndeterminate = true
            status.text = p.label
        }
        detail.text = "${mb(p.bytes)} تم تنزيلها   •   ${p.label}"
    }

    private fun checkInBackground() {
        if (!store.installed() || syncing) return
        thread {
            val st = try {
                sync.checkUpdate()
            } catch (e: Exception) {
                null // offline: nothing to report
            }
            runOnUiThread {
                if (st != null && !syncing) {
                    updateAvailable = st == SiteSync.Status.UPDATE_AVAILABLE
                    refresh()
                }
            }
        }
    }

    private fun confirmWipe() {
        AlertDialog.Builder(this)
            .setMessage("حذف كل ملفات اللعبة من الجهاز؟ ستحتاج لتحميلها من جديد. (تقدمك داخل اللعبة لا يُحذف)")
            .setPositiveButton("حذف") { _, _ ->
                store.clear()
                updateAvailable = false
                message = null
                refresh()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
