package com.home.nenek

import android.app.Application
import android.content.Context
import com.home.nenek.alarm.AlarmNotifications

class NenekApp : Application() {
    lateinit var core: Core
        private set

    override fun onCreate() {
        super.onCreate()
        core = Core(this)
        AlarmNotifications.createChannels(this)
    }
}

val Context.core: Core get() = (applicationContext as NenekApp).core
