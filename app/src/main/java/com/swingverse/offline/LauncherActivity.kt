package com.swingverse.offline

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Start screen: ONLINE MODE (updates first, then plays with the live leaderboard), OFFLINE MODE,
 * UPDATE GAME (glows when the site has something new) and RESET GAME.
 */
class LauncherActivity : Activity() {

    private lateinit var store: SiteStore
    private lateinit var sync: SiteSync
    private lateinit var comic: ComicView
    private lateinit var scrim: FrameLayout
    private lateinit var oStatus: TextView
    private lateinit var oDetail: TextView
    private lateinit var oBar: ProgressBar
    private lateinit var oCancel: Button
    private lateinit var oOk: Button

    private val cancel = AtomicBoolean(false)
    private var syncing = false
    private var updateAvailable = false

    private val ui: Typeface by lazy { Typeface.createFromAsset(assets, "fonts/ui.ttf") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SiteStore(this)
        sync = SiteSync(store)

        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)

        comic = ComicView(this)
        comic.onPress = { b -> onButton(b) }

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#EFE3C8"))
        root.addView(comic, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(buildOverlay(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        hideBars()
    }

    override fun onResume() {
        super.onResume()
        comic.dimOffline = !store.installed()
        comic.updateAvailable = updateAvailable
        hideBars()
        checkInBackground()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (scrim.visibility == View.VISIBLE && !syncing) hideOverlay() else super.onBackPressed()
    }

    // ------------------------------------------------------------------ overlay

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(text: String): Button = Button(this).apply {
        this.text = text
        typeface = ui
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.parseColor("#0A080C"))
        stateListAnimator = null
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#FFD21F"))
            setStroke(dp(3), Color.parseColor("#0A080C"))
            cornerRadius = dp(8).toFloat()
        }
    }

    private fun buildOverlay(): View {
        scrim = FrameLayout(this)
        scrim.setBackgroundColor(Color.argb(150, 0, 0, 0))
        scrim.isClickable = true
        scrim.visibility = View.GONE

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(22), dp(20), dp(18))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EFE3C8"))
                setStroke(dp(4), Color.parseColor("#0A080C"))
                cornerRadius = dp(10).toFloat()
            }
        }
        oStatus = TextView(this).apply {
            typeface = ui
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(Color.parseColor("#0A080C"))
            gravity = Gravity.CENTER
        }
        oDetail = TextView(this).apply {
            typeface = ui
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#3B3350"))
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(10))
        }
        oBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        oCancel = chip("CANCEL").apply { setOnClickListener { cancel.set(true) } }
        oOk = chip("OK").apply { setOnClickListener { hideOverlay() } }

        card.addView(oStatus)
        card.addView(oDetail)
        card.addView(oBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(10)).apply { bottomMargin = dp(14) })
        card.addView(oCancel, LinearLayout.LayoutParams(dp(180), dp(48)))
        card.addView(oOk, LinearLayout.LayoutParams(dp(180), dp(48)))

        scrim.addView(
            card,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
                .apply { setMargins(dp(26), 0, dp(26), 0) },
        )
        return scrim
    }

    private fun showBusy(title: String) {
        oStatus.text = title
        oDetail.text = ""
        oBar.visibility = View.VISIBLE
        oBar.isIndeterminate = true
        oCancel.visibility = View.VISIBLE
        oOk.visibility = View.GONE
        scrim.visibility = View.VISIBLE
        comic.busy = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun showMessage(text: String) {
        oStatus.text = text
        oDetail.text = ""
        oBar.visibility = View.GONE
        oCancel.visibility = View.GONE
        oOk.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        comic.busy = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun hideOverlay() {
        scrim.visibility = View.GONE
        comic.busy = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun mb(b: Long): String = String.format(Locale.US, "%.1f MB", b / 1048576.0)

    // ------------------------------------------------------------------ buttons

    private fun onButton(b: ComicView.Btn) {
        if (syncing) return
        when (b) {
            ComicView.Btn.ONLINE -> startRun(playOnlineAfter = true)
            ComicView.Btn.OFFLINE -> {
                if (store.installed()) launchGame(false)
                else showMessage("لا توجد ملفات على الجهاز بعد.\nاضغط ONLINE MODE أو UPDATE GAME لتحميل اللعبة مرة واحدة.")
            }
            ComicView.Btn.UPDATE -> startRun(playOnlineAfter = false)
            ComicView.Btn.RESET -> confirmReset()
        }
    }

    private fun launchGame(online: Boolean) {
        startActivity(Intent(this, GameActivity::class.java).putExtra(GameActivity.EXTRA_ONLINE, online))
    }

    /**
     * ONLINE MODE: if the site has not changed, go straight in; otherwise update first.
     * UPDATE GAME: always bring the files up to date, then stay on this screen.
     */
    private fun startRun(playOnlineAfter: Boolean) {
        val firstTime = !store.installed()
        syncing = true
        cancel.set(false)
        showBusy(if (firstTime) "جاري تحميل اللعبة…" else "جاري البحث عن تحديثات…")

        thread {
            var result: SiteSync.SyncResult? = null
            var error: Throwable? = null
            var upToDate = false
            try {
                if (playOnlineAfter && !firstTime) {
                    upToDate = sync.checkUpdate() == SiteSync.Status.UP_TO_DATE
                }
                if (!upToDate) {
                    result = sync.sync(cancel) { p -> runOnUiThread { showProgress(p) } }
                }
            } catch (e: Throwable) {
                error = e
            }
            val err = error
            val res = result
            runOnUiThread {
                syncing = false
                comic.dimOffline = !store.installed()
                when {
                    err is SyncCancelled -> hideOverlay()
                    err != null -> {
                        val hint = if (store.installed()) "\nيمكنك اللعب الآن بوضع OFFLINE MODE." else ""
                        showMessage("تعذر التحديث: ${err.message ?: err.javaClass.simpleName}$hint")
                    }
                    else -> {
                        updateAvailable = false
                        comic.updateAvailable = false
                        if (playOnlineAfter) {
                            hideOverlay()
                            launchGame(true)
                        } else {
                            showMessage(
                                when {
                                    firstTime -> "تم تحميل اللعبة ✓\nيمكنك اللعب الآن بدون إنترنت."
                                    res != null && res.changed -> "تم تحديث اللعبة ✓"
                                    else -> "أنت على آخر نسخة ✓"
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun showProgress(p: SiteSync.Progress) {
        if (!syncing) return
        if (p.total > 0) {
            oBar.isIndeterminate = false
            oBar.max = p.total
            oBar.progress = p.done
            oStatus.text = "${p.done} / ${p.total}"
        } else {
            oBar.isIndeterminate = true
            oStatus.text = p.label
        }
        oDetail.text = "${mb(p.bytes)} تم تنزيلها   •   ${p.label}"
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
                    comic.updateAvailable = updateAvailable
                }
            }
        }
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setMessage("ماذا تريد أن تحذف؟")
            .setPositiveButton("ملفات اللعبة فقط") { _, _ -> wipe(progress = false) }
            .setNeutralButton("الملفات والتقدم") { _, _ -> wipe(progress = true) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun wipe(progress: Boolean) {
        store.clear()
        if (progress) {
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null)
        }
        updateAvailable = false
        comic.updateAvailable = false
        comic.dimOffline = true
        showMessage(
            (if (progress) "تم حذف الملفات والتقدم." else "تم حذف الملفات (تقدمك داخل اللعبة محفوظ).") +
                "\nاضغط ONLINE MODE لتحميل اللعبة من جديد.",
        )
    }
}
