package com.neuron.ai.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreDeliveryQualityGateTest {

    @Test
    fun `requires post-edit verification until verified after last mutation`() {
        assertFalse(
            PreDeliveryQualityGate.shouldRequirePostEditVerification(
                mutatedCodeFiles = emptySet(),
                verifiedAfterLastMutation = false
            )
        )
        assertTrue(
            PreDeliveryQualityGate.shouldRequirePostEditVerification(
                mutatedCodeFiles = setOf("app/src/Main.kt"),
                verifiedAfterLastMutation = false
            )
        )
        assertFalse(
            PreDeliveryQualityGate.shouldRequirePostEditVerification(
                mutatedCodeFiles = setOf("app/src/Main.kt"),
                verifiedAfterLastMutation = true
            )
        )
        assertTrue(PreDeliveryQualityGate.isMutatingWorkspaceTool("code.edit"))
        assertTrue(PreDeliveryQualityGate.isVerificationTool("code.test"))
        assertTrue(PreDeliveryQualityGate.isVerifiableCodePath("game/index.html"))
        assertFalse(PreDeliveryQualityGate.isVerifiableCodePath("notes/readme.txt"))
    }

    @Test
    fun `inspectCompleteness flags truncated HTML, unclosed scripts, hollow apps, and TODO stubs`() {
        val truncatedHtml = """
            ```html_app
            <!DOCTYPE html>
            <html><body><div>Halfway
            ```
        """.trimIndent()
        val truncatedIssues = PreDeliveryQualityGate.inspectCompleteness(truncatedHtml, "build a game")
        assertTrue(truncatedIssues.any { it.kind == "TRUNCATED_HTML" })

        val hollowHtml = """
            ```html_app
            <html><body><h1>Hi</h1></body></html>
            ```
        """.trimIndent()
        val hollowIssues = PreDeliveryQualityGate.inspectCompleteness(hollowHtml, "create an interactive website")
        assertTrue(hollowIssues.any { it.kind == "HOLLOW_HTML_APP" })

        val unclosedScript = """
            ```html
            <!DOCTYPE html>
            <html><body><script>console.log(1);</body></html>
            ```
        """.trimIndent()
        val scriptIssues = PreDeliveryQualityGate.inspectCompleteness(unclosedScript, "make page")
        assertTrue(scriptIssues.any { it.kind == "UNCLOSED_SCRIPT" })

        val stubKotlin = """
            ```kotlin
            class GameEngine {
                fun start() {
                    val state = listOf(1, 2, 3, 4)
                    // TODO: implement collision physics loop and scoring
                }
            }
            ```
        """.trimIndent()
        val stubIssues = PreDeliveryQualityGate.inspectCompleteness(stubKotlin, "implement game engine")
        assertTrue(stubIssues.any { it.kind == "CODE_PLACEHOLDER_STUB" })
    }

    @Test
    fun `inspectCompleteness accepts complete rich HTML app and real Kotlin code`() {
        val richApp = """
            ```html_app
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <style>
                body { margin: 0; font-family: system-ui, sans-serif; background: #0f172a; color: #f8fafc; display: grid; place-items: center; min-height: 100vh; }
                .card { padding: 24px; border-radius: 16px; background: #1e293b; box-shadow: 0 20px 40px rgba(0,0,0,0.4); }
              </style>
            </head>
            <body>
              <div class="card"><button id="btn">Tap: 0</button></div>
              <script>
                let count = 0;
                const btn = document.getElementById('btn');
                btn.addEventListener('click', () => { count++; btn.textContent = 'Tap: ' + count; });
              </script>
            </body>
            </html>
            ```
        """.trimIndent()
        val appIssues = PreDeliveryQualityGate.inspectCompleteness(richApp, "create an interactive click counter app")
        assertTrue(appIssues.isEmpty())

        val completeKotlin = """
            ```kotlin
            fun fibonacci(n: Int): Long {
                if (n <= 1) return n.toLong()
                var a = 0L
                var b = 1L
                repeat(n - 1) { val next = a + b; a = b; b = next }
                return b
            }
            ```
        """.trimIndent()
        val ktIssues = PreDeliveryQualityGate.inspectCompleteness(completeKotlin, "write fibonacci function")
        assertTrue(ktIssues.isEmpty())
    }
}
