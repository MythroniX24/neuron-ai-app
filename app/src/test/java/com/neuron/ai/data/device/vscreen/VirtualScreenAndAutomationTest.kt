/*
 * Neuron AI — Unit Tests for Adapted Agent-VScreen Engine & Automation Stack
 */
package com.neuron.ai.data.device.vscreen

import android.view.Display
import android.view.KeyEvent
import com.neuron.ai.core.agent.ToolDiscoveryEngine
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualScreenAndAutomationTest {

    @Test
    fun `input fence enforces monotonic epochs and isolates user takeover`() {
        val fence = VScreenInputFence()
        // Before fence is set, agent is allowed
        assertTrue(fence.admits(10, 1L))
        // User always bypasses fence
        assertTrue(fence.admits(10, VScreenInputFence.USER))

        // Lock agent out at epoch 50
        assertEquals(50L, fence.set(10, 50L, agentAllowed = false))
        assertFalse(fence.admits(10, 49L))
        assertFalse(fence.admits(10, 50L))
        assertFalse(fence.admits(10, 51L))
        assertTrue(fence.admits(10, VScreenInputFence.USER))

        // Stale allow at epoch 40 cannot undo stop at 50
        assertEquals(50L, fence.set(10, 40L, agentAllowed = true))
        assertFalse(fence.admits(10, 60L))

        // Newer allow at epoch 55 unlocks epoch >= 55 only
        assertEquals(55L, fence.set(10, 55L, agentAllowed = true))
        assertFalse(fence.admits(10, 54L))
        assertTrue(fence.admits(10, 55L))

        // Cancellation scopes user pointer separately from agent pointers
        assertTrue(VScreenInputFence.cancels(VScreenInputFence.USER, VScreenInputFence.USER_FINGER))
        assertFalse(VScreenInputFence.cancels(VScreenInputFence.USER, 0))
        assertTrue(VScreenInputFence.cancels(0L, 0))
        assertFalse(VScreenInputFence.cancels(0L, VScreenInputFence.USER_FINGER))
    }

    @Test
    fun `task windows normalizer detaches split parents and fixes non-fullscreen windows`() {
        val splitRoot = VScreenTaskWindows.RootView(
            rootId = 900,
            mode = VScreenTaskWindows.MULTI_WINDOW,
            type = 1,
            children = listOf(101, 102)
        )
        assertTrue(VScreenTaskWindows.detachBeforeMove(splitRoot, 101))
        assertEquals(listOf(101), VScreenTaskWindows.moveIds(splitRoot, 101))

        val pipRoot = VScreenTaskWindows.RootView(
            rootId = 201,
            mode = VScreenTaskWindows.PINNED,
            type = 1,
            children = listOf(201)
        )
        val fixes = VScreenTaskWindows.fixes(listOf(splitRoot, pipRoot))
        assertEquals(3, fixes.size)
        assertTrue(fixes.any { it.taskId == 101 && it.detach && !it.toBack })
        assertTrue(fixes.any { it.taskId == 201 && !it.detach && it.toBack })
    }

    @Test
    fun `ui hierarchy parser extracts interactive nodes matches queries and diffs changes`() {
        val sampleXml = """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <hierarchy rotation="0">
              <node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.example.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" bounds="[0,0][720,1600]">
                <node index="0" text="Search notes" resource-id="com.example.app:id/search_box" class="android.widget.EditText" package="com.example.app" content-desc="" clickable="true" enabled="true" focused="true" editable="true" bounds="[24,100][696,190]" />
                <node index="1" text="Settings" resource-id="com.example.app:id/btn_settings" class="android.widget.Button" package="com.example.app" content-desc="Open Settings" clickable="true" enabled="true" bounds="[40,240][340,320]" />
              </node>
            </hierarchy>
        """.trimIndent()

        val snap1 = VScreenUiHierarchyParser.parseXml(
            xml = sampleXml,
            displayId = 4,
            width = 720,
            height = 1600,
            foregroundPackage = "com.example.app",
            foregroundActivity = "com.example.app/.MainActivity",
            capturedAtMs = 1000L,
            frameVersion = 1L
        )
        assertEquals(2, snap1.elements.size)
        val el1 = snap1.elements[0]
        assertTrue(el1.editable)
        assertEquals(360, el1.bounds.centerX)
        assertEquals(145, el1.bounds.centerY)

        val matchedByText = VScreenUiHierarchyParser.matchElement(snap1, query = "Settings")
        assertNotNull(matchedByText)
        assertEquals(190, matchedByText!!.bounds.centerX)

        val matchedEditable = VScreenUiHierarchyParser.matchElement(snap1, editableOnly = true)
        assertNotNull(matchedEditable)
        assertEquals(1, matchedEditable!!.id)

        val snap2Xml = sampleXml.replace("Settings", "Save Profile")
        val snap2 = VScreenUiHierarchyParser.parseXml(
            xml = snap2Xml,
            displayId = 4,
            width = 720,
            height = 1600,
            foregroundPackage = "com.example.app",
            foregroundActivity = "com.example.app/.MainActivity",
            capturedAtMs = 1200L,
            frameVersion = 2L
        )
        val diff = snap2.diffFrom(snap1)
        assertTrue(diff.contains("+ Save Profile"))
        assertTrue(diff.contains("- Settings"))
    }

    @Test
    fun `display protection guards never inject into main screen or leak own package`() {
        assertFalse(VScreenDisplayService.injectableDisplay(Display.DEFAULT_DISPLAY, true, "com.neuron.ai", "com.neuron.ai"))
        assertTrue(VScreenDisplayService.injectableDisplay(7, true, null, "com.neuron.ai"))
        assertFalse(VScreenDisplayService.injectableDisplay(7, false, "com.other.app", "com.neuron.ai"))
        assertTrue(VScreenDisplayService.shouldRefuseMoveTask(5, listOf("com.neuron.ai"), "com.neuron.ai"))
        assertFalse(VScreenDisplayService.shouldRefuseMoveTask(Display.DEFAULT_DISPLAY, listOf("com.neuron.ai"), "com.neuron.ai"))
        assertTrue((VScreenDisplayService.keyFlags(KeyEvent.KEYCODE_BACK) and KeyEvent.FLAG_FROM_SYSTEM) != 0)
        assertEquals(0, VScreenDisplayService.keyFlags(KeyEvent.KEYCODE_ENTER))
    }

    @Test
    fun `virtual screen config and telemetry math work accurately`() {
        val cfgPortrait = VirtualScreenConfig(width = 720, height = 1600, orientation = VirtualScreenOrientation.PORTRAIT)
        assertEquals(720 to 1600, cfgPortrait.effectiveDimensions())

        val cfgLandscape = cfgPortrait.copy(orientation = VirtualScreenOrientation.LANDSCAPE)
        assertEquals(1600 to 720, cfgLandscape.effectiveDimensions())

        assertEquals(33L, cfgPortrait.minFrameIntervalMs())
        assertEquals(12L, computePercentileMs(listOf(4L, 6L, 8L, 12L, 95L), 80))
        assertEquals(95L, computePercentileMs(listOf(4L, 6L, 8L, 12L, 95L), 95))
    }

    @Test
    fun `tool discovery engine surfaces virtual screen automation bundle`() {
        val fakeTools = listOf(
            "device.vscreen_control",
            "device.launch_app",
            "device.screen_inspect",
            "device.screenshot",
            "device.tap",
            "device.swipe",
            "device.type_text",
            "device.batch",
            "device.apps_and_tasks",
            "device.system_control"
        ).map { toolId ->
            object : Tool {
                override val id = toolId
                override val title = toolId
                override val description = "Virtual Screen Android phone automation tool $toolId"
                override val requiredCapabilities = emptySet<Capability>()
                override val riskLevel = RiskLevel.SAFE
                override val parametersSchemaJson = """{"type":"object","properties":{}}"""
                override suspend fun execute(argumentsJson: String) = ToolResult.Success("")
            }
        }
        val res = ToolDiscoveryEngine.search(
            query = "open whatsapp on virtual screen and tap send",
            tools = fakeTools,
            limit = 10
        )
        val ids = res.matches.map { it.tool.id }.toSet()
        assertTrue("Expected device.vscreen_control to be discovered", "device.vscreen_control" in ids)
        assertTrue("Expected device.tap to be discovered", "device.tap" in ids)
        assertTrue("Expected device.batch to be discovered", "device.batch" in ids)
    }

    @Test
    fun `key name mapping resolves navigation and alphanumeric keys`() {
        assertEquals(KeyEvent.KEYCODE_BACK, VirtualScreenEngine.resolveKeyCode("back"))
        assertEquals(KeyEvent.KEYCODE_ENTER, VirtualScreenEngine.resolveKeyCode("ENTER"))
        assertEquals(KeyEvent.KEYCODE_A, VirtualScreenEngine.resolveKeyCode("a"))
        assertEquals(KeyEvent.KEYCODE_VOLUME_UP, VirtualScreenEngine.resolveKeyCode("volume_up"))
        assertNull(VirtualScreenEngine.resolveKeyCode("nonexistent_key_xyz"))
    }

    @Test
    fun `shell launch error formatter explains missing adb cleanly`() {
        val adbMissing = VScreenRemoteClient.formatShellLaunchError(
            mode = com.neuron.ai.data.device.DeviceControlMode.ADB,
            exitCode = 127,
            output = "__ADB_MISSING__"
        )
        assertTrue(adbMissing.contains("ADB binary is not installed"))
        assertTrue(adbMissing.contains("Shizuku"))

        val shizukuErr = VScreenRemoteClient.formatShellLaunchError(
            mode = com.neuron.ai.data.device.DeviceControlMode.SHIZUKU,
            exitCode = 1,
            output = "permission denied"
        )
        assertTrue(shizukuErr.contains("Shizuku"))
        assertTrue(shizukuErr.contains("exit=1"))
    }

    @Test
    fun `route constants include dedicated device control and project sub-screens`() {
        assertEquals("device-virtual-screen", com.neuron.ai.ui.navigation.Routes.DEVICE_VIRTUAL_SCREEN)
        assertEquals("device-telemetry", com.neuron.ai.ui.navigation.Routes.DEVICE_TELEMETRY)
        assertEquals("device-vscreen-settings", com.neuron.ai.ui.navigation.Routes.DEVICE_VSCREEN_SETTINGS)
        assertEquals("project/{projectId}/settings", com.neuron.ai.ui.navigation.Routes.PROJECT_SETTINGS)
        assertEquals("project/{projectId}/knowledge", com.neuron.ai.ui.navigation.Routes.PROJECT_KNOWLEDGE)
        assertEquals("project/{projectId}/secrets", com.neuron.ai.ui.navigation.Routes.PROJECT_SECRETS)
    }

    @Test
    fun `snapshot diff prevents cross display and empty metadata leakage`() {
        val sendEl = VScreenUiElement(
            id = 1, text = "Send", contentDesc = "", resourceId = "com.app:id/send",
            className = "android.widget.ImageButton", packageName = "com.app",
            bounds = VScreenUiBounds(600, 1400, 700, 1500),
            clickable = true, longClickable = false, editable = false,
            scrollable = false, checkable = false, checked = false,
            focused = false, enabled = true, password = false,
            windowId = 10, windowLayer = 1, windowType = "dialog"
        )
        val mainSnap = VScreenUiSnapshot(
            displayId = 0, width = 1080, height = 2400,
            foregroundPackage = "com.neuron.ai", foregroundActivity = "MainActivity",
            elements = listOf(sendEl.copy(text = "Neuron Chat", packageName = "com.neuron.ai")),
            source = "a11y_ipc", capturedAtMs = 100L, frameVersion = 1L
        )
        val virtualSnap = VScreenUiSnapshot(
            displayId = 9, width = 720, height = 1600,
            foregroundPackage = "com.app", foregroundActivity = "AppActivity",
            elements = listOf(sendEl),
            source = "a11y_ipc", capturedAtMs = 200L, frameVersion = 2L, windowCount = 2
        )
        // Cross-display diff must stay strictly empty
        assertTrue(virtualSnap.diffFrom(mainSnap).isEmpty())

        // Empty display vs non-accessibility canvas messages
        val emptyVirtual = virtualSnap.copy(elements = emptyList(), source = "empty_display", activeTaskCount = 0)
        assertTrue(emptyVirtual.diffFrom(virtualSnap).isEmpty())
        assertTrue(emptyVirtual.renderForAi().contains("0 active app tasks"))

        val gameVirtual = virtualSnap.copy(elements = emptyList(), source = "non_accessibility_surface", activeTaskCount = 1)
        assertTrue(gameVirtual.renderForAi().contains("no Accessibility/XML nodes"))

        val rendered = virtualSnap.renderForAi()
        assertTrue(rendered.contains("Windows: 2"))
        assertTrue(rendered.contains("{dialog}"))
    }

    @Test
    fun `stale element guard rebinds shifted button and rejects gone target`() {
        fun el(id: Int, text: String, rid: String, top: Int) = VScreenUiElement(
            id = id, text = text, contentDesc = text, resourceId = rid,
            className = "android.widget.Button", packageName = "com.whatsapp",
            bounds = VScreenUiBounds(600, top, 700, top + 80),
            clickable = true, longClickable = false, editable = false,
            scrollable = false, checkable = false, checked = false,
            focused = false, enabled = true, password = false,
            windowId = 42
        )
        val sendOrig = el(7, "Send", "com.whatsapp:id/send", 1420)
        val voiceInstead = el(7, "Voice note", "com.whatsapp:id/voice_note_btn", 1420)
        val sendShifted = el(8, "Send", "com.whatsapp:id/send", 1360)

        val snapSame = VScreenUiSnapshot(
            displayId = 9, width = 720, height = 1600, foregroundPackage = "com.whatsapp",
            foregroundActivity = null, elements = listOf(sendOrig), source = "a11y_ipc",
            capturedAtMs = 1L, frameVersion = 1L
        )
        assertTrue(VirtualScreenEngine.resolveElementIdentityOrRebind(sendOrig, snapSame, 7) is VirtualScreenEngine.Companion.RebindOutcome.Same)

        val snapShifted = snapSame.copy(elements = listOf(voiceInstead, sendShifted))
        val rebound = VirtualScreenEngine.resolveElementIdentityOrRebind(sendOrig, snapShifted, 7)
        assertTrue(rebound is VirtualScreenEngine.Companion.RebindOutcome.Rebound)
        assertEquals(8, (rebound as VirtualScreenEngine.Companion.RebindOutcome.Rebound).element.id)

        val snapGone = snapSame.copy(elements = listOf(voiceInstead))
        val stale = VirtualScreenEngine.resolveElementIdentityOrRebind(sendOrig, snapGone, 7)
        assertTrue(stale is VirtualScreenEngine.Companion.RebindOutcome.Stale)
    }

    @Test
    fun `playbook contact normalization and disambiguation guard work accurately`() {
        assertTrue(DevicePlaybookEngine.looksLikePhoneNumber("+91 98765-43210"))
        assertFalse(DevicePlaybookEngine.looksLikePhoneNumber("Om hom"))
        assertEquals("919876543210", DevicePlaybookEngine.normalizePhoneDigits("+91 98765-43210"))
        assertEquals("9876543210", DevicePlaybookEngine.normalizePhoneDigits("09876543210"))

        val omHom = DevicePlaybookEngine.ContactCandidate(10L, "Om hom", "+919876543210", "919876543210")
        val omWork = DevicePlaybookEngine.ContactCandidate(11L, "Om office", "+919111222333", "919111222333")

        val exact = DevicePlaybookEngine.disambiguateContacts("Om hom", listOf(omHom, omWork))
        assertTrue(exact is DevicePlaybookEngine.ContactResolution.Unique)
        assertEquals(omHom, (exact as DevicePlaybookEngine.ContactResolution.Unique).candidate)

        val ambiguous = DevicePlaybookEngine.disambiguateContacts("Om", listOf(omHom, omWork))
        assertTrue(ambiguous is DevicePlaybookEngine.ContactResolution.Ambiguous)
        assertEquals(2, (ambiguous as DevicePlaybookEngine.ContactResolution.Ambiguous).candidates.size)

        assertTrue(DevicePlaybookEngine.disambiguateContacts("Unknown", emptyList()) is DevicePlaybookEngine.ContactResolution.NotFound)
    }
}
