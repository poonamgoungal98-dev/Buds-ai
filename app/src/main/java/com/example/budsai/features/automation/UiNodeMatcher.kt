package com.example.budsai.features.automation

import com.example.budsai.core.command.FuzzyPhoneticMatcher

/**
 * Pure, framework-independent snapshot of a UI node from the active Android window.
 * Keeps matching & screen-summary logic fast, deterministic, and 100% unit-testable on the JVM.
 */
data class UiNodeSnapshot(
    val id: Int,
    val text: String = "",
    val contentDescription: String = "",
    val hintText: String = "",
    val className: String = "",
    val viewIdResourceName: String = "",
    val isClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isFocused: Boolean = false,
    val isVisibleToUser: Boolean = true,
    val centerX: Float = 0f,
    val centerY: Float = 0f,
    val boundsLeft: Int = 0,
    val boundsTop: Int = 0,
    val boundsRight: Int = 0,
    val boundsBottom: Int = 0
) {
    val widthPx: Int get() = (boundsRight - boundsLeft).coerceAtLeast(0)
    val heightPx: Int get() = (boundsBottom - boundsTop).coerceAtLeast(0)
    val combinedLabel: String
        get() = listOf(text, contentDescription, hintText)
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
}

data class ScoredUiNodeMatch(
    val node: UiNodeSnapshot,
    val score: Float,
    val matchedText: String
)

object UiNodeMatcher {

    const val MIN_CLICK_MATCH_SCORE = 0.62f

    private val sendButtonKeywords = setOf(
        "send", "bhejo", "send message", "send sms", "submit"
    )

    private val searchFieldKeywords = setOf(
        "search", "find", "khojo", "dhoondo", "query", "type a message", "message"
    )

    /**
     * Finds the best fuzzy match for a spoken button/text label inside the active window's nodes.
     * Prefers exact matches, clickable nodes, and high token/Levenshtein similarity.
     */
    fun findBestClickableMatch(
        query: String,
        nodes: List<UiNodeSnapshot>
    ): ScoredUiNodeMatch? {
        val cleanQuery = FuzzyPhoneticMatcher.applyPhoneticAndFuzzyRewrite(query.trim().lowercase())
            .ifBlank { query.trim().lowercase() }
        if (cleanQuery.isEmpty() || nodes.isEmpty()) return null

        val queryTokens = cleanQuery.split(Regex("\\s+")).filter { it.length >= 2 }

        var best: ScoredUiNodeMatch? = null
        for (node in nodes) {
            if (!node.isVisibleToUser) continue
            val labels = listOf(node.text, node.contentDescription, node.hintText)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (labels.isEmpty()) continue

            for (rawLabel in labels) {
                val label = rawLabel.lowercase()
                val baseScore = when {
                    label == cleanQuery -> 1.0f
                    label.startsWith(cleanQuery) -> 0.93f
                    label.contains(cleanQuery) -> 0.87f
                    cleanQuery.contains(label) && label.length >= 3 -> 0.80f
                    else -> {
                        val fullSim = FuzzyPhoneticMatcher.similarity(cleanQuery, label)
                        val labelTokens = label.split(Regex("[\\s,._-]+")).filter { it.isNotEmpty() }
                        val tokenSim = if (queryTokens.isNotEmpty() && labelTokens.isNotEmpty()) {
                            queryTokens.map { qt ->
                                labelTokens.maxOf { lt -> FuzzyPhoneticMatcher.similarity(qt, lt) }
                            }.average().toFloat() * 0.92f
                        } else {
                            0f
                        }
                        maxOf(fullSim, tokenSim)
                    }
                }

                // Slight preference for natively clickable targets & concise UI labels
                val clickableBonus = if (node.isClickable) 0.05f else 0f
                val lengthPenalty = if (label.length > 60) 0.06f else 0f
                val finalScore = (baseScore + clickableBonus - lengthPenalty).coerceIn(0f, 1.05f)

                if (finalScore >= MIN_CLICK_MATCH_SCORE && (best == null || finalScore > best.score)) {
                    best = ScoredUiNodeMatch(
                        node = node,
                        score = finalScore.coerceAtMost(1f),
                        matchedText = rawLabel
                    )
                }
            }
        }
        return best
    }

    /**
     * Selects the best text input field in the current window:
     * 1. Currently focused editable field
     * 2. Search/Message-hinted editable field when [preferSearchField] is true
     * 3. First visible editable EditText node
     */
    fun findBestEditableNode(
        nodes: List<UiNodeSnapshot>,
        preferSearchField: Boolean = false
    ): UiNodeSnapshot? {
        val editableNodes = nodes.filter { node ->
            node.isVisibleToUser && (
                node.isEditable ||
                    node.className.endsWith("EditText", ignoreCase = true) ||
                    node.className.contains("AutoCompleteTextView", ignoreCase = true)
                )
        }
        if (editableNodes.isEmpty()) return null

        editableNodes.firstOrNull { it.isFocused }?.let { return it }

        if (preferSearchField) {
            editableNodes.firstOrNull { node ->
                val combined = "${node.hintText} ${node.contentDescription} ${node.viewIdResourceName}".lowercase()
                searchFieldKeywords.any { combined.contains(it) }
            }?.let { return it }
        }

        return editableNodes.first()
    }

    /**
     * Locates a messaging app's Send button strictly for post-confirmation execution.
     */
    fun findSendButtonNode(nodes: List<UiNodeSnapshot>): UiNodeSnapshot? {
        val visible = nodes.filter { it.isVisibleToUser }
        // 1. Resource ID match (WhatsApp/Telegram/Messages)
        visible.firstOrNull { node ->
            val res = node.viewIdResourceName.lowercase()
            res.endsWith(":id/send") || res.contains("send_button") || res.contains("send_message")
        }?.let { return it }

        // 2. Content description / text match ("Send")
        return visible.firstOrNull { node ->
            val label = "${node.text} ${node.contentDescription}".trim().lowercase()
            label in sendButtonKeywords || sendButtonKeywords.any { label == it || label.startsWith("$it ") }
        }
    }

    /**
     * Builds a clean, deduplicated, TTS-friendly spoken summary of visible on-screen text
     * capped at [maxChars] so TTS never rambles endlessly.
     */
    fun summarizeScreenNodes(
        nodes: List<UiNodeSnapshot>,
        maxItems: Int = 12,
        maxChars: Int = 360
    ): String {
        val uniqueChunks = LinkedHashSet<String>()
        for (node in nodes) {
            if (!node.isVisibleToUser) continue
            val candidate = node.text.trim().ifEmpty { node.contentDescription.trim() }
            if (candidate.length < 2) continue
            if (candidate.length > 140) {
                uniqueChunks += candidate.take(137).trimEnd() + "..."
            } else {
                uniqueChunks += candidate
            }
            if (uniqueChunks.size >= maxItems) break
        }

        if (uniqueChunks.isEmpty()) return ""
        val joined = uniqueChunks.joinToString(". ")
        return if (joined.length > maxChars) {
            joined.take(maxChars - 3).trimEnd() + "..."
        } else {
            joined
        }
    }
}
