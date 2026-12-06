package com.example.budsai.services

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.example.budsai.core.copilot.CoPilotOptionItem

/**
 * Lightweight, zero-focus, zero-touch Set-of-Mark overlay manager rendering compact translucent
 * `1..6` circular badges via `TYPE_ACCESSIBILITY_OVERLAY` directly over visible screen items.
 *
 * Guarantees:
 * - Uses `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN` so user touch input
 *   passes cleanly through to Chrome / any open app.
 * - Tracks every attached overlay view and immediately removes all badges on app switch, scroll,
 *   cancel, or Accessibility service teardown (zero WindowManager leaks).
 */
class SetOfMarkOverlayManager(
    private val service: AccessibilityService
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val attachedBadges = mutableListOf<View>()

    @Volatile
    var activeBadgeCount: Int = 0
        private set

    fun showBadges(options: List<CoPilotOptionItem>) {
        mainHandler.post {
            clearInternal()
            val wm = windowManager ?: return@post
            val dp = service.resources.displayMetrics.density
            val badgeSizePx = (28f * dp).toInt().coerceAtLeast(36)

            options.take(6).forEachIndexed { idx, opt ->
                val rect = opt.badgeBounds ?: return@forEachIndexed
                val number = idx + 1
                val bgColor = if (opt.safetyBlocked) "#E6FF9100" else "#E600B8D4"
                val strokeColor = if (opt.safetyBlocked) "#FFF8E1" else "#E0F7FA"

                val badgeView = TextView(service).apply {
                    text = number.toString()
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(bgColor))
                        setStroke((1.5f * dp).toInt().coerceAtLeast(1), Color.parseColor(strokeColor))
                    }
                    elevation = 8f * dp
                }

                val params = WindowManager.LayoutParams(
                    badgeSizePx,
                    badgeSizePx,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (rect.left + (4 * dp).toInt()).coerceAtLeast(4)
                    y = (rect.top + (4 * dp).toInt()).coerceAtLeast(4)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }

                runCatching {
                    wm.addView(badgeView, params)
                    attachedBadges += badgeView
                }
            }
            activeBadgeCount = attachedBadges.size
        }
    }

    fun clear() {
        mainHandler.post { clearInternal() }
    }

    private fun clearInternal() {
        val wm = windowManager
        for (v in attachedBadges) {
            runCatching { wm?.removeViewImmediate(v) }
        }
        attachedBadges.clear()
        activeBadgeCount = 0
    }
}
