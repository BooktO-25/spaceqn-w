package com.spaceq.kiosk

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.VideoView

/** Plays or shows one stored (validated) file straight from disk. Any key or Back closes it. */
class PreviewActivity : Activity() {
    private var video: VideoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        val pair = MediaCache.previewFile(intent.getStringExtra("key") ?: "")
        if (pair == null) {
            root.addView(TextView(this).apply { text = "File not available"; setTextColor(Color.WHITE) })
            return
        }
        val (file, mime) = pair
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (mime.startsWith("video")) {
            val v = VideoView(this)
            video = v
            root.addView(v, lp)
            v.setOnPreparedListener { it.isLooping = true; it.setVolume(0f, 0f); v.start() }
            v.setOnErrorListener { _, _, _ ->
                root.removeAllViews()
                root.addView(TextView(this).apply { text = "This file cannot be played"; setTextColor(Color.WHITE) })
                true
            }
            v.setVideoPath(file.absolutePath)
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 2200) sample *= 2
            val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            root.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
            }, lp)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        Foreground.onResume()
    }

    override fun onPause() {
        video?.stopPlayback()
        Foreground.onPause()
        super.onPause()
    }
}
