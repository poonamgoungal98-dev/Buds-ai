package com.example.budsai.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.budsai.BudsAiApplication

/**
 * Zero-Activity BroadcastReceiver for Home Screen Widget, Quick Notification actions,
 * and post-boot 1-tap resume. Executes 100% headlessly inside [BudsAiApplication.headlessRuntime]
 * WITHOUT EVER launching `MainActivity`.
 */
class HeadlessTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? BudsAiApplication ?: return
        val source = intent.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: "Headless Broadcast"

        when (action) {
            ACTION_ON_DEMAND_TRIGGER -> {
                app.headlessRuntime.triggerHeadlessOnDemandCapture(source)
            }

            ACTION_RESUME_HEADLESS -> {
                val settingsWakePhrase = BudsAiVoiceService.state.value.wakePhrase
                val started = BudsAiVoiceService.startWakeWordMode(context.applicationContext, settingsWakePhrase)
                if (!started) {
                    app.headlessRuntime.triggerHeadlessOnDemandCapture("Boot Resume Trigger")
                }
            }

            ACTION_INSTANT_STOP -> {
                app.headlessRuntime.instantStopAll("Stopped via Headless Trigger.")
            }
        }
    }

    companion object {
        const val ACTION_ON_DEMAND_TRIGGER = "com.example.budsai.action.HEADLESS_ON_DEMAND_TRIGGER"
        const val ACTION_RESUME_HEADLESS = "com.example.budsai.action.HEADLESS_RESUME_LISTENING"
        const val ACTION_INSTANT_STOP = "com.example.budsai.action.HEADLESS_INSTANT_STOP"
        const val EXTRA_TRIGGER_SOURCE = "extra_trigger_source"
    }
}
