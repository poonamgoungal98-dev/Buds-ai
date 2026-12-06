package com.example.budsai

import android.app.Notification
import android.os.Bundle
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.notifications.NotificationBridge
import com.example.budsai.features.notifications.NotificationTtsPreparer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTtsPipelineTest {

    @Before
    fun setUp() {
        NotificationBridge.clearLiveCache()
    }

    @After
    fun tearDown() {
        NotificationBridge.clearLiveCache()
    }

    @Test
    fun shouldSkipForTtsCapture_filtersNoisySystemAndMediaNotifications() {
        val groupSummary = Notification().apply {
            flags = Notification.FLAG_GROUP_SUMMARY
            extras = Bundle().apply { putCharSequence(Notification.EXTRA_TITLE, "3 messages") }
        }
        assertTrue(NotificationTtsPreparer.shouldSkipForTtsCapture(groupSummary))

        val mediaControl = Notification().apply {
            category = Notification.CATEGORY_TRANSPORT
            extras = Bundle().apply { putCharSequence(Notification.EXTRA_TITLE, "Now Playing") }
        }
        assertTrue(NotificationTtsPreparer.shouldSkipForTtsCapture(mediaControl))

        val progressCategory = Notification().apply {
            category = Notification.CATEGORY_PROGRESS
            extras = Bundle().apply { putCharSequence(Notification.EXTRA_TITLE, "Downloading") }
        }
        assertTrue(NotificationTtsPreparer.shouldSkipForTtsCapture(progressCategory))

        val ongoingDownload = Notification().apply {
            flags = Notification.FLAG_ONGOING_EVENT
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Backup")
                putInt(Notification.EXTRA_PROGRESS_MAX, 100)
            }
        }
        assertTrue(NotificationTtsPreparer.shouldSkipForTtsCapture(ongoingDownload))

        val normalMessage = Notification().apply {
            category = Notification.CATEGORY_MESSAGE
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Aarav")
                putCharSequence(Notification.EXTRA_TEXT, "See you at 6 pm")
            }
        }
        assertFalse(NotificationTtsPreparer.shouldSkipForTtsCapture(normalMessage))
    }

    @Test
    fun extractContent_parsesMessagingInboxBigTextAndStandardStyles() {
        // 1. MessagingStyle with multiple messages and group conversation title
        val msg1 = Bundle().apply {
            putCharSequence("sender", "Neha")
            putCharSequence("text", "First message")
        }
        val msg2 = Bundle().apply {
            putCharSequence("sender", "Aarav")
            putCharSequence("text", "Dinner is ready")
        }
        val messagingNotif = Notification().apply {
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_CONVERSATION_TITLE, "Family Group")
                putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(msg1, msg2))
            }
        }
        val extractedMsg = NotificationTtsPreparer.extractContent(messagingNotif, "WhatsApp")
        assertNotNull(extractedMsg)
        assertEquals("Aarav (Family Group)", extractedMsg!!.sender)
        assertEquals("Dinner is ready", extractedMsg.messageBody)
        assertTrue(extractedMsg.isGroupConversation)
        assertEquals("MessagingStyle", extractedMsg.styleSource)

        // 2. InboxStyle multi-line summary
        val inboxNotif = Notification().apply {
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Gmail")
                putCharSequenceArray(
                    Notification.EXTRA_TEXT_LINES,
                    arrayOf<CharSequence>(
                        "Invoice ready",
                        "Flight check-in open",
                        "Team standup moved to 11 AM"
                    )
                )
            }
        }
        val extractedInbox = NotificationTtsPreparer.extractContent(inboxNotif, "Gmail")
        assertNotNull(extractedInbox)
        assertEquals("InboxStyle", extractedInbox!!.styleSource)
        assertTrue(extractedInbox.messageBody.contains("3 updates:"))
        assertTrue(extractedInbox.messageBody.contains("Team standup moved to 11 AM"))

        // 3. BigTextStyle prefers expanded body over short preview
        val bigTextNotif = Notification().apply {
            extras = Bundle().apply {
                putCharSequence(Notification.EXTRA_TITLE, "Rohan")
                putCharSequence(Notification.EXTRA_TEXT, "Short preview...")
                putCharSequence(Notification.EXTRA_BIG_TEXT, "Full expanded message with all meeting notes.")
            }
        }
        val extractedBig = NotificationTtsPreparer.extractContent(bigTextNotif, "Slack")
        assertNotNull(extractedBig)
        assertEquals("BigTextStyle", extractedBig!!.styleSource)
        assertEquals("Full expanded message with all meeting notes.", extractedBig.messageBody)
    }

    @Test
    fun prepareForTts_sanitizesTextDetectsOtpAndAdaptsMultilingualSpeech() {
        val enPrepared = NotificationTtsPreparer.prepareForTts(
            notificationKey = "k1",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            sender = "Aarav",
            rawMessage = "\uD83D\uDCF7 *Look* at https://example.com/photo!!!",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 1_000L,
            canDirectReply = true
        )
        assertEquals(VoiceLanguageMode.ENGLISH, enPrepared.languageMode)
        assertEquals("WhatsApp message from Aarav: Photo Look at a link!", enPrepared.preparedSpeechText)
        assertFalse(enPrepared.isSensitiveOtp)

        val otpPrepared = NotificationTtsPreparer.prepareForTts(
            notificationKey = "k2",
            packageName = "com.google.android.apps.messaging",
            appName = "Messages",
            sender = "BankAlert",
            rawMessage = "Your OTP for login is 482910. Do not share.",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 2_000L
        )
        assertTrue(otpPrepared.isSensitiveOtp)

        val hiPrepared = NotificationTtsPreparer.prepareForTts(
            notificationKey = "k3",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            sender = "माँ",
            rawMessage = "खाना तैयार है",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 3_000L
        )
        assertEquals(VoiceLanguageMode.HINDI, hiPrepared.languageMode)
        assertTrue(hiPrepared.preparedSpeechText.contains("का मैसेज है"))
        assertTrue(hiPrepared.preparedSpeechText.contains("खाना तैयार है"))
    }

    @Test
    fun notificationBridge_managesPreparedTtsQueueLifecycle() {
        val first = NotificationTtsPreparer.prepareForTts(
            notificationKey = "n1",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            sender = "Aarav",
            rawMessage = "First ping",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 100L
        )
        val second = NotificationTtsPreparer.prepareForTts(
            notificationKey = "n2",
            packageName = "com.telegram",
            appName = "Telegram",
            sender = "Maya",
            rawMessage = "Second ping",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 200L
        )

        NotificationBridge.enqueueForTts(second)
        NotificationBridge.enqueueForTts(first)

        // Chronological order (oldest first for natural sequential TTS playback)
        assertEquals(listOf("n1", "n2"), NotificationBridge.ttsQueue.value.map { it.notificationKey })
        assertEquals(2, NotificationBridge.getPendingTtsItems().size)

        NotificationBridge.markSpoken("n1")
        assertEquals(listOf("n2"), NotificationBridge.getPendingTtsItems().map { it.notificationKey })

        NotificationBridge.remove("n2")
        assertEquals(listOf("n1"), NotificationBridge.ttsQueue.value.map { it.notificationKey })

        NotificationBridge.clearTtsQueue()
        assertTrue(NotificationBridge.ttsQueue.value.isEmpty())
    }
}
