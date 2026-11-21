package com.ravi.powerguard

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock

enum class LockVisualMode {
    /** Unplugged and no active charge commitment -> normal device usage */
    UNLOCKED,

    /** Red: unplugged at <= 20% or unplugged before reaching active charge target */
    UNPLUGGED_LOCKED,

    /** Amber: charging toward active dynamic target */
    CHARGING_TARGET,

    /** Green: charging while target is already achieved or plugged in at >= 80% free zone */
    CHARGING_READY
}

data class PersistedCommitment(
    val mustChargeUntilTarget: Boolean = false,
    val targetLevel: Int = 0,
    val sessionTargetSatisfied: Boolean = false,
    val lastAchievedTarget: Int = 0,
    val lastSatisfiedUnplugAtMs: Long = 0L
)

data class CommitmentTransition(
    val next: PersistedCommitment,
    val justAchievedTarget: Int = 0
)

data class PowerGuardSnapshot(
    val level: Int,
    val isCharging: Boolean,
    val isBatteryFull: Boolean,
    val mustChargeUntilTarget: Boolean,
    val targetLevel: Int,
    val sessionTargetSatisfied: Boolean,
    val lastAchievedTarget: Int
) {
    val shouldLockScreen: Boolean
        get() = isCharging || mustChargeUntilTarget

    val effectiveTarget: Int
        get() = if (targetLevel > 0) targetLevel else PowerGuardState.MIN_TARGET_THRESHOLD

    val achievedTargetToDisplay: Int
        get() = if (!mustChargeUntilTarget && isCharging && sessionTargetSatisfied) {
            lastAchievedTarget
        } else {
            0
        }

    val visualMode: LockVisualMode
        get() = when {
            !isCharging && mustChargeUntilTarget -> LockVisualMode.UNPLUGGED_LOCKED
            isCharging && mustChargeUntilTarget -> LockVisualMode.CHARGING_TARGET
            isCharging -> LockVisualMode.CHARGING_READY
            else -> LockVisualMode.UNLOCKED
        }
}

object PowerGuardState {
    const val LOW_THRESHOLD = 20
    const val MIN_TARGET_THRESHOLD = 50
    const val MIN_CHARGE_GAIN = 20
    const val MAX_TARGET_THRESHOLD = 80
    const val FREE_PLUG_IN_THRESHOLD = 80

    /** Mechanical USB-C unplug-bounce window right after an already-satisfied session */
    const val SATISFIED_UNPLUG_BOUNCE_MS = 1_500L

    private const val PREFS_NAME = "power_guard_prefs"
    private const val KEY_MUST_CHARGE_TO_TARGET = "must_charge_to_target"
    private const val KEY_TARGET_LEVEL = "target_level"
    private const val KEY_SESSION_TARGET_SATISFIED = "session_target_satisfied"
    private const val KEY_LAST_ACHIEVED_TARGET = "last_achieved_target"
    private const val KEY_LAST_SATISFIED_UNPLUG_AT_MS = "last_satisfied_unplug_at_ms"

    const val ACTION_UNLOCK = "com.ravi.powerguard.UNLOCK"
    const val ACTION_WAKE_CHECK = "com.ravi.powerguard.WAKE_CHECK"

    fun computeDynamicTarget(startLevel: Int): Int {
        return (startLevel + MIN_CHARGE_GAIN)
            .coerceAtLeast(MIN_TARGET_THRESHOLD)
            .coerceAtMost(MAX_TARGET_THRESHOLD)
    }

    /**
     * Authoritatively determine charging state from a battery broadcast.
     *
     * When `EXTRA_PLUGGED` is present, `plugged != 0` is authoritative:
     * - During USB-PD negotiation on plug-in, `plugged != 0` immediately even before `status == CHARGING`.
     * - During unplug, `plugged` flips to `0` immediately even if `status` briefly lags as `CHARGING`.
     */
    internal fun resolveIsCharging(
        hasPluggedExtra: Boolean,
        plugged: Int,
        status: Int,
        forceDisconnectedOverride: Boolean = false,
        forceConnectedOverride: Boolean = false
    ): Boolean = when {
        forceDisconnectedOverride -> false
        forceConnectedOverride -> true
        hasPluggedExtra -> plugged != 0
        else -> status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    /**
     * Unified pure state transition function for PowerGuard.
     */
    fun computeNextState(
        previous: PersistedCommitment,
        level: Int,
        isCharging: Boolean,
        isBatteryFull: Boolean,
        nowElapsedMs: Long = 0L
    ): CommitmentTransition {
        val normalizedTarget = if (previous.mustChargeUntilTarget) {
            if (previous.targetLevel in MIN_TARGET_THRESHOLD..MAX_TARGET_THRESHOLD) {
                previous.targetLevel
            } else {
                MIN_TARGET_THRESHOLD
            }
        } else {
            0
        }

        // Case 1: Active commitment already exists
        if (previous.mustChargeUntilTarget) {
            if (isBatteryFull || level >= normalizedTarget) {
                val achieved = if (level >= normalizedTarget) normalizedTarget else level
                return CommitmentTransition(
                    next = PersistedCommitment(
                        mustChargeUntilTarget = false,
                        targetLevel = 0,
                        sessionTargetSatisfied = isCharging,
                        lastAchievedTarget = if (isCharging) achieved else 0,
                        lastSatisfiedUnplugAtMs = 0L
                    ),
                    justAchievedTarget = achieved
                )
            }
            return CommitmentTransition(
                next = PersistedCommitment(
                    mustChargeUntilTarget = true,
                    targetLevel = normalizedTarget,
                    sessionTargetSatisfied = false,
                    lastAchievedTarget = 0,
                    lastSatisfiedUnplugAtMs = 0L
                )
            )
        }

        // Case 2: No active commitment & unplugged
        if (!isCharging) {
            if (!isBatteryFull && level <= LOW_THRESHOLD) {
                return CommitmentTransition(
                    next = PersistedCommitment(
                        mustChargeUntilTarget = true,
                        targetLevel = MIN_TARGET_THRESHOLD,
                        sessionTargetSatisfied = false,
                        lastAchievedTarget = 0,
                        lastSatisfiedUnplugAtMs = 0L
                    )
                )
            }
            // Record timestamp when transitioning out of a satisfied charging session to absorb
            // sub-second mechanical USB-C contact bounce during unplugging.
            val satisfiedUnplugAt = when {
                previous.sessionTargetSatisfied && nowElapsedMs > 0L -> nowElapsedMs
                previous.lastSatisfiedUnplugAtMs > 0L &&
                    nowElapsedMs >= previous.lastSatisfiedUnplugAtMs &&
                    (nowElapsedMs - previous.lastSatisfiedUnplugAtMs) <= SATISFIED_UNPLUG_BOUNCE_MS ->
                    previous.lastSatisfiedUnplugAtMs
                else -> 0L
            }
            return CommitmentTransition(
                next = PersistedCommitment(
                    mustChargeUntilTarget = false,
                    targetLevel = 0,
                    sessionTargetSatisfied = false,
                    lastAchievedTarget = 0,
                    lastSatisfiedUnplugAtMs = satisfiedUnplugAt
                )
            )
        }

        // Case 3: No active commitment & currently charging
        if (previous.sessionTargetSatisfied) {
            return CommitmentTransition(
                next = previous.copy(lastSatisfiedUnplugAtMs = 0L)
            )
        }

        // Absorb mechanical connector bounce immediately (< 1.5s) after a satisfied unplug
        val withinSatisfiedBounce = previous.lastSatisfiedUnplugAtMs > 0L &&
            nowElapsedMs >= previous.lastSatisfiedUnplugAtMs &&
            (nowElapsedMs - previous.lastSatisfiedUnplugAtMs) <= SATISFIED_UNPLUG_BOUNCE_MS
        if (withinSatisfiedBounce && level > LOW_THRESHOLD) {
            return CommitmentTransition(
                next = PersistedCommitment(
                    mustChargeUntilTarget = false,
                    targetLevel = 0,
                    sessionTargetSatisfied = true,
                    lastAchievedTarget = 0,
                    lastSatisfiedUnplugAtMs = 0L
                )
            )
        }

        if (isBatteryFull) {
            return CommitmentTransition(
                next = PersistedCommitment(
                    mustChargeUntilTarget = false,
                    targetLevel = 0,
                    sessionTargetSatisfied = true,
                    lastAchievedTarget = 0,
                    lastSatisfiedUnplugAtMs = 0L
                )
            )
        }

        if (level <= LOW_THRESHOLD) {
            return CommitmentTransition(
                next = PersistedCommitment(
                    mustChargeUntilTarget = true,
                    targetLevel = MIN_TARGET_THRESHOLD,
                    sessionTargetSatisfied = false,
                    lastAchievedTarget = 0,
                    lastSatisfiedUnplugAtMs = 0L
                )
            )
        }

        if (level < FREE_PLUG_IN_THRESHOLD) {
            return CommitmentTransition(
                next = PersistedCommitment(
                    mustChargeUntilTarget = true,
                    targetLevel = computeDynamicTarget(level),
                    sessionTargetSatisfied = false,
                    lastAchievedTarget = 0,
                    lastSatisfiedUnplugAtMs = 0L
                )
            )
        }

        // Plugged in at >= 80% free zone
        return CommitmentTransition(
            next = PersistedCommitment(
                mustChargeUntilTarget = false,
                targetLevel = 0,
                sessionTargetSatisfied = true,
                lastAchievedTarget = 0,
                lastSatisfiedUnplugAtMs = 0L
            )
        )
    }

    private fun prefs(context: Context) =
        context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun readPersisted(context: Context): PersistedCommitment {
        val sp = prefs(context)
        val mustCharge = sp.getBoolean(KEY_MUST_CHARGE_TO_TARGET, false)
        val storedTarget = sp.getInt(KEY_TARGET_LEVEL, 0)
        val normalizedTarget = if (mustCharge) {
            if (storedTarget in MIN_TARGET_THRESHOLD..MAX_TARGET_THRESHOLD) {
                storedTarget
            } else {
                MIN_TARGET_THRESHOLD
            }
        } else {
            0
        }
        return PersistedCommitment(
            mustChargeUntilTarget = mustCharge,
            targetLevel = normalizedTarget,
            sessionTargetSatisfied = sp.getBoolean(KEY_SESSION_TARGET_SATISFIED, false),
            lastAchievedTarget = sp.getInt(KEY_LAST_ACHIEVED_TARGET, 0),
            lastSatisfiedUnplugAtMs = sp.getLong(KEY_LAST_SATISFIED_UNPLUG_AT_MS, 0L)
        )
    }

    private fun writePersisted(context: Context, state: PersistedCommitment) {
        prefs(context).edit()
            .putBoolean(KEY_MUST_CHARGE_TO_TARGET, state.mustChargeUntilTarget)
            .putInt(KEY_TARGET_LEVEL, state.targetLevel)
            .putBoolean(KEY_SESSION_TARGET_SATISFIED, state.sessionTargetSatisfied)
            .putInt(KEY_LAST_ACHIEVED_TARGET, state.lastAchievedTarget)
            .putLong(KEY_LAST_SATISFIED_UNPLUG_AT_MS, state.lastSatisfiedUnplugAtMs)
            .apply()
    }

    fun clearCommitment(context: Context) {
        writePersisted(context, PersistedCommitment())
    }

    fun evaluateAndUpdate(
        context: Context,
        batteryIntent: Intent? = null,
        forceDisconnectedOverride: Boolean = false,
        forceConnectedOverride: Boolean = false
    ): PowerGuardSnapshot {
        val stickyIntent = batteryIntent ?: context.applicationContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )

        val previous = readPersisted(context)

        val rawLevel = stickyIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = stickyIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val hasValidLevel = rawLevel >= 0 && scale > 0

        val status = stickyIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val hasPluggedExtra = stickyIntent?.hasExtra(BatteryManager.EXTRA_PLUGGED) == true
        val plugged = stickyIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

        val isCharging = resolveIsCharging(
            hasPluggedExtra = hasPluggedExtra,
            plugged = plugged,
            status = status,
            forceDisconnectedOverride = forceDisconnectedOverride,
            forceConnectedOverride = forceConnectedOverride
        )
        val isBatteryFull = isCharging && status == BatteryManager.BATTERY_STATUS_FULL

        // Guard against invalid/missing sticky battery intent during early direct boot
        if (!hasValidLevel) {
            return PowerGuardSnapshot(
                level = -1,
                isCharging = isCharging,
                isBatteryFull = isBatteryFull,
                mustChargeUntilTarget = previous.mustChargeUntilTarget,
                targetLevel = previous.targetLevel,
                sessionTargetSatisfied = previous.sessionTargetSatisfied,
                lastAchievedTarget = previous.lastAchievedTarget
            )
        }

        val level = ((rawLevel * 100f) / scale).toInt().coerceIn(0, 100)
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val transition = computeNextState(
            previous = previous,
            level = level,
            isCharging = isCharging,
            isBatteryFull = isBatteryFull,
            nowElapsedMs = nowElapsedMs
        )

        if (transition.next != previous) {
            writePersisted(context, transition.next)
        }

        return PowerGuardSnapshot(
            level = level,
            isCharging = isCharging,
            isBatteryFull = isBatteryFull,
            mustChargeUntilTarget = transition.next.mustChargeUntilTarget,
            targetLevel = transition.next.targetLevel,
            sessionTargetSatisfied = transition.next.sessionTargetSatisfied,
            lastAchievedTarget = transition.next.lastAchievedTarget
        )
    }
}
