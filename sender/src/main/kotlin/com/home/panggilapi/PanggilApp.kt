package com.home.panggilapi

import android.app.Application
import android.content.Context
import kotlin.concurrent.thread

class PanggilApp : Application() {
    lateinit var core: SenderCore
        private set

    override fun onCreate() {
        super.onCreate()
        core = SenderCore(this)
        core.wifi.start()
        // Unlocking the stored identity takes a moment. Start before the first screen needs it.
        thread(name = "warm-up") { core.prepare() }
    }
}

val Context.core: SenderCore get() = (applicationContext as PanggilApp).core
