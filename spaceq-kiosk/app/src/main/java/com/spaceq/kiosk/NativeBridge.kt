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

    @JavascriptInterface
    fun setAssignedMedia(json: String?) {
        MediaCache.setAssigned(json)
    }

    /** What is stored on this TV: used/limit bytes and one entry per file (u = url, s = size, at = saved time). */
    @JavascriptInterface
    fun getCacheInfo(): String {
        val files = JSONArray()
        MediaCache.listStored().forEach {
            files.put(JSONObject().put("u", it.url).put("s", it.size).put("at", it.savedAt))
        }
        return JSONObject()
            .put("usedBytes", MediaCache.usedBytes())
            .put("limitBytes", MediaCache.limitMb().toLong() * 1024L * 1024L)
            .put("files", files)
            .toString()
    }
}
