package com.neuron.ai.data.provider

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OmniRouteManagerValidationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `keeps mandatory runtime packages next, react, react-dom, tsx, and mcp`() {
        assertFalse(OmniRouteManager.isDesktopOnlyUiDep("next"))
        assertFalse(OmniRouteManager.isDesktopOnlyUiDep("react"))
        assertFalse(OmniRouteManager.isDesktopOnlyUiDep("react-dom"))
        assertFalse(OmniRouteManager.isDesktopOnlyUiDep("tsx"))
        assertFalse(OmniRouteManager.isDesktopOnlyUiDep("@modelcontextprotocol/sdk"))
        assertFalse(OmniRouteManager.isDesktopOnlyUiDep("@simplewebauthn/server"))
    }

    @Test
    fun `prunes heavy desktop and native binaries`() {
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("playwright"))
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("playwright-core"))
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("better-sqlite3"))
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("onnxruntime-node"))
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("sharp"))
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("@ngrok/ngrok"))
        assertTrue(OmniRouteManager.isDesktopOnlyUiDep("@radix-ui/react-dialog"))
    }

    @Test
    fun `isValidOmniRouteDir rejects partial extraction without node_modules`() {
        val root = tempFolder.newFolder("omniroute")
        File(root, "package.json").writeText("{}")
        File(root, "dist").mkdirs()
        File(root, "dist/server.js").writeText("// server")
        assertFalse(OmniRouteManager.isValidOmniRouteDir(root))

        File(root, "node_modules/next").mkdirs()
        File(root, "node_modules/next/package.json").writeText("{}")
        assertFalse(OmniRouteManager.isValidOmniRouteDir(root))

        File(root, "node_modules/tsx").mkdirs()
        File(root, "node_modules/tsx/package.json").writeText("{}")
        assertTrue(OmniRouteManager.isValidOmniRouteDir(root))
    }
}
