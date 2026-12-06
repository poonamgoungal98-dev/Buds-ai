package com.example.budsai.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        CommandHistoryEntity::class,
        PdfDocumentEntity::class,
        CustomAliasEntity::class,
        NotificationRecordEntity::class,
        FavoriteAppEntity::class,
        VoiceShortcutEntity::class,
        RecordedMacroEntity::class,
        SmartRoutineEntity::class,
        QuickNoteEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class BudsAiDatabase : RoomDatabase() {
    abstract fun commandHistoryDao(): CommandHistoryDao
    abstract fun pdfDocumentDao(): PdfDocumentDao
    abstract fun customAliasDao(): CustomAliasDao
    abstract fun notificationRecordDao(): NotificationRecordDao
    abstract fun favoriteAppDao(): FavoriteAppDao
    abstract fun voiceShortcutDao(): VoiceShortcutDao
    abstract fun recordedMacroDao(): RecordedMacroDao
    abstract fun smartRoutineDao(): SmartRoutineDao
    abstract fun quickNoteDao(): QuickNoteDao

    companion object {
        @Volatile
        private var INSTANCE: BudsAiDatabase? = null

        fun getInstance(context: Context): BudsAiDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    BudsAiDatabase::class.java,
                    "buds_ai_local.db"
                ).fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
