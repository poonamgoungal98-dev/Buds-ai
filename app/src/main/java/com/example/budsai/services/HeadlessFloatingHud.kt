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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

data class FloatingHudPayload(
    val title: String,
    val subtitle: String = "",
    val showConfirmActions: Boolean = false,
    val showNextAction: Boolean = false,
    val isListening: Boolean = false,
    val isSafetyWarning: Boolean = false,
    val optionChips: List<String> = emptyList(),
    val showReaderControls: Boolean = false,
    val isReaderPaused: Boolean = false,
    // 3-Stage Verification Card fields
    val isVerificationCard: Boolean = false,
    val heardText: String = "",
    val understoodText: String = "",
    val scopeBadgeText: String = "",
    val scopeBadgeTone: Int = 0, // 0 = Green, 1 = Amber, 2 = Red
    val setupActionLabel: String = "",
    val approveButtonLabel: String = "✓ OK / Chalao",
    val retryButtonLabel: String = "↻ Dobara Bolein",
    val cancelButtonLabel: String = "✕ Cancel"
)

/**
 * Headless Floating Robotic HUD rendered via `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY`.
 *
 * - Runs 100% inside [BudsAccessibilityAgentService] without EVER opening `MainActivity`.
 * - Appears ONLY while listening, verifying (3-Stage Verification Card), confirming (`Haan / Next / STOP`),
 *   or executing multi-step actions.
 * - Auto-dismisses the instant execution finishes or when the user taps `[STOP]` (Instant Barge-In).
 */
class HeadlessFloatingHud(
    private val service: AccessibilityService
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private var rootView: View? = null
    private var autoDismissRunnable: Runnable? = null

    @Volatile
    var isShowing: Boolean = false
        private set

    fun show(
        payload: FloatingHudPayload,
        autoDismissAfterMs: Long = 0L,
        onApprove: (() -> Unit)? = null,
        onNext: (() -> Unit)? = null,
        onStop: (() -> Unit)? = null,
        onSelectOption: ((Int) -> Unit)? = null,
        onReaderPauseResume: (() -> Unit)? = null,
        onReaderNextPage: (() -> Unit)? = null,
        onReaderCopy: (() -> Unit)? = null,
        onRetry: (() -> Unit)? = null,
        onSetupAction: (() -> Unit)? = null
    ) {
        mainHandler.post {
            cancelAutoDismiss()
            dismissInternal()

            val wm = windowManager ?: return@post
            val dp = service.resources.displayMetrics.density
            fun Int.dpPx(): Int = (this * dp).toInt()

            val accentHex = when {
                payload.isVerificationCard && payload.scopeBadgeTone == 2 -> "#FF5252"
                payload.isVerificationCard && payload.scopeBadgeTone == 1 -> "#FFAB40"
                payload.isVerificationCard -> "#2EE59D"
                payload.isSafetyWarning -> "#FFAB40"
                payload.isListening -> "#00E5FF"
                else -> "#2EE59D"
            }

            val container = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dpPx(), 12.dpPx(), 16.dpPx(), 12.dpPx())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EB0B1324"))
                    cornerRadius = 22f * dp
                    setStroke(2.dpPx().coerceAtLeast(1), Color.parseColor(accentHex))
                }
                elevation = 10f * dp
            }

            val headerRow = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val badgeDot = View(service).apply {
                layoutParams = LinearLayout.LayoutParams(10.dpPx(), 10.dpPx()).apply {
                    marginEnd = 8.dpPx()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(accentHex))
                }
            }

            val titleTv = TextView(service).apply {
                text = payload.title
                setTextColor(Color.parseColor("#F0F7FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            headerRow.addView(badgeDot)
            headerRow.addView(titleTv)

            if (payload.isVerificationCard && payload.scopeBadgeText.isNotBlank()) {
                val (pillBg, pillFg) = when (payload.scopeBadgeTone) {
                    2 -> "#3D151B" to "#FF8A80"
                    1 -> "#3D2B10" to "#FFD180"
                    else -> "#0F3829" to "#69F0AE"
                }
                val scopePill = TextView(service).apply {
                    text = payload.scopeBadgeText
                    setTextColor(Color.parseColor(pillFg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(10.dpPx(), 4.dpPx(), 10.dpPx(), 4.dpPx())
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor(pillBg))
                        cornerRadius = 14f * dp
                        setStroke(1.dpPx().coerceAtLeast(1), Color.parseColor(accentHex))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 6.dpPx() }
                }
                headerRow.addView(scopePill)
            }

            val stopBtn = Button(service).apply {
                text = "STOP"
                isAllCaps = true
                contentDescription = "Stop BUDS AI immediately"
                setTextColor(Color.parseColor("#FFFFFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                minHeight = 36.dpPx()
                minimumHeight = 36.dpPx()
                setPadding(12.dpPx(), 4.dpPx(), 12.dpPx(), 4.dpPx())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#D93848"))
                    cornerRadius = 16f * dp
                }
                setOnClickListener {
                    dismiss()
                    onStop?.invoke()
                }
            }

            headerRow.addView(stopBtn)
            container.addView(headerRow)

            if (payload.isVerificationCard) {
                if (payload.heardText.isNotBlank()) {
                    val heardTv = TextView(service).apply {
                        text = "Suna: \"${payload.heardText}\""
                        setTextColor(Color.parseColor("#8DA9C8"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 6.dpPx() }
                    }
                    container.addView(heardTv)
                }

                if (payload.understoodText.isNotBlank()) {
                    val understoodTv = TextView(service).apply {
                        text = "Samjha: \"${payload.understoodText}\""
                        setTextColor(Color.parseColor("#F5FAFF"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 4.dpPx() }
                    }
                    container.addView(understoodTv)
                }

                if (payload.subtitle.isNotBlank()) {
                    val subTv = TextView(service).apply {
                        text = payload.subtitle
                        setTextColor(Color.parseColor("#BFD8F2"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 4.dpPx() }
                    }
                    container.addView(subTv)
                }

                val verifyActionsRow = LinearLayout(service).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10.dpPx() }
                }

                fun buildVerifyBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button {
                    return Button(service).apply {
                        text = label
                        isAllCaps = false
                        setTextColor(Color.parseColor(textHex))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        minHeight = 42.dpPx()
                        minimumHeight = 42.dpPx()
                        setPadding(10.dpPx(), 4.dpPx(), 10.dpPx(), 4.dpPx())
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor(bgHex))
                            cornerRadius = 16f * dp
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = 6.dpPx() }
                        setOnClickListener { onClick() }
                    }
                }

                if (payload.setupActionLabel.isNotBlank()) {
                    verifyActionsRow.addView(
                        buildVerifyBtn(payload.setupActionLabel, "#FFAB40", "#1A1002") {
                            dismiss()
                            onSetupAction?.invoke()
                        }
                    )
                } else if (payload.scopeBadgeTone != 2 && onApprove != null) {
                    verifyActionsRow.addView(
                        buildVerifyBtn(payload.approveButtonLabel, "#2EE59D", "#04121F") {
                            dismiss()
                            onApprove.invoke()
                        }
                    )
                }

                if (onRetry != null) {
                    verifyActionsRow.addView(
                        buildVerifyBtn(payload.retryButtonLabel, "#1D3254", "#E6F4FF") {
                            dismiss()
                            onRetry.invoke()
                        }
                    )
                }

                verifyActionsRow.addView(
                    buildVerifyBtn(payload.cancelButtonLabel, "#2A2438", "#FFCDD2") {
                        dismiss()
                        onStop?.invoke()
                    }
                )
                container.addView(verifyActionsRow)
            } else if (payload.subtitle.isNotBlank()) {
                val subTv = TextView(service).apply {
                    text = payload.subtitle
                    setTextColor(Color.parseColor("#BFD8F2"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 6.dpPx() }
                }
                container.addView(subTv)
            }

            if (payload.showConfirmActions && !payload.isVerificationCard) {
                val actionsRow = LinearLayout(service).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10.dpPx() }
                }

                val approveBtn = Button(service).apply {
                    text = "Confirm (Haan)"
                    isAllCaps = false
                    setTextColor(Color.parseColor("#04121F"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    minHeight = 40.dpPx()
                    minimumHeight = 40.dpPx()
                    setPadding(12.dpPx(), 4.dpPx(), 12.dpPx(), 4.dpPx())
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#2EE59D"))
                        cornerRadius = 16f * dp
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 8.dpPx() }
                    setOnClickListener {
                        dismiss()
                        onApprove?.invoke()
                    }
                }
                actionsRow.addView(approveBtn)

                if (payload.showNextAction) {
                    val nextBtn = Button(service).apply {
                        text = "Next"
                        isAllCaps = false
                        setTextColor(Color.parseColor("#E6F4FF"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        minHeight = 40.dpPx()
                        minimumHeight = 40.dpPx()
                        setPadding(12.dpPx(), 4.dpPx(), 12.dpPx(), 4.dpPx())
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#1D3254"))
                            cornerRadius = 16f * dp
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = 8.dpPx() }
                        setOnClickListener {
                            onNext?.invoke()
                        }
                    }
                    actionsRow.addView(nextBtn)
                }

                container.addView(actionsRow)
            }

            // Compact 1-tap [1] [2] [3] ... [Next] chips for UniversalCoPilotSession
            if (payload.optionChips.isNotEmpty()) {
                val chipsRow = LinearLayout(service).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.START
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10.dpPx() }
                }
                payload.optionChips.take(4).forEachIndexed { idx, chipLabel ->
                    val optionNum = idx + 1
                    val chipBtn = Button(service).apply {
                        text = chipLabel
                        isAllCaps = false
                        contentDescription = "Select option $optionNum"
                        setTextColor(Color.parseColor("#04121F"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        minHeight = 40.dpPx()
                        minimumHeight = 40.dpPx()
                        minWidth = 44.dpPx()
                        setPadding(12.dpPx(), 4.dpPx(), 12.dpPx(), 4.dpPx())
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#00E5FF"))
                            cornerRadius = 16f * dp
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = 6.dpPx() }
                        setOnClickListener { onSelectOption?.invoke(optionNum) }
                    }
                    chipsRow.addView(chipBtn)
                }
                if (payload.showNextAction) {
                    val nextChip = Button(service).apply {
                        text = "Next"
                        isAllCaps = false
                        setTextColor(Color.parseColor("#E6F4FF"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        minHeight = 40.dpPx()
                        minimumHeight = 40.dpPx()
                        setPadding(12.dpPx(), 4.dpPx(), 12.dpPx(), 4.dpPx())
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#1D3254"))
                            cornerRadius = 16f * dp
                        }
                        setOnClickListener { onNext?.invoke() }
                    }
                    chipsRow.addView(nextChip)
                }
                container.addView(chipsRow)
            }

            // Deep Agent Detail Reader Controls: [Pause/Resume] [Next Page] [Copy]
            if (payload.showReaderControls) {
                val readerRow = LinearLayout(service).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10.dpPx() }
                }

                fun buildReaderBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button {
                    return Button(service).apply {
                        text = label
                        isAllCaps = false
                        setTextColor(Color.parseColor(textHex))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        minHeight = 40.dpPx()
                        minimumHeight = 40.dpPx()
                        setPadding(12.dpPx(), 4.dpPx(), 12.dpPx(), 4.dpPx())
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor(bgHex))
                            cornerRadius = 16f * dp
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = 6.dpPx() }
                        setOnClickListener { onClick() }
                    }
                }

                readerRow.addView(
                    buildReaderBtn(
                        label = if (payload.isReaderPaused) "Resume" else "Pause",
                        bgHex = "#2EE59D",
                        textHex = "#04121F"
                    ) { onReaderPauseResume?.invoke() }
                )
                readerRow.addView(
                    buildReaderBtn(
                        label = "Next Page",
                        bgHex = "#1D3254",
                        textHex = "#E6F4FF"
                    ) { onReaderNextPage?.invoke() }
                )
                readerRow.addView(
                    buildReaderBtn(
                        label = "Copy",
                        bgHex = "#263B5E",
                        textHex = "#E6F4FF"
                    ) { onReaderCopy?.invoke() }
                )
                container.addView(readerRow)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 44.dpPx()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            runCatching {
                wm.addView(container, params)
                rootView = container
                isShowing = true
                if (autoDismissAfterMs > 0L) {
                    val r = Runnable { dismissInternal() }
                    autoDismissRunnable = r
                    mainHandler.postDelayed(r, autoDismissAfterMs)
                }
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            cancelAutoDismiss()
            dismissInternal()
        }
    }

    private fun cancelAutoDismiss() {
        autoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        autoDismissRunnable = null
    }

    private fun dismissInternal() {
        val view = rootView ?: return
        rootView = null
        isShowing = false
        runCatching { windowManager?.removeViewImmediate(view) }
    }
}
