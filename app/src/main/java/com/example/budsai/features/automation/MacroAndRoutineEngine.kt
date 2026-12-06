package com.example.budsai.features.automation

import com.example.budsai.data.database.RecordedMacroEntity
import com.example.budsai.data.database.SmartRoutineEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class RoutineTriggerType(val label: String) {
    MANUAL("Voice / Tap"),
    EARBUDS_CONNECT("Earbuds Connected"),
    EARBUDS_DISCONNECT("Earbuds Disconnected"),
    LOW_BATTERY("Low Battery (<=15%)"),
    APP_OPEN("Specific App Opens"),
    SCHEDULED_TIME("Scheduled Time");

    companion object {
        fun fromString(raw: String): RoutineTriggerType =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: MANUAL
    }
}

enum class RoutineActionType(val label: String) {
    DND_ON("Turn DND ON"),
    DND_OFF("Turn DND OFF"),
    DARK_MODE_ON("Dark Mode ON"),
    DARK_MODE_OFF("Dark Mode OFF"),
    WIFI_ON("Wi-Fi ON"),
    WIFI_OFF("Wi-Fi OFF"),
    BLUETOOTH_ON("Bluetooth ON"),
    BRIGHTNESS_SET("Set Brightness %"),
    VOLUME_SET("Set Volume %"),
    MEDIA_PAUSE("Pause Media"),
    OPEN_APP("Open App"),
    RUN_MACRO("Run Macro"),
    SPEAK_MESSAGE("Speak Announcement");

    companion object {
        fun fromString(raw: String): RoutineActionType =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: SPEAK_MESSAGE
    }
}

data class RoutineActionSpec(
    val type: RoutineActionType,
    val payload: String = ""
)

data class MacroRecorderState(
    val isRecording: Boolean = false,
    val draftName: String = "",
    val targetPackage: String = "",
    val capturedSteps: List<AgentStepSpec> = emptyList(),
    val statusMessage: String = "Tap Start Seekho Recording to teach BUDS AI any tap/type workflow."
)

/**
 * "Seekho" Teach-By-Demonstration Macro Recorder & Proactive Smart Routine Engine.
 *
 * - Captures live Accessibility events (clicks, text typing, scrolls) into portable JSON macros.
 * - Converts recorded macros directly into [AgentStepSpec] lists for headless replay through
 *   [AutonomousUiAgentLoop] (preserving all Hard Safety Guardrails!).
 * - Provides customizable built-in Smart Routines (Study Mode, Sleep Mode, Travel/Earbuds Mode)
 *   plus event trigger evaluation (Earbuds Connect/Disconnect, Battery <=15%, App Open, Schedule).
 */
class MacroAndRoutineEngine {

    private val _recorderState = MutableStateFlow(MacroRecorderState())
    val recorderState: StateFlow<MacroRecorderState> = _recorderState.asStateFlow()

    fun startRecording(draftName: String = "") {
        _recorderState.value = MacroRecorderState(
            isRecording = true,
            draftName = draftName.trim(),
            targetPackage = "",
            capturedSteps = emptyList(),
            statusMessage = "Recording... Perform taps, typing, or scrolls in any app, then tap Stop & Save."
        )
    }

    fun recordClickEvent(packageName: String, targetLabel: String) {
        val current = _recorderState.value
        if (!current.isRecording) return
        val clean = targetLabel.trim()
        if (clean.isEmpty() || current.capturedSteps.size >= AutonomousUiAgentLoop.MAX_STEPS) return

        val nextStep = AgentStepSpec(kind = AgentStepKind.HUNT_AND_CLICK, targetLabel = clean)
        val pkg = current.targetPackage.ifBlank { packageName }
        _recorderState.value = current.copy(
            targetPackage = pkg,
            capturedSteps = current.capturedSteps + nextStep,
            statusMessage = "Recorded ${current.capturedSteps.size + 1} step(s): Tap \"$clean\""
        )
    }

    fun recordTypeEvent(packageName: String, typedText: String) {
        val current = _recorderState.value
        if (!current.isRecording) return
        val clean = typedText.trim()
        if (clean.isEmpty()) return

        val steps = current.capturedSteps.toMutableList()
        // Coalesce consecutive typing updates in the same field into one clean TYPE_TEXT step
        if (steps.lastOrNull()?.kind == AgentStepKind.TYPE_TEXT) {
            steps[steps.lastIndex] = AgentStepSpec(kind = AgentStepKind.TYPE_TEXT, textPayload = clean)
        } else if (steps.size < AutonomousUiAgentLoop.MAX_STEPS) {
            steps += AgentStepSpec(kind = AgentStepKind.TYPE_TEXT, textPayload = clean)
        }
        val pkg = current.targetPackage.ifBlank { packageName }
        _recorderState.value = current.copy(
            targetPackage = pkg,
            capturedSteps = steps,
            statusMessage = "Recorded ${steps.size} step(s): Type \"${clean.take(24)}\""
        )
    }

    fun recordScrollEvent(packageName: String, isDown: Boolean = true) {
        val current = _recorderState.value
        if (!current.isRecording) return
        if (current.capturedSteps.size >= AutonomousUiAgentLoop.MAX_STEPS) return
        val kind = if (isDown) AgentStepKind.SCROLL_DOWN else AgentStepKind.SCROLL_UP
        // Avoid spamming duplicate scroll events
        if (current.capturedSteps.lastOrNull()?.kind == kind) return
        val pkg = current.targetPackage.ifBlank { packageName }
        _recorderState.value = current.copy(
            targetPackage = pkg,
            capturedSteps = current.capturedSteps + AgentStepSpec(kind = kind),
            statusMessage = "Recorded ${current.capturedSteps.size + 1} step(s): ${if (isDown) "Scroll down" else "Scroll up"}"
        )
    }

    fun stopAndBuildMacro(finalName: String): RecordedMacroEntity? {
        val current = _recorderState.value
        val cleanName = finalName.trim().ifBlank { current.draftName }.ifBlank { "Custom Macro" }
        val steps = current.capturedSteps
        _recorderState.value = MacroRecorderState(
            isRecording = false,
            statusMessage = if (steps.isNotEmpty()) {
                "Saved macro \"$cleanName\" (${steps.size} steps)."
            } else {
                "Recording stopped — no steps captured."
            }
        )
        if (steps.isEmpty()) return null
        return RecordedMacroEntity(
            name = cleanName,
            normalizedName = cleanName.lowercase(),
            targetPackage = current.targetPackage,
            stepsJson = serializeSteps(steps),
            stepCount = steps.size
        )
    }

    fun cancelRecording() {
        _recorderState.value = MacroRecorderState(
            isRecording = false,
            statusMessage = "Macro recording cancelled."
        )
    }

    companion object {
        fun serializeSteps(steps: List<AgentStepSpec>): String {
            val arr = JSONArray()
            for (s in steps) {
                arr.put(
                    JSONObject().apply {
                        put("kind", s.kind.name)
                        put("targetLabel", s.targetLabel)
                        put("textPayload", s.textPayload)
                        put("submitSearch", s.submitSearch)
                        put("delayAfterMs", s.delayAfterMs)
                    }
                )
            }
            return arr.toString()
        }

        fun deserializeSteps(json: String): List<AgentStepSpec> = runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val kind = runCatching { AgentStepKind.valueOf(obj.optString("kind")) }
                        .getOrDefault(AgentStepKind.CLICK_TARGET)
                    add(
                        AgentStepSpec(
                            kind = kind,
                            targetLabel = obj.optString("targetLabel"),
                            textPayload = obj.optString("textPayload"),
                            submitSearch = obj.optBoolean("submitSearch", false),
                            delayAfterMs = obj.optLong("delayAfterMs", 260L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())

        fun serializeRoutineActions(actions: List<RoutineActionSpec>): String {
            val arr = JSONArray()
            for (a in actions) {
                arr.put(
                    JSONObject().apply {
                        put("type", a.type.name)
                        put("payload", a.payload)
                    }
                )
            }
            return arr.toString()
        }

        fun deserializeRoutineActions(json: String): List<RoutineActionSpec> = runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        RoutineActionSpec(
                            type = RoutineActionType.fromString(obj.optString("type")),
                            payload = obj.optString("payload")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())

        fun defaultBuiltInRoutines(): List<SmartRoutineEntity> = listOf(
            SmartRoutineEntity(
                id = "routine_study_mode",
                name = "Study Mode",
                description = "Turns Do Not Disturb ON, lowers volume to 30%, brightness to 55%, and announces study focus.",
                triggerType = RoutineTriggerType.MANUAL.name,
                triggerValue = "study mode",
                actionsJson = serializeRoutineActions(
                    listOf(
                        RoutineActionSpec(RoutineActionType.DND_ON),
                        RoutineActionSpec(RoutineActionType.VOLUME_SET, "30"),
                        RoutineActionSpec(RoutineActionType.BRIGHTNESS_SET, "55"),
                        RoutineActionSpec(RoutineActionType.SPEAK_MESSAGE, "Study mode activated. Do Not Disturb is on.")
                    )
                ),
                isEnabled = true,
                isBuiltIn = true
            ),
            SmartRoutineEntity(
                id = "routine_sleep_mode",
                name = "Sleep Mode",
                description = "Enables Dark Mode & DND, dims brightness to 12%, pauses active media.",
                triggerType = RoutineTriggerType.SCHEDULED_TIME.name,
                triggerValue = "23:00",
                actionsJson = serializeRoutineActions(
                    listOf(
                        RoutineActionSpec(RoutineActionType.DND_ON),
                        RoutineActionSpec(RoutineActionType.DARK_MODE_ON),
                        RoutineActionSpec(RoutineActionType.BRIGHTNESS_SET, "12"),
                        RoutineActionSpec(RoutineActionType.MEDIA_PAUSE),
                        RoutineActionSpec(RoutineActionType.SPEAK_MESSAGE, "Sleep mode activated. Good night.")
                    )
                ),
                isEnabled = true,
                isBuiltIn = true
            ),
            SmartRoutineEntity(
                id = "routine_travel_earbuds",
                name = "Travel / Earbuds Mode",
                description = "Auto-triggers when Bluetooth Earbuds connect: sets media volume to 70% and announces readiness.",
                triggerType = RoutineTriggerType.EARBUDS_CONNECT.name,
                triggerValue = "any_earbuds",
                actionsJson = serializeRoutineActions(
                    listOf(
                        RoutineActionSpec(RoutineActionType.VOLUME_SET, "70"),
                        RoutineActionSpec(RoutineActionType.SPEAK_MESSAGE, "Earbuds connected. BUDS AI Omni-Agent is ready.")
                    )
                ),
                isEnabled = true,
                isBuiltIn = true
            ),
            SmartRoutineEntity(
                id = "routine_low_battery_saver",
                name = "Low Battery Guard",
                description = "Auto-triggers at <=15% battery: dims brightness to 20% and notifies you.",
                triggerType = RoutineTriggerType.LOW_BATTERY.name,
                triggerValue = "15",
                actionsJson = serializeRoutineActions(
                    listOf(
                        RoutineActionSpec(RoutineActionType.BRIGHTNESS_SET, "20"),
                        RoutineActionSpec(RoutineActionType.SPEAK_MESSAGE, "Battery is low. Brightness lowered to save power.")
                    )
                ),
                isEnabled = true,
                isBuiltIn = true
            )
        )

        /**
         * Matches routines eligible for a runtime system event (Earbuds connect/disconnect,
         * battery threshold, specific app open, or scheduled HH:mm clock match).
         */
        fun findMatchingRoutinesForEvent(
            routines: List<SmartRoutineEntity>,
            triggerType: RoutineTriggerType,
            eventValue: String = ""
        ): List<SmartRoutineEntity> {
            val cleanVal = eventValue.trim().lowercase()
            return routines.filter { r ->
                if (!r.isEnabled) return@filter false
                if (!r.triggerType.equals(triggerType.name, ignoreCase = true)) return@filter false
                val targetVal = r.triggerValue.trim().lowercase()
                when (triggerType) {
                    RoutineTriggerType.EARBUDS_CONNECT,
                    RoutineTriggerType.EARBUDS_DISCONNECT ->
                        targetVal.isEmpty() || targetVal == "any_earbuds" || cleanVal.contains(targetVal)

                    RoutineTriggerType.LOW_BATTERY -> {
                        val threshold = targetVal.toIntOrNull() ?: 15
                        val pct = cleanVal.toIntOrNull() ?: 100
                        pct in 1..threshold
                    }

                    RoutineTriggerType.APP_OPEN ->
                        targetVal.isNotEmpty() && (cleanVal == targetVal || cleanVal.contains(targetVal))

                    RoutineTriggerType.SCHEDULED_TIME ->
                        targetVal.isNotEmpty() && cleanVal == targetVal

                    RoutineTriggerType.MANUAL ->
                        cleanVal.isNotEmpty() && (
                            r.name.lowercase().contains(cleanVal) ||
                                cleanVal.contains(r.name.lowercase()) ||
                                (targetVal.isNotEmpty() && cleanVal.contains(targetVal))
                            )
                }
            }
        }
    }
}
