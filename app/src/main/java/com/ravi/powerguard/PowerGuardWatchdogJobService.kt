package com.ravi.powerguard

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

/**
 * OS-level survival & wake-up scheduler for low-RAM devices (e.g. 2.7 GB tablets):
 * 1. Charging-trigger JobScheduler (setRequiresCharging(true)) — Android OS wakes PowerGuard
 *    whenever a charger is plugged in, even if LMKD/Device Care previously killed the service.
 * 2. Periodic 15-minute Watchdog JobScheduler — revives PowerGuardService if ever killed.
 * 3. Short-delay AlarmManager self-restart — recovers quickly after unexpected crash or task swipe.
 */
object PowerGuardWatchdog {
    private const val JOB_ID_CHARGING_TRIGGER = 7001
    private const val JOB_ID_PERIODIC_WATCHDOG = 7002
    private const val PERIODIC_INTERVAL_MS = 15L * 60L * 1000L
    private const val RESTART_ALARM_REQUEST_CODE = 7099

    fun startGuardService(context: Context) {
        val appContext = context.applicationContext
        if (appContext.packageManager.isPackageSuspended) return
        if (!Settings.canDrawOverlays(appContext)) return

        runCatching {
            val serviceIntent = Intent(appContext, PowerGuardService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(serviceIntent)
            } else {
                appContext.startService(serviceIntent)
            }
        }
    }

    fun schedulePeriodicWatchdog(context: Context) {
        val appContext = context.applicationContext
        if (appContext.packageManager.isPackageSuspended) return

        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        if (scheduler.getPendingJob(JOB_ID_PERIODIC_WATCHDOG) != null) return

        val component = ComponentName(appContext, PowerGuardWatchdogJobService::class.java)
        val jobInfo = JobInfo.Builder(JOB_ID_PERIODIC_WATCHDOG, component)
            .setPeriodic(PERIODIC_INTERVAL_MS)
            .setPersisted(true)
            .build()

        runCatching { scheduler.schedule(jobInfo) }
    }

    /**
     * Arms the OS-level charging trigger job. Only armed while currently NOT charging so it does
     * not spin in a tight loop during an active charge session; re-armed immediately on unplug.
     */
    fun armChargingTrigger(context: Context, forceReschedule: Boolean = false) {
        val appContext = context.applicationContext
        if (appContext.packageManager.isPackageSuspended) return

        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        if (!forceReschedule && scheduler.getPendingJob(JOB_ID_CHARGING_TRIGGER) != null) return

        val component = ComponentName(appContext, PowerGuardWatchdogJobService::class.java)
        val jobInfo = JobInfo.Builder(JOB_ID_CHARGING_TRIGGER, component)
            .setRequiresCharging(true)
            .setPersisted(true)
            .build()

        runCatching { scheduler.schedule(jobInfo) }
    }

    fun scheduleAll(context: Context, isCurrentlyCharging: Boolean = false) {
        schedulePeriodicWatchdog(context)
        if (!isCurrentlyCharging) {
            armChargingTrigger(context)
        }
    }

    fun cancelAll(context: Context) {
        val scheduler = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
        runCatching {
            scheduler?.cancel(JOB_ID_CHARGING_TRIGGER)
            scheduler?.cancel(JOB_ID_PERIODIC_WATCHDOG)
        }
    }

    fun scheduleQuickSelfRestart(context: Context, delayMs: Long = 1_200L) {
        val appContext = context.applicationContext
        if (appContext.packageManager.isPackageSuspended) return

        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val wakeIntent = Intent(PowerGuardState.ACTION_WAKE_CHECK).apply {
            setClass(appContext, BootReceiver::class.java)
            setPackage(appContext.packageName)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            RESTART_ALARM_REQUEST_CODE,
            wakeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        runCatching {
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pendingIntent
            )
        }
    }
}

class PowerGuardWatchdogJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        if (packageManager.isPackageSuspended) {
            PowerGuardState.clearCommitment(this)
            PowerGuardWatchdog.cancelAll(this)
            jobFinished(params, false)
            return false
        }

        val snap = PowerGuardState.evaluateAndUpdate(this)
        PowerGuardWatchdog.startGuardService(this)
        PowerGuardWatchdog.schedulePeriodicWatchdog(this)
        if (!snap.isCharging) {
            PowerGuardWatchdog.armChargingTrigger(this)
        }

        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        if (!packageManager.isPackageSuspended) {
            PowerGuardWatchdog.armChargingTrigger(this, forceReschedule = true)
        }
        return false
    }
}
