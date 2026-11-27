package org.webosarchive.lunacy.shell

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import org.webosarchive.lunacy.card.AppServer
import org.webosarchive.lunacy.card.AppWindow

/**
 * webOS's lock screen (LunaSysMgr's LockWindow, Src/lunaui/lockscreen in LunaCE), shown when the
 * screen goes off, over Android's own keyguard: the wallpaper under its top and bottom masks, the
 * clock in LunaCE's digit images 35% of the screen above the middle, the dashboards in a 320 px
 * column in the middle, and the padlock 10% of the screen above the bottom. The padlock dragged
 * more than 146 px up unlocks (kSaucerRadiusSquared); while it is held, the target scrim says
 * "Drag up to unlock". A tap on a dashboard goes to the dashboard, as LockWindow sent it.
 *
 * Unlocking dismisses Android's keyguard behind it: a swipe keyguard goes at once, a secure one
 * asks for its PIN or password. Only in the ROM ([LockScreen.enabled]), where Lunacy is the whole
 * UI; an ordinary Lunacy leaves the phone's own lock screen alone.
 */
object LockScreen {
    /** The shell's side: its look, its wallpaper and its dashboards. */
    interface Host {
        val luna: Luna
        /** The shell's wallpaper as drawn, and whether it fills the screen (else it is centred on grey at its own size). */
        fun wallpaper(): Pair<Bitmap, Boolean>?
        /** The dashboards showing, oldest first. */
        fun dashboards(): List<AppWindow>
    }

    @Volatile var host: Host? = null
    @Volatile internal var showing = false

    private var enabledCached: Boolean? = null

    /** In the ROM: Lunacy holds STATUS_BAR_SERVICE (platform-signed, the system's UI), and Android has showWhenLocked (8.1). */
    fun enabled(context: Context): Boolean = enabledCached ?: (Build.VERSION.SDK_INT >= 27 &&
        context.checkCallingOrSelfPermission("android.permission.STATUS_BAR_SERVICE") == PackageManager.PERMISSION_GRANTED)
        .also { enabledCached = it }

    /** The screen went off (or the shell found itself behind Android's keyguard): the lock screen goes up, ready for it coming on. */
    fun show(context: Context) {
        if (!enabled(context) || showing) return
        runCatching {
            context.startActivity(Intent(context, LockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }.onFailure { Log.w(AppServer.TAG, "lock: couldn't show the lock screen: $it") }
    }
}

class LockActivity : Activity() {
    private lateinit var view: LockView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = LockScreen.host
        if (host == null) { finish(); return }
        LockScreen.showing = true
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        // Under the status bar, which Lunacy's own bar (SystemBarWindow) draws over it, as
        // LockWindow had its own StatusBar on top.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        view = LockView(this, host) { unlock() }
        setContentView(view)
    }

    override fun onResume() { super.onResume(); view.start() }
    override fun onPause() { view.stop(); super.onPause() }

    override fun onDestroy() {
        LockScreen.showing = false
        super.onDestroy()
    }

    /** Back does nothing on a locked screen; LockWindow ate every key. */
    @Deprecated("Android 13's OnBackInvokedCallback is not in minSdk 21")
    override fun onBackPressed() { }

    /** The padlock went up far enough: fade (lockWindowFadeDuration, 150 ms) and let Android's keyguard go. */
    private fun unlock() {
        view.animate().alpha(0f).setDuration(150).withEndAction {
            val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
            if (Build.VERSION.SDK_INT >= 26 && keyguard.isKeyguardLocked) {
                keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = done()
                    // The PIN screen backed out of, or the dismiss refused: locked again, as LockWindow went back to StateNormal.
                    override fun onDismissCancelled() { view.reset(); view.alpha = 1f }
                    override fun onDismissError() { view.reset(); view.alpha = 1f }
                })
            } else done()
        }.start()
    }

    private fun done() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}

@SuppressLint("ViewConstructor")
private class LockView(context: Context, private val host: LockScreen.Host, private val onUnlock: () -> Unit) : View(context) {
    private val luna = host.luna
    private val main = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    companion object {
        const val LOCK_BUTTON_OFFSET = 0.1f    // the padlock's rest, of the height, above the bottom
        const val CLOCK_OFFSET = 0.35f         // the clock's centre, of the height, above the middle
        const val SAUCER_RADIUS = 146f         // kSaucerRadiusSquared = 146 * 146
        const val HIDE_HELP_MS = 1000L         // kHideHelpTimeoutInMS
        const val HELP_FADE_MS = 200L          // lockFadeDuration, linear
        const val MAX_WIDTH = 320              // kMaxWidth, the dashboards' column
        const val MAX_DASHBOARDS = 6           // kMaxDashboardItems
        const val SHADOW = 10                  // kShadowWidth, popup-bg.png's
        const val CORNER = 9                   // kBackgroundCornerWidth
        const val CLICK_SLOP = 5               // kSlopFactorForClicks, manhattan
        const val REFRESH_MS = 1000L           // kPaintTick: the clock and the dashboards drawn again
    }

    // ---- state ----
    private var wallpaper: Pair<Bitmap, Boolean>? = null
    private var dashboards: List<Pair<AppWindow, Bitmap>> = emptyList()
    private var pressed = false
    private var buttonX = 0f
    private var buttonY = 0f
    private var helpAlpha = 0f
    private var helpAnim: ValueAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private var downOnButton = false
    private val hideHelp = Runnable { fadeHelp(0f) }
    private val tick = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, REFRESH_MS) }
    }

    private val anchorX get() = width / 2f
    private val anchorY get() = height - height * LOCK_BUTTON_OFFSET - (padlock(false)?.height ?: 0) / 2f

    private val label = "Drag up to unlock"  // kUnlockLabel
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = luna.px(20f); typeface = luna.fontBold; textAlign = Paint.Align.CENTER
    }

    fun start() {
        wallpaper = host.wallpaper()
        reset()
        main.removeCallbacks(tick); tick.run()
    }

    fun stop() { main.removeCallbacks(tick); main.removeCallbacks(hideHelp) }

    /** The padlock back at rest and the help gone, as LockWindow left it after a cancelled unlock. */
    fun reset() {
        pressed = false; buttonX = anchorX; buttonY = anchorY
        helpAnim?.cancel(); helpAlpha = 0f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (!pressed) { buttonX = anchorX; buttonY = anchorY } }

    private fun refresh() {
        dashboards = host.dashboards().takeLast(MAX_DASHBOARDS).reversed().mapNotNull { w -> snapshot(w)?.let { w to it } }
        invalidate()
    }

    /** A dashboard as it would draw, as LockWindow drew each DashboardWindow's pixmap. */
    private fun snapshot(w: AppWindow): Bitmap? {
        val ww = w.width.takeIf { it > 0 } ?: return null
        val wh = w.height.takeIf { it > 0 } ?: return null
        return runCatching { Bitmap.createBitmap(ww, wh, Bitmap.Config.ARGB_8888).also { w.draw(Canvas(it)) } }.getOrNull()
    }

    private fun padlock(on: Boolean) = luna.image(if (on) "screen-lock-padlock-on.png" else "screen-lock-padlock-off.png")

    // ---- drawing ----

    override fun onDraw(c: Canvas) {
        drawBackground(c)
        drawClock(c)
        drawDashboards(c)
        drawHelp(c)
        padlock(pressed)?.let { c.drawBitmap(it, buttonX - it.width / 2f, buttonY - it.height / 2f, paint) }
    }

    /** LockBackground: the wallpaper, the bottom mask stretched across, the top mask under the status bar. */
    private fun drawBackground(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val wp = wallpaper
        if (wp == null) c.drawColor(Color.DKGRAY) else {
            val (bmp, fills) = wp
            if (fills) {
                val s = maxOf(w / bmp.width, h / bmp.height)
                val dw = bmp.width * s; val dh = bmp.height * s
                c.drawBitmap(bmp, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
            } else {
                c.drawColor(Color.rgb(0x80, 0x80, 0x80))
                c.drawBitmap(bmp, (w - bmp.width) / 2, (h - bmp.height) / 2, paint)
            }
        }
        luna.image("screen-lock-wallpaper-mask-bottom.png")?.let { c.drawBitmap(it, null, RectF(0f, h - it.height, w, h), paint) }
        luna.image("screen-lock-wallpaper-mask-top.png")?.let {
            val top = luna.px(StatusBar.HEIGHT).toFloat()
            c.drawBitmap(it, null, RectF(0f, top, w, top + it.height), paint)
        }
    }

    /** ClockWindow: the time in digit images, centred; 12-hour without its leading zero. */
    private fun drawClock(c: Canvas) {
        val twentyFour = DateFormat.is24HourFormat(context)
        var time = DateFormat.format(if (twentyFour) "HH:mm" else "hh:mm", System.currentTimeMillis()).toString()
        if (!twentyFour && time.startsWith("0")) time = time.substring(1)
        val digits = time.mapNotNull { ch -> luna.image(if (ch == ':') "screen-lock-clock-colon.png" else "screen-lock-clock-$ch.png") }
        if (digits.isEmpty()) return
        var x = (width - digits.sumOf { it.width }) / 2f
        val cy = height / 2f - height * CLOCK_OFFSET
        for (d in digits) { c.drawBitmap(d, x, cy - d.height / 2f, paint); x += d.width }
    }

    /** The dashboards' rect, centred on the screen, newest at the top; null with none. */
    private fun dashboardBounds(): RectF? {
        if (dashboards.isEmpty()) return null
        val divider = luna.image("menu-divider.png")?.height ?: 0
        val total = dashboards.sumOf { it.second.height } + divider * (dashboards.size - 1)
        val w = luna.px(MAX_WIDTH).toFloat()
        return RectF((width - w) / 2, (height - total) / 2f, (width + w) / 2, (height + total) / 2f)
    }

    /** DashboardAlerts: popup-bg.png around them, clipped to rounded corners, dividers between. */
    private fun drawDashboards(c: Canvas) {
        val b = dashboardBounds() ?: return
        val s = luna.px(SHADOW).toFloat()
        luna.nine(c, "popup-bg.png", RectF(b.left - s, b.top - s - luna.px(1), b.right + s, b.bottom + s + luna.px(3)),
            SHADOW + CORNER, SHADOW + CORNER, SHADOW + CORNER, SHADOW + CORNER)
        c.save()
        c.clipPath(Path().apply { addRoundRect(b, luna.px(10f), luna.px(10f), Path.Direction.CW) })
        var y = b.top
        dashboards.forEachIndexed { i, (_, bmp) ->
            c.drawBitmap(bmp, null, RectF(b.left, y, b.right, y + bmp.height), paint)
            y += bmp.height
            if (i != dashboards.size - 1) luna.image("menu-divider.png")?.let { d ->
                c.drawBitmap(d, null, RectF(b.left, y, b.right, y + d.height), paint); y += d.height
            } else if (dashboards.size == MAX_DASHBOARDS) luna.image("dashboard-scroll-fade.png")?.let { f ->
                c.drawBitmap(f, null, RectF(b.left, b.bottom - f.height, b.right, b.bottom), paint)
            }
        }
        c.restore()
    }

    /** HelpWindow: the target scrim behind the padlock's rest, "Drag up to unlock" in Prelude Bold 20 px. */
    private fun drawHelp(c: Canvas) {
        if (helpAlpha <= 0f) return
        val scrim = luna.image("screen-lock-target-scrim.png") ?: return
        val cy = height - height * LOCK_BUTTON_OFFSET - scrim.height / 2f
        val p = Paint(paint).apply { alpha = (helpAlpha * 255).toInt() }
        c.drawBitmap(scrim, width / 2f - scrim.width / 2f, cy - scrim.height / 2f, p)
        labelPaint.alpha = (helpAlpha * 255).toInt()
        c.drawText(label, width / 2f, cy - (labelPaint.descent() + labelPaint.ascent()) / 2, labelPaint)
    }

    private fun fadeHelp(to: Float) {
        main.removeCallbacks(hideHelp)
        if (helpAlpha == to) return
        helpAnim?.cancel()
        helpAnim = ValueAnimator.ofFloat(helpAlpha, to).setDuration(HELP_FADE_MS).apply {
            interpolator = Easing.Linear
            addUpdateListener { helpAlpha = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    // ---- touch: LockWindow's handlePen*StateNormal ----

    private fun onButton(x: Float, y: Float): Boolean {
        val b = padlock(false) ?: return false
        // The hit target is half again the image (LockButton::m_hitTarget).
        return Math.abs(x - buttonX) <= b.width * 0.75f && Math.abs(y - buttonY) <= b.height * 0.75f
    }

    private fun beyondSaucer(x: Float, y: Float): Boolean {
        val dx = anchorX - x; val dy = anchorY - y; val r = luna.px(SAUCER_RADIUS)
        return dx * dx + dy * dy > r * r && y < anchorY
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                downOnButton = onButton(e.x, e.y)
                if (downOnButton) { pressed = true; fadeHelp(1f); invalidate() }
            }
            MotionEvent.ACTION_MOVE -> {
                // A move over the resting padlock picks it up too.
                if (!pressed && onButton(e.x, e.y) && buttonX == anchorX && buttonY == anchorY) { pressed = true; downOnButton = true }
                if (pressed) {
                    buttonX = e.x; buttonY = e.y
                    fadeHelp(if (beyondSaucer(e.x, e.y)) 0f else 1f)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (pressed) {
                    pressed = false
                    if (beyondSaucer(e.x, e.y)) { buttonX = e.x; buttonY = e.y; invalidate(); onUnlock(); return true }
                    buttonX = anchorX; buttonY = anchorY
                    main.postDelayed(hideHelp, HIDE_HELP_MS)
                    invalidate()
                } else if (Math.abs(e.x - downX) + Math.abs(e.y - downY) <= luna.px(CLICK_SLOP) && helpAlpha == 0f) {
                    tapDashboard(e.x, e.y)
                }
            }
            MotionEvent.ACTION_CANCEL -> if (pressed) {
                pressed = false; buttonX = anchorX; buttonY = anchorY
                main.postDelayed(hideHelp, HIDE_HELP_MS); invalidate()
            }
        }
        return true
    }

    /** DashboardAlerts::sendClickAt: a tap goes to the dashboard under it, at its own coordinates. */
    private fun tapDashboard(x: Float, y: Float) {
        val b = dashboardBounds() ?: return
        if (!b.contains(x, y)) return
        val divider = luna.image("menu-divider.png")?.height ?: 0
        var top = b.top
        for ((w, bmp) in dashboards) {
            if (y < top + bmp.height) {
                val lx = (x - b.left) * w.width / b.width(); val ly = y - top
                val t = SystemClock.uptimeMillis()
                listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { a ->
                    MotionEvent.obtain(t, t, a, lx, ly, 0).also { w.dispatchTouchEvent(it); it.recycle() }
                }
                main.postDelayed({ refresh() }, 300)
                return
            }
            top += bmp.height + divider
        }
    }
}
