package com.neuron.ai.data.tool

import android.content.ContextWrapper
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.neuron.ai.TestDispatchers
import com.neuron.ai.core.agent.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceToolsTest {

    @Test
    fun `device tools reject missing or malformed arguments cleanly`() = runBlocking {
        val ctx = ContextWrapper(null)
        val tools = DeviceTools.all(ctx, TestDispatchers).associateBy { it.id }

        assertTrue(tools.getValue("device.clipboard_write").execute("""{"text":""}""") is ToolResult.Failure)
        assertTrue(tools.getValue("device.set_alarm").execute("""{"minute":30}""") is ToolResult.Failure)
        assertTrue(tools.getValue("device.set_timer").execute("""{}""") is ToolResult.Failure)
        assertTrue(tools.getValue("device.launch_app").execute("""{"app":""}""") is ToolResult.Failure)
        assertTrue(tools.getValue("device.qr_generate").execute("""{"content":"   "}""") is ToolResult.Failure)
    }

    @Test
    fun `zxing QR encoder produces deterministic non-empty square BitMatrix`() {
        val matrix = QRCodeWriter().encode("https://github.com/MythroniX24/neuron-ai-app", BarcodeFormat.QR_CODE, 256, 256)
        assertEquals(256, matrix.width)
        assertEquals(256, matrix.height)
        var darkModules = 0
        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                if (matrix[x, y]) darkModules++
            }
        }
        assertTrue("Expected finder & data modules in QR matrix", darkModules in 1_000..64_000)
    }
}
