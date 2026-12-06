package com.example.budsai

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.MainActivity
import com.example.budsai.services.BootCompletedReceiver
import com.example.budsai.services.BudsAiVoiceService
import com.example.budsai.services.BudsAiWidgetProvider
import com.example.budsai.services.HeadlessTriggerActivity
import com.example.budsai.services.HeadlessTriggerReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Robolectric proofs for Section 0 (100% Headless Zero-Activity Execution):
 * Verifies that hardware/widget/earbuds/notification triggers NEVER launch `MainActivity`,
 * that `BudsAiVoiceService.onTaskRemoved()` schedules an AlarmManager re-arm cleanly, and
 * that `BootCompletedReceiver`'s 1-tap resume notification routes to `HeadlessTriggerReceiver`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OmniAgentHeadlessRobolectricTest {

    @Test
    fun headlessTriggerReceiver_neverStartsMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.clearNextStartedActivities()

        val receiver = HeadlessTriggerReceiver()
        receiver.onReceive(
            app,
            Intent(HeadlessTriggerReceiver.ACTION_ON_DEMAND_TRIGGER)
                .putExtra(HeadlessTriggerReceiver.EXTRA_TRIGGER_SOURCE, "Widget Test")
        )
        receiver.onReceive(
            app,
            Intent(HeadlessTriggerReceiver.ACTION_INSTANT_STOP)
        )

        val started = shadowApp.nextStartedActivity
        assertNull("HeadlessTriggerReceiver must NEVER start MainActivity", started)
    }

    @Test
    fun headlessTriggerActivity_earbudsActionVoiceCommand_finishesWithoutStartingMainActivity() {
        val intent = Intent(Intent.ACTION_VOICE_COMMAND)
        val controller = Robolectric.buildActivity(HeadlessTriggerActivity::class.java, intent).create()
        val activity = controller.get()

        assertTrue("HeadlessTriggerActivity must finish immediately", activity.isFinishing)
        val nextActivity = shadowOf(activity).nextStartedActivity
        assertNull("HeadlessTriggerActivity must NEVER start MainActivity", nextActivity)
    }

    @Test
    fun bootOneTapResumeNotification_routesToHeadlessTriggerReceiver_notMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        shadowApp.clearNextStartedActivities()

        val receiver = BootCompletedReceiver()
        val posted = receiver.postOneTapResumeNotification(app)
        assertTrue(posted)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = shadowOf(nm).getNotification(BootCompletedReceiver.BOOT_NOTIFICATION_ID)
        assertNotNull(notification)

        val pendingIntent = shadowOf(notification.contentIntent)
        assertTrue("Boot resume notification must target a BroadcastReceiver, not an Activity", pendingIntent.isBroadcast)
        assertEquals(HeadlessTriggerReceiver::class.java.name, pendingIntent.savedIntent.component?.className)
        assertNotEquals(MainActivity::class.java.name, pendingIntent.savedIntent.component?.className)
        assertNull(shadowApp.nextStartedActivity)
    }

    @Test
    fun voiceService_onTaskRemoved_schedulesAlarmManagerRearm_withoutLaunchingMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.clearNextStartedActivities()

        val serviceController = Robolectric.buildService(BudsAiVoiceService::class.java).create()
        val service = serviceController.get()
        service.onTaskRemoved(Intent(Intent.ACTION_MAIN))

        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val scheduled = shadowOf(alarmManager).peekNextScheduledAlarm()
        assertNotNull("onTaskRemoved should schedule AlarmManager re-arm when daemon is armed", scheduled)
        assertNull("onTaskRemoved must NEVER launch MainActivity", shadowApp.nextStartedActivity)
    }

    @Test
    fun widgetProvider_pendingIntent_targetsHeadlessReceiver_andNeverStartsMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.clearNextStartedActivities()

        val pi = BudsAiWidgetProvider.buildHeadlessTriggerPendingIntent(app, widgetId = 7)
        val shadowPi = shadowOf(pi)
        assertTrue("Widget must dispatch a Broadcast PendingIntent, not an Activity", shadowPi.isBroadcast)
        assertEquals(HeadlessTriggerReceiver::class.java.name, shadowPi.savedIntent.component?.className)
        assertEquals(HeadlessTriggerReceiver.ACTION_ON_DEMAND_TRIGGER, shadowPi.savedIntent.action)
        assertNotEquals(MainActivity::class.java.name, shadowPi.savedIntent.component?.className)

        val provider = BudsAiWidgetProvider()
        provider.onReceive(app, Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE))
        assertNull("BudsAiWidgetProvider must NEVER launch MainActivity", shadowApp.nextStartedActivity)
    }
}
