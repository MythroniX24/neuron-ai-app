package com.neuron.ai.data.device

import com.neuron.ai.data.provider.OpenAIWireCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceControlAndOpenCodeTest {

    @Test
    fun testDeviceControlModeRoundTrip() {
        assertEquals(DeviceControlMode.ADB, DeviceControlMode.fromId(null))
        assertEquals(DeviceControlMode.ADB, DeviceControlMode.fromId("adb"))
        assertEquals(DeviceControlMode.SHIZUKU, DeviceControlMode.fromId("shizuku"))
        assertEquals(DeviceControlMode.SHIZUKU, DeviceControlMode.fromId("SHIZUKU"))
        assertEquals(DeviceControlMode.ROOT, DeviceControlMode.fromId("root"))
        assertEquals(DeviceControlMode.ADB, DeviceControlMode.fromId("unknown"))
    }

    @Test
    fun testShizukuShellServiceOutputParsing() {
        val ok = ShizukuShellService.parseResult("__EXIT__:0\nuid=2000(shell) gid=2000(shell)")
        assertEquals(0, ok.first)
        assertEquals("uid=2000(shell) gid=2000(shell)", ok.second)

        val err = ShizukuShellService.parseResult("__EXIT__:127\nnot found")
        assertEquals(127, err.first)
        assertEquals("not found", err.second)
    }

    @Test
    fun testOpenCodeFreeUsageLimitErrorMessage() {
        val body = """
            {
              "type": "error",
              "error": {
                "type": "FreeUsageLimitError",
                "message": "Free usage limit reached. Free models work in OpenCode (https://opencode.ai); subscribe to OpenCode Go to keep going"
              }
            }
        """.trimIndent()
        val mapped = OpenAIWireCodec.mapHttpError(body, 429)
        assertTrue(mapped.message.contains("OpenCode", ignoreCase = true))
        assertTrue(mapped.message.contains("API key", ignoreCase = true))
    }
}
