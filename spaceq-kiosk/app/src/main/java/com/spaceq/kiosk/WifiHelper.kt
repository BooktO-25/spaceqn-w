package com.spaceq.kiosk

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

data class KnownWifi(val ssid: String, val pass: String)

/**
 * Known Wi-Fi networks (for example a host's hotspot) and a once-a-minute check that
 * tries to get the TV back online when it has no internet.
 *
 * Android 9 and below: the app saves the networks and joins them itself.
 * Android 10+: Google no longer lets apps switch networks, so the app registers the
 * networks as "suggestions" and Android joins them automatically when they are in range.
 */
object WifiHelper {
    private const val CHECK_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var lastApplied: String? = null
    private var lastSync = 0L

    @Volatile var lastStatus: String = "Not checked yet"
        private set

    // ---- stored list -------------------------------------------------

    fun list(c: Context): List<KnownWifi> {
        val raw = c.getSharedPreferences("kiosk", Context.MODE_PRIVATE).getString("wifis", "[]") ?: "[]"
        val out = ArrayList<KnownWifi>()
        try {
            val a = JSONArray(raw)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(KnownWifi(o.getString("ssid"), o.optString("pass", "")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun save(c: Context, nets: List<KnownWifi>) {
        val a = JSONArray()
        nets.forEach { a.put(JSONObject().put("ssid", it.ssid).put("pass", it.pass)) }
        c.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().putString("wifis", a.toString()).apply()
        apply(c, true)
    }

    // ---- connectivity ------------------------------------------------

    @Suppress("DEPRECATION")
    fun isOnline(c: Context): Boolean {
        val cm = c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return if (Build.VERSION.SDK_INT >= 23) {
            val n = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(n) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } else {
            cm.activeNetworkInfo?.isConnected == true
        }
    }

    // ---- register networks with Android ------------------------------

    @Suppress("DEPRECATION")
    fun apply(c: Context, force: Boolean = false) {
        val app = c.applicationContext
        val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val nets = list(app)
        val sig = nets.joinToString("|") { it.ssid + "\u0000" + it.pass }
        if (!force && sig == lastApplied) return
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                wm.removeNetworkSuggestions(emptyList())
                val suggestions = ArrayList<WifiNetworkSuggestion>()
                for (n in nets) {
                    try {
                        val b = WifiNetworkSuggestion.Builder()
                            .setSsid(n.ssid)
                            .setIsAppInteractionRequired(false)
                        if (n.pass.isNotEmpty()) b.setWpa2Passphrase(n.pass)
                        suggestions.add(b.build())
                    } catch (_: Exception) {
                        // invalid name or password length: skip this one
                    }
                }
                if (suggestions.isNotEmpty()) {
                    lastStatus = when (wm.addNetworkSuggestions(suggestions)) {
                        WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ->
                            "Saved ${suggestions.size} network(s). Android will join them automatically when in range."
                        WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_APP_DISALLOWED ->
                            "Android has not allowed this app to suggest networks. Approve it in Android settings > Apps > SpaceQ Kiosk."
                        else -> "Android refused the network list."
                    }
                }
            } else {
                val existing = wm.configuredNetworks ?: emptyList()
                for (n in nets) {
                    val quoted = "\"${n.ssid}\""
                    val cfg = WifiConfiguration().apply {
                        SSID = quoted
                        if (n.pass.isEmpty()) allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                        else preSharedKey = "\"${n.pass}\""
                    }
                    val old = existing.firstOrNull { it.SSID == quoted }
                    if (old != null) {
                        cfg.networkId = old.networkId
                        wm.updateNetwork(cfg)
                    } else {
                        wm.addNetwork(cfg)
                    }
                }
                wm.saveConfiguration()
                lastStatus = "Saved ${nets.size} network(s)."
            }
            lastApplied = sig
        } catch (t: Throwable) {
            lastStatus = "Wi-Fi setup error: ${t.message}"
        }
    }

    // ---- the once-a-minute check -------------------------------------

    @Suppress("DEPRECATION")
    fun check(c: Context) {
        val app = c.applicationContext
        val nets = list(app)
        if (nets.isEmpty()) {
            lastStatus = "No known Wi-Fi networks added."
            return
        }
        if (isOnline(app)) {
            lastStatus = "Online."
            return
        }
        apply(app)
        if (Build.VERSION.SDK_INT < 29) {
            try {
                val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
                if (!wm.isWifiEnabled) wm.isWifiEnabled = true
                val wanted = nets.map { "\"${it.ssid}\"" }.toSet()
                val ids = (wm.configuredNetworks ?: emptyList()).filter { it.SSID in wanted }
                ids.forEach { wm.enableNetwork(it.networkId, false) }
                wm.reconnect()
                lastStatus = "No internet: trying ${ids.size} known network(s)."
            } catch (t: Throwable) {
                lastStatus = "Wi-Fi reconnect error: ${t.message}"
            }
        } else {
            lastStatus = "No internet: waiting for Android to join a known network."
        }
    }

    // ---- start-up ----------------------------------------------------

    fun startWatch(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        main.postDelayed(object : Runnable {
            override fun run() {
                try {
                    check(app)
                } catch (_: Throwable) {
                }
                main.postDelayed(this, CHECK_MS)
            }
        }, 20_000L)

        // The moment internet works again, run a media sync right away.
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastSync > 60_000L) {
                            lastSync = now
                            MediaCache.syncNow()
                        }
                    }
                }
            })
        } catch (_: Throwable) {
        }
    }
}
