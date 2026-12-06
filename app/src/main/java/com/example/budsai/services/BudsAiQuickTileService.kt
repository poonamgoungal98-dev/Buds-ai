package com.example.budsai.services

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.budsai.BudsAiApplication

/**
 * Headless Quick Settings Tile trigger for instant one-tap voice command capture.
 * Runs 100% in the background via [BudsAiApplication.headlessRuntime] WITHOUT opening `MainActivity`.
 */
class BudsAiQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val app = applicationContext as? BudsAiApplication
        val micActive = app?.headlessRuntime?.state?.value?.isMicHardwareOpen == true
        qsTile?.apply {
            state = if (micActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "BUDS AI"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = if (micActive) "Listening..." else "Mic OFF 0% • Tap"
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? BudsAiApplication
        val runtime = app?.headlessRuntime
        if (runtime != null) {
            if (runtime.state.value.isMicHardwareOpen) {
                runtime.instantStopAll("Stopped via Quick Settings Tile.")
            } else {
                runtime.triggerHeadlessOnDemandCapture(source = "Quick Settings Tile")
            }
        }
        qsTile?.apply {
            val active = runtime?.state?.value?.isMicHardwareOpen == true
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = if (active) "Listening..." else "Mic OFF 0% • Tap"
            }
            updateTile()
        }
    }
}
