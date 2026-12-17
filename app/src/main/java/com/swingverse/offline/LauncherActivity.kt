package com.swingverse.offline

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Start screen: ONLINE MODE (updates first, then plays with the live leaderboard), OFFLINE MODE,
 * UPDATE GAME (glows when the site has something new) and RESET GAME.
 * The system status and navigation bars stay visible here, so the notification shade pulls down normally.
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SiteStore(this)
        sync = SiteSync(store)

        comic = ComicView(this)
        comic.onPress = { b -> onButton(b) }

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#18152F"))
        root.addView(comic, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(buildOverlay(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        comic.dimOffline = !store.installed()
        comic.updateAvailable = updateAvailable
        checkInBackground()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (scrim.visibility == View.VISIBLE && !syncing) hideOverlay() else super.onBackPressed()
    }

    // ------------------------------------------------------------------ overlay

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(text: String): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.parseColor("#201B34"))
        stateListAnimator = null
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#FFBD75"))
            setStroke(dp(3), Color.parseColor("#201B34"))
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
                setColor(Color.parseColor("#FFEDCF"))
                setStroke(dp(4), Color.parseColor("#201B34"))
                cornerRadius = dp(10).toFloat()
            }
        }
        oStatus = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(Color.parseColor("#201B34"))
            gravity = Gravity.CENTER
        }
        oDetail = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#473150"))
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
                else showMessage("There are no game files on this device yet.\nTap ONLINE MODE or UPDATE GAME to download them once.")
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
        showBusy(if (firstTime) "Downloading the game…" else "Checking for updates…")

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
                        val hint = if (store.installed()) "\nYou can still play with OFFLINE MODE." else ""
                        showMessage("Update failed: ${err.message ?: err.javaClass.simpleName}$hint")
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
                                    firstTime -> "Game downloaded ✓\nYou can now play without internet."
                                    res != null && res.changed -> "Game updated ✓"
                                    else -> "You already have the latest version ✓"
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
        oDetail.text = "${mb(p.bytes)} downloaded   •   ${p.label}"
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
            .setMessage("What do you want to delete?")
            .setPositiveButton("Game files only") { _, _ -> wipe(progress = false) }
            .setNeutralButton("Files and progress") { _, _ -> wipe(progress = true) }
            .setNegativeButton("Cancel", null)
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
            (if (progress) "Game files and progress deleted." else "Game files deleted (your in-game progress is kept).") +
                "\nTap ONLINE MODE to download the game again.",
        )
    }
}
