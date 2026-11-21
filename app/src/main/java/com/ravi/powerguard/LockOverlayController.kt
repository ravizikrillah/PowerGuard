package com.ravi.powerguard

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat

/**
 * Lightweight, native Canvas TYPE_APPLICATION_OVERLAY fullscreen lock screen (~2 MB RAM).
 *
 * Unlike a standard Activity, a WindowManager TYPE_APPLICATION_OVERLAY cannot be minimized by
 * Home, switched away via Recents, dragged into Samsung Split-Screen / Pop-up View, or bypassed
 * by tapping notifications or hitting Android 14 Background Activity Launch cooldowns.
 */
class LockOverlayController(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var overlayView: TrafficLightOverlayView? = null
    private var isShowing = false

    fun showOrUpdate(snapshot: PowerGuardSnapshot) {
        if (!Settings.canDrawOverlays(context)) return

        val view = overlayView ?: TrafficLightOverlayView(context).also { overlayView = it }
        view.updateSnapshot(snapshot)

        if (!isShowing) {
            val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.OPAQUE
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            runCatching {
                windowManager.addView(view, params)
                isShowing = true
                view.applyImmersiveMode()
                view.setAnimationsActive(true)
            }
        }
    }

    fun setScreenInteractive(interactive: Boolean) {
        overlayView?.setAnimationsActive(interactive && isShowing)
    }

    fun hide() {
        if (!isShowing) return
        val view = overlayView ?: return
        view.setAnimationsActive(false)
        runCatching { windowManager.removeViewImmediate(view) }
        isShowing = false
        overlayView = null
    }

    fun isVisible(): Boolean = isShowing
}

private class TrafficLightOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density
    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        resources.displayMetrics
    )

    private var batteryLevel: Int = 0
    private var targetLevel: Int = PowerGuardState.MIN_TARGET_THRESHOLD
    private var achievedTarget: Int = 0
    private var visualMode: LockVisualMode = LockVisualMode.CHARGING_READY

    // Animated visual properties
    private var sweepAngle: Float = 0f
    private var iconAlpha: Float = 1f
    private var displayedProgress: Float = 0f

    private var currentRingPrimary: Int = Color.parseColor("#00C853")
    private var currentRingSecondary: Int = Color.parseColor("#B2FF59")
    private var currentIconTint: Int = Color.YELLOW
    private var currentBadgeColor: Int = Color.parseColor("#B2FF59")

    private val argbEvaluator = ArgbEvaluator()
    private var colorAnimator: ValueAnimator? = null
    private var progressAnimator: ValueAnimator? = null

    private val sweepAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = DecelerateInterpolator()
        addUpdateListener {
            sweepAngle = it.animatedValue as Float
            invalidate()
        }
    }

    private val pulseAnimator = ValueAnimator.ofFloat(0.35f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener {
            iconAlpha = it.animatedValue as Float
            invalidate()
        }
    }

    private val alertDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_overlay_alert)?.mutate()
    private val boltDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_overlay_bolt)?.mutate()
    private val checkDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_overlay_check)?.mutate()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F0F0F")
        style = Paint.Style.FILL
    }

    private val trackRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        style = Paint.Style.STROKE
        strokeWidth = dp(12f)
        strokeCap = Paint.Cap.ROUND
    }

    private val activeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(12f)
        strokeCap = Paint.Cap.ROUND
    }

    private val percentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(54f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(26, 255, 255, 255)
        style = Paint.Style.FILL
    }

    private val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(14f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.12f
        textAlign = Paint.Align.CENTER
    }

    private val messagePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(20f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }

    private val progressTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(36, 255, 255, 255)
        style = Paint.Style.FILL
    }

    private val progressFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val captionLeftPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        textSize = sp(13f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    private val captionRightPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(13f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }

    private val ringRect = RectF()
    private val cardRect = RectF()
    private val barTrackRect = RectF()
    private val barFillRect = RectF()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        keepScreenOn = false
    }

    fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowInsetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    fun setAnimationsActive(active: Boolean) {
        if (active) {
            if (!sweepAnimator.isStarted) sweepAnimator.start() else sweepAnimator.resume()
            if (!pulseAnimator.isStarted) pulseAnimator.start() else pulseAnimator.resume()
        } else {
            if (sweepAnimator.isRunning) sweepAnimator.pause()
            if (pulseAnimator.isRunning) pulseAnimator.pause()
        }
    }

    fun updateSnapshot(snap: PowerGuardSnapshot) {
        if (snap.level >= 0) {
            batteryLevel = snap.level
        }
        targetLevel = snap.effectiveTarget
        achievedTarget = snap.achievedTargetToDisplay
        visualMode = snap.visualMode

        val isRed = visualMode == LockVisualMode.UNPLUGGED_LOCKED
        val isAmber = visualMode == LockVisualMode.CHARGING_TARGET
        val isAchievedGreen = visualMode == LockVisualMode.CHARGING_READY && achievedTarget > 0

        val nextPrimary = when {
            isRed -> Color.parseColor("#FF1744")
            isAmber -> Color.parseColor("#FFAB00")
            else -> Color.parseColor("#00C853")
        }
        val nextSecondary = when {
            isRed -> Color.parseColor("#FF9100")
            isAmber -> Color.parseColor("#FFEA00")
            else -> Color.parseColor("#B2FF59")
        }
        val nextIconTint = when {
            isRed -> Color.parseColor("#FF5252")
            isAmber -> Color.parseColor("#FFD740")
            isAchievedGreen -> Color.parseColor("#B2FF59")
            else -> Color.YELLOW
        }
        val nextBadge = when {
            isRed -> Color.parseColor("#FF6E40")
            isAmber -> Color.parseColor("#FFD740")
            else -> Color.parseColor("#B2FF59")
        }

        if (nextPrimary != currentRingPrimary || nextSecondary != currentRingSecondary ||
            nextIconTint != currentIconTint || nextBadge != currentBadgeColor
        ) {
            val startPrimary = currentRingPrimary
            val startSecondary = currentRingSecondary
            val startIcon = currentIconTint
            val startBadge = currentBadgeColor

            colorAnimator?.cancel()
            colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 300L
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    currentRingPrimary = argbEvaluator.evaluate(f, startPrimary, nextPrimary) as Int
                    currentRingSecondary = argbEvaluator.evaluate(f, startSecondary, nextSecondary) as Int
                    currentIconTint = argbEvaluator.evaluate(f, startIcon, nextIconTint) as Int
                    currentBadgeColor = argbEvaluator.evaluate(f, startBadge, nextBadge) as Int
                    invalidate()
                }
                start()
            }
        }

        val targetProgress = when {
            isAmber && targetLevel > 0 -> (batteryLevel.toFloat() / targetLevel.toFloat()).coerceIn(0f, 1f)
            isAchievedGreen -> 1f
            else -> 0f
        }
        if (targetProgress != displayedProgress) {
            val startProg = displayedProgress
            progressAnimator?.cancel()
            progressAnimator = ValueAnimator.ofFloat(startProg, targetProgress).apply {
                duration = 380L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    displayedProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        // Swallow 100% of touches so nothing underneath can ever be clicked
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        // Swallow Back / Menu / Assist keys while locked
        return when (event?.keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_SEARCH -> true
            else -> super.dispatchKeyEvent(event)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) applyImmersiveMode()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Obsidian background
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val isRed = visualMode == LockVisualMode.UNPLUGGED_LOCKED
        val isAmber = visualMode == LockVisualMode.CHARGING_TARGET
        val isAchievedGreen = visualMode == LockVisualMode.CHARGING_READY && achievedTarget > 0
        val showProgressBar = (isAmber || isAchievedGreen) && (if (isAmber) targetLevel else achievedTarget) > 0
        val displayTarget = if (isAmber) targetLevel else achievedTarget

        val badgeText = when {
            isRed && batteryLevel <= PowerGuardState.LOW_THRESHOLD ->
                context.getString(R.string.low_battery_title)
            isRed ->
                context.getString(R.string.under_target_title, targetLevel)
            isAmber ->
                context.getString(R.string.lock_target_badge, targetLevel)
            isAchievedGreen ->
                context.getString(R.string.lock_target_reached_badge, achievedTarget)
            else ->
                context.getString(R.string.lock_badge)
        }

        val messageText = when {
            isRed && batteryLevel <= PowerGuardState.LOW_THRESHOLD ->
                context.getString(R.string.low_battery_message, batteryLevel, targetLevel)
            isRed ->
                context.getString(R.string.under_target_message, batteryLevel, targetLevel)
            isAmber ->
                context.getString(R.string.lock_target_message, targetLevel)
            isAchievedGreen ->
                context.getString(R.string.lock_target_reached_message, achievedTarget)
            else ->
                context.getString(R.string.lock_message)
        }

        val horizontalPadding = dp(24f)
        val cardWidth = (w - horizontalPadding * 2f).coerceAtMost(dp(520f))
        val cardLeft = (w - cardWidth) / 2f
        val cardInnerPadding = dp(20f)
        val textMaxWidth = (cardWidth - cardInnerPadding * 2f).toInt().coerceAtLeast(100)

        val messageLayout = StaticLayout.Builder
            .obtain(messageText, 0, messageText.length, messagePaint, textMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(dp(4f), 1f)
            .build()

        val badgeHeight = badgePaint.fontMetrics.let { it.descent - it.ascent }
        val progressBlockHeight = if (showProgressBar) dp(18f + 10f + 8f + 18f) else 0f
        val cardHeight = cardInnerPadding + badgeHeight + dp(12f) + messageLayout.height + progressBlockHeight + cardInnerPadding

        val ringDiameter = dp(220f)
        val spacerBetween = dp(48f)
        val totalContentHeight = ringDiameter + spacerBetween + cardHeight
        val startY = ((h - totalContentHeight) / 2f).coerceAtLeast(dp(32f))

        // 1. Ring centered at (cx, cy)
        val cx = w / 2f
        val cy = startY + ringDiameter / 2f
        val radius = ringDiameter / 2f
        ringRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        canvas.drawArc(ringRect, 0f, 360f, false, trackRingPaint)
        activeRingPaint.shader = SweepGradient(
            cx,
            cy,
            intArrayOf(currentRingPrimary, currentRingSecondary, currentRingPrimary),
            null
        )
        canvas.drawArc(ringRect, sweepAngle, 90f, false, activeRingPaint)

        // 2. Center Icon + Percentage
        val iconSize = dp(56f).toInt()
        val drawable = when {
            isRed -> alertDrawable
            isAchievedGreen -> checkDrawable
            else -> boltDrawable
        }
        val iconTop = (cy - dp(54f)).toInt()
        drawable?.let {
            it.setTint(currentIconTint)
            it.alpha = if (isAchievedGreen) 255 else (iconAlpha * 255).toInt().coerceIn(0, 255)
            it.setBounds(
                (cx - iconSize / 2f).toInt(),
                iconTop,
                (cx + iconSize / 2f).toInt(),
                iconTop + iconSize
            )
            it.draw(canvas)
        }

        val percentBaseline = cy + dp(46f)
        canvas.drawText("$batteryLevel%", cx, percentBaseline, percentPaint)

        // 3. Status Card
        val cardTop = startY + ringDiameter + spacerBetween
        cardRect.set(cardLeft, cardTop, cardLeft + cardWidth, cardTop + cardHeight)
        canvas.drawRoundRect(cardRect, dp(20f), dp(20f), cardPaint)

        badgePaint.color = currentBadgeColor
        val badgeBaseline = cardTop + cardInnerPadding - badgePaint.fontMetrics.ascent
        canvas.drawText(badgeText, cx, badgeBaseline, badgePaint)

        val messageTop = cardTop + cardInnerPadding + badgeHeight + dp(12f)
        canvas.save()
        canvas.translate(cardLeft + cardInnerPadding, messageTop)
        messageLayout.draw(canvas)
        canvas.restore()

        // 4. Optional Target Progress Bar
        if (showProgressBar) {
            val barTop = messageTop + messageLayout.height + dp(18f)
            val barHeight = dp(10f)
            val barLeft = cardLeft + cardInnerPadding
            val barRight = cardLeft + cardWidth - cardInnerPadding
            val barRadius = barHeight / 2f

            barTrackRect.set(barLeft, barTop, barRight, barTop + barHeight)
            canvas.drawRoundRect(barTrackRect, barRadius, barRadius, progressTrackPaint)

            val fillWidth = ((barRight - barLeft) * displayedProgress.coerceIn(0f, 1f))
            if (fillWidth > dp(4f)) {
                barFillRect.set(barLeft, barTop, barLeft + fillWidth, barTop + barHeight)
                progressFillPaint.shader = LinearGradient(
                    barLeft,
                    barTop,
                    barRight,
                    barTop,
                    currentRingPrimary,
                    currentRingSecondary,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(barFillRect, barRadius, barRadius, progressFillPaint)
            }

            val captionBaseline = barTop + barHeight + dp(8f) - captionLeftPaint.fontMetrics.ascent
            canvas.drawText("$batteryLevel%", barLeft, captionBaseline, captionLeftPaint)
            captionRightPaint.color = currentBadgeColor
            canvas.drawText(
                context.getString(R.string.target_progress_label, displayTarget),
                barRight,
                captionBaseline,
                captionRightPaint
            )
        }
    }
}
