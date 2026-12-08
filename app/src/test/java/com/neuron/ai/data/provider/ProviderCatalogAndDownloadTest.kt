package com.neuron.ai.data.provider

import com.neuron.ai.core.integration.BrowserDownloadItem
import com.neuron.ai.core.integration.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCatalogAndDownloadTest {

    @Test
    fun `provider presets catalog has at least 100 unique entries including omniroute`() {
        val all = ProviderPresets.ALL
        assertTrue("Expected >= 100 providers, got ${all.size}", all.size >= 100)
        val ids = all.map { it.id }
        assertEquals("Provider IDs must be unique", ids.size, ids.toSet().size)
        assertTrue(all.all { it.displayName.isNotBlank() })
        val omni = ProviderPresets.byId("omniroute")
        assertNotNull(omni)
        assertTrue(omni!!.baseUrl.contains("20128"))
    }

    @Test
    fun `browser download item tracks lifecycle states cleanly`() {
        val item = BrowserDownloadItem(
            id = "dl1",
            url = "https://example.com/archive.zip",
            filename = "archive.zip",
            bytesDownloaded = 512,
            totalBytes = 1024,
            status = DownloadStatus.DOWNLOADING
        )
        val done = item.copy(status = DownloadStatus.COMPLETED, localPath = "/storage/emulated/0/Download/Neuron/archive.zip")
        assertEquals(DownloadStatus.COMPLETED, done.status)
        assertEquals("archive.zip", done.filename)
    }
}
