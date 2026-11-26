package org.webosarchive.lunacy.shell

import android.content.Context
import android.graphics.Insets
import android.graphics.PixelFormat
import android.os.Binder
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import org.webosarchive.lunacy.card.AppServer

/**
 * Lunacy x86: the status bar as the system's, over every app, Android's included.
 *
 * In the Lunacy ROM, SystemUI leaves the window manager's one status bar window to Lunacy
 * (config_lunacyOwnsStatusBar in the ROM's SystemUI), and this is it: a TYPE_STATUS_BAR window
 * holding the bar and what drops from it - the system menu, the dashboard drop-down, the popup
 * alerts and the scrim that closes the menus. It reserves the bar's height at the top of the
 * screen (its statusBars insets), so Android's apps lay out under it, and since it is the
 * status bar, the window manager hides it when an app goes full screen and shows it again for
 * a swipe from the top edge, as it did Android's own.
 *
 * It is [barHeight] tall, and the whole screen while a menu or an alert is up ([expanded]), as
 * SystemUI's shade was; the insets stay the bar's height either way.
 *
 * Adding it takes STATUS_BAR_SERVICE, a platform-signature permission: as an ordinary app
 * (Lunacy installed on a phone) [attach] fails, and the shell keeps the bar in its own window.
 */
class SystemBarWindow(private val context: Context, private val barHeight: Int) {
    /** What goes in the window: the shell adds the bar and its menus here. */
    val layer = FrameLayout(context).apply { clipChildren = false }
    private val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val owner = Binder()
    var attached = false
        private set

    /** The whole screen: a menu or an alert is up. */
    var expanded = false
        set(v) { if (v != field) { field = v; update() } }

    /** Taps go through to the app under the bar (a full-screen card has slid it away). */
    var passThrough = false
        set(v) { if (v != field) { field = v; update() } }

    fun attach(): Boolean {
        if (attached) return true
        // The Lunacy ROM is Android 15; the window's insets API is Android 11's.
        if (android.os.Build.VERSION.SDK_INT < 30) return false
        return try {
            wm.addView(layer, params())
            attached = true
            Log.i(AppServer.TAG, "status bar: Lunacy's bar is the system status bar")
            true
        } catch (e: Exception) {
            // Not the ROM (no STATUS_BAR_SERVICE), or SystemUI still has its own bar window.
            Log.i(AppServer.TAG, "status bar: can't be the system's (${e.javaClass.simpleName}: ${e.message}); kept in the shell")
            false
        }
    }

    fun detach() {
        if (!attached) return
        attached = false
        runCatching { wm.removeViewImmediate(layer) }
    }

    private fun update() {
        if (attached && android.os.Build.VERSION.SDK_INT >= 30) runCatching { wm.updateViewLayout(layer, params()) }
            .onFailure { Log.w(AppServer.TAG, "status bar: relayout failed", it) }
    }

    @android.annotation.TargetApi(30)
    private fun params() = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        if (expanded) ViewGroup.LayoutParams.MATCH_PARENT else barHeight,
        WindowManager.LayoutParams.TYPE_STATUS_BAR,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
            (if (passThrough && !expanded) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP
        title = "LunacyStatusBar"
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        token = owner
        provideInsets(this)
    }

    /**
     * The window's insets, as SystemUI's bar gave them: statusBars and tappableElement, the bar's
     * height from the top. LayoutParams.providedInsets and InsetsFrameProvider are hidden APIs,
     * open to a platform-signed app.
     */
    @android.annotation.TargetApi(30)
    private fun provideInsets(lp: WindowManager.LayoutParams) {
        try {
            val provider = Class.forName("android.view.InsetsFrameProvider")
            val ctor = provider.getConstructor(Any::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            val setSize = provider.getMethod("setInsetsSize", Insets::class.java)
            val size = Insets.of(0, barHeight, 0, 0)
            val types = intArrayOf(android.view.WindowInsets.Type.statusBars(), android.view.WindowInsets.Type.tappableElement())
            val array = java.lang.reflect.Array.newInstance(provider, types.size)
            types.forEachIndexed { i, t -> java.lang.reflect.Array.set(array, i, setSize.invoke(ctor.newInstance(owner, 0, t), size)) }
            WindowManager.LayoutParams::class.java.getField("providedInsets").set(lp, array)
        } catch (e: Exception) {
            Log.w(AppServer.TAG, "status bar: can't provide insets; apps will draw under the bar", e)
        }
    }

    companion object {
        // StatusBarManager.DISABLE_EXPAND, DISABLE_NOTIFICATION_ALERTS (hidden).
        private const val DISABLE_EXPAND = 0x00010000
        private const val DISABLE_NOTIFICATION_ALERTS = 0x00040000
        private var statusBarManager: Any? = null

        /**
         * Android's notification shade and its heads-up popups are off while Lunacy runs:
         * notifications are Lunacy's (its banners and dashboards). SystemUI drops the flags if
         * this process dies. Needs STATUS_BAR, a signature|privileged permission.
         */
        fun disableAndroidShade(context: Context) {
            try {
                val sbm = statusBarManager ?: context.applicationContext.getSystemService("statusbar").also { statusBarManager = it } ?: return
                sbm.javaClass.getMethod("disable", Int::class.javaPrimitiveType).invoke(sbm, DISABLE_EXPAND or DISABLE_NOTIFICATION_ALERTS)
            } catch (e: Exception) {
                Log.i(AppServer.TAG, "status bar: can't turn Android's shade off (${e.cause?.message ?: e.message})")
            }
        }
    }
}
