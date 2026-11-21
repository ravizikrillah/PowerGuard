package com.ravi.powerguard

import android.app.Application

class PowerGuardApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // Auto-recover if an unexpected uncaught exception ever crashes the process
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (!packageManager.isPackageSuspended) {
                PowerGuardWatchdog.scheduleQuickSelfRestart(this, delayMs = 1_500L)
                PowerGuardWatchdog.schedulePeriodicWatchdog(this)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        if (!packageManager.isPackageSuspended) {
            val snap = PowerGuardState.evaluateAndUpdate(this)
            PowerGuardWatchdog.scheduleAll(this, isCurrentlyCharging = snap.isCharging)
            PowerGuardWatchdog.startGuardService(this)
        }
    }
}
