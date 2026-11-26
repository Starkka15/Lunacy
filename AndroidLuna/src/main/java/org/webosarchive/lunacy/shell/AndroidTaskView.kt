package org.webosarchive.lunacy.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View

/**
 * Lunacy x86: what an Android task's card shows - the task as it last looked (its snapshot),
 * or the app's icon on black until there is one. The card is laid out below the status bar
 * like a webOS app's, so the snapshot is drawn without the strip the bar covered; a full-screen
 * app's has none, and its card is laid out over the bar's space too (Card.fullScreen).
 */
@SuppressLint("ViewConstructor")
class AndroidTaskView(context: Context, val task: AndroidTasks.Task, val label: String, private val icon: Bitmap?) : View(context) {
    var snapshot: AndroidTasks.Snapshot? = null
        set(v) { field?.bitmap?.takeIf { it != v?.bitmap }?.recycle(); field = v; invalidate() }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()

    init { setBackgroundColor(Color.BLACK) }

    override fun onDraw(canvas: Canvas) {
        val s = snapshot
        val b = s?.bitmap?.takeUnless { it.isRecycled }
        if (b != null) {
            src.set(0, s.insetTop.coerceIn(0, b.height - 1), b.width, b.height)
            dst.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(b, src, dst, paint)
            return
        }
        icon?.let {
            val side = minOf(width, height) / 4f
            dst.set(width / 2f - side / 2, height / 2f - side / 2, width / 2f + side / 2, height / 2f + side / 2)
            canvas.drawBitmap(it, null, dst, paint)
        }
    }
}
