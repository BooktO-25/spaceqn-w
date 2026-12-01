package com.spaceq.kiosk

import android.app.Application

class KioskApp : Application() {
    override fun onCreate() {
        super.onCreate()
        MediaCache.init(this)
        WifiHelper.startWatch(this)
    }
}
