package com.spaceq.player.ui

import android.content.Context
import android.view.View
import android.widget.FrameLayout

/**
 * Full-screen container that rotates its children by 0/90/180/270 degrees for a TV
 * mounted sideways (the CMS "rotation" setting). For 90/270 each child is measured
 * with width and height swapped, centred, then rotated, so nothing is clipped.
 */
class RotatedStage(context: Context) : FrameLayout(context) {
    var rotationDegrees: Int = 0
        set(value) {
            val v = if (value in setOf(0, 90, 180, 270)) value else 0
            if (field != v) { field = v; requestLayout() }
        }

    private val swapped get() = rotationDegrees == 90 || rotationDegrees == 270

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val cw = if (swapped) h else w
        val ch = if (swapped) w else h
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            val child: View = getChildAt(i)
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            val left = (w - cw) / 2
            val top = (h - ch) / 2
            child.layout(left, top, left + cw, top + ch)
            child.pivotX = cw / 2f
            child.pivotY = ch / 2f
            child.rotation = rotationDegrees.toFloat()
        }
    }
}
