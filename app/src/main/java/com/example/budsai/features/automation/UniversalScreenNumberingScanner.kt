package com.example.budsai.features.automation

import com.example.budsai.core.copilot.CoPilotOptionItem
import com.example.budsai.core.copilot.CoPilotOptionPayload
import com.example.budsai.core.copilot.ScreenBadgeRect
import kotlin.math.abs

/**
 * A single visible on-screen target selected for Set-of-Mark `1..6` numbering.
 */
data class NumberedScreenTarget(
    val number: Int,
    val label: String,
    val subtitle: String,
    val packageName: String,
    val bounds: ScreenBadgeRect,
    val isImageTile: Boolean,
    val safetyBlocked: Boolean,
    val safetyReason: String
) {
    fun toCoPilotOption(globalIndex: Int): CoPilotOptionItem = CoPilotOptionItem(
        globalIndex = globalIndex,
        id = "screen_${packageName}_${number}_${bounds.left}_${bounds.top}",
        title = label,
        subtitle = if (safetyBlocked) "Safety confirm required" else subtitle,
        badgeBounds = bounds,
        safetyBlocked = safetyBlocked,
        safetyReason = safetyReason,
        payload = CoPilotOptionPayload.ScreenNodePayload(
            nodeLabel = label,
            packageName = packageName,
            bounds = bounds,
            isImageTile = isImageTile
        )
    )
}

/**
 * Pure, JVM-testable Set-of-Mark visual target scanner for:
 * 1. **Chrome Image Search** (`chromeImageMode = true`): filters out tiny icons (< 120px),
 *    header chrome, and overlapping thumbnails, returning top 6 visible image tiles ordered
 *    naturally top-to-bottom, left-to-right.
 * 2. **Universal Any-App Numbering** (`chromeImageMode = false`): scans visible clickable
 *    cards, file rows (Google Files), videos (YouTube), products (Amazon/Flipkart), chats
 *    (WhatsApp), or settings rows, tagging every item with [SafetyGuardrailPolicy].
 */
object UniversalScreenNumberingScanner {

    const val CHROME_MIN_IMAGE_PX = 120
    const val GENERAL_MIN_CONTROL_PX = 44
    const val DEFAULT_MAX_BADGES = 6

    private val chromeNoiseLabels = setOf(
        "google", "search", "sign in", "all", "images", "videos", "news", "shopping",
        "more", "tools", "safesearch", "filters", "back", "forward", "home", "tabs",
        "switch or close tabs", "more options", "customize and control google chrome",
        "voice search", "google lens", "lens", "close", "menu"
    )

    fun scanVisibleTargets(
        nodes: List<UiNodeSnapshot>,
        packageName: String,
        chromeImageMode: Boolean = false,
        maxItems: Int = DEFAULT_MAX_BADGES,
        topSafeMarginPx: Int = 110
    ): List<NumberedScreenTarget> {
        if (nodes.isEmpty()) return emptyList()

        val candidates = if (chromeImageMode) {
            filterChromeImageTiles(nodes, topSafeMarginPx)
        } else {
            filterUniversalClickableItems(nodes, topSafeMarginPx)
        }

        val deduplicated = deduplicateOverlapping(candidates)
            .sortedWith(compareBy<UiNodeSnapshot>({ it.boundsTop / 90 }, { it.boundsLeft }))
            .take(maxItems.coerceIn(1, 6))

        return deduplicated.mapIndexed { idx, node ->
            val label = buildReadableLabel(node, idx + 1, chromeImageMode)
            val safety = SafetyGuardrailPolicy.inspectTarget(
                targetLabel = "${node.text} ${node.contentDescription} ${node.hintText}",
                activePackage = packageName
            )
            val rect = ScreenBadgeRect(
                left = node.boundsLeft,
                top = node.boundsTop,
                right = node.boundsRight,
                bottom = node.boundsBottom
            )
            NumberedScreenTarget(
                number = idx + 1,
                label = label,
                subtitle = if (chromeImageMode) "Image #${idx + 1}" else extractShortSubtitle(node),
                packageName = packageName,
                bounds = rect,
                isImageTile = chromeImageMode,
                safetyBlocked = safety.isBlocked,
                safetyReason = safety.reason
            )
        }
    }

    /**
     * Finds the largest visible full-resolution image preview node in Chrome after clicking a tile.
     */
    fun findLargestChromePreviewNode(
        nodes: List<UiNodeSnapshot>,
        minSizePx: Int = 220
    ): UiNodeSnapshot? {
        return nodes
            .filter { node ->
                node.isVisibleToUser &&
                    node.widthPx >= minSizePx &&
                    node.heightPx >= minSizePx &&
                    (node.className.contains("Image", ignoreCase = true) ||
                        node.contentDescription.isNotBlank() ||
                        node.isClickable)
            }
            .maxByOrNull { it.widthPx.toLong() * it.heightPx.toLong() }
    }

    private fun filterChromeImageTiles(
        nodes: List<UiNodeSnapshot>,
        topSafeMarginPx: Int
    ): List<UiNodeSnapshot> {
        return nodes.filter { node ->
            if (!node.isVisibleToUser) return@filter false
            if (node.widthPx < CHROME_MIN_IMAGE_PX || node.heightPx < CHROME_MIN_IMAGE_PX) return@filter false
            if (node.boundsTop < topSafeMarginPx) return@filter false

            val labelLower = node.combinedLabel.lowercase()
            if (labelLower in chromeNoiseLabels) return@filter false

            val looksLikeImage = node.className.contains("Image", ignoreCase = true) ||
                node.className.contains("View", ignoreCase = true)
            val reasonableTile = node.widthPx <= 1_100 && node.heightPx <= 1_400
            looksLikeImage && reasonableTile && (node.isClickable || node.className.contains("Image", ignoreCase = true))
        }
    }

    private fun filterUniversalClickableItems(
        nodes: List<UiNodeSnapshot>,
        topSafeMarginPx: Int
    ): List<UiNodeSnapshot> {
        return nodes.filter { node ->
            if (!node.isVisibleToUser) return@filter false
            if (!node.isClickable) return@filter false
            if (node.widthPx < GENERAL_MIN_CONTROL_PX || node.heightPx < GENERAL_MIN_CONTROL_PX) return@filter false
            if (node.boundsTop < topSafeMarginPx) return@filter false

            val label = node.combinedLabel
            val resLower = node.viewIdResourceName.lowercase()
            if (resLower.contains("navigation_bar") || resLower.contains("status_bar")) return@filter false
            label.length >= 2 || node.className.contains("Image", ignoreCase = true)
        }
    }

    private fun deduplicateOverlapping(nodes: List<UiNodeSnapshot>): List<UiNodeSnapshot> {
        val kept = mutableListOf<UiNodeSnapshot>()
        val seenLabels = HashSet<String>()
        for (node in nodes) {
            val normLabel = node.combinedLabel.lowercase().take(48)
            val overlapsExisting = kept.any { existing ->
                val dx = abs(existing.centerX - node.centerX)
                val dy = abs(existing.centerY - node.centerY)
                dx < 48f && dy < 48f
            }
            if (overlapsExisting) continue
            if (normLabel.isNotEmpty() && !seenLabels.add(normLabel)) continue
            kept += node
        }
        return kept
    }

    private fun buildReadableLabel(
        node: UiNodeSnapshot,
        number: Int,
        chromeImageMode: Boolean
    ): String {
        val raw = node.combinedLabel.replace(Regex("\\s+"), " ").trim()
        return when {
            raw.isNotBlank() -> raw.take(64)
            chromeImageMode -> "Image $number"
            else -> "Item $number"
        }
    }

    private fun extractShortSubtitle(node: UiNodeSnapshot): String {
        val secondary = node.contentDescription.trim()
        return if (secondary.isNotBlank() && secondary != node.text.trim()) {
            secondary.take(36)
        } else {
            ""
        }
    }
}
