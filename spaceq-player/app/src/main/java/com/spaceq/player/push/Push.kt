package com.spaceq.player.push

import android.content.Context
import android.os.PowerManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.spaceq.player.App
import com.spaceq.player.BuildConfig
import com.spaceq.player.core.AppLog

/**
 * Firebase Cloud Messaging: the CMS's instant channel to this TV.
 *
 * Polling stops when Android freezes the app in TV standby, but Google Play services keeps its
 * own connection alive (that's how Google Home wakes the TV). A high-priority push travels on
 * that connection and wakes this app, which then runs the command (e.g. turn the screen on).
 * Everything still works without push: commands also arrive on the normal poll.
 */
object Push {
    @Volatile var token: String = ""
        private set

    private fun prefs(c: Context) = c.getSharedPreferences("player_push", Context.MODE_PRIVATE)

    fun init(c: Context) {
        token = prefs(c).getString("token", "") ?: ""
        if (BuildConfig.FCM_APP_ID.isBlank()) {
            AppLog.i("Instant push not configured in this build; using polling only")
            return
        }
        try {
            if (FirebaseApp.getApps(c).isEmpty()) {
                FirebaseApp.initializeApp(c, FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FCM_APP_ID)
                    .setApiKey(BuildConfig.FCM_API_KEY)
                    .setProjectId(BuildConfig.FCM_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                    .build())
            }
            FirebaseMessaging.getInstance().isAutoInitEnabled = true
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { saveToken(c, it) }
                .addOnFailureListener { AppLog.w("Instant push unavailable on this TV: ${it.message}") }
        } catch (t: Throwable) {
            AppLog.w("Instant push could not start (no Google Play services?)", t)
        }
    }

    fun saveToken(c: Context, t: String) {
        if (t.isBlank() || t == token) return
        token = t
        prefs(c).edit().putString("token", t).apply()
        AppLog.i("Instant push ready")
        runCatching { App.sync.syncNow() } // report the new token straight away
    }
}

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Push.saveToken(applicationContext, token)

    override fun onMessageReceived(message: RemoteMessage) {
        val d = message.data
        AppLog.i("Instant message from CMS: ${d["t"]} ${d["a"] ?: ""}".trim())
        // Keep the CPU up long enough to act and report back, even in standby.
        runCatching {
            (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spaceq:push").acquire(60_000)
        }
        when (d["t"]) {
            "power" -> App.sync.runPowerCommand(d["id"].orEmpty(), d["a"].orEmpty())
            else -> App.sync.syncNow()
        }
    }
}
