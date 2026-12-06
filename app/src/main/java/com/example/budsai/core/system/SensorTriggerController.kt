package com.example.budsai.core.system

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

/**
 * Zero-Mic Hardware Sensor Trigger & Pocket Guard Controller.
 *
 * - Optional Mode 1 Zero-Mic triggers (OFF by default):
 *   1. Gentle Shake (`TYPE_ACCELEROMETER`)
 *   2. Desk Proximity Double-Wave (`TYPE_PROXIMITY`)
 * - Pocket Guard (`TYPE_PROXIMITY`): tracks whether phone is covered/in-pocket so Mode 2 Direct
 *   Hands-Free mic shuts 100% OFF unless Bluetooth Earbuds are connected.
 */
class SensorTriggerController(
    context: Context,
    private val onSensorTrigger: (source: String) -> Unit
) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val proximitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

    private val _isProximityNear = MutableStateFlow(false)
    val isProximityNear: StateFlow<Boolean> = _isProximityNear.asStateFlow()

    private var shakeEnabled = false
    private var proximityWaveEnabled = false
    private var pocketGuardMonitoring = false

    private var lastShakeAtMs = 0L
    private var shakePeakCount = 0
    private var lastWaveNearAtMs = 0L
    private var lastWaveFarAtMs = 0L
    private var waveTransitions = 0
    private var lastTriggerCooldownMs = 0L

    fun configure(
        enableShakeTrigger: Boolean,
        enableProximityWaveTrigger: Boolean,
        enablePocketGuard: Boolean
    ) {
        val accelChanged = shakeEnabled != enableShakeTrigger
        val proxNeededBefore = proximityWaveEnabled || pocketGuardMonitoring
        val proxNeededNow = enableProximityWaveTrigger || enablePocketGuard

        shakeEnabled = enableShakeTrigger
        proximityWaveEnabled = enableProximityWaveTrigger
        pocketGuardMonitoring = enablePocketGuard

        val sm = sensorManager ?: return
        if (accelChanged) {
            accelerometer?.let { sensor ->
                runCatching {
                    if (shakeEnabled) {
                        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
                    } else {
                        sm.unregisterListener(this, sensor)
                    }
                }
            }
        }
        if (proxNeededBefore != proxNeededNow) {
            proximitySensor?.let { sensor ->
                runCatching {
                    if (proxNeededNow) {
                        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                    } else {
                        sm.unregisterListener(this, sensor)
                        _isProximityNear.value = false
                    }
                }
            }
        }
    }

    fun stopAll() {
        shakeEnabled = false
        proximityWaveEnabled = false
        pocketGuardMonitoring = false
        _isProximityNear.value = false
        runCatching { sensorManager?.unregisterListener(this) }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val now = SystemClock.elapsedRealtime()
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> if (shakeEnabled && event.values.size >= 3) {
                val gx = event.values[0] / SensorManager.GRAVITY_EARTH
                val gy = event.values[1] / SensorManager.GRAVITY_EARTH
                val gz = event.values[2] / SensorManager.GRAVITY_EARTH
                val gForce = sqrt(gx * gx + gy * gy + gz * gz)
                if (gForce > SHAKE_G_THRESHOLD) {
                    if (now - lastShakeAtMs <= 650L) {
                        shakePeakCount++
                    } else {
                        shakePeakCount = 1
                    }
                    lastShakeAtMs = now
                    if (shakePeakCount >= 2 && (now - lastTriggerCooldownMs) > TRIGGER_COOLDOWN_MS) {
                        shakePeakCount = 0
                        lastTriggerCooldownMs = now
                        onSensorTrigger("Gentle Shake Trigger")
                    }
                }
            }

            Sensor.TYPE_PROXIMITY -> if (event.values.isNotEmpty()) {
                val maxRange = event.sensor.maximumRange.coerceAtLeast(1f)
                val isNear = event.values[0] < (maxRange * 0.5f).coerceAtMost(3f)
                val prevNear = _isProximityNear.value
                _isProximityNear.value = isNear

                if (proximityWaveEnabled && isNear != prevNear) {
                    if (isNear) {
                        lastWaveNearAtMs = now
                    } else if (now - lastWaveNearAtMs in 40L..550L) {
                        // Completed one quick wave over the desk sensor
                        if (now - lastWaveFarAtMs <= 900L) {
                            waveTransitions++
                        } else {
                            waveTransitions = 1
                        }
                        lastWaveFarAtMs = now
                        if (waveTransitions >= 2 && (now - lastTriggerCooldownMs) > TRIGGER_COOLDOWN_MS) {
                            waveTransitions = 0
                            lastTriggerCooldownMs = now
                            onSensorTrigger("Proximity Double-Wave Trigger")
                        }
                    }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val SHAKE_G_THRESHOLD = 2.15f
        private const val TRIGGER_COOLDOWN_MS = 2_500L
    }
}
