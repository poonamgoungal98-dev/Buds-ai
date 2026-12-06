package com.example.budsai.data.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "command_history")
data class CommandHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rawTranscript: String,
    val commandCategory: String,
    val assistantResponse: String,
    val languageTag: String,
    val confidence: Float,
    val succeeded: Boolean,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "pdf_documents")
data class PdfDocumentEntity(
    @PrimaryKey val uriString: String,
    val fileName: String,
    val normalizedName: String,
    val folderName: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val pageCount: Int = 0,
    val lastReadPage: Int = 0,
    val isScannedOnly: Boolean = false,
    val lastOpenedAt: Long = 0L
)

@Entity(tableName = "custom_aliases")
data class CustomAliasEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val spokenAlias: String,
    val normalizedAlias: String,
    val targetCommand: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "notification_records")
data class NotificationRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val notificationKey: String,
    val packageName: String,
    val appName: String,
    val sender: String,
    val messageText: String,
    val canDirectReply: Boolean,
    val isGroupConversation: Boolean,
    val receivedAt: Long = System.currentTimeMillis(),
    val isReadAloud: Boolean = false
)

@Entity(tableName = "favorite_apps")
data class FavoriteAppEntity(
    @PrimaryKey val packageName: String,
    val appLabel: String,
    val isFavorite: Boolean = false,
    val launchCount: Int = 0,
    val lastLaunchedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "voice_shortcuts")
data class VoiceShortcutEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val triggerPhrase: String,
    val normalizedTrigger: String,
    val learnedAliasesCsv: String = "",
    val targetType: String, // APP_LAUNCH, APP_SEARCH, APP_FORCE_STOP, LOCAL_FILE, SYSTEM_SETTING, MACRO, ROUTINE, CONTACT_CALL, CONTACT_SMS, YOUTUBE_PLAY
    val targetValue: String,
    val targetLabel: String,
    val extraPayload: String = "",
    val requireConfirmation: Boolean = false,
    val allowInHandsFreeMode: Boolean = true,
    val usageCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "recorded_macros")
data class RecordedMacroEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val normalizedName: String,
    val targetPackage: String = "",
    val stepsJson: String,
    val stepCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "smart_routines")
data class SmartRoutineEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val triggerType: String, // MANUAL, EARBUDS_CONNECT, EARBUDS_DISCONNECT, LOW_BATTERY, APP_OPEN, SCHEDULED_TIME
    val triggerValue: String = "",
    val actionsJson: String,
    val isEnabled: Boolean = true,
    val isBuiltIn: Boolean = false,
    val lastTriggeredAt: Long = 0L
)

@Entity(tableName = "quick_notes")
data class QuickNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String,
    val createdAt: Long = System.currentTimeMillis()
)

