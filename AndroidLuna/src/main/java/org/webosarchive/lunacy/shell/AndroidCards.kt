package org.webosarchive.lunacy.shell

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.webosarchive.lunacy.card.AppServer

/**
 * Lunacy x86: Android's apps as cards, as Lunacy is Android's whole interface in the ROM and
 * its card view is the recents (Android's recents only ever was the apps last opened).
 *
 * While an Android app covers the shell, the shell watches which task is on top and names its
 * app in the status bar, which stays over it (SystemBarWindow). Coming back - Home, or the app
 * going - every task the user had on screen and still running has a card holding its last
 * picture, and the one that was up is shown full screen and shrinks into the card view, as a
 * webOS card did on the way out of an app. Tapping an Android card brings its app back over
 * the shell once the card has grown to fill the screen; throwing it away closes the task.
 * Tasks closed elsewhere lose their cards the next time the shell comes back.
 */
class AndroidCards(private val activity: Activity, private val host: Host) {
    interface Host {
        val cardHost: CardHost
        val statusBar: StatusBar
        val luna: Luna
    }

    private val handler = Handler(Looper.getMainLooper())
    private val cards get() = host.cardHost.cards
    /** Each Android task's card, by task id: read from the card layer, which a reshell replaces. */
    private val byTask: Map<Int, Card> get() = cards.cards.mapNotNull { c -> c.task?.let { it.task.id to c } }.toMap()
    /** The tasks seen on top while the shell was covered, the latest last. */
    private val seen = LinkedHashMap<Int, AndroidTasks.Task>()
    private var watching = false
    /**
     * The shell is putting a task's card up itself, to shrink it into the card view on the way
     * back from the app: that maximize is not a tap asking for the app again.
     */
    private var returning: Card? = null

    private val watch = object : Runnable {
        override fun run() {
            if (!watching) return
            look()
            handler.postDelayed(this, WATCH_MS)
        }
    }

    /** The task on top now: remembered, and its app named in the bar. */
    private fun look() {
        val t = AndroidTasks.top(activity) ?: return
        val last = seen.values.lastOrNull()
        seen.remove(t.id); seen[t.id] = t
        if (last != t) {
            host.statusBar.setMode(StatusBar.Mode.APP)
            host.statusBar.title = label(t)
        }
    }

    /** An Android app (or anything else) has come over the shell. */
    fun covered() {
        watching = true
        handler.removeCallbacks(watch)
        handler.post(watch)
    }

    /**
     * The shell is back in front. The cards follow Android's tasks, and the card of the app
     * that was up shrinks into the card view. True if it did, so the shell leaves the card
     * view to it.
     */
    fun uncovered(): Boolean {
        watching = false
        handler.removeCallbacks(watch)
        val running = AndroidTasks.running(activity).associateBy { it.id }
        // Closed while the shell was away (Back out of the app, or Android's own doing).
        byTask.filterKeys { it !in running }.values.forEach { forget(it) }
        val up = seen.values.lastOrNull()?.let { running[it.id] }
        val have = byTask
        for (t in seen.values) if (t.id in running && t.id !in have) newCard(running.getValue(t.id))
        seen.clear()
        byTask.values.forEach { refresh(it) }
        val card = up?.let { byTask[it.id] } ?: return false
        if (cards.maximized == card) { cards.showCardView(); return true }
        returning = card
        cards.openMaximized(card)
        return true
    }

    /**
     * [card] is up. On the way back from its app it goes on into the card view; tapped in the
     * card view, its app comes back over the shell. True if the card is an Android task's.
     */
    fun maximized(card: Card): Boolean {
        val view = card.task ?: return false
        host.statusBar.setMode(StatusBar.Mode.APP)
        host.statusBar.title = view.label
        host.statusBar.slide(false)
        if (returning == card) {
            returning = null
            handler.post { if (cards.maximized == card) cards.showCardView() }
            return true
        }
        if (!AndroidTasks.toFront(activity, view.task.id)) {
            Log.i(AppServer.TAG, "android cards: ${view.label}'s task has gone")
            forget(card)
        }
        return true
    }

    /** [card] was thrown away in the card view: its task closes. True if it was an Android task's. */
    fun thrownAway(card: Card): Boolean {
        val view = card.task ?: return false
        AndroidTasks.remove(view.task.id)
        view.snapshot = null
        return true
    }

    private fun newCard(t: AndroidTasks.Task): Card {
        val view = AndroidTaskView(activity, t, label(t), icon(t))
        return host.cardHost.showAndroidTask(view)
    }

    /** The task's last picture, and whether its app was full screen (its card then covers the bar's space too). */
    private fun refresh(card: Card, tries: Int = SNAPSHOT_TRIES) {
        val view = card.task ?: return
        val s = AndroidTasks.snapshot(view.task.id)
        if (s != null) {
            view.snapshot = s
            card.fullScreen = s.insetTop == 0
        } else if (tries > 1 && view.snapshot == null) {
            // The window manager may still be taking the picture of an app that has only just left.
            handler.postDelayed({ if (card.group != null) refresh(card, tries - 1) }, SNAPSHOT_RETRY_MS)
        }
    }

    private fun forget(card: Card) {
        card.task?.snapshot = null
        if (card.group != null) cards.remove(card)
    }

    /** The app's name, as webOS named a card by its app (an activity's own label is often the screen's, "Network & internet"). */
    private fun label(t: AndroidTasks.Task): String {
        val pm = activity.packageManager
        return runCatching { pm.getApplicationLabel(pm.getApplicationInfo(t.packageName, 0)).toString() }.getOrNull()
            ?: runCatching { pm.getActivityInfo(t.component, 0).loadLabel(pm).toString() }.getOrNull()
            ?: t.packageName
    }

    private fun icon(t: AndroidTasks.Task): Bitmap? = runCatching {
        val d = activity.packageManager.getActivityIcon(t.component)
        val side = host.luna.px(Launcher.Params.ICON.toInt())
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { b ->
            d.setBounds(0, 0, side, side); d.draw(android.graphics.Canvas(b))
        }
    }.getOrNull()

    private companion object {
        /** How often the shell looks at which app is on top while it is covered. */
        const val WATCH_MS = 500L
        /** A card with no picture yet asks again, this often, so many times. */
        const val SNAPSHOT_RETRY_MS = 250L
        const val SNAPSHOT_TRIES = 4
    }
}
