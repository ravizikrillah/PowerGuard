package com.ravi.powerguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (context.packageManager.isPackageSuspended) {
            PowerGuardState.clearCommitment(context)
            PowerGuardWatchdog.cancelAll(context)
            return
        }

        // After parent unblocks PowerGuard in Google Family Link, reset any old unfinished
        // commitment so the device only locks if live battery/charging conditions require it.
        if (intent.action == Intent.ACTION_MY_PACKAGE_UNSUSPENDED) {
            PowerGuardState.clearCommitment(context)
        }

        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_MY_PACKAGE_UNSUSPENDED,
            Intent.ACTION_BATTERY_LOW,
            PowerGuardState.ACTION_WAKE_CHECK -> {
                val snap = PowerGuardState.evaluateAndUpdate(context)
                PowerGuardWatchdog.scheduleAll(context, isCurrentlyCharging = snap.isCharging)
                PowerGuardWatchdog.startGuardService(context)
            }
        }
    }
}
