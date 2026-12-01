package com.spaceq.kiosk

import android.app.Application

class KioskApp : Application() {
    companion object {
        lateinit var instance: KioskApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        MediaCache.init(this)
        WifiHelper.startWatch(this)
    }
}
