package com.example.budsai.features.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.example.budsai.core.command.FuzzyPhoneticMatcher
import com.example.budsai.data.database.PdfDocumentEntity
import com.example.budsai.features.media.ActionOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class LocalFileCategory(val label: String) {
    PDF("PDF"),
    DOC("Document"),
    AUDIO("Audio"),
    VIDEO("Video"),
    IMAGE("Image"),
    APK("APK"),
    ARCHIVE("Archive"),
    OTHER("File")
}

data class IndexedLocalFile(
    val uriString: String,
    val displayName: String,
    val normalizedName: String,
    val extension: String,
    val parentFolder: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val category: LocalFileCategory,
    val source: String
)

data class RankedLocalFileMatch(
    val file: IndexedLocalFile,
    val matchPercent: Int,
    val rawScore: Float
)

/**
 * Low-RAM on-device Local Smart File Indexer & Fuzzy PDF Finder.
 *
 * Combines:
 * 1. User-granted SAF study folders (`OpenDocumentTree`) & existing Room PDF index
 * 2. Scoped Android MediaStore files (Downloads / Documents / media)
 * 3. Direct Downloads/Documents/WhatsApp/Telegram folder indexing when optional
 *    `Environment.isExternalStorageManager()` is unlocked via Shizuku Power Mode
 *
 * Caches compact file metadata in memory (90s TTL, capped at 800 entries) so repeated voice
 * searches are instant on 4 GB RAM devices without heavy disk traversal.
 */
class LocalSmartFileIndexer(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    private var cachedFiles: List<IndexedLocalFile> = emptyList()

    @Volatile
    private var lastIndexedAtMs: Long = 0L

    fun cachedCount(): Int = cachedFiles.size

    fun getCachedFilesSnapshot(): List<IndexedLocalFile> = cachedFiles

    fun invalidateCache() {
        lastIndexedAtMs = 0L
    }

    suspend fun findBestMatches(
        query: String,
        fileTypeHint: String = "",
        qualityModifiers: List<String> = emptyList(),
        roomPdfs: List<PdfDocumentEntity> = emptyList(),
        studyFolderUris: Set<String> = emptySet(),
        forceReindex: Boolean = false,
        limit: Int = 3
    ): List<RankedLocalFileMatch> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val files = if (forceReindex || cachedFiles.isEmpty() || (now - lastIndexedAtMs) > CACHE_TTL_MS) {
            rebuildIndex(roomPdfs, studyFolderUris).also {
                cachedFiles = it
                lastIndexedAtMs = now
            }
        } else {
            cachedFiles
        }

        rankMatches(
            query = query,
            files = files,
            fileTypeHint = fileTypeHint,
            qualityModifiers = qualityModifiers,
            limit = limit
        )
    }

    suspend fun findBestLocalSongs(
        query: String,
        studyFolderUris: Set<String> = emptySet(),
        limit: Int = 3
    ): List<RankedLocalFileMatch> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val files = if (cachedFiles.isEmpty() || (now - lastIndexedAtMs) > CACHE_TTL_MS) {
            rebuildIndex(emptyList(), studyFolderUris).also {
                cachedFiles = it
                lastIndexedAtMs = now
            }
        } else {
            cachedFiles
        }
        val audioOnly = files.filter { it.category == LocalFileCategory.AUDIO }
        rankMatches(
            query = query,
            files = audioOnly,
            fileTypeHint = "AUDIO",
            qualityModifiers = emptyList(),
            limit = limit
        )
    }

    suspend fun refreshIndexNow(
        roomPdfs: List<PdfDocumentEntity> = emptyList(),
        studyFolderUris: Set<String> = emptySet()
    ): Int = withContext(Dispatchers.IO) {
        val indexed = rebuildIndex(roomPdfs, studyFolderUris)
        cachedFiles = indexed
        lastIndexedAtMs = System.currentTimeMillis()
        indexed.size
    }

    private fun rebuildIndex(
        roomPdfs: List<PdfDocumentEntity>,
        studyFolderUris: Set<String>
    ): List<IndexedLocalFile> {
        val results = LinkedHashMap<String, IndexedLocalFile>(128)

        // 1. Existing BUDS AI Room PDF index (instant, already SAF-granted)
        roomPdfs.forEach { entity ->
            if (results.size >= MAX_CACHED_FILES) return@forEach
            val ext = entity.fileName.substringAfterLast('.', "pdf").lowercase()
            results[entity.uriString] = IndexedLocalFile(
                uriString = entity.uriString,
                displayName = entity.fileName,
                normalizedName = entity.normalizedName.ifBlank { entity.fileName.lowercase() },
                extension = ext,
                parentFolder = entity.folderName.ifBlank { "Study Library" },
                sizeBytes = entity.sizeBytes,
                lastModifiedMs = entity.lastModified,
                category = categoryForExtension(ext),
                source = "SAF"
            )
        }

        // 2. User-granted SAF Study Folders (Downloads / Documents / custom folders)
        studyFolderUris.forEach { uriStr ->
            if (results.size >= MAX_CACHED_FILES) return@forEach
            runCatching {
                val root = DocumentFile.fromTreeUri(appContext, Uri.parse(uriStr)) ?: return@runCatching
                val rootName = root.name?.takeIf { it.isNotBlank() } ?: "Study Folder"
                walkSafDirectory(root, rootName, depth = 0, out = results)
            }
        }

        // 3. Android MediaStore (Play-safe scoped queries: Files + Audio + Video + Images)
        queryMediaStoreFiles(results)
        queryTypedMediaStore(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, LocalFileCategory.AUDIO, "Music", results)
        queryTypedMediaStore(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, LocalFileCategory.VIDEO, "Videos", results)
        queryTypedMediaStore(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, LocalFileCategory.IMAGE, "Pictures", results)

        // 4. Direct common folders ONLY when optional full storage access is active (e.g. via Shizuku)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        ) {
            scanDirectKnownFolders(results)
        }

        return results.values.toList()
    }

    private fun walkSafDirectory(
        dir: DocumentFile,
        folderName: String,
        depth: Int,
        out: MutableMap<String, IndexedLocalFile>
    ) {
        if (depth > 3 || out.size >= MAX_CACHED_FILES) return
        val children = runCatching { dir.listFiles() }.getOrDefault(emptyArray())
        for (child in children) {
            if (out.size >= MAX_CACHED_FILES) break
            if (child.isDirectory) {
                walkSafDirectory(child, child.name ?: folderName, depth + 1, out)
            } else {
                val name = child.name?.trim().orEmpty()
                if (name.isEmpty()) continue
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in SUPPORTED_EXTENSIONS) continue
                val uriStr = child.uri.toString()
                out[uriStr] = IndexedLocalFile(
                    uriString = uriStr,
                    displayName = name,
                    normalizedName = name.lowercase(),
                    extension = ext,
                    parentFolder = folderName,
                    sizeBytes = child.length(),
                    lastModifiedMs = child.lastModified(),
                    category = categoryForExtension(ext),
                    source = "SAF"
                )
            }
        }
    }

    private fun queryMediaStoreFiles(out: MutableMap<String, IndexedLocalFile>) {
        if (out.size >= MAX_CACHED_FILES) return
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Files.FileColumns.RELATIVE_PATH
            } else {
                MediaStore.Files.FileColumns.DISPLAY_NAME
            }
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"

        runCatching {
            appContext.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val pathIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                } else -1

                while (cursor.moveToNext() && out.size < MAX_CACHED_FILES) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    if (name.isEmpty()) continue
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext !in SUPPORTED_EXTENSIONS) continue

                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val uriStr = Uri.withAppendedPath(collection, id.toString()).toString()
                    if (uriStr in out) continue

                    val rawPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty().trim('/') else ""
                    val folder = rawPath.substringAfterLast('/').ifBlank { "Downloads" }
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    val modifiedMs = if (modIdx >= 0) cursor.getLong(modIdx) * 1000L else 0L

                    out[uriStr] = IndexedLocalFile(
                        uriString = uriStr,
                        displayName = name,
                        normalizedName = name.lowercase(),
                        extension = ext,
                        parentFolder = folder,
                        sizeBytes = size,
                        lastModifiedMs = modifiedMs,
                        category = categoryForExtension(ext),
                        source = "MEDIA_STORE"
                    )
                }
            }
        }
    }

    private fun queryTypedMediaStore(
        collection: Uri,
        defaultCategory: LocalFileCategory,
        defaultFolder: String,
        out: MutableMap<String, IndexedLocalFile>
    ) {
        if (out.size >= MAX_CACHED_FILES) return
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.MediaColumns.RELATIVE_PATH
            } else {
                MediaStore.MediaColumns.DISPLAY_NAME
            }
        )
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        runCatching {
            appContext.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val pathIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else -1

                var perTypeCount = 0
                while (cursor.moveToNext() && out.size < MAX_CACHED_FILES && perTypeCount < 220) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    if (name.isEmpty()) continue
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val uriStr = Uri.withAppendedPath(collection, id.toString()).toString()
                    if (uriStr in out) continue
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val rawPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty().trim('/') else ""
                    val folder = rawPath.substringAfterLast('/').ifBlank { defaultFolder }
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    val modifiedMs = if (modIdx >= 0) cursor.getLong(modIdx) * 1000L else 0L

                    out[uriStr] = IndexedLocalFile(
                        uriString = uriStr,
                        displayName = name,
                        normalizedName = name.lowercase(),
                        extension = ext,
                        parentFolder = folder,
                        sizeBytes = size,
                        lastModifiedMs = modifiedMs,
                        category = if (ext in SUPPORTED_EXTENSIONS) categoryForExtension(ext) else defaultCategory,
                        source = "MEDIA_STORE"
                    )
                    perTypeCount++
                }
            }
        }
    }

    private fun scanDirectKnownFolders(out: MutableMap<String, IndexedLocalFile>) {
        val extRoot = Environment.getExternalStorageDirectory() ?: return
        val folders = listOf(
            File(extRoot, "Download") to "Downloads",
            File(extRoot, "Documents") to "Documents",
            File(extRoot, "Music") to "Music",
            File(extRoot, "Movies") to "Movies",
            File(extRoot, "Pictures") to "Pictures",
            File(extRoot, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents") to "WhatsApp Documents",
            File(extRoot, "WhatsApp/Media/WhatsApp Documents") to "WhatsApp Documents",
            File(extRoot, "Telegram/Telegram Documents") to "Telegram Documents"
        )
        for ((dir, label) in folders) {
            if (!dir.exists() || !dir.isDirectory || out.size >= MAX_CACHED_FILES) continue
            walkDirectDir(dir, label, depth = 0, out = out)
        }
    }

    private fun walkDirectDir(
        dir: File,
        folderLabel: String,
        depth: Int,
        out: MutableMap<String, IndexedLocalFile>
    ) {
        if (depth > 2 || out.size >= MAX_CACHED_FILES) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= MAX_CACHED_FILES) break
            if (child.isDirectory) {
                walkDirectDir(child, child.name.ifBlank { folderLabel }, depth + 1, out)
            } else {
                val name = child.name.trim()
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in SUPPORTED_EXTENSIONS) continue
                val uriStr = Uri.fromFile(child).toString()
                if (out.values.any { it.displayName.equals(name, ignoreCase = true) && it.sizeBytes == child.length() }) {
                    continue
                }
                out[uriStr] = IndexedLocalFile(
                    uriString = uriStr,
                    displayName = name,
                    normalizedName = name.lowercase(),
                    extension = ext,
                    parentFolder = folderLabel,
                    sizeBytes = child.length(),
                    lastModifiedMs = child.lastModified(),
                    category = categoryForExtension(ext),
                    source = "DIRECT_STORAGE"
                )
            }
        }
    }

    fun openExternalFileViewer(file: IndexedLocalFile): Boolean =
        openFileInTargetApp(file, targetPackage = null, targetAppLabel = "").success

    /**
     * Opens [file] with proper MIME type and `FLAG_GRANT_READ_URI_PERMISSION`, explicitly
     * targeting [targetPackage] (e.g., Adobe Acrobat, VLC, MX Player, Google Files) when
     * installed, and falling back gracefully to Android's viewer/chooser if unavailable.
     */
    fun openFileInTargetApp(
        file: IndexedLocalFile,
        targetPackage: String? = null,
        targetAppLabel: String = ""
    ): ActionOutcome {
        val mime = mimeTypeForExtension(file.extension)
        val uri = Uri.parse(file.uriString)

        if (!targetPackage.isNullOrBlank()) {
            val targeted = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                setPackage(targetPackage)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val launchedTargeted = runCatching {
                appContext.startActivity(targeted)
                true
            }.getOrDefault(false)
            if (launchedTargeted) {
                val appLabel = targetAppLabel.ifBlank { targetPackage.substringAfterLast('.') }
                return ActionOutcome(true, "Opened ${file.displayName} in $appLabel.")
            }
        }

        // Graceful fallback to system default viewer / chooser
        val fallbackIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val launchedFallback = runCatching {
            appContext.startActivity(fallbackIntent)
            true
        }.getOrElse {
            runCatching {
                val chooser = Intent.createChooser(fallbackIntent, "Open ${file.displayName}").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
                true
            }.getOrDefault(false)
        }

        return if (launchedFallback) {
            val note = if (!targetPackage.isNullOrBlank()) {
                "$targetAppLabel was unavailable for this file, so opened with your default viewer."
            } else null
            ActionOutcome(true, "Opened ${file.displayName}.", limitationNote = note)
        } else {
            ActionOutcome(false, "No app found to open ${file.displayName}.")
        }
    }

    companion object {
        fun mimeTypeForExtension(extension: String): String = when (extension.lowercase()) {
            "pdf" -> "application/pdf"
            "docx", "doc" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "txt", "md" -> "text/plain"
            "mp3", "m4a", "wav", "aac", "ogg", "flac" -> "audio/*"
            "mp4", "mkv", "webm", "avi", "mov" -> "video/*"
            "jpg", "jpeg", "png", "webp", "heic" -> "image/*"
            "apk" -> "application/vnd.android.package-archive"
            "zip", "rar", "7z" -> "application/zip"
            else -> "*/*"
        }
        private const val CACHE_TTL_MS = 90_000L
        private const val MAX_CACHED_FILES = 900
        const val MIN_FUZZY_THRESHOLD = 0.60f

        private val SUPPORTED_EXTENSIONS = setOf(
            "pdf", "docx", "doc", "txt", "md",
            "mp3", "m4a", "wav", "aac", "ogg", "flac",
            "mp4", "mkv", "webm", "avi", "mov",
            "jpg", "jpeg", "png", "webp", "heic",
            "apk", "zip", "rar", "7z"
        )

        fun categoryForExtension(ext: String): LocalFileCategory = when (ext.lowercase()) {
            "pdf" -> LocalFileCategory.PDF
            "docx", "doc", "txt", "md" -> LocalFileCategory.DOC
            "mp3", "m4a", "wav", "aac", "ogg", "flac" -> LocalFileCategory.AUDIO
            "mp4", "mkv", "webm", "avi", "mov" -> LocalFileCategory.VIDEO
            "jpg", "jpeg", "png", "webp", "heic" -> LocalFileCategory.IMAGE
            "apk" -> LocalFileCategory.APK
            "zip", "rar", "7z" -> LocalFileCategory.ARCHIVE
            else -> LocalFileCategory.OTHER
        }

        fun formatFileSize(bytes: Long): String {
            return when {
                bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
                bytes >= 1_024L -> "${bytes / 1_024L} KB"
                bytes > 0L -> "$bytes B"
                else -> "Local file"
            }
        }

        /**
         * Multi-Factor Fuzzy Matching across cached local files:
         * Exact match > Prefix match > Substring match > Token overlap + Levenshtein fuzzy (>= 0.60),
         * with tie-breakers for requested extension (e.g. `.pdf`), quality modifiers, and recency.
         */
        fun rankMatches(
            query: String,
            files: List<IndexedLocalFile>,
            fileTypeHint: String = "",
            qualityModifiers: List<String> = emptyList(),
            limit: Int = 3
        ): List<RankedLocalFileMatch> {
            val cleanQuery = FuzzyPhoneticMatcher.applyPhoneticAndFuzzyRewrite(query.trim().lowercase())
                .ifBlank { query.trim().lowercase() }
            if (cleanQuery.isEmpty() || files.isEmpty()) return emptyList()

            val queryTokens = cleanQuery
                .split(Regex("[^a-z0-9\\u0900-\\u097F]+"))
                .filter { it.length >= 2 }
            val newestMs = files.maxOfOrNull { it.lastModifiedMs }?.coerceAtLeast(1L) ?: 1L
            val hintUpper = fileTypeHint.trim().uppercase()

            return files.mapNotNull { file ->
                val stem = file.normalizedName.substringBeforeLast('.')
                val stemClean = stem.replace(Regex("[_\\-.]+"), " ").replace(Regex("\\s+"), " ").trim()
                val fileTokens = stemClean.split(" ").filter { it.isNotEmpty() }

                val baseScore = when {
                    stemClean == cleanQuery || file.normalizedName == cleanQuery -> 1.00f
                    stemClean.startsWith(cleanQuery) -> 0.93f
                    stemClean.contains(cleanQuery) -> 0.87f
                    else -> {
                        val fullSim = FuzzyPhoneticMatcher.similarity(cleanQuery, stemClean)
                        val tokenSim = if (queryTokens.isNotEmpty() && fileTokens.isNotEmpty()) {
                            queryTokens.map { qt ->
                                fileTokens.maxOf { ft ->
                                    when {
                                        ft == qt -> 1.0f
                                        ft.startsWith(qt) || ft.contains(qt) -> 0.90f
                                        else -> FuzzyPhoneticMatcher.similarity(qt, ft)
                                    }
                                }
                            }.average().toFloat()
                        } else {
                            0f
                        }
                        maxOf(fullSim, tokenSim)
                    }
                }

                if (baseScore < MIN_FUZZY_THRESHOLD) return@mapNotNull null

                var adjusted = baseScore

                // Extension / file-type hint bonus
                val extensionMatches = when (hintUpper) {
                    "PDF" -> file.extension == "pdf"
                    "DOC" -> file.extension in setOf("pdf", "docx", "doc", "txt", "md")
                    "AUDIO" -> file.category == LocalFileCategory.AUDIO
                    "VIDEO" -> file.category == LocalFileCategory.VIDEO
                    "IMAGE" -> file.category == LocalFileCategory.IMAGE
                    "APK" -> file.category == LocalFileCategory.APK
                    "ARCHIVE", "ZIP" -> file.category == LocalFileCategory.ARCHIVE
                    else -> file.extension == "pdf"
                }
                if (extensionMatches) {
                    adjusted += if (hintUpper == "PDF" && file.extension == "pdf") 0.09f else 0.05f
                }

                // Quality modifiers ("notes", "chapter 1", "unit 3")
                qualityModifiers.forEach { mod ->
                    if (stemClean.contains(mod.lowercase())) {
                        adjusted += 0.05f
                    }
                }

                // Recency tie-breaker (up to +0.03f)
                if (file.lastModifiedMs > 0L) {
                    val recencyRatio = (file.lastModifiedMs.toDouble() / newestMs.toDouble()).toFloat().coerceIn(0f, 1f)
                    adjusted += recencyRatio * 0.03f
                }

                val matchPercent = (baseScore * 100f).toInt().coerceIn(60, 100)
                RankedLocalFileMatch(
                    file = file,
                    matchPercent = matchPercent,
                    rawScore = adjusted
                )
            }
                .sortedWith(
                    compareByDescending<RankedLocalFileMatch> { it.rawScore }
                        .thenByDescending { it.file.lastModifiedMs }
                )
                .take(limit)
        }
    }
}
