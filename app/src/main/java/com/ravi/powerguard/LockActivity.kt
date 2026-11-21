package com.ravi.powerguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ravi.powerguard.ui.theme.PowerGuardTheme

class LockActivity : ComponentActivity() {

    companion object {
        @Volatile
        var isResumed: Boolean = false
            private set
    }

    private val batteryLevel = mutableIntStateOf(0)
    private val targetLevel = mutableIntStateOf(PowerGuardState.MIN_TARGET_THRESHOLD)
    private val achievedTarget = mutableIntStateOf(0)
    private val visualMode = mutableStateOf(LockVisualMode.CHARGING_READY)

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    applySnapshot(PowerGuardState.evaluateAndUpdate(this@LockActivity, intent))
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    applySnapshot(
                        PowerGuardState.evaluateAndUpdate(
                            this@LockActivity,
                            forceConnectedOverride = true
                        )
                    )
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    applySnapshot(
                        PowerGuardState.evaluateAndUpdate(
                            this@LockActivity,
                            forceDisconnectedOverride = true
                        )
                    )
                }
                PowerGuardState.ACTION_UNLOCK -> {
                    applySnapshot(PowerGuardState.evaluateAndUpdate(this@LockActivity))
                }
            }
        }
    }

    private fun applySnapshot(snap: PowerGuardSnapshot) {
        if (packageManager.isPackageSuspended) {
            unlockToHome()
            return
        }
        if (snap.level >= 0) {
            batteryLevel.intValue = snap.level
        }
        targetLevel.intValue = snap.effectiveTarget
        achievedTarget.intValue = snap.achievedTargetToDisplay
        visualMode.value = snap.visualMode

        if (!snap.shouldLockScreen) {
            unlockToHome()
        }
    }

    private fun unlockToHome() {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(homeIntent)
        finishAffinity()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        val initialSnap = PowerGuardState.evaluateAndUpdate(this)
        if (packageManager.isPackageSuspended || !initialSnap.shouldLockScreen) {
            unlockToHome()
            return
        }

        if (initialSnap.level >= 0) {
            batteryLevel.intValue = initialSnap.level
        }
        targetLevel.intValue = initialSnap.effectiveTarget
        achievedTarget.intValue = initialSnap.achievedTargetToDisplay
        visualMode.value = initialSnap.visualMode

        setShowWhenLocked(true)
        setTurnScreenOn(true)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(PowerGuardState.ACTION_UNLOCK)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(stateReceiver, filter)
        }

        enableEdgeToEdge()
        setContent {
            PowerGuardTheme {
                BackHandler {
                    // Block back button completely while locked
                }
                UnifiedTrafficLightLockScreen(
                    batteryLevel = batteryLevel.intValue,
                    targetLevel = targetLevel.intValue,
                    achievedTarget = achievedTarget.intValue,
                    visualMode = visualMode.value
                )
            }
        }

        hideSystemUI()
    }

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isInteractive
    }

    private fun shouldEnforceLockRightNow(): Boolean {
        if (isFinishing || packageManager.isPackageSuspended) return false
        // Do NOT fight screen sleep / power button off
        if (!isScreenInteractive()) return false
        return PowerGuardState.evaluateAndUpdate(this).shouldLockScreen
    }

    private fun bringBackToFront() {
        if (!isScreenInteractive()) return
        val intent = Intent(this, LockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        hideSystemUI()
        applySnapshot(PowerGuardState.evaluateAndUpdate(this))
    }

    override fun onPause() {
        super.onPause()
        isResumed = false
    }

    override fun onStop() {
        super.onStop()
        isResumed = false
        if (shouldEnforceLockRightNow()) {
            bringBackToFront()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUI()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (shouldEnforceLockRightNow()) {
            bringBackToFront()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isResumed = false
        runCatching { unregisterReceiver(stateReceiver) }
    }
}

@Composable
fun UnifiedTrafficLightLockScreen(
    batteryLevel: Int,
    targetLevel: Int,
    achievedTarget: Int,
    visualMode: LockVisualMode
) {
    val infiniteTransition = rememberInfiniteTransition(label = "power_guard_lock")

    val iconAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "icon_pulse"
    )

    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ring_sweep"
    )

    val isRed = visualMode == LockVisualMode.UNPLUGGED_LOCKED
    val isAmber = visualMode == LockVisualMode.CHARGING_TARGET
    val isAchievedGreen = visualMode == LockVisualMode.CHARGING_READY && achievedTarget > 0

    // Smooth single-screen 3-stage Traffic-Light morph: Red <-> Amber <-> Green
    val ringPrimary by animateColorAsState(
        targetValue = when {
            isRed -> Color(0xFFFF1744)
            isAmber -> Color(0xFFFFAB00)
            else -> Color(0xFF00C853)
        },
        animationSpec = tween(320),
        label = "ring_primary"
    )
    val ringSecondary by animateColorAsState(
        targetValue = when {
            isRed -> Color(0xFFFF9100)
            isAmber -> Color(0xFFFFEA00)
            else -> Color(0xFFB2FF59)
        },
        animationSpec = tween(320),
        label = "ring_secondary"
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            isRed -> Color(0xFFFF5252)
            isAmber -> Color(0xFFFFD740)
            isAchievedGreen -> Color(0xFFB2FF59)
            else -> Color.Yellow
        },
        animationSpec = tween(320),
        label = "icon_tint"
    )
    val badgeColor by animateColorAsState(
        targetValue = when {
            isRed -> Color(0xFFFF6E40)
            isAmber -> Color(0xFFFFD740)
            else -> Color(0xFFB2FF59)
        },
        animationSpec = tween(320),
        label = "badge_color"
    )

    val showProgressBar = isAmber || isAchievedGreen
    val displayTarget = if (isAmber) targetLevel else achievedTarget
    val rawProgress = if (isAmber && targetLevel > 0) {
        (batteryLevel.toFloat() / targetLevel.toFloat()).coerceIn(0f, 1f)
    } else {
        1f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = tween(450, easing = LinearOutSlowInEasing),
        label = "target_progress"
    )

    val badgeText = when {
        isRed && batteryLevel <= PowerGuardState.LOW_THRESHOLD ->
            stringResource(id = R.string.low_battery_title)
        isRed ->
            stringResource(id = R.string.under_target_title, targetLevel)
        isAmber ->
            stringResource(id = R.string.lock_target_badge, targetLevel)
        isAchievedGreen ->
            stringResource(id = R.string.lock_target_reached_badge, achievedTarget)
        else ->
            stringResource(id = R.string.lock_badge)
    }

    val messageText = when {
        isRed && batteryLevel <= PowerGuardState.LOW_THRESHOLD ->
            stringResource(id = R.string.low_battery_message, batteryLevel, targetLevel)
        isRed ->
            stringResource(id = R.string.under_target_message, batteryLevel, targetLevel)
        isAmber ->
            stringResource(id = R.string.lock_target_message, targetLevel)
        isAchievedGreen ->
            stringResource(id = R.string.lock_target_reached_message, achievedTarget)
        else ->
            stringResource(id = R.string.lock_message)
    }

    val centerIcon = when {
        isRed -> Icons.Default.BatteryAlert
        isAchievedGreen -> Icons.Default.CheckCircle
        else -> Icons.Default.FlashOn
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0F0F0F)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.size(220.dp)) {
                    drawArc(
                        color = Color.DarkGray,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        brush = Brush.sweepGradient(
                            listOf(ringPrimary, ringSecondary, ringPrimary)
                        ),
                        startAngle = sweepAngle,
                        sweepAngle = 90f,
                        useCenter = false,
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = centerIcon,
                        contentDescription = "PowerGuard Status",
                        tint = if (isAchievedGreen) iconTint else iconTint.copy(alpha = iconAlpha),
                        modifier = Modifier.size(60.dp)
                    )
                    Text(
                        text = "$batteryLevel%",
                        color = Color.White,
                        fontSize = 54.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(48.dp))

            Surface(
                shape = MaterialTheme.shapes.large,
                color = Color.White.copy(alpha = 0.1f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = messageText,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        lineHeight = 28.sp
                    )

                    AnimatedVisibility(
                        visible = showProgressBar && displayTarget > 0,
                        enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                        exit = fadeOut(tween(200)) + shrinkVertically(tween(200))
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(modifier = Modifier.height(18.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White.copy(alpha = 0.14f))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(animatedProgress)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(ringPrimary, ringSecondary)
                                            )
                                        )
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "$batteryLevel%",
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(id = R.string.target_progress_label, displayTarget),
                                    color = badgeColor,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
