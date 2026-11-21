package com.ravi.powerguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerGuardStateTest {

    private fun snapshotFrom(
        state: PersistedCommitment,
        level: Int,
        isCharging: Boolean,
        isBatteryFull: Boolean = false
    ): PowerGuardSnapshot = PowerGuardSnapshot(
        level = level,
        isCharging = isCharging,
        isBatteryFull = isBatteryFull,
        mustChargeUntilTarget = state.mustChargeUntilTarget,
        targetLevel = state.targetLevel,
        sessionTargetSatisfied = state.sessionTargetSatisfied,
        lastAchievedTarget = state.lastAchievedTarget
    )

    @Test
    fun computeDynamicTarget_followsFormulaAndCaps() {
        assertEquals(50, PowerGuardState.computeDynamicTarget(10))
        assertEquals(50, PowerGuardState.computeDynamicTarget(20))
        assertEquals(50, PowerGuardState.computeDynamicTarget(21))
        assertEquals(50, PowerGuardState.computeDynamicTarget(30))
        assertEquals(51, PowerGuardState.computeDynamicTarget(31))
        assertEquals(55, PowerGuardState.computeDynamicTarget(35))
        assertEquals(68, PowerGuardState.computeDynamicTarget(48))
        assertEquals(70, PowerGuardState.computeDynamicTarget(50))
        assertEquals(80, PowerGuardState.computeDynamicTarget(60))
        assertEquals(80, PowerGuardState.computeDynamicTarget(65))
        assertEquals(80, PowerGuardState.computeDynamicTarget(79))
    }

    @Test
    fun trafficLightFullCycle_lowBattery_toAmber_toGreen_toUnlocked() {
        // 1. Battery drops to 20% unplugged -> RED (UNPLUGGED_LOCKED, target 50%)
        val red = PowerGuardState.computeNextState(
            previous = PersistedCommitment(),
            level = 20,
            isCharging = false,
            isBatteryFull = false
        ).next
        val redSnap = snapshotFrom(red, level = 20, isCharging = false)
        assertTrue(redSnap.shouldLockScreen)
        assertEquals(LockVisualMode.UNPLUGGED_LOCKED, redSnap.visualMode)
        assertEquals(50, redSnap.effectiveTarget)

        // 2. Charger plugged in at 20% -> AMBER (CHARGING_TARGET, target 50%)
        val amber = PowerGuardState.computeNextState(red, level = 20, isCharging = true, isBatteryFull = false).next
        val amberSnap = snapshotFrom(amber, level = 20, isCharging = true)
        assertTrue(amberSnap.shouldLockScreen)
        assertEquals(LockVisualMode.CHARGING_TARGET, amberSnap.visualMode)
        assertEquals(50, amberSnap.targetLevel)

        // 3. Kid unplugs early at 35% -> immediately morphs back to RED (same LockActivity, target stays 50%)
        val earlyUnplug = PowerGuardState.computeNextState(amber, level = 35, isCharging = false, isBatteryFull = false).next
        val earlyUnplugSnap = snapshotFrom(earlyUnplug, level = 35, isCharging = false)
        assertTrue(earlyUnplugSnap.shouldLockScreen)
        assertEquals(LockVisualMode.UNPLUGGED_LOCKED, earlyUnplugSnap.visualMode)
        assertEquals(50, earlyUnplugSnap.targetLevel)

        // 4. Kid plugs back in at 35% -> AMBER, target stays 50% (NOT bumped to 55%)
        val replug = PowerGuardState.computeNextState(earlyUnplug, level = 35, isCharging = true, isBatteryFull = false).next
        val replugSnap = snapshotFrom(replug, level = 35, isCharging = true)
        assertEquals(LockVisualMode.CHARGING_TARGET, replugSnap.visualMode)
        assertEquals(50, replugSnap.targetLevel)

        // 5. Reaches 50% while plugged -> GREEN (CHARGING_READY, achievedTarget = 50)
        val green50 = PowerGuardState.computeNextState(replug, level = 50, isCharging = true, isBatteryFull = false).next
        val green50Snap = snapshotFrom(green50, level = 50, isCharging = true)
        assertTrue(green50Snap.shouldLockScreen)
        assertEquals(LockVisualMode.CHARGING_READY, green50Snap.visualMode)
        assertEquals(50, green50Snap.achievedTargetToDisplay)

        // 6. Continues to 55% while still plugged -> stays GREEN (does NOT re-trigger new target!)
        val green55 = PowerGuardState.computeNextState(green50, level = 55, isCharging = true, isBatteryFull = false).next
        val green55Snap = snapshotFrom(green55, level = 55, isCharging = true)
        assertEquals(LockVisualMode.CHARGING_READY, green55Snap.visualMode)
        assertEquals(50, green55Snap.achievedTargetToDisplay)

        // 7. Unplugged at 55% -> UNLOCKED cleanly!
        val unlocked = PowerGuardState.computeNextState(green55, level = 55, isCharging = false, isBatteryFull = false).next
        val unlockedSnap = snapshotFrom(unlocked, level = 55, isCharging = false)
        assertFalse(unlockedSnap.shouldLockScreen)
        assertEquals(LockVisualMode.UNLOCKED, unlockedSnap.visualMode)
        assertEquals(0, unlockedSnap.achievedTargetToDisplay)
    }

    @Test
    fun antiYoYo_plugInAt21_locksUntil50() {
        val plug21 = PowerGuardState.computeNextState(
            previous = PersistedCommitment(),
            level = 21,
            isCharging = true,
            isBatteryFull = false
        ).next
        assertEquals(LockVisualMode.CHARGING_TARGET, snapshotFrom(plug21, 21, isCharging = true).visualMode)
        assertEquals(50, plug21.targetLevel)

        val unplug26 = PowerGuardState.computeNextState(plug21, level = 26, isCharging = false, isBatteryFull = false).next
        assertEquals(LockVisualMode.UNPLUGGED_LOCKED, snapshotFrom(unplug26, 26, isCharging = false).visualMode)
        assertEquals(50, unplug26.targetLevel)
    }

    @Test
    fun antiYoYoShift_plugInAt48_locksUntil68_andCannotLowerByDraining() {
        val plug48 = PowerGuardState.computeNextState(
            previous = PersistedCommitment(),
            level = 48,
            isCharging = true,
            isBatteryFull = false
        ).next
        assertEquals(68, plug48.targetLevel)

        // Unplug at 52% -> RED (still needs 68%)
        val unplug52 = PowerGuardState.computeNextState(plug48, level = 52, isCharging = false, isBatteryFull = false).next
        assertEquals(LockVisualMode.UNPLUGGED_LOCKED, snapshotFrom(unplug52, 52, isCharging = false).visualMode)
        assertEquals(68, unplug52.targetLevel)

        // Drain down to 18% -> target MUST stay 68% (cannot reduce to 50%)
        val drained18 = PowerGuardState.computeNextState(unplug52, level = 18, isCharging = false, isBatteryFull = false).next
        assertEquals(LockVisualMode.UNPLUGGED_LOCKED, snapshotFrom(drained18, 18, isCharging = false).visualMode)
        assertEquals(68, drained18.targetLevel)
    }

    @Test
    fun plugInAt80OrAbove_isFreeZoneGreen_andUnlocksImmediatelyOnUnplug() {
        val plug82 = PowerGuardState.computeNextState(
            previous = PersistedCommitment(),
            level = 82,
            isCharging = true,
            isBatteryFull = false
        ).next
        val snap82 = snapshotFrom(plug82, level = 82, isCharging = true)
        assertTrue(snap82.shouldLockScreen)
        assertEquals(LockVisualMode.CHARGING_READY, snap82.visualMode)
        assertEquals(0, snap82.achievedTargetToDisplay)

        // Weak charger dip to 79% during same free-zone session stays GREEN
        val dip79 = PowerGuardState.computeNextState(plug82, level = 79, isCharging = true, isBatteryFull = false).next
        assertEquals(LockVisualMode.CHARGING_READY, snapshotFrom(dip79, 79, isCharging = true).visualMode)

        // Unplugging immediately unlocks
        val unplug = PowerGuardState.computeNextState(dip79, level = 79, isCharging = false, isBatteryFull = false).next
        assertFalse(snapshotFrom(unplug, 79, isCharging = false).shouldLockScreen)
    }

    @Test
    fun batteryProtectionFullStatus_releasesCommitmentEvenBelowTarget() {
        val committed = PowerGuardState.computeNextState(
            previous = PersistedCommitment(),
            level = 65,
            isCharging = true,
            isBatteryFull = false
        ).next
        assertEquals(80, committed.targetLevel)

        val fullAt75 = PowerGuardState.computeNextState(
            previous = committed,
            level = 75,
            isCharging = true,
            isBatteryFull = true
        ).next
        val snap = snapshotFrom(fullAt75, level = 75, isCharging = true, isBatteryFull = true)
        assertEquals(LockVisualMode.CHARGING_READY, snap.visualMode)
        assertEquals(75, snap.achievedTargetToDisplay)
        assertFalse(fullAt75.mustChargeUntilTarget)
    }

    @Test
    fun resolveIsCharging_prefersPluggedZeroOverStaleChargingStatusOnUnplug() {
        // Real Samsung/Android unplug race: EXTRA_PLUGGED is already 0 while status briefly stays CHARGING (2)
        assertFalse(
            PowerGuardState.resolveIsCharging(
                hasPluggedExtra = true,
                plugged = 0,
                status = 2 // BATTERY_STATUS_CHARGING
            )
        )
        // Early USB-PD negotiation on plug-in: EXTRA_PLUGGED is AC (1) while status is still DISCHARGING (3)
        assertTrue(
            PowerGuardState.resolveIsCharging(
                hasPluggedExtra = true,
                plugged = 1,
                status = 3 // BATTERY_STATUS_DISCHARGING
            )
        )
    }

    @Test
    fun satisfiedUnplugBounce_absorbsSubSecondGlitch_butLocksGenuineNewPlugInAfterWindow() {
        val satisfied = PersistedCommitment(
            mustChargeUntilTarget = false,
            targetLevel = 0,
            sessionTargetSatisfied = true,
            lastAchievedTarget = 50
        )

        // Unplug at t = 10_000ms
        val unplugged = PowerGuardState.computeNextState(
            previous = satisfied,
            level = 53,
            isCharging = false,
            isBatteryFull = false,
            nowElapsedMs = 10_000L
        ).next
        assertFalse(unplugged.mustChargeUntilTarget)

        // Mechanical contact bounce 500ms later -> stays free (does NOT lock to 73%)
        val bounced = PowerGuardState.computeNextState(
            previous = unplugged,
            level = 53,
            isCharging = true,
            isBatteryFull = false,
            nowElapsedMs = 10_500L
        ).next
        assertFalse(bounced.mustChargeUntilTarget)
        assertTrue(bounced.sessionTargetSatisfied)

        // Unplug cleanly again at 10_600ms, then genuine new plug-in 5 seconds later at 48% -> locks to 68%!
        val cleanUnplug = PowerGuardState.computeNextState(
            previous = bounced,
            level = 53,
            isCharging = false,
            isBatteryFull = false,
            nowElapsedMs = 10_600L
        ).next
        val newPlugIn = PowerGuardState.computeNextState(
            previous = cleanUnplug,
            level = 48,
            isCharging = true,
            isBatteryFull = false,
            nowElapsedMs = 15_600L
        ).next
        assertTrue(newPlugIn.mustChargeUntilTarget)
        assertEquals(68, newPlugIn.targetLevel)
    }
}
