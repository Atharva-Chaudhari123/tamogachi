package com.example.tamogachi.agent.perception

import android.text.InputType
import com.example.tamogachi.agent.model.CompactElement
import com.example.tamogachi.agent.model.ElementBounds
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenElement
import com.example.tamogachi.agent.model.ScreenSnapshot

/**
 * Pure-Kotlin intermediate representation of a node extracted from Android's
 * AccessibilityNodeInfo tree. Separating extraction from filtering/formatting
 * keeps the core perception logic easy to unit-test on the JVM.
 */
data class RawNode<T>(
    val depth: Int,
    val className: String,
    val viewId: String?,
    val rawText: String?,
    val contentDescription: String?,
    val hintText: String?,
    val bounds: ElementBounds,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isFocused: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isEnabled: Boolean,
    val isVisibleToUser: Boolean,
    val isPassword: Boolean,
    val inputType: Int,
    val handle: T? = null
)

data class BuiltScreenSnapshot<T>(
    val snapshot: ScreenSnapshot,
    val compactHandles: Map<Int, T>
)

/**
 * Transforms raw traversed nodes into [ScreenSnapshot] (detailed + compact views),
 * enforcing password redaction and compact element filtering rules.
 */
object ScreenTreeBuilder {

    /**
     * Checks both `node.isPassword` and `InputType` password variations so we
     * never accidentally capture text from custom password fields.
     */
    fun isPasswordField(isPasswordFlag: Boolean, inputType: Int): Boolean {
        if (isPasswordFlag) return true
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputClass) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    fun <T> build(
        snapshotId: Long,
        timestampMs: Long,
        packageName: String?,
        windowTitle: String?,
        rawNodes: List<RawNode<T>>
    ): BuiltScreenSnapshot<T> {
        if (rawNodes.isEmpty()) {
            return BuiltScreenSnapshot(
                snapshot = ScreenSnapshot(
                    snapshotId = snapshotId,
                    timestampMs = timestampMs,
                    status = PerceptionStatus.EMPTY_SCREEN,
                    packageName = packageName,
                    windowTitle = windowTitle,
                    note = "Active window returned zero accessibility nodes."
                ),
                compactHandles = emptyMap()
            )
        }

        val hasMiniplayerContext = rawNodes.any { raw ->
            raw.isVisibleToUser && (
                raw.viewId?.endsWith("floaty_bar_controls_view") == true ||
                    raw.viewId?.endsWith("modern_miniplayer_close") == true ||
                    raw.viewId?.endsWith("floaty_bar_time_bar_view") == true ||
                    raw.contentDescription?.contains("minimised player", ignoreCase = true) == true ||
                    raw.contentDescription?.contains("minimized player", ignoreCase = true) == true
                )
        }

        val allElements = ArrayList<ScreenElement>(rawNodes.size)
        val compactElements = mutableListOf<CompactElement>()
        val compactHandles = mutableMapOf<Int, T>()

        for (raw in rawNodes) {
            val password = isPasswordField(raw.isPassword, raw.inputType)
            // Security guarantee: never store text from password fields.
            val safeText = if (password) null else raw.rawText?.takeIf { it.isNotBlank() }
            val safeDesc = raw.contentDescription?.takeIf { it.isNotBlank() }
            val safeHint = raw.hintText?.takeIf { it.isNotBlank() }
            val shortType = simplifyClassName(raw.className)

            val element = ScreenElement(
                depth = raw.depth,
                className = raw.className,
                shortType = shortType,
                viewId = raw.viewId,
                text = safeText,
                contentDescription = safeDesc,
                hintText = safeHint,
                bounds = raw.bounds,
                isClickable = raw.isClickable,
                isLongClickable = raw.isLongClickable,
                isEditable = raw.isEditable,
                isScrollable = raw.isScrollable,
                isFocused = raw.isFocused,
                isCheckable = raw.isCheckable,
                isChecked = raw.isChecked,
                isEnabled = raw.isEnabled,
                isVisibleToUser = raw.isVisibleToUser,
                isPassword = password
            )
            allElements.add(element)

            if (isUsefulForCompact(element)) {
                val index = compactElements.size
                val shortId = raw.viewId?.substringAfterLast('/')
                val label = pickCompactLabel(element, shortId, hasMiniplayerContext)
                compactElements.add(
                    CompactElement(
                        index = index,
                        shortType = shortType,
                        label = label,
                        viewIdShort = shortId,
                        bounds = element.bounds,
                        isClickable = element.isClickable,
                        isEditable = element.isEditable,
                        isScrollable = element.isScrollable,
                        isFocused = element.isFocused,
                        isCheckable = element.isCheckable,
                        isChecked = element.isChecked,
                        isEnabled = element.isEnabled,
                        isPassword = password
                    )
                )
                if (raw.handle != null) {
                    compactHandles[index] = raw.handle
                }
            }
        }

        val status = if (allElements.all { !it.isVisibleToUser }) {
            PerceptionStatus.EMPTY_SCREEN
        } else {
            PerceptionStatus.SUCCESS
        }

        val snapshot = ScreenSnapshot(
            snapshotId = snapshotId,
            timestampMs = timestampMs,
            status = status,
            packageName = packageName,
            windowTitle = windowTitle,
            allElements = allElements,
            compactElements = compactElements
        )

        return BuiltScreenSnapshot(
            snapshot = snapshot,
            compactHandles = compactHandles
        )
    }

    /**
     * Keeps only elements that are visible with non-empty bounds AND either convey
     * user-readable text/description or can be interacted with.
     */
    internal fun isUsefulForCompact(element: ScreenElement): Boolean {
        if (!element.isVisibleToUser || element.bounds.isEmpty) return false

        val hasLabel = !element.text.isNullOrBlank() ||
            !element.contentDescription.isNullOrBlank() ||
            (element.isEditable && !element.hintText.isNullOrBlank())

        val isInteractive = element.isClickable ||
            element.isLongClickable ||
            element.isEditable ||
            element.isScrollable ||
            element.isCheckable ||
            element.isPassword ||
            element.shortType.contains("SeekBar", ignoreCase = true) ||
            element.shortType.contains("Slider", ignoreCase = true)

        return hasLabel || isInteractive
    }

    private fun pickCompactLabel(
        element: ScreenElement,
        shortId: String?,
        hasMiniplayerContext: Boolean
    ): String? {
        if (element.isPassword) {
            // Never surface password field text; only show accessibility label or hint if helpful.
            return element.contentDescription ?: element.hintText
        }
        return when {
            !element.text.isNullOrBlank() && !element.contentDescription.isNullOrBlank() -> {
                if (element.text == element.contentDescription) {
                    element.text
                } else {
                    "${element.text} (${element.contentDescription})"
                }
            }
            !element.text.isNullOrBlank() -> element.text
            !element.contentDescription.isNullOrBlank() -> element.contentDescription
            !element.hintText.isNullOrBlank() -> "hint:${element.hintText}"
            shortId == "player_overlays" -> {
                val isMiniplayerOverlay = hasMiniplayerContext ||
                    (element.bounds.top >= 800 && element.bounds.height in 1..650)
                if (isMiniplayerOverlay) {
                    "Minimised player overlay (tapping expands video)"
                } else {
                    "Video player overlay (tap for controls)"
                }
            }
            shortId == "floaty_bar_controls_view" -> "Minimised player"
            else -> null
        }
    }

    internal fun simplifyClassName(className: String): String {
        if (className.isBlank()) return "View"
        return className.substringAfterLast('.')
    }
}

/**
 * Rich search hit pairing a matched [element] with an optional checkable toggle/switch on the same row.
 */
data class ScreenSearchMatch(
    val element: CompactElement,
    val score: Int,
    val pairedSwitch: CompactElement?
)

/**
 * Pure-Kotlin label matcher for semantic `click_text` and `find_on_screen` element targeting
 * across multi-window trees (including calendar dates, alarm times, and row-level switches).
 */
object ElementTextMatcher {

    private data class ParsedDateQuery(
        val day: Int,
        val monthAliases: List<String>,
        val year: Int?
    )

    private data class ParsedTimeQuery(
        val hour24Candidates: List<Int>,
        val hour12Candidates: List<Int>,
        val minute: Int,
        val explicitMeridiem: String?
    )

    private val MONTHS = listOf(
        listOf("january", "jan"),
        listOf("february", "feb"),
        listOf("march", "mar"),
        listOf("april", "apr"),
        listOf("may", "may"),
        listOf("june", "jun"),
        listOf("july", "jul"),
        listOf("august", "aug"),
        listOf("september", "sep", "sept"),
        listOf("october", "oct"),
        listOf("november", "nov"),
        listOf("december", "dec")
    )

    private val NUMERIC_DMY_REGEX = Regex("""^(\d{1,2})[/-](\d{1,2})(?:[/-](\d{2,4}))?$""")
    private val NUMERIC_YMD_REGEX = Regex("""^(\d{4})[/-](\d{1,2})[/-](\d{1,2})$""")
    private val TEXT_DM_REGEX = Regex("""(?:^|\b)(\d{1,2})(?:st|nd|rd|th)?\s+([a-z]{3,9})(?:\s+(\d{4}))?(?:\b|$)""")
    private val TEXT_MD_REGEX = Regex("""(?:^|\b)([a-z]{3,9})\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?(?:\b|$)""")
    private val TIME_QUERY_REGEX = Regex("""(?:^|\b)(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?(?:\b|$)""")

    private val PUNCT_SEPARATORS_REGEX = Regex("""[:\-_/•|,'"&()+\s]+""")

    private fun normalizeForMatch(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(PUNCT_SEPARATORS_REGEX, " ")
            .trim()

    fun findBestMatch(elements: List<CompactElement>, query: String): CompactElement? =
        findAllMatches(elements, query).firstOrNull()?.element

    fun findAllMatches(elements: List<CompactElement>, query: String): List<ScreenSearchMatch> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val qNorm = normalizeForMatch(q)
        val qTokens = qNorm.split(' ').filter { it.length >= 2 }
        val orderedTokenRegex = if (qTokens.size >= 2) {
            Regex("""\b""" + qTokens.joinToString(""".*\b""") { Regex.escape(it) } + """\b""")
        } else {
            null
        }
        val parsedDate = parseDateQuery(q)
        val parsedTime = if (parsedDate == null) parseTimeQuery(q) else null

        val hits = mutableListOf<ScreenSearchMatch>()
        for (el in elements) {
            if (el.isPassword || el.bounds.isEmpty) continue
            val labelLower = el.label?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: continue
            val labelNorm = normalizeForMatch(labelLower)

            val textScore = when {
                labelLower == q -> 120
                qNorm.isNotEmpty() && labelNorm == qNorm -> 115
                labelLower.startsWith(q) -> 75
                qNorm.length >= 3 && labelNorm.startsWith(qNorm) -> 70
                labelLower.contains(q) -> 45
                qNorm.length >= 3 && labelNorm.contains(qNorm) -> 42
                parsedDate != null && matchesCalendarLabel(labelLower, parsedDate) -> {
                    // Prefer individual calendar day cells ("Friday, 18 December 2026") over header summaries.
                    if (labelLower.contains("current selection")) 50 else 105
                }
                parsedTime != null && matchesTimeLabel(labelLower, parsedTime) -> 95
                orderedTokenRegex != null && orderedTokenRegex.containsMatchIn(labelNorm) -> 38
                labelLower.length >= 3 && q.contains(labelLower) -> 20
                else -> continue
            }

            var score = textScore
            // Crucial for autocomplete dropdowns: prefer non-editable suggestion rows over the already-focused EditText.
            if (!el.isEditable) score += 35
            if (el.isEditable && el.isFocused) score -= 60
            if (el.isClickable) score += 25
            if (el.isEnabled) score += 10 else score -= 25

            val pairedSwitch = findPairedToggle(el, elements)
            hits.add(ScreenSearchMatch(element = el, score = score, pairedSwitch = pairedSwitch))
        }

        return hits.sortedWith(
            compareByDescending<ScreenSearchMatch> { it.score }
                .thenBy { it.element.bounds.top }
                .thenBy { it.element.index }
        )
    }

    /**
     * Finds a toggle/checkbox/switch belonging to the same visual row as [target]
     * (either [target] itself or a checkable control centered in the same horizontal band).
     */
    fun findPairedToggle(target: CompactElement, elements: List<CompactElement>): CompactElement? {
        if (target.isCheckable) return target
        val bandHalfHeight = maxOf(target.bounds.height / 2, 70)
        return elements
            .filter { candidate ->
                candidate.isCheckable &&
                    !candidate.isPassword &&
                    !candidate.bounds.isEmpty &&
                    kotlin.math.abs(candidate.bounds.centerY - target.bounds.centerY) <= bandHalfHeight
            }
            .minByOrNull { kotlin.math.abs(it.bounds.centerY - target.bounds.centerY) }
    }

    private fun parseDateQuery(queryLower: String): ParsedDateQuery? {
        NUMERIC_DMY_REGEX.matchEntire(queryLower)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return null
            val monthNum = m.groupValues[2].toIntOrNull() ?: return null
            val rawYear = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()
            val year = rawYear?.let { if (it < 100) 2000 + it else it }
            val aliases = MONTHS.getOrNull(monthNum - 1) ?: return null
            if (day !in 1..31) return null
            return ParsedDateQuery(day, aliases, year)
        }
        NUMERIC_YMD_REGEX.matchEntire(queryLower)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return null
            val monthNum = m.groupValues[2].toIntOrNull() ?: return null
            val day = m.groupValues[3].toIntOrNull() ?: return null
            val aliases = MONTHS.getOrNull(monthNum - 1) ?: return null
            if (day !in 1..31) return null
            return ParsedDateQuery(day, aliases, year)
        }
        TEXT_DM_REGEX.find(queryLower)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val word = m.groupValues[2]
            val aliases = MONTHS.firstOrNull { word in it }
            if (day != null && day in 1..31 && aliases != null) {
                val year = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()
                return ParsedDateQuery(day, aliases, year)
            }
        }
        TEXT_MD_REGEX.find(queryLower)?.let { m ->
            val word = m.groupValues[1]
            val day = m.groupValues[2].toIntOrNull()
            val aliases = MONTHS.firstOrNull { word in it }
            if (day != null && day in 1..31 && aliases != null) {
                val year = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()
                return ParsedDateQuery(day, aliases, year)
            }
        }
        return null
    }

    private fun matchesCalendarLabel(labelLower: String, date: ParsedDateQuery): Boolean {
        val hasDay = Regex("""\b0?${date.day}\b""").containsMatchIn(labelLower)
        if (!hasDay) return false
        val hasMonth = date.monthAliases.any { alias ->
            Regex("""\b${Regex.escape(alias)}\b""").containsMatchIn(labelLower)
        }
        if (!hasMonth) return false
        if (date.year != null && Regex("""\b\d{4}\b""").containsMatchIn(labelLower)) {
            if (!Regex("""\b${date.year}\b""").containsMatchIn(labelLower)) return false
        }
        return true
    }

    private fun parseTimeQuery(queryLower: String): ParsedTimeQuery? {
        val cleaned = queryLower.replace("alarm", "").trim()
        val m = TIME_QUERY_REGEX.find(cleaned) ?: return null
        val hasColon = m.groupValues[2].isNotEmpty()
        val meridiemRaw = m.groupValues[3].replace(".", "")
        if (!hasColon && meridiemRaw.isEmpty()) return null

        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: 0
        if (h !in 0..23 || min !in 0..59) return null

        val hour12 = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        val hour24List = when (meridiemRaw) {
            "am" -> listOf(if (h == 12) 0 else h)
            "pm" -> listOf(if (h < 12) h + 12 else h, h)
            else -> if (h in 1..11) listOf(h, h + 12) else listOf(h)
        }.distinct()

        return ParsedTimeQuery(
            hour24Candidates = hour24List,
            hour12Candidates = listOf(hour12, h).distinct(),
            minute = min,
            explicitMeridiem = meridiemRaw.ifEmpty { null }
        )
    }

    private fun matchesTimeLabel(labelLower: String, time: ParsedTimeQuery): Boolean {
        if (time.explicitMeridiem == "am" && Regex("""\bpm\b""").containsMatchIn(labelLower)) return false
        if (time.explicitMeridiem == "pm" && Regex("""\bam\b""").containsMatchIn(labelLower)) return false

        val minStr = "%02d".format(time.minute)
        val hours = (time.hour24Candidates + time.hour12Candidates).distinct()

        for (hr in hours) {
            val hNoPad = hr.toString()
            val hPad = "%02d".format(hr)
            // Standard "06:00" / "6:00"
            if (Regex("""\b(?:$hPad|$hNoPad):$minStr\b""").containsMatchIn(labelLower)) {
                return true
            }
            // Samsung Clock TalkBack format: "06 05 ," or when :00 -> "06 , Thursday, 17 December"
            if (time.minute == 0) {
                if (Regex("""\b(?:$hPad|$hNoPad)\s*(?:am|pm)?\s*[,)]""").containsMatchIn(labelLower)) {
                    return true
                }
            } else {
                if (Regex("""\b(?:$hPad|$hNoPad)\s+$minStr\b""").containsMatchIn(labelLower)) {
                    return true
                }
            }
        }
        return false
    }
}
