package com.neuron.ai.data.provider

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderPresetsTest {

    @Test
    fun testFreeZeroKeyProviders() {
        val kilo = ProviderPresets.ALL.firstOrNull { it.id == "kilo" }
        assertNotNull(kilo)
        assertFalse(kilo!!.requiresApiKey)
        assertTrue(kilo.defaultModels.contains("kilo-auto/free"))

        val pollinations = ProviderPresets.ALL.firstOrNull { it.id == "pollinations" }
        assertNotNull(pollinations)
        assertFalse(pollinations!!.requiresApiKey)
        assertTrue(pollinations.defaultModels.contains("openai"))

        val openCode = ProviderPresets.ALL.firstOrNull { it.id == "opencode" }
        assertNotNull(openCode)
        assertTrue(openCode!!.requiresApiKey)
        assertTrue(openCode.defaultModels.contains("big-pickle"))
        assertTrue(openCode.defaultModels.contains("mimo-v2.6-flash-free"))
    }

    @Test
    fun testExpandedProviderCatalog() {
        assertTrue(ProviderPresets.ALL.size >= 40)
        listOf("deepinfra", "siliconflow", "chutes", "venice", "cloudflare", "azure_ai").forEach { id ->
            assertNotNull("Expected preset '$id'", ProviderPresets.byId(id))
        }
    }
}
