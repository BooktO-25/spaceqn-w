package com.spaceq.kiosk

import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/** Exposed to the web player as window.SpaceQNative. */
class NativeBridge {
    @JavascriptInterface
    fun cacheMedia(url: String?) {
        if (url != null) MediaCache.request(url)
    }

    /** JSON array of URL strings or {u, id, t, v} objects. */
    @JavascriptInterface
    fun setAssignedMedia(json: String?) {
        MediaCache.setAssigned(json)
    }

    /** The player reports each file it puts on screen so it is never deleted while playing. */
    @JavascriptInterface
    fun setNowPlaying(url: String?) {
        MediaCache.markPlaying(url)
    }

    /** Device ID and name, so the on-TV Device screen can show them. */
    @JavascriptInterface
    fun setDeviceInfo(id: String?, name: String?) {
        Prefs.setDevice(KioskApp.instance, (id ?: "").take(32), (name ?: "").take(80))
    }

    /** Result of the latest call to the CMS (true = reached). */
    @JavascriptInterface
    fun setCmsStatus(ok: Boolean) {
        Prefs.setCmsResult(KioskApp.instance, ok)
    }

    /** What is stored on this TV, validated. Contains no storage URLs. */
    @JavascriptInterface
    fun getCacheInfo(): String = MediaCache.snapshot(200, 30).toString()
}
