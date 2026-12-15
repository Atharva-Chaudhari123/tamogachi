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
                val label = pickCompactLabel(element)
                val shortId = raw.viewId?.substringAfterLast('/')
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

    private fun pickCompactLabel(element: ScreenElement): String? {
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
            else -> null
        }
    }

    internal fun simplifyClassName(className: String): String {
        if (className.isBlank()) return "View"
        return className.substringAfterLast('.')
    }
}
