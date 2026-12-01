package com.spaceq.kiosk

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/** Lists every image/video stored on this TV for offline playback. */
class StoredMediaActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val files = MediaCache.listStored()
        val usedMb = MediaCache.usedBytes() / (1024.0 * 1024.0)

        col.addView(TextView(this).apply {
            text = "Stored on this TV"
            textSize = 22f
        })
        col.addView(TextView(this).apply {
            text = String.format("%.1f MB of %d MB used, %d files", usedMb, MediaCache.limitMb(), files.size)
            textSize = 14f
            setPadding(0, pad / 2, 0, pad)
        })
        col.addView(Button(this).apply {
            text = "Back"
            setOnClickListener { finish() }
        })

        if (files.isEmpty()) {
            col.addView(TextView(this).apply {
                text = "Nothing stored yet. Files appear here after the TV downloads its playlist."
                textSize = 14f
                setPadding(0, pad, 0, 0)
            })
        }
        for (f in files) {
            val name = Uri.parse(f.url).lastPathSegment ?: f.url
            val kind = if (f.mime.startsWith("video")) "Video" else if (f.mime.startsWith("image")) "Image" else "File"
            col.addView(TextView(this).apply {
                text = "$name\n$kind, " + String.format("%.1f MB", f.size / (1024.0 * 1024.0)) +
                    ", saved ${fmt.format(Date(f.savedAt))}, last played ${fmt.format(Date(f.lastPlayed))}" +
                    if (f.assigned) "" else ", not assigned (will be removed)"
                textSize = 13f
                setPadding(0, pad / 2, 0, pad / 2)
            })
        }

        setContentView(
            ScrollView(this).apply {
                addView(
                    col,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        )
    }

    override fun onResume() {
        super.onResume()
        Foreground.onResume()
    }

    override fun onPause() {
        Foreground.onPause()
        super.onPause()
    }
}
