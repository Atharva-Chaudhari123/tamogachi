package com.example.tamogachi.agent.model

/**
 * Screen-coordinate bounding rectangle in pixels (matching Android's Rect in screen space).
 */
data class ElementBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val area: Long get() = width.toLong() * height.toLong()
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun toCompactString(): String = "[$left,$top,$right,$bottom]@($centerX,$centerY)"
}

/**
 * Outcome of a perception pass.
 */
enum class PerceptionStatus {
    SUCCESS,
    SERVICE_NOT_CONNECTED,
    NO_ACTIVE_WINDOW,
    EMPTY_SCREEN,
    ACCESS_BLOCKED
}

/**
 * Full structured representation of a single node in the Accessibility UI tree.
 *
 * Kept independent of android.view.accessibility.AccessibilityNodeInfo so the
 * reasoning/LLM layer and unit tests never depend on Android framework objects.
 */
data class ScreenElement(
    val depth: Int,
    val className: String,
    val shortType: String,
    val viewId: String?,
    val text: String?,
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
    val isPassword: Boolean
)

/**
 * Condensed representation of an actionable or informative UI element,
 * assigned a stable [index] within a single [ScreenSnapshot] for LLM selection
 * and `clickElementByIndex(index)` actions.
 */
data class CompactElement(
    val index: Int,
    val shortType: String,
    val label: String?,
    val viewIdShort: String?,
    val bounds: ElementBounds,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isFocused: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isEnabled: Boolean,
    val isPassword: Boolean
)

/**
 * Complete snapshot of what is currently visible on the phone screen.
 */
data class ScreenSnapshot(
    val snapshotId: Long,
    val timestampMs: Long,
    val status: PerceptionStatus,
    val packageName: String?,
    val windowTitle: String?,
    val note: String? = null,
    val allElements: List<ScreenElement> = emptyList(),
    val compactElements: List<CompactElement> = emptyList()
) {
    /**
     * LLM-friendly compact summary: only useful elements, with index + coordinates + key flags.
     */
    fun toCompactString(): String {
        val sb = StringBuilder()
        sb.appendLine(
            "STATUS=${status.name} | PKG=${packageName ?: "unknown"} | " +
                "WIN=${windowTitle ?: "none"} | COMPACT=${compactElements.size}/${allElements.size}"
        )
        if (!note.isNullOrBlank()) {
            sb.appendLine("NOTE: $note")
        }
        compactElements.forEach { el ->
            val flags = buildList {
                if (el.isClickable) add("click")
                if (el.isEditable) add("edit")
                if (el.isScrollable) add("scroll")
                if (el.isFocused) add("focused")
                if (el.isCheckable) add(if (el.isChecked) "checked" else "unchecked")
                if (!el.isEnabled) add("disabled")
                if (el.isPassword) add("password")
            }
            sb.append("[${el.index}] ${el.shortType}")
            if (!el.label.isNullOrBlank()) {
                sb.append(" \"${escapeInline(el.label)}\"")
            } else if (el.isPassword) {
                sb.append(" [PASSWORD]")
            }
            if (!el.viewIdShort.isNullOrBlank()) {
                sb.append(" #${el.viewIdShort}")
            }
            sb.append(" ${el.bounds.toCompactString()}")
            if (flags.isNotEmpty()) {
                sb.append(" {${flags.joinToString(",")}}")
            }
            sb.appendLine()
        }
        return sb.toString().trimEnd()
    }

    /**
     * Full detailed dump of every traversed node in the active window.
     */
    fun toDetailedString(): String {
        val sb = StringBuilder()
        sb.appendLine(
            "DETAILED SCREEN DUMP | id=$snapshotId | status=${status.name} | " +
                "pkg=${packageName ?: "unknown"} | window=${windowTitle ?: "none"} | " +
                "nodes=${allElements.size} | compact=${compactElements.size}"
        )
        if (!note.isNullOrBlank()) {
            sb.appendLine("note: $note")
        }
        allElements.forEachIndexed { idx, el ->
            val indent = "  ".repeat(el.depth.coerceAtMost(20))
            sb.append("$indent($idx) ${el.className}")
            if (!el.viewId.isNullOrBlank()) sb.append(" id=${el.viewId}")
            sb.append(" bounds=${el.bounds.toCompactString()}")
            if (el.isPassword) {
                sb.append(" text=[REDACTED_PASSWORD]")
            } else if (!el.text.isNullOrBlank()) {
                sb.append(" text=\"${escapeInline(el.text)}\"")
            }
            if (!el.contentDescription.isNullOrBlank()) {
                sb.append(" desc=\"${escapeInline(el.contentDescription)}\"")
            }
            if (!el.hintText.isNullOrBlank()) {
                sb.append(" hint=\"${escapeInline(el.hintText)}\"")
            }
            sb.append(
                " [click=${el.isClickable}, longClick=${el.isLongClickable}, " +
                    "edit=${el.isEditable}, scroll=${el.isScrollable}, " +
                    "focused=${el.isFocused}, checkable=${el.isCheckable}, " +
                    "checked=${el.isChecked}, enabled=${el.isEnabled}, " +
                    "visible=${el.isVisibleToUser}, password=${el.isPassword}]"
            )
            sb.appendLine()
        }
        return sb.toString().trimEnd()
    }

    private fun escapeInline(raw: String): String =
        raw.replace("\n", "\\n").replace("\r", "\\r").take(160)
}
