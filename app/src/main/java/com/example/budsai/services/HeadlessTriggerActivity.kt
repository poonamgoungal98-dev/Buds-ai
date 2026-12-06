package com.example.budsai.services

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.example.budsai.BudsAiApplication

/**
 * Zero-UI transparent trampoline Activity (`Theme.NoDisplay`) that intercepts Bluetooth Earbuds
 * `ACTION_VOICE_COMMAND` and system `ACTION_ASSIST` intents and routes them straight into the
 * background [com.example.budsai.core.agent.HeadlessAgentRuntime] WITHOUT EVER opening `MainActivity`.
 */
class HeadlessTriggerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = when (intent?.action) {
            Intent.ACTION_VOICE_COMMAND -> "Bluetooth Earbuds Button"
            Intent.ACTION_ASSIST -> "System Assist Gesture"
            else -> intent?.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: "Headless Trigger"
        }
        val app = applicationContext as? BudsAiApplication
        app?.headlessRuntime?.triggerHeadlessOnDemandCapture(source)
        finish()
    }

    companion object {
        const val EXTRA_TRIGGER_SOURCE = "extra_headless_trigger_source"
    }
}
