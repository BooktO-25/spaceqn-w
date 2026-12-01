package com.spaceq.kiosk

import android.webkit.JavascriptInterface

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

    @JavascriptInterface
    fun getCacheInfo(): String =
        "{\"usedBytes\":${MediaCache.usedBytes()},\"files\":${MediaCache.fileCount()}}"
}
