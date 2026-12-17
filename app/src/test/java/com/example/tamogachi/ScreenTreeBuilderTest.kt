package com.example.tamogachi

import android.text.InputType
import com.example.tamogachi.agent.model.ElementBounds
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.perception.RawNode
import com.example.tamogachi.agent.perception.ScreenTreeBuilder
import com.example.tamogachi.agent.util.PetLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTreeBuilderTest {

    @Test
    fun `empty raw nodes yields EMPTY_SCREEN`() {
        val built = ScreenTreeBuilder.build<String>(
            snapshotId = 1L,
            timestampMs = 1000L,
            packageName = "com.example.app",
            windowTitle = "Main",
            rawNodes = emptyList()
        )
        assertEquals(PerceptionStatus.EMPTY_SCREEN, built.snapshot.status)
        assertTrue(built.snapshot.allElements.isEmpty())
        assertTrue(built.snapshot.compactElements.isEmpty())
    }

    @Test
    fun `password fields never store rawText in detailed or compact outputs`() {
        val secret = "SuperSecret123!"
        val nodes = listOf(
            RawNode(
                depth = 0,
                className = "android.widget.EditText",
                viewId = "com.example:id/password_input",
                rawText = secret,
                contentDescription = "Password",
                hintText = "Enter password",
                bounds = ElementBounds(10, 20, 500, 100),
                isClickable = true,
                isLongClickable = false,
                isEditable = true,
                isScrollable = false,
                isFocused = true,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                handle = "pw-node"
            ),
            RawNode(
                depth = 0,
                className = "android.widget.EditText",
                viewId = "com.example:id/pin_input",
                rawText = "9876",
                contentDescription = null,
                hintText = null,
                bounds = ElementBounds(10, 120, 500, 200),
                isClickable = true,
                isLongClickable = false,
                isEditable = true,
                isScrollable = false,
                isFocused = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false, // even if flag is false, InputType catches it
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                handle = "pin-node"
            )
        )

        val built = ScreenTreeBuilder.build(
            snapshotId = 2L,
            timestampMs = 2000L,
            packageName = "com.example",
            windowTitle = "Login",
            rawNodes = nodes
        )

        assertEquals(2, built.snapshot.allElements.size)
        assertNull(built.snapshot.allElements[0].text)
        assertNull(built.snapshot.allElements[1].text)
        assertTrue(built.snapshot.allElements[0].isPassword)
        assertTrue(built.snapshot.allElements[1].isPassword)

        val detailed = built.snapshot.toDetailedString()
        val compact = built.snapshot.toCompactString()
        assertFalse(detailed.contains(secret))
        assertFalse(compact.contains(secret))
        assertFalse(detailed.contains("9876"))
        assertFalse(compact.contains("9876"))
        assertTrue(detailed.contains("[REDACTED_PASSWORD]"))
        assertTrue(compact.contains("[PASSWORD]") || compact.contains("{"))
    }

    @Test
    fun `compact view filters out invisible or empty layout containers and assigns sequential indices`() {
        val nodes = listOf(
            // Non-interactive empty container -> excluded from compact
            RawNode(
                depth = 0,
                className = "android.widget.LinearLayout",
                viewId = null,
                rawText = null,
                contentDescription = null,
                hintText = null,
                bounds = ElementBounds(0, 0, 1080, 1920),
                isClickable = false,
                isLongClickable = false,
                isEditable = false,
                isScrollable = false,
                isFocused = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false,
                inputType = InputType.TYPE_NULL,
                handle = "root"
            ),
            // Invisible text -> excluded from compact
            RawNode(
                depth = 1,
                className = "android.widget.TextView",
                viewId = null,
                rawText = "Hidden",
                contentDescription = null,
                hintText = null,
                bounds = ElementBounds(0, 0, 100, 50),
                isClickable = false,
                isLongClickable = false,
                isEditable = false,
                isScrollable = false,
                isFocused = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isVisibleToUser = false,
                isPassword = false,
                inputType = InputType.TYPE_NULL,
                handle = "hidden"
            ),
            // Visible button -> compact index 0
            RawNode(
                depth = 1,
                className = "android.widget.Button",
                viewId = "com.example:id/btn_go",
                rawText = "Go",
                contentDescription = null,
                hintText = null,
                bounds = ElementBounds(100, 200, 300, 300),
                isClickable = true,
                isLongClickable = false,
                isEditable = false,
                isScrollable = false,
                isFocused = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false,
                inputType = InputType.TYPE_NULL,
                handle = "btn-go"
            )
        )

        val built = ScreenTreeBuilder.build(
            snapshotId = 3L,
            timestampMs = 3000L,
            packageName = "com.example",
            windowTitle = "Home",
            rawNodes = nodes
        )

        assertEquals(3, built.snapshot.allElements.size)
        assertEquals(1, built.snapshot.compactElements.size)
        val compact0 = built.snapshot.compactElements[0]
        assertEquals(0, compact0.index)
        assertEquals("Button", compact0.shortType)
        assertEquals("Go", compact0.label)
        assertEquals("btn_go", compact0.viewIdShort)
        assertEquals("btn-go", built.compactHandles[0])
    }

    @Test
    fun `splitIntoChunks splits along newline boundaries without losing characters`() {
        val lines = (1..40).joinToString("\n") { "Line $it: some sample screen element data" }
        val chunks = PetLogger.splitIntoChunks(lines, maxChunkChars = 200)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 200 })
        assertEquals(lines, chunks.joinToString(separator = ""))
    }

    @Test
    fun `element text matcher prefers non-editable dropdown stop over focused input field`() {
        val elements = listOf(
            com.example.tamogachi.agent.model.CompactElement(
                index = 0,
                shortType = "EditText",
                label = "Pune",
                viewIdShort = "dest_input",
                bounds = ElementBounds(40, 200, 900, 320),
                isClickable = true,
                isEditable = true,
                isScrollable = false,
                isFocused = true,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isPassword = false
            ),
            com.example.tamogachi.agent.model.CompactElement(
                index = 1,
                shortType = "TextView",
                label = "Pune Swargate",
                viewIdShort = "stop_name",
                bounds = ElementBounds(40, 340, 900, 440),
                isClickable = true,
                isEditable = false,
                isScrollable = false,
                isFocused = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isPassword = false
            )
        )

        val match = com.example.tamogachi.agent.perception.ElementTextMatcher.findBestMatch(elements, "Pune")
        assertEquals(1, match?.index)
    }

    @Test
    fun `youtube player_overlays gets descriptive miniplayer vs fullscreen labels instead of null`() {
        fun rawOverlay(bounds: ElementBounds, desc: String? = null, viewId: String = "com.google.android.youtube:id/player_overlays") =
            RawNode(
                depth = 2,
                className = "android.view.ViewGroup",
                viewId = viewId,
                rawText = null,
                contentDescription = desc,
                hintText = null,
                bounds = bounds,
                isClickable = true,
                isLongClickable = false,
                isEditable = false,
                isScrollable = false,
                isFocused = false,
                isCheckable = false,
                isChecked = false,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false,
                inputType = InputType.TYPE_NULL,
                handle = "node"
            )

        val miniBuilt = ScreenTreeBuilder.build(
            snapshotId = 10L,
            timestampMs = 10L,
            packageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            rawNodes = listOf(
                rawOverlay(ElementBounds(555, 1910, 1059, 2193), desc = "Minimised player", viewId = "com.google.android.youtube:id/floaty_bar_controls_view"),
                rawOverlay(ElementBounds(555, 1910, 1059, 2193))
            )
        )
        assertEquals("Minimised player overlay (tapping expands video)", miniBuilt.snapshot.compactElements[1].label)

        val fullBuilt = ScreenTreeBuilder.build(
            snapshotId = 11L,
            timestampMs = 11L,
            packageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            rawNodes = listOf(rawOverlay(ElementBounds(0, 83, 1080, 691)))
        )
        assertEquals("Video player overlay (tap for controls)", fullBuilt.snapshot.compactElements[0].label)
    }
}
