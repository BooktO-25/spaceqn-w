package com.spaceq.player.playback

import android.content.Context
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout

/**
 * Lays its children out in fractional rectangles of its own size (split-screen zones).
 * Child i uses rects[i]; a child without a rect fills the whole area.
 */
class ZoneLayout(context: Context) : FrameLayout(context) {
    private var rects: List<RectF> = emptyList()

    fun setRects(r: List<RectF>) {
        if (r == rects) return
        rects = r
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val r = rects.getOrNull(i) ?: RectF(0f, 0f, 1f, 1f)
            val cw = edge(w, r.right) - edge(w, r.left)
            val ch = edge(h, r.bottom) - edge(h, r.top)
            c.measure(MeasureSpec.makeMeasureSpec(cw.coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch.coerceAtLeast(0), MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val f = rects.getOrNull(i) ?: RectF(0f, 0f, 1f, 1f)
            c.layout(edge(w, f.left), edge(h, f.top), edge(w, f.right), edge(h, f.bottom))
        }
    }

    /** Shared edges round the same way, so neighbouring zones never leave a gap or overlap. */
    private fun edge(size: Int, frac: Float) = Math.round(size * frac.coerceIn(0f, 1f))
}
