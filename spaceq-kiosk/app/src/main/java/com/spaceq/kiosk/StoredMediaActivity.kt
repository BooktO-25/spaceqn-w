package com.spaceq.kiosk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

/**
 * Device screen: identity, connectivity, storage, and every media file with its validated status.
 * Select a file (OK on the remote) to preview or delete it.
 */
class StoredMediaActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var col: LinearLayout
    private val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    private val refreshTick = object : Runnable {
        override fun run() {
            render()
            ui.postDelayed(this, 3000L)
        }
    }

    private fun mb(b: Long) = String.format("%.1f MB", b / (1024.0 * 1024.0))
    private fun gb(b: Long) = String.format("%.1f GB", b / (1024.0 * 1024.0 * 1024.0))
    private fun at(ms: Long) = if (ms <= 0) "never" else fmt.format(Date(ms))

    private fun label(st: String) = when (st) {
        "AVAILABLE" -> "Available (verified)"
        "OUTDATED" -> "Outdated - updating"
        "DOWNLOADING" -> "Downloading"
        "PENDING" -> "Pending"
        "MISSING" -> "Missing on disk"
        "FAILED" -> "Download failed"
        "CORRUPTED" -> "Corrupted - re-downloading"
        "EXTRA" -> "Not assigned (will be removed)"
        else -> st
    }

    private fun color(st: String) = when (st) {
        "AVAILABLE" -> Color.parseColor("#2E7D32")
        "FAILED", "CORRUPTED", "MISSING" -> Color.parseColor("#C62828")
        "EXTRA" -> Color.GRAY
        else -> Color.parseColor("#1565C0")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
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

    private fun text(t: String, size: Float = 14f, bold: Boolean = false, c: Int? = null) =
        TextView(this).apply {
            text = t
            textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            if (c != null) setTextColor(c)
            val p = (4 * resources.displayMetrics.density).toInt()
            setPadding(0, p, 0, p)
        }

    private fun render() {
        val pad = (12 * resources.displayMetrics.density).toInt()
        col.removeAllViews()
        val items = MediaCache.inventory()
        val (total, free) = MediaCache.deviceStorage()
        val now = System.currentTimeMillis()

        col.addView(text("Device & stored media", 22f, true))
        val id = Prefs.deviceId(this).ifEmpty { "not paired yet" }
        val name = Prefs.deviceName(this).ifEmpty { "-" }
        col.addView(text("Device: $name   ID: $id   App v${MediaCache.appVersion()}"))

        val ok = Prefs.cmsOkAt(this)
        val fail = Prefs.cmsFailAt(this)
        val cms = when {
            ok > 0 && ok >= fail && now - ok < 3 * 60_000L -> "connected (last contact ${(now - ok) / 1000}s ago)"
            ok > 0 && ok >= fail -> "last contact ${at(ok)}"
            fail > 0 -> "not reachable (last contact ${at(ok)})"
            else -> "waiting for first contact"
        }
        col.addView(text("Network: ${MediaCache.networkType()}   CMS: $cms"))
        col.addView(text("Last successful sync: ${at(MediaCache.lastSync())}"))
        col.addView(
            text(
                "Storage: " + (if (total > 0) "${gb(total - free)} used of ${gb(total)}, ${gb(free)} free" else "unknown") +
                    "\nMedia files: ${items.count { it.size > 0 }} stored, ${mb(MediaCache.usedBytes())} of ${MediaCache.limitMb()} MB limit"
            )
        )

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, a: () -> Unit) = Button(this).apply {
            text = t
            setOnClickListener { a() }
        }
        bar.addView(btn("Back") { finish() })
        bar.addView(btn("Refresh") {
            MediaCache.refreshInventory()
            Toast.makeText(this, "Checking files...", Toast.LENGTH_SHORT).show()
        })
        bar.addView(btn("Sync with CMS") {
            MediaCache.syncNow()
            Toast.makeText(this, "Sync started", Toast.LENGTH_SHORT).show()
        })
        bar.addView(btn("Retry failed") {
            MediaCache.retryFailed()
            Toast.makeText(this, "Retrying", Toast.LENGTH_SHORT).show()
        })
        col.addView(bar)

        val assigned = items.count { it.assigned }
        val good = items.count { it.assigned && it.status == "AVAILABLE" }
        col.addView(text("$good of $assigned assigned files are stored and verified", 15f, true))
        if (items.isEmpty()) {
            col.addView(text("Nothing yet. Files appear here after the TV loads its playlist."))
        }

        for (i in items) {
            val row = TextView(this).apply {
                isFocusable = true
                isClickable = true
                setPadding(pad, pad / 2, pad, pad / 2)
                setBackgroundColor(Color.parseColor("#11000000"))
                textSize = 13f
                text = "${i.name}   [${i.type.ifEmpty { "?" }}]   ${if (i.size > 0) mb(i.size) else "-"}\n" +
                    "ID ${i.id}   downloaded ${at(i.savedAt)}   verified ${at(i.verifiedAt)}\n" +
                    label(i.status) + if (i.error.isNotEmpty()) " (${i.error})" else ""
                setOnClickListener { actions(i) }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = pad / 3 }
            col.addView(row, lp)
            row.append("")
            // status colour on the whole row text
            row.setTextColor(color(i.status))
        }
    }

    private fun actions(i: MediaCache.Item) {
        val canPreview = i.status == "AVAILABLE" || i.status == "OUTDATED" || i.status == "EXTRA"
        val opts = ArrayList<String>()
        if (canPreview) opts.add("Preview / play")
        if (i.size > 0) opts.add("Delete from this TV")
        if (i.status == "FAILED" || i.status == "CORRUPTED" || i.status == "MISSING") opts.add("Retry download")
        opts.add("Cancel")
        AlertDialog.Builder(this)
            .setTitle(i.name)
            .setItems(opts.toTypedArray()) { _, which ->
                when (opts[which]) {
                    "Preview / play" -> {
                        if (MediaCache.previewFile(i.key) == null) {
                            Toast.makeText(this, "File is not valid yet", Toast.LENGTH_SHORT).show()
                        } else {
                            startActivity(Intent(this, PreviewActivity::class.java).putExtra("key", i.key))
                        }
                    }
                    "Delete from this TV" -> AlertDialog.Builder(this)
                        .setTitle("Delete ${i.name}?")
                        .setMessage(
                            if (i.assigned) "It is still assigned, so the TV will download it again on the next sync."
                            else "It is not assigned to this screen."
                        )
                        .setPositiveButton("Delete") { _, _ ->
                            if (MediaCache.deleteStored(i.key)) render()
                            else Toast.makeText(this, "It is playing right now - not deleted", Toast.LENGTH_LONG).show()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                    "Retry download" -> {
                        MediaCache.retryFailed()
                        Toast.makeText(this, "Retrying", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        Foreground.onResume()
        ui.post(refreshTick)
    }

    override fun onPause() {
        ui.removeCallbacks(refreshTick)
        Foreground.onPause()
        super.onPause()
    }
}
