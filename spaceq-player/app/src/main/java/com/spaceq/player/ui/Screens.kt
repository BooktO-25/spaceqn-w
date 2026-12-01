package com.spaceq.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

private const val BG_TOP = 0xFF0B1230.toInt()
private const val BG_BOTTOM = 0xFF05070F.toInt()
private const val PINK = 0xFFFF2E88.toInt()
private const val CYAN = 0xFF7DD3FC.toInt()
private const val MUTED = 0xFF94A3B8.toInt()

private fun Context.sp(v: Float) = v
private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun brandBackground() = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG_TOP, BG_BOTTOM))

/** "Enter this code in your SpaceQ dashboard" screen, same look as the web kiosk. */
class PairingScreen(context: Context) : FrameLayout(context) {
    private val code = TextView(context)
    private val qr = ImageView(context)
    private val footer = TextView(context)
    private var lastCode = ""

    init {
        background = brandBackground()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        col.addView(text("SPACEQ Display", 18f, CYAN, bold = true))
        col.addView(text("Enter this code in your SPACEQ dashboard:", 22f, Color.WHITE).apply { setPadding(0, context.dp(18), 0, context.dp(8)) })
        code.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 84f)
            setTextColor(PINK)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        }
        col.addView(code)
        col.addView(text("Dashboard → Devices → Pair New Display, then enter this code — or scan the QR with a phone that's signed in.\nThis screen switches to your content automatically.", 15f, MUTED).apply {
            setPadding(context.dp(40), context.dp(12), context.dp(40), context.dp(18))
        })
        val qrSize = context.dp(170)
        col.addView(qr, LinearLayout.LayoutParams(qrSize, qrSize).apply { gravity = Gravity.CENTER_HORIZONTAL })
        footer.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(MUTED); gravity = Gravity.CENTER; setPadding(0, context.dp(16), 0, 0) }
        col.addView(footer)
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun bind(pairingCode: String, claimUrl: String, footerText: String) {
        if (pairingCode != lastCode) {
            lastCode = pairingCode
            code.text = pairingCode.chunked(3).joinToString(" ")
            qr.setImageBitmap(qrBitmap(claimUrl, 512))
        }
        footer.text = footerText
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
}

/** Shown only before anything has ever played: connecting / downloading progress. Never plain black. */
class IdleScreen(context: Context) : FrameLayout(context) {
    private val title = TextView(context)
    private val detail = TextView(context)

    init {
        background = brandBackground()
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        title.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f); setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        detail.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(MUTED); gravity = Gravity.CENTER; setPadding(0, context.dp(12), 0, 0) }
        col.addView(TextView(context).apply { text = "SPACEQ"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(CYAN); gravity = Gravity.CENTER; letterSpacing = 0.3f })
        col.addView(title)
        col.addView(detail)
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun bind(t: String, d: String) {
        title.text = t
        detail.text = d
    }
}

fun qrBitmap(text: String, size: Int): Bitmap? = try {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val pixels = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) pixels[y * size + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
} catch (_: Throwable) { null }
