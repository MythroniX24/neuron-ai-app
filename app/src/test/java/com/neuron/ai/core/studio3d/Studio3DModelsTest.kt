package com.neuron.ai.core.studio3d

import com.neuron.ai.core.agent.AgentActivity
import com.neuron.ai.core.agent.AgentStepMapper
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolDiscoveryEngine
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.permissions.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Studio3DModelsTest {

    @Test
    fun `format registry validates all major 3D import and export formats`() {
        val requiredBoth = listOf("glb", "gltf", "obj", "stl", "ply", "usdz", "dae", "3mf", "fbx", "off", "json")
        requiredBoth.forEach { ext ->
            assertTrue("Expected .$ext exportable", Studio3DFormats.isExportSupported(ext))
            assertTrue("Expected .$ext importable", Studio3DFormats.isImportSupported(ext))
        }
        assertTrue(Studio3DFormats.isImportSupported(".BLEND"))
        assertTrue(Studio3DFormats.isImportSupported("3ds"))
        assertFalse(Studio3DFormats.isExportSupported("exe"))
        assertEquals("model/gltf-binary", Studio3DFormats.mimeFor("GLB"))
        assertEquals("video/mp4", Studio3DFormats.mimeFor(".mp4"))
    }

    @Test
    fun `markers encode, extract, and strip cleanly without leaking to UI`() {
        val asset = Studio3DAssetPayload(
            assetId = "s3d-1234",
            title = "Ocean Lighthouse",
            kind = "model",
            format = "glb",
            filePath = "/tmp/lighthouse.glb",
            previewImagePath = "/tmp/lighthouse_thumb.png",
            modelGlbPath = "/tmp/lighthouse.glb",
            mimeType = "model/gltf-binary",
            sizeBytes = 42_000L,
            meshCount = 8,
            triangleCount = 2400,
            summary = "8 parts · 2400 tris"
        )
        val raw = buildString {
            appendLine("Built 3D scene cleanly.")
            appendLine(Studio3DMarkers.encodeAssetMarker(asset))
            appendLine(Studio3DMarkers.encodeVisionMarker("/tmp/inspect.png"))
        }

        val extractedAssets = Studio3DMarkers.extractAssets(raw)
        assertEquals(1, extractedAssets.size)
        assertEquals("Ocean Lighthouse", extractedAssets.first().title)
        assertEquals(2400, extractedAssets.first().triangleCount)

        val visionPaths = Studio3DMarkers.extractVisionPaths(raw)
        assertEquals(listOf("/tmp/inspect.png"), visionPaths)

        val stripped = Studio3DMarkers.stripInternalMarkers(raw)
        assertEquals("Built 3D scene cleanly.", stripped)
    }

    @Test
    fun `agent step mapper classifies studio3d tools cleanly`() {
        val record = AgentStepMapper.toRecord(
            AgentActivity(
                stepId = "step-3d-1",
                title = "Building 3D model",
                state = AgentActivity.State.DONE,
                toolId = "studio3d.build_scene"
            )
        )
        assertEquals(AgentStepRecord.TYPE_3D_STUDIO, record.type)
        assertEquals(
            "Building 3D model",
            AgentStepMapper.resolveActivityTitle("studio3d.build_scene", "{}", "fallback")
        )
        assertEquals(
            "Simulating 3D physics",
            AgentStepMapper.resolveActivityTitle("studio3d.physics_and_animate", "{}", "fallback")
        )
        assertEquals(
            "Rendering 3D video",
            AgentStepMapper.resolveActivityTitle("studio3d.render_video", "{}", "fallback")
        )
        assertEquals(
            "Showing 3D result",
            AgentStepMapper.resolveActivityTitle("studio3d.present", "{}", "fallback")
        )
    }

    @Test
    fun `tool discovery engine surfaces studio3d domain for 3D and wave queries`() {
        fun fakeTool(id: String): Tool = object : Tool {
            override val id = id
            override val title = id
            override val description = "Studio tool $id"
            override val requiredCapabilities = emptySet<Capability>()
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchemaJson = """{"type":"object","properties":{}}"""
            override suspend fun execute(argumentsJson: String) = ToolResult.Success("")
        }

        val catalog = listOf(
            fakeTool("tool.search"),
            fakeTool("studio3d.build_scene"),
            fakeTool("studio3d.set_environment"),
            fakeTool("studio3d.physics_and_animate"),
            fakeTool("studio3d.inspect"),
            fakeTool("studio3d.render_video"),
            fakeTool("studio3d.import_export"),
            fakeTool("studio3d.present"),
            fakeTool("web.search")
        )

        assertEquals("studio3d", ToolDiscoveryEngine.categoryOf("studio3d.build_scene"))

        val searchOcean = ToolDiscoveryEngine.search("ocean waves water simulation", tools = catalog, limit = 6)
        assertTrue(searchOcean.matches.any { it.tool.id == "studio3d.set_environment" })

        val searchVideo = ToolDiscoveryEngine.search("3d mp4 animation render", tools = catalog, limit = 6)
        assertTrue(searchVideo.matches.any { it.tool.id == "studio3d.render_video" })

        val searchPresent = ToolDiscoveryEngine.search("present 3d model card", tools = catalog, limit = 6)
        assertTrue(searchPresent.matches.any { it.tool.id == "studio3d.present" })

        val searchCar = ToolDiscoveryEngine.search("realistic 3d sports car", tools = catalog, limit = 6)
        assertTrue(searchCar.matches.any { it.tool.id == "studio3d.build_scene" })
        assertTrue(searchCar.matches.any { it.tool.id == "studio3d.inspect" })
    }

    @Test
    fun `interrupted metadata defaults false and preserves interrupted flag`() {
        val normal = com.neuron.ai.core.conversation.MessageMetadata(modelId = "gpt-5")
        assertFalse(normal.isInterrupted)
        val interrupted = normal.copy(isInterrupted = true)
        assertTrue(interrupted.isInterrupted)
    }
}
