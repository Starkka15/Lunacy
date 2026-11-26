package org.webosarchive.lunacy.shell

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import org.webosarchive.lunacy.card.AppServer

/**
 * Lunacy x86: Android's tasks, which the shell shows as cards (Lunacy as the recents
 * provider, as Android's own launcher is). What a task is, which ones are running, a picture
 * of one as it was last on screen, bringing one back and closing one.
 *
 * The calls are the window manager's own, and the ROM's platform signature is what opens
 * them: listing every app's tasks (GET_TASKS, honoured for a privileged app), the snapshot
 * (READ_FRAME_BUFFER) and closing a task (REMOVE_TASKS). Outside the ROM they fail quietly:
 * the list holds only Lunacy's own task, and there are no Android cards.
 */
object AndroidTasks {
    /** A running task: its id, and the app whose activity is on top of it. */
    data class Task(val id: Int, val component: ComponentName) {
        val packageName: String get() = component.packageName
    }

    /** A task's picture, and how much of its top the status bar covered (a full-screen app's is 0). */
    class Snapshot(val bitmap: Bitmap, val insetTop: Int)

    private fun am(context: Context) = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    /**
     * Running tasks other than Lunacy's own, the most recent first. Only tasks with an
     * activity: a task whose last activity finished has gone.
     */
    fun running(context: Context, max: Int = 32): List<Task> {
        if (android.os.Build.VERSION.SDK_INT < 29) return emptyList()
        return try {
            @Suppress("DEPRECATION")
            am(context).getRunningTasks(max).mapNotNull { t ->
                val top = t.topActivity ?: t.baseActivity ?: return@mapNotNull null
                if (top.packageName == context.packageName) null else Task(t.taskId, top)
            }
        } catch (e: Exception) {
            Log.w(AppServer.TAG, "android tasks: can't list them (${e.message})")
            emptyList()
        }
    }

    /** The task on top of the screen, if it isn't Lunacy's. */
    fun top(context: Context): Task? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        return try {
            @Suppress("DEPRECATION")
            am(context).getRunningTasks(1).firstOrNull()?.let { t ->
                val top = t.topActivity ?: return null
                if (top.packageName == context.packageName) null else Task(t.taskId, top)
            }
        } catch (e: Exception) { null }
    }

    private val atm: Any? by lazy {
        runCatching { Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null) }
            .onFailure { Log.w(AppServer.TAG, "android tasks: no ActivityTaskManager (${it.message})") }.getOrNull()
    }

    /**
     * The task as it was when it last left the screen (the window manager takes the picture),
     * copied out of its hardware buffer. Null when there is none yet or it can't be had.
     */
    @android.annotation.TargetApi(29)
    fun snapshot(taskId: Int): Snapshot? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val service = atm ?: return null
        return try {
            val snap = service.javaClass.getMethod("getTaskSnapshot", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(service, taskId, false) ?: return null
            val c = snap.javaClass
            val buffer = c.getMethod("getHardwareBuffer").invoke(snap) as? android.hardware.HardwareBuffer ?: return null
            val space = c.getMethod("getColorSpace").invoke(snap) as? android.graphics.ColorSpace
            val insets = c.getMethod("getContentInsets").invoke(snap) as? Rect
            val wrapped = Bitmap.wrapHardwareBuffer(buffer, space) ?: return null
            // A software copy: the card draws it on any canvas, and the buffer is let go now.
            val copy = wrapped.copy(Bitmap.Config.ARGB_8888, false)
            wrapped.recycle(); buffer.close()
            copy?.let { Snapshot(it, insets?.top ?: 0) }
        } catch (e: Throwable) {
            Log.w(AppServer.TAG, "android tasks: no snapshot of $taskId (${(e.cause ?: e).message})")
            null
        }
    }

    /** Brings the task back over the shell. */
    fun toFront(context: Context, taskId: Int): Boolean =
        runCatching { am(context).moveTaskToFront(taskId, 0) }
            .onFailure { Log.w(AppServer.TAG, "android tasks: can't bring $taskId forward (${it.message})") }.isSuccess

    /** Closes the task, as swiping it away in Android's recents does: its activities finish. */
    fun remove(taskId: Int): Boolean {
        val service = atm ?: return false
        return try {
            service.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType).invoke(service, taskId) as? Boolean ?: false
        } catch (e: Throwable) {
            Log.w(AppServer.TAG, "android tasks: can't close $taskId (${(e.cause ?: e).message})")
            false
        }
    }
}
