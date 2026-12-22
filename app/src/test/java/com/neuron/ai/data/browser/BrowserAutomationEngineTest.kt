package com.neuron.ai.data.browser

import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.integration.BrowserManager
import com.neuron.ai.core.integration.BrowserPage
import com.neuron.ai.core.integration.BrowserResult
import com.neuron.ai.core.integration.BrowserSession
import com.neuron.ai.data.permissions.SessionPermissionManager
import com.neuron.ai.data.tool.BrowserTools
import com.neuron.ai.data.tool.WorkspaceToolEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAutomationEngineTest {

    private class RecordingSession(
        initialUrl: String = "http://127.0.0.1:8080/app"
    ) : BrowserSession {
        override val sessionId = "rec-1"
        override val page = MutableStateFlow<BrowserPage?>(
            BrowserPage(
                url = initialUrl,
                title = "Local App",
                readableText = "Ready",
                truncated = false,
                scrollY = 200,
                maxScrollY = 1800,
                viewportHeight = 800,
                contentHeight = 2600,
                modalOpen = true
            )
        )

        var lastBatchJson: String? = null
        var lastClickId: Int? = null
        var lastClickDesc: String? = null
        var lastClickCount: Int = 1
        var lastScrollSpec: BrowserAutomationCore.ScrollSpec? = null
        var lastWaitArgs: List<String?> = emptyList()

        override fun activeUrl(): String? = page.value?.url
        override suspend fun navigate(url: String) = BrowserResult.Success(page.value)
        override suspend fun readPage(maxChars: Int) = BrowserResult.Success(page.value)
        override suspend fun findOnPage(query: String) = BrowserResult.Success(page.value)
        override suspend fun clickElement(description: String) = BrowserResult.Success(page.value).also { lastClickDesc = description }
        override suspend fun typeText(description: String, text: String) = BrowserResult.Success(page.value)
        override suspend fun selectOption(description: String, value: String) = BrowserResult.Success(page.value)
        override suspend fun scroll(direction: String) = BrowserResult.Success(page.value)

        override suspend fun clickAdvanced(id: Int?, selector: String?, description: String?, count: Int): BrowserResult {
            lastClickId = id
            lastClickDesc = description
            lastClickCount = count
            return BrowserResult.Success(page.value, "Clicked")
        }

        override suspend fun clickById(id: Int): BrowserResult {
            lastClickId = id
            return BrowserResult.Success(page.value, "Clicked $id")
        }

        override suspend fun scrollAdvanced(
            direction: String?,
            pixels: Int?,
            percent: Int?,
            pages: Double?,
            toId: Int?,
            toSelector: String?,
            toText: String?,
            containerSelector: String?,
            smooth: Boolean
        ): BrowserResult {
            lastScrollSpec = BrowserAutomationCore.ScrollSpec(
                direction = direction,
                pixels = pixels,
                percent = percent,
                pages = pages,
                toId = toId,
                toSelector = toSelector,
                toText = toText,
                containerSelector = containerSelector,
                smooth = smooth
            )
            return BrowserResult.Success(page.value, "Scrolled custom")
        }

        override suspend fun waitForCondition(
            urlContains: String?,
            text: String?,
            textGone: String?,
            selector: String?,
            idle: Boolean,
            waitMs: Long
        ): BrowserResult {
            lastWaitArgs = listOf(urlContains, text, textGone, selector, idle.toString(), waitMs.toString())
            return BrowserResult.Success(page.value, "Condition met")
        }

        override suspend fun runBatch(actionsJson: String): BrowserResult {
            lastBatchJson = actionsJson
            return BrowserResult.Success(page.value, "Batch ok")
        }

        override fun close() {}
    }

    private fun testEnv() = object : WorkspaceToolEnv {
        override suspend fun activeWorkspace() = null
        override suspend fun terminalEnabled() = false
        override suspend fun browserEnabled() = true
        override suspend fun terminalSessionKey() = "conv-browser"
    }

    private fun managerFor(session: BrowserSession) = object : BrowserManager {
        override suspend fun sessionFor(contextKey: String) = session
        override fun closeSession(contextKey: String) {}
        override fun closeAll() {}
    }

    @Test
    fun `parseBatchSteps parses multi_click, fill_form, delays, conditional triggers and granular scroll`() {
        val raw = """
            [
              {"action":"click","description":"Settings","delayAfterMs":350},
              {"action":"multi_click","targets":[{"id":2,"delayAfterMs":150},{"selector":"#save-btn"}]},
              {"action":"fill_form","fields":[{"id":3,"value":"Alice"},{"selector":"#email","value":"a@b.c"}],"submitTarget":{"description":"Continue"}},
              {"action":"click","description":"Confirm","whenUrl":"/checkout","whenText":"Order Ready","whenTextGone":"Loading","whenSelector":"#confirm-btn","timeoutMs":8000,"optional":true},
              {"action":"scroll","pixels":480,"containerSelector":".chat-list","smooth":true}
            ]
        """.trimIndent()
        val steps = BrowserAutomationCore.parseBatchSteps(raw)
        assertNotNull(steps)
        assertEquals(5, steps!!.size)

        assertEquals(350L, steps[0].delayAfterMs)
        assertEquals("Settings", steps[0].description)

        assertEquals("multi_click", steps[1].action)
        assertEquals(2, steps[1].clickTargets.size)
        assertEquals(2, steps[1].clickTargets[0].id)
        assertEquals(150L, steps[1].clickTargets[0].delayAfterMs)
        assertEquals("#save-btn", steps[1].clickTargets[1].selector)

        assertEquals("fill_form", steps[2].action)
        assertEquals(2, steps[2].formFields.size)
        assertEquals("Continue", steps[2].submitTarget?.description)

        assertEquals("/checkout", steps[3].whenUrl)
        assertEquals("Order Ready", steps[3].whenText)
        assertEquals("Loading", steps[3].whenTextGone)
        assertEquals("#confirm-btn", steps[3].whenSelector)
        assertEquals(8_000L, steps[3].timeoutMs)
        assertTrue(steps[3].optional)

        val sc = steps[4].scroll!!
        assertEquals(480, sc.pixels)
        assertEquals(".chat-list", sc.containerSelector)
        assertTrue(sc.smooth)
    }

    @Test
    fun `BrowserDomScripts builds safe condition, scroll, snapshot and click JS`() {
        val cond = BrowserDomScripts.checkConditionScript(
            urlContains = "/Dashboard",
            text = "Welcome 'User'\nOk",
            textGone = "Loading...",
            selector = "#app > .ready"
        )
        assertTrue(cond.contains("/dashboard"))
        assertTrue(cond.contains("welcome \\'user\\'\\nok"))
        assertTrue(cond.contains("loading..."))
        assertTrue(cond.contains("#app \\x3e .ready"))

        val scrollJs = BrowserDomScripts.scrollScript(
            BrowserAutomationCore.ScrollSpec(percent = 65, containerSelector = ".feed", smooth = true)
        )
        assertTrue(scrollJs.contains("var hasPct = true;"))
        assertTrue(scrollJs.contains("var pctVal = 65;"))
        assertTrue(scrollJs.contains("document.querySelector('.feed')"))
        assertTrue(scrollJs.contains("behavior:'smooth'") || scrollJs.contains("behavior: 'smooth'"))

        val snapJs = BrowserDomScripts.snapshotScript(maxChars = 4000, indexOnly = true)
        assertTrue(snapJs.contains("shadowRoot"))
        assertTrue(snapJs.contains("modalRoots"))
        assertTrue(snapJs.contains("!true"))

        val clickJs = BrowserDomScripts.clickScript(id = 7, count = 2)
        assertTrue(clickJs.contains("pointerdown"))
        assertTrue(clickJs.contains("var clicks = 2;"))
        assertTrue(clickJs.contains("DISABLED:"))
    }

    @Test
    fun `BrowserTools execute safely from Dispatchers_Default and route advanced scroll wait and multi-click`() = runTest {
        val session = RecordingSession("http://127.0.0.1:44215/#top")
        val mgr = managerFor(session)
        val env = testEnv()
        val perms = SessionPermissionManager()
        val approver = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch {
            while (true) {
                val pending = perms.pendingRequests.first { it.isNotEmpty() }
                perms.decide(pending.first().id, true, com.neuron.ai.core.permissions.DecisionScope.SESSION)
            }
        }

        try {
            // Must succeed on background Default worker (localhost auto-allowed + zero WebView thread calls)
            val clickRes = withContext(Dispatchers.Default) {
                BrowserTools.ClickElement(env, perms, mgr, "c1").execute("""{"elementId":7}""")
            }
            assertTrue(clickRes is ToolResult.Success)
            assertEquals(7, session.lastClickId)

            val multiRes = withContext(Dispatchers.Default) {
                BrowserTools.ClickElement(env, perms, mgr, "c1")
                    .execute("""{"targets":[{"id":1,"delayAfterMs":120},{"description":"Save"}]}""")
            }
            assertTrue(multiRes is ToolResult.Success)
            assertTrue(session.lastBatchJson?.contains("multi_click") == true)

            val scrollRes = withContext(Dispatchers.Default) {
                BrowserTools.ScrollPage(env, perms, mgr, "c1")
                    .execute("""{"pixels":640,"pages":1.5,"containerSelector":"#list","smooth":true}""")
            }
            assertTrue(scrollRes is ToolResult.Success)
            assertEquals(640, session.lastScrollSpec?.pixels)
            assertEquals("#list", session.lastScrollSpec?.containerSelector)
            assertTrue(session.lastScrollSpec?.smooth == true)

            val waitRes = withContext(Dispatchers.Default) {
                BrowserTools.WaitFor(env, perms, mgr, "c1")
                    .execute("""{"url":"/done","text":"Success","textGone":"Spinner","selector":".toast","idle":true,"waitMs":4200}""")
            }
            assertTrue(waitRes is ToolResult.Success)
            assertEquals(listOf("/done", "Success", "Spinner", ".toast", "true", "4200"), session.lastWaitArgs)

            val batchOut = withContext(Dispatchers.Default) {
                (BrowserTools.BatchActions(env, perms, mgr, "c1")
                    .execute("""{"steps":[{"action":"click","id":1,"delayAfterMs":250},{"action":"click","description":"Next","whenUrl":"/next"}]}""") as ToolResult.Success).output
            }
            assertFalse(batchOut.isBlank())
            assertTrue(batchOut.contains("MODAL_OPEN"))
            assertTrue(batchOut.contains("200/1800px"))
        } finally {
            approver.cancel()
        }
    }
}
