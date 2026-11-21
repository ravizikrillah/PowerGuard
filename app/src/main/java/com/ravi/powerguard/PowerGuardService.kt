package com.ravi.powerguard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class PowerGuardService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var overlayController: LockOverlayController
    private var watchdogRunning = false

    companion object {
        private const val ENFORCEMENT_WATCHDOG_INTERVAL_MS = 1_500L
    }

    private val enforcementWatchdog = object : Runnable {
        override fun run() {
            if (!watchdogRunning) return

            if (packageManager.isPackageSuspended) {
                handleSuspendedCleanup()
                return
            }

            val snap = PowerGuardState.evaluateAndUpdate(this@PowerGuardService)
            if (!snap.shouldLockScreen) {
                stopWatchdog()
                overlayController.hide()
                sendUnlockBroadcast()
                return
            }

            // Re-assert overlay + LockActivity whenever locked & screen is awake
            // (prevents escaping via Recents, Notification shade, Split-Screen, or Settings)
            if (isScreenInteractive()) {
                overlayController.showOrUpdate(snap)
                if (!LockActivity.isResumed) {
                    launchLockActivity()
                }
            }

            mainHandler.postDelayed(this, ENFORCEMENT_WATCHDOG_INTERVAL_MS)
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    handleStateCheck(batteryIntent = intent)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    handleStateCheck(forceConnected = true)
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    handleStateCheck(forceDisconnected = true)
                    // Re-arm OS-level charging trigger job for next plug-in
                    PowerGuardWatchdog.armChargingTrigger(this@PowerGuardService, forceReschedule = true)
                    mainHandler.postDelayed({ handleStateCheck() }, 250L)
                }
                Intent.ACTION_SCREEN_ON -> {
                    overlayController.setScreenInteractive(true)
                    handleStateCheck()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    // Pause animations & watchdog while screen sleeps -> zero idle battery drain
                    overlayController.setScreenInteractive(false)
                    stopWatchdog()
                }
                Intent.ACTION_LOCALE_CHANGED -> {
                    startAsForeground()
                    handleStateCheck()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlayController = LockOverlayController(this)
        startAsForeground()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(systemReceiver, filter)
        }

        handleStateCheck()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (packageManager.isPackageSuspended) {
            handleSuspendedCleanup()
            return START_NOT_STICKY
        }
        handleStateCheck()
        return START_STICKY
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isInteractive
    }

    private fun startWatchdogIfAwake() {
        if (!isScreenInteractive()) return
        if (watchdogRunning) return
        watchdogRunning = true
        mainHandler.postDelayed(enforcementWatchdog, ENFORCEMENT_WATCHDOG_INTERVAL_MS)
    }

    private fun stopWatchdog() {
        watchdogRunning = false
        mainHandler.removeCallbacks(enforcementWatchdog)
    }

    private fun handleSuspendedCleanup() {
        stopWatchdog()
        PowerGuardState.clearCommitment(this)
        PowerGuardWatchdog.cancelAll(this)
        overlayController.hide()
        sendUnlockBroadcast()
        stopSelf()
    }

    private fun handleStateCheck(
        batteryIntent: Intent? = null,
        forceDisconnected: Boolean = false,
        forceConnected: Boolean = false
    ) {
        if (packageManager.isPackageSuspended) {
            handleSuspendedCleanup()
            return
        }

        val snapshot = PowerGuardState.evaluateAndUpdate(
            context = this,
            batteryIntent = batteryIntent,
            forceDisconnectedOverride = forceDisconnected,
            forceConnectedOverride = forceConnected
        )

        PowerGuardWatchdog.scheduleAll(this, isCurrentlyCharging = snapshot.isCharging)

        if (snapshot.shouldLockScreen) {
            // Primary impenetrable shield: WindowManager TYPE_APPLICATION_OVERLAY
            overlayController.showOrUpdate(snapshot)
            overlayController.setScreenInteractive(isScreenInteractive())
            // Secondary shield underneath: hardened LockActivity (covers system dialogs)
            if (isScreenInteractive() && !LockActivity.isResumed) {
                launchLockActivity()
            }
            startWatchdogIfAwake()
        } else {
            stopWatchdog()
            overlayController.hide()
            sendUnlockBroadcast()
        }
    }

    private fun launchLockActivity() {
        runCatching {
            val lockIntent = Intent(this, LockActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(lockIntent)
        }
    }

    private fun sendUnlockBroadcast() {
        sendBroadcast(Intent(PowerGuardState.ACTION_UNLOCK).setPackage(packageName))
    }

    private fun startAsForeground() {
        val channelId = "power_guard_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_message))
            .setSmallIcon(R.drawable.ic_stat_powerguard)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notification)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!packageManager.isPackageSuspended) {
            PowerGuardWatchdog.scheduleQuickSelfRestart(this, delayMs = 1_000L)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopWatchdog()
        mainHandler.removeCallbacksAndMessages(null)
        overlayController.hide()
        runCatching { unregisterReceiver(systemReceiver) }
        if (!packageManager.isPackageSuspended) {
            val snap = PowerGuardState.evaluateAndUpdate(this)
            PowerGuardWatchdog.scheduleAll(this, isCurrentlyCharging = snap.isCharging)
            if (snap.shouldLockScreen) {
                PowerGuardWatchdog.scheduleQuickSelfRestart(this, delayMs = 1_200L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
