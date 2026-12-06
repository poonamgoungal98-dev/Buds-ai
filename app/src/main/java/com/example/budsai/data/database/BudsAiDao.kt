package com.example.budsai.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CommandHistoryDao {
    @Query("SELECT * FROM command_history ORDER BY timestamp DESC LIMIT 60")
    fun observeRecentCommands(): Flow<List<CommandHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: CommandHistoryEntity)

    @Query("DELETE FROM command_history WHERE id NOT IN (SELECT id FROM command_history ORDER BY timestamp DESC LIMIT 60)")
    suspend fun pruneOld()

    @Query("DELETE FROM command_history")
    suspend fun clearAll()
}

@Dao
interface PdfDocumentDao {
    @Query("SELECT * FROM pdf_documents ORDER BY fileName COLLATE NOCASE ASC")
    fun observeAllByName(): Flow<List<PdfDocumentEntity>>

    @Query("SELECT * FROM pdf_documents ORDER BY lastModified DESC")
    fun observeAllByDate(): Flow<List<PdfDocumentEntity>>

    @Query("SELECT * FROM pdf_documents WHERE lastOpenedAt > 0 ORDER BY lastOpenedAt DESC LIMIT 10")
    fun observeRecent(): Flow<List<PdfDocumentEntity>>

    @Query("SELECT * FROM pdf_documents")
    suspend fun getAllSnapshot(): List<PdfDocumentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(docs: List<PdfDocumentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(doc: PdfDocumentEntity)

    @Query("UPDATE pdf_documents SET lastReadPage = :page, pageCount = :pageCount, isScannedOnly = :isScanned, lastOpenedAt = :openedAt WHERE uriString = :uri")
    suspend fun updateReadingProgress(uri: String, page: Int, pageCount: Int, isScanned: Boolean, openedAt: Long)

    @Query("DELETE FROM pdf_documents WHERE uriString = :uri")
    suspend fun deleteByUri(uri: String)

    @Query("DELETE FROM pdf_documents")
    suspend fun clearAll()
}

@Dao
interface CustomAliasDao {
    @Query("SELECT * FROM custom_aliases ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<CustomAliasEntity>>

    @Query("SELECT * FROM custom_aliases")
    suspend fun getAllSnapshot(): List<CustomAliasEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(alias: CustomAliasEntity)

    @Query("DELETE FROM custom_aliases WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM custom_aliases")
    suspend fun clearAll()
}

@Dao
interface NotificationRecordDao {
    @Query("SELECT * FROM notification_records ORDER BY receivedAt DESC LIMIT 50")
    fun observeRecent(): Flow<List<NotificationRecordEntity>>

    @Query("SELECT * FROM notification_records ORDER BY receivedAt DESC LIMIT 50")
    suspend fun getRecentSnapshot(): List<NotificationRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: NotificationRecordEntity)

    @Query("UPDATE notification_records SET isReadAloud = 1 WHERE id = :id")
    suspend fun markRead(id: Long)

    @Query("DELETE FROM notification_records WHERE id NOT IN (SELECT id FROM notification_records ORDER BY receivedAt DESC LIMIT 50)")
    suspend fun pruneOld()

    @Query("DELETE FROM notification_records")
    suspend fun clearAll()
}

@Dao
interface FavoriteAppDao {
    @Query("SELECT * FROM favorite_apps WHERE isFavorite = 1 ORDER BY appLabel COLLATE NOCASE ASC")
    fun observeFavorites(): Flow<List<FavoriteAppEntity>>

    @Query("SELECT * FROM favorite_apps ORDER BY lastLaunchedAt DESC LIMIT 12")
    fun observeRecent(): Flow<List<FavoriteAppEntity>>

    @Query("SELECT * FROM favorite_apps WHERE packageName = :pkg LIMIT 1")
    suspend fun findByPackage(pkg: String): FavoriteAppEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(app: FavoriteAppEntity)

    @Query("DELETE FROM favorite_apps")
    suspend fun clearAll()
}

@Dao
interface VoiceShortcutDao {
    @Query("SELECT * FROM voice_shortcuts ORDER BY usageCount DESC, createdAt DESC")
    fun observeAll(): Flow<List<VoiceShortcutEntity>>

    @Query("SELECT * FROM voice_shortcuts ORDER BY usageCount DESC, createdAt DESC")
    suspend fun getAllSnapshot(): List<VoiceShortcutEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(shortcut: VoiceShortcutEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(shortcuts: List<VoiceShortcutEntity>)

    @Query("UPDATE voice_shortcuts SET usageCount = usageCount + 1 WHERE id = :id")
    suspend fun incrementUsage(id: Long)

    @Query("DELETE FROM voice_shortcuts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM voice_shortcuts")
    suspend fun clearAll()
}

@Dao
interface RecordedMacroDao {
    @Query("SELECT * FROM recorded_macros ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<RecordedMacroEntity>>

    @Query("SELECT * FROM recorded_macros ORDER BY createdAt DESC")
    suspend fun getAllSnapshot(): List<RecordedMacroEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(macro: RecordedMacroEntity): Long

    @Query("DELETE FROM recorded_macros WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM recorded_macros")
    suspend fun clearAll()
}

@Dao
interface SmartRoutineDao {
    @Query("SELECT * FROM smart_routines ORDER BY isBuiltIn DESC, name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<SmartRoutineEntity>>

    @Query("SELECT * FROM smart_routines")
    suspend fun getAllSnapshot(): List<SmartRoutineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(routine: SmartRoutineEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(routines: List<SmartRoutineEntity>)

    @Query("UPDATE smart_routines SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE smart_routines SET lastTriggeredAt = :timestamp WHERE id = :id")
    suspend fun markTriggered(id: String, timestamp: Long)

    @Query("DELETE FROM smart_routines WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteCustomById(id: String)

    @Query("DELETE FROM smart_routines WHERE isBuiltIn = 0")
    suspend fun clearCustom()
}

@Dao
interface QuickNoteDao {
    @Query("SELECT * FROM quick_notes ORDER BY createdAt DESC LIMIT 50")
    fun observeAll(): Flow<List<QuickNoteEntity>>

    @Query("SELECT * FROM quick_notes ORDER BY createdAt DESC LIMIT 50")
    suspend fun getAllSnapshot(): List<QuickNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: QuickNoteEntity): Long

    @Query("DELETE FROM quick_notes WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM quick_notes")
    suspend fun clearAll()
}

