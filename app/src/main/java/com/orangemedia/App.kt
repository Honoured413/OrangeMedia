package com.orangemedia

import android.app.Application
import android.os.SystemClock

class Session {
    @Volatile var lastTouch = SystemClock.elapsedRealtime()
    /** True while a system picker/chooser is open so the vault is not auto-locked by onStop. */
    @Volatile var externalFlow = false
    fun touch() { lastTouch = SystemClock.elapsedRealtime() }
}

class App : Application() {
    lateinit var store: VaultStore
    lateinit var auth: VaultAuth
    val session = Session()

    override fun onCreate() {
        super.onCreate()
        store = VaultStore(this)
        auth = VaultAuth(this)
    }
}
