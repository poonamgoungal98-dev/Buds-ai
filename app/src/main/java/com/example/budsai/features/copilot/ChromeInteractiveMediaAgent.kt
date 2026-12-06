package com.example.budsai.features.copilot

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.copilot.CoPilotOptionItem
import com.example.budsai.core.copilot.CoPilotOptionPayload
import com.example.budsai.core.copilot.ScreenBadgeRect
import com.example.budsai.features.media.ActionOutcome
import com.example.budsai.services.BudsAccessibilityAgentService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ChromeSearchIntent(
    val query: String,
    val isImageSearch: Boolean,
    val autoDownloadFlowHint: Boolean = false
)

enum class WallpaperTarget(val label: String) {
    HOME("Home Screen"),
    LOCK("Lock Screen"),
    BOTH("Home & Lock Screen")
}

data class ChromeDownloadResult(
    val success: Boolean,
    val message: String,
    val downloadedUri: String? = null,
    val downloadedName: String? = null,
    val followUpOptions: List<CoPilotOptionItem> = emptyList()
)

/**
 * Headless Chrome Visual Image & Web Interactive Co-Pilot.
 *
 * Supports:
 * - Launching Chrome directly to Google Image Search (`tbm=isch`) or Web Search without opening `MainActivity`.
 * - High-Res Image Download Pipeline: click tile -> wait 900ms for full-res preview -> 850ms long-press
 *   -> fuzzy-match multilingual download menu -> handle `"Download file again?"` dialog -> track new
 *   file in `MediaStore.Downloads`/`Images` -> offer Open / WhatsApp Share / Wallpaper follow-ups.
 * - Flexible `"Ya Kuch Bhi"` actions: `"Options batao"`, `"Share karo"`, `"Copy image"`,
 *   `"New tab mein kholo"`, `"Wallpaper lagao"` (Home/Lock/Both), and `"WhatsApp par X ko bhejo"`.
 */
class ChromeInteractiveMediaAgent(
    context: Context,
    private val workingContextMemory: WorkingContextMemory
) {
    private val appContext = context.applicationContext

    fun launchChromeSearch(intentSpec: ChromeSearchIntent): ActionOutcome {
        val encoded = URLEncoder.encode(intentSpec.query.trim(), StandardCharsets.UTF_8.name())
        val url = if (intentSpec.isImageSearch) {
            "https://www.google.com/search?tbm=isch&q=$encoded"
        } else {
            "https://www.google.com/search?q=$encoded"
        }
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage(CHROME_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchedChrome = runCatching {
            appContext.startActivity(viewIntent)
            true
        }.getOrDefault(false)

        if (launchedChrome) {
            workingContextMemory.recordAppInteraction(CHROME_PACKAGE, "Chrome")
            workingContextMemory.recordSearchQuery(intentSpec.query)
            return ActionOutcome(
                true,
                if (intentSpec.isImageSearch) "Opened Chrome image search for ${intentSpec.query}."
                else "Opened Chrome search for ${intentSpec.query}."
            )
        }

        // Graceful fallback to default browser if Chrome isn't installed
        val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchedFallback = runCatching {
            appContext.startActivity(fallback)
            true
        }.getOrDefault(false)
        return if (launchedFallback) {
            workingContextMemory.recordSearchQuery(intentSpec.query)
            ActionOutcome(true, "Opened browser search for ${intentSpec.query}.")
        } else {
            ActionOutcome(false, "Could not launch Chrome or a web browser.")
        }
    }

    /**
     * High-Res Image Download Pipeline:
     * 1. Tap selected tile `#N` and wait ~900ms for full-resolution preview.
     * 2. Perform 850ms long-press at preview center to open Chrome context menu.
     * 3. Fuzzy-match multilingual `"Download image"` menu item and click it.
     * 4. Auto-handle `"Download file again?"` dialog if it appears within 1.5s.
     * 5. Record newly saved image URI in [WorkingContextMemory] and return post-download follow-ups.
     */
    suspend fun downloadSelectedImage(
        tileBounds: ScreenBadgeRect,
        tileLabel: String
    ): ChromeDownloadResult {
        if (!BudsAccessibilityAgentService.isConnected()) {
            return ChromeDownloadResult(
                success = false,
                message = "In-App Accessibility Agent is OFF — enable it in Control Center to download images from Chrome."
            )
        }

        val beforeDownloadMs = System.currentTimeMillis() - 1_500L

        // Step 1: Click selected image tile first to load full-resolution preview (not thumbnail)
        BudsAccessibilityAgentService.clearSetOfMarkBadges()
        val tappedTile = BudsAccessibilityAgentService.executeAction { exec ->
            exec.tapAtCoordinates(tileBounds.centerX, tileBounds.centerY, tileLabel)
        }
        if (!tappedTile.success) {
            return ChromeDownloadResult(false, "Could not select $tileLabel on Chrome.")
        }
        delay(900L)

        // Step 2: Locate full-res preview center and perform 850ms long-press
        val previewCenter = BudsAccessibilityAgentService.runWithExecutor { it.findLargestChromePreviewCenter() }
            ?: (tileBounds.centerX to tileBounds.centerY)

        val longPressed = BudsAccessibilityAgentService.executeAction { exec ->
            exec.longPressAtCoordinates(previewCenter.first, previewCenter.second, durationMs = 850L)
        }
        if (!longPressed.success) {
            return ChromeDownloadResult(false, "Could not open Chrome image menu via long-press.")
        }
        delay(550L)

        // Step 3: Fuzzy-match multilingual Download menu text
        val menuLabels = BudsAccessibilityAgentService.runWithExecutor { it.extractVisibleMenuLabels() }.orEmpty()
        val downloadItem = matchChromeDownloadMenuItem(menuLabels)
            ?: return ChromeDownloadResult(
                success = false,
                message = "Could not find 'Download image' in Chrome's menu. Try saying 'Options batao'."
            )

        val clickedDownload = BudsAccessibilityAgentService.executeAction { exec ->
            exec.clickByText(downloadItem, allowConfirmedSensitive = false)
        }
        if (!clickedDownload.success) {
            return ChromeDownloadResult(false, "Failed to tap '$downloadItem' in Chrome.")
        }

        // Step 4: Auto-handle Chrome's "Download file again?" dialog within 1.5s
        delay(950L)
        val dialogLabels = BudsAccessibilityAgentService.runWithExecutor { it.extractVisibleMenuLabels() }.orEmpty()
        matchDownloadAgainConfirmButton(dialogLabels)?.let { confirmBtn ->
            BudsAccessibilityAgentService.executeAction { exec ->
                exec.clickByText(confirmBtn, allowConfirmedSensitive = false)
            }
            delay(600L)
        }

        // Step 5: Locate newest image in MediaStore.Downloads / MediaStore.Images
        val newest = findNewestDownloadedImage(sinceMs = beforeDownloadMs)
        if (newest != null) {
            workingContextMemory.recordDownloadedImage(newest.first, newest.second)
        }

        val followUps = buildPostDownloadFollowUpOptions(newest?.first.orEmpty())
        val spoken = if (newest != null) {
            "Image download ho gayi hai (${newest.second}). Kya ise kholna hai, WhatsApp par bhejna hai, ya wallpaper lagana hai? Option 1, 2, 3, ya Cancel bolein."
        } else {
            "Chrome mein image download start ho gaya hai. Kya aap ise kholna, WhatsApp par bhejna, ya wallpaper lagana chahte hain?"
        }

        return ChromeDownloadResult(
            success = true,
            message = spoken,
            downloadedUri = newest?.first,
            downloadedName = newest?.second,
            followUpOptions = followUps
        )
    }

    /**
     * `"Options batao"`: Long-presses the preview/item and reads real visible Chrome menu options aloud.
     */
    suspend fun inspectChromeMenuOptions(targetBounds: ScreenBadgeRect): ActionOutcome {
        if (!BudsAccessibilityAgentService.isConnected()) {
            return ActionOutcome(false, "Enable Accessibility Agent to inspect Chrome options.")
        }
        BudsAccessibilityAgentService.executeAction { exec ->
            exec.longPressAtCoordinates(targetBounds.centerX, targetBounds.centerY, durationMs = 850L)
        }
        delay(550L)
        val labels = BudsAccessibilityAgentService.runWithExecutor { it.extractVisibleMenuLabels() }.orEmpty()
        return if (labels.isNotEmpty()) {
            val top = labels.take(6).joinToString(", ")
            ActionOutcome(true, "Chrome menu mein ye options hain: $top. Kaunsa option click karun?")
        } else {
            ActionOutcome(false, "Chrome context menu options could not be read.")
        }
    }

    /**
     * Performs context actions (`"Share image"`, `"Copy image"`, `"Open image in new tab"`) on a Chrome item.
     */
    suspend fun performChromeContextAction(
        targetBounds: ScreenBadgeRect,
        preferredMenuKeywords: List<String>,
        actionName: String
    ): ActionOutcome {
        if (!BudsAccessibilityAgentService.isConnected()) {
            return ActionOutcome(false, "Enable Accessibility Agent to perform $actionName in Chrome.")
        }
        BudsAccessibilityAgentService.executeAction { exec ->
            exec.longPressAtCoordinates(targetBounds.centerX, targetBounds.centerY, durationMs = 850L)
        }
        delay(550L)
        val labels = BudsAccessibilityAgentService.runWithExecutor { it.extractVisibleMenuLabels() }.orEmpty()
        val matched = matchMenuByKeywords(labels, preferredMenuKeywords)
            ?: return ActionOutcome(false, "Could not find '$actionName' in Chrome menu.")
        return BudsAccessibilityAgentService.executeAction { it.clickByText(matched) }
    }

    fun openDownloadedImage(uriString: String): ActionOutcome {
        if (uriString.isBlank()) return ActionOutcome(false, "No recently downloaded image found.")
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriString), "image/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val ok = runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
        return if (ok) ActionOutcome(true, "Opened downloaded image.") else ActionOutcome(false, "Could not open downloaded image.")
    }

    /**
     * Opens WhatsApp share screen with the downloaded image attached — stops before Send
     * so user keeps mandatory confirmation control.
     */
    fun shareImageToWhatsAppGuided(uriString: String, contactHint: String = ""): ActionOutcome {
        if (uriString.isBlank()) return ActionOutcome(false, "No downloaded image available to share.")
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString))
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val ok = runCatching {
            appContext.startActivity(shareIntent)
            true
        }.getOrElse {
            runCatching {
                val chooser = Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "image/*"
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Share image"
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                appContext.startActivity(chooser)
                true
            }.getOrDefault(false)
        }
        return if (ok) {
            val contactPart = if (contactHint.isNotBlank()) " for $contactHint" else ""
            ActionOutcome(
                true,
                "Opened WhatsApp image share$contactPart. Select chat and confirm before tapping Send."
            )
        } else {
            ActionOutcome(false, "Could not open WhatsApp to share the image.")
        }
    }

    suspend fun setWallpaperFromUri(
        uriString: String,
        target: WallpaperTarget
    ): ActionOutcome = withContext(Dispatchers.IO) {
        if (uriString.isBlank()) {
            return@withContext ActionOutcome(false, "No downloaded image found to set as wallpaper.")
        }
        runCatching {
            val wm = WallpaperManager.getInstance(appContext)
            val bitmap = appContext.contentResolver.openInputStream(Uri.parse(uriString))?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: return@withContext ActionOutcome(false, "Could not read image data for wallpaper.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val flags = when (target) {
                    WallpaperTarget.HOME -> WallpaperManager.FLAG_SYSTEM
                    WallpaperTarget.LOCK -> WallpaperManager.FLAG_LOCK
                    WallpaperTarget.BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
                }
                wm.setBitmap(bitmap, null, true, flags)
            } else {
                wm.setBitmap(bitmap)
            }
            bitmap.recycle()
            ActionOutcome(true, "Wallpaper set on ${target.label}.")
        }.getOrElse { err ->
            ActionOutcome(false, "Could not apply wallpaper: ${err.localizedMessage ?: "Permission denied"}.")
        }
    }

    private suspend fun findNewestDownloadedImage(sinceMs: Long): Pair<String, String>? = withContext(Dispatchers.IO) {
        val collections = buildList {
            add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            }
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED
        )
        var newest: Triple<String, String, Long>? = null
        val sinceSec = sinceMs / 1000L

        for (uri in collections) {
            runCatching {
                appContext.contentResolver.query(
                    uri,
                    projection,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val dateIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                    var checked = 0
                    while (cursor.moveToNext() && checked < 5) {
                        checked++
                        val addedSec = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else "downloaded_image.jpg"
                        val lower = name.lowercase()
                        val isImage = lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                            lower.endsWith(".png") || lower.endsWith(".webp") || uri == MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        if (!isImage) continue
                        if (addedSec >= sinceSec || newest == null) {
                            val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                            val itemUri = Uri.withAppendedPath(uri, id.toString()).toString()
                            if (newest == null || addedSec > newest!!.third) {
                                newest = Triple(itemUri, name, addedSec)
                            }
                        }
                    }
                }
            }
        }
        newest?.let { it.first to it.second }
    }

    companion object {
        const val CHROME_PACKAGE = "com.android.chrome"

        private val DOWNLOAD_MENU_KEYWORDS = listOf(
            "download image",
            "save image",
            "download link",
            "download",
            "इमेज डाउनलोड करें",
            "फोटो डाउनलोड करें",
            "चित्र डाउनलोड करें",
            "डाउनलोड करें"
        )

        private val DOWNLOAD_AGAIN_KEYWORDS = listOf(
            "download again",
            "download",
            "फिर से डाउनलोड करें",
            "डाउनलोड"
        )

        val SHARE_MENU_KEYWORDS = listOf("share image", "share", "शेयर करें", "शेयर")
        val COPY_MENU_KEYWORDS = listOf("copy image", "copy link", "copy", "कॉपी करें", "कॉपी")
        val NEW_TAB_MENU_KEYWORDS = listOf("open image in new tab", "open in new tab", "नए टैब में खोलें")

        /**
         * Parses Chrome search / image-search intents:
         * - `"Chrome par sunset image search karo"`
         * - `"Chrome par cat image search kare phir download kare"`
         * - `"Chrome par BSc zoology syllabus search karo"`
         */
        fun parseChromeIntent(rawUtterance: String): ChromeSearchIntent? {
            val trimmed = rawUtterance.trim()
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase().replace(Regex("\\s+"), " ")
            if (!lower.contains("chrome") && !lower.contains("क्रोम")) return null

            val isSearch = lower.contains("search") || lower.contains("khoj") || lower.contains("dhund") ||
                lower.contains("dikhao") || lower.contains("image") || lower.contains("photo") ||
                lower.contains("picture") || lower.contains("pic") || lower.contains("download")
            if (!isSearch) return null

            val isImage = lower.contains("image") || lower.contains("images") || lower.contains("photo") ||
                lower.contains("photos") || lower.contains("picture") || lower.contains("wallpaper") ||
                lower.contains("फोटो") || lower.contains("इमेज")
            val autoDownload = lower.contains("download") || lower.contains("डाउनलोड")

            val cleanedQuery = lower
                .replace(Regex("""\b(chrome|क्रोम|par|pe|mein|me|on|in|image|images|photo|photos|picture|pic|search|karo|kare|karen|kar|do|phir|fir|aur|then|and|download|save|please|dikhao|show|find|for)\b"""), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            if (cleanedQuery.isEmpty()) return null
            return ChromeSearchIntent(
                query = cleanedQuery,
                isImageSearch = isImage,
                autoDownloadFlowHint = autoDownload
            )
        }

        /**
         * Multilingual fuzzy matcher for Chrome's context menu `"Download image"` entry.
         */
        fun matchChromeDownloadMenuItem(visibleMenuLabels: List<String>): String? =
            matchMenuByKeywords(visibleMenuLabels, DOWNLOAD_MENU_KEYWORDS)

        /**
         * Detects the confirm button inside Chrome's `"Download file again?"` dialog.
         */
        fun matchDownloadAgainConfirmButton(visibleLabels: List<String>): String? {
            val hasAgainPrompt = visibleLabels.any { lbl ->
                val l = lbl.lowercase()
                l.contains("download file again") || l.contains("download again") || l.contains("फिर से डाउनलोड")
            }
            if (!hasAgainPrompt) return null
            return matchMenuByKeywords(
                visibleLabels.filterNot { it.lowercase().contains("download file again") || it.lowercase().contains("cancel") },
                DOWNLOAD_AGAIN_KEYWORDS
            )
        }

        fun matchMenuByKeywords(visibleLabels: List<String>, keywords: List<String>): String? {
            for (kw in keywords) {
                visibleLabels.firstOrNull { it.trim().equals(kw, ignoreCase = true) }?.let { return it }
            }
            for (kw in keywords) {
                visibleLabels.firstOrNull { it.lowercase().contains(kw) }?.let { return it }
            }
            return null
        }

        fun buildPostDownloadFollowUpOptions(imageUri: String): List<CoPilotOptionItem> = listOf(
            CoPilotOptionItem(
                globalIndex = 0,
                id = "post_dl_open",
                title = "Open Image",
                subtitle = "View in Gallery",
                payload = CoPilotOptionPayload.ActionPayload("OPEN_DOWNLOADED_IMAGE", imageUri)
            ),
            CoPilotOptionItem(
                globalIndex = 1,
                id = "post_dl_whatsapp",
                title = "Share on WhatsApp",
                subtitle = "Guided send with confirmation",
                payload = CoPilotOptionPayload.ActionPayload("SHARE_WHATSAPP_IMAGE", imageUri)
            ),
            CoPilotOptionItem(
                globalIndex = 2,
                id = "post_dl_wallpaper",
                title = "Set as Wallpaper",
                subtitle = "Home / Lock / Both",
                payload = CoPilotOptionPayload.ActionPayload("SET_WALLPAPER_ASK", imageUri)
            )
        )

        fun buildWallpaperTargetOptions(imageUri: String): List<CoPilotOptionItem> = listOf(
            CoPilotOptionItem(
                globalIndex = 0,
                id = "wp_home",
                title = "Home Screen",
                payload = CoPilotOptionPayload.ActionPayload("WALLPAPER_HOME", imageUri)
            ),
            CoPilotOptionItem(
                globalIndex = 1,
                id = "wp_lock",
                title = "Lock Screen",
                payload = CoPilotOptionPayload.ActionPayload("WALLPAPER_LOCK", imageUri)
            ),
            CoPilotOptionItem(
                globalIndex = 2,
                id = "wp_both",
                title = "Both (Home & Lock)",
                payload = CoPilotOptionPayload.ActionPayload("WALLPAPER_BOTH", imageUri)
            )
        )
    }
}
