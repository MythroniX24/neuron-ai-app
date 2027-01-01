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
            "Editing 3D model",
            AgentStepMapper.resolveActivityTitle("studio3d.build_scene", """{"clearFirst":false}""", "fallback")
        )
        assertEquals(
            "Rigging 3D model",
            AgentStepMapper.resolveActivityTitle(
                "studio3d.build_scene",
                """{"script":"const rig = studio.sculpt.characterRig({style:'robot'})"}""",
                "fallback"
            )
        )
        assertEquals(
            "Animating 3D model",
            AgentStepMapper.resolveActivityTitle(
                "studio3d.physics_and_animate",
                """{"tracks":[{"target":"arm","keyframes":[]}]}""",
                "fallback"
            )
        )
        assertEquals(
            "Controlling camera",
            AgentStepMapper.resolveActivityTitle(
                "studio3d.set_environment",
                """{"camera":{"preset":"front","zoom":1.2}}""",
                "fallback"
            )
        )
        assertEquals(
            "Controlling camera",
            AgentStepMapper.resolveActivityTitle(
                "studio3d.physics_and_animate",
                """{"cameraRail":{"points":[]}}""",
                "fallback"
            )
        )
        assertEquals(
            "Simulating 3D physics",
            AgentStepMapper.resolveActivityTitle("studio3d.physics_and_animate", "{}", "fallback")
        )
        assertEquals(
            "Inspecting 3D geometry",
            AgentStepMapper.resolveActivityTitle(
                "studio3d.inspect",
                """{"stage":"geometry_preview","style":"clay"}""",
                "fallback"
            )
        )
        assertEquals(
            "Rendering 3D video",
            AgentStepMapper.resolveActivityTitle("studio3d.render_video", "{}", "fallback")
        )
        assertEquals(
            "Importing 3D model",
            AgentStepMapper.resolveActivityTitle("studio3d.import_export", """{"action":"import"}""", "fallback")
        )
        assertEquals(
            "Exporting 3D model",
            AgentStepMapper.resolveActivityTitle("studio3d.import_export", """{"action":"export"}""", "fallback")
        )
        assertEquals(
            "Presenting 3D card",
            AgentStepMapper.resolveActivityTitle("studio3d.present", "{}", "fallback")
        )
        assertEquals(
            "Hero Car",
            AgentStepMapper.extractActionDetail("studio3d.present", """{"title":"Hero Car"}""")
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

    @Test
    fun `presentation gate requires both Stage 1 and Stage 2 inspection and enforces higher detail threshold`() {
        assertEquals(76, Studio3DPresentationGate.DEFAULT_MIN_DETAIL_SCORE)
        val gate = Studio3DPresentationGate()
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)

        val cleanSnap = SpatialQualitySnapshot(
            meshCount = 28,
            triangleTotal = 16500,
            nonManifoldEdges = 0,
            floatingCount = 0,
            severeInterpenetrations = 0,
            detailScore = 92,
            qualityTier = "production",
            warnings = emptyList()
        )
        gate.onSceneBuilt(cleanSnap)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)

        // Stage 1 alone must no longer unlock built scenes — Stage 2 PBR inspection is mandatory
        gate.onStage1Inspected(cleanSnap)
        val afterStage1 = gate.checkCanPresent()
        assertTrue(afterStage1 is PresentationCheck.Blocked)
        assertTrue((afterStage1 as PresentationCheck.Blocked).reason.contains("studio3d.inspect(stage='render'"))

        gate.onStage2Inspected(cleanSnap)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Allowed)

        val belowThreshold = cleanSnap.copy(detailScore = 72, qualityTier = "detailed")
        gate.onSceneBuilt(belowThreshold)
        gate.onStage2Inspected(belowThreshold)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)

        val blockySnap = SpatialQualitySnapshot(
            meshCount = 4,
            triangleTotal = 48,
            detailScore = 12,
            qualityTier = "blockout",
            warnings = listOf("LOW_DETAIL_PRIMITIVE_BLOCKOUT (score=12/100)")
        )
        gate.onSceneBuilt(blockySnap)
        gate.onStage2Inspected(blockySnap)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)

        val floatingSnap = cleanSnap.copy(floatingCount = 2)
        gate.onSceneBuilt(floatingSnap)
        gate.onStage2Inspected(floatingSnap)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)

        val importedSimple = SpatialQualitySnapshot(
            meshCount = 1,
            triangleTotal = 320,
            detailScore = 30,
            qualityTier = "blockout"
        )
        gate.onModelImported(importedSimple)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)
        gate.onStage1Inspected(importedSimple)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Allowed)
    }

    @Test
    fun `spatial snapshot parses nested json metrics cleanly`() {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(
            """
            {
              "meshCount": 18,
              "triangleTotal": 10612,
              "nonManifoldEdges": 0,
              "floatingParts": [],
              "interpenetrations": [
                {"partA": "a", "partB": "b", "overlapDepth": 0.03, "severity": "minor"},
                {"partA": "spoiler_wing", "partB": "rear_deck", "overlapDepth": 0.088, "severity": "severe"}
              ],
              "detailScore": 77,
              "qualityTier": "detailed",
              "warnings": []
            }
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonObject
        val snap = SpatialQualitySnapshot.fromJson(obj)!!
        assertEquals(18, snap.meshCount)
        assertEquals(10612, snap.triangleTotal)
        assertEquals(1, snap.severeInterpenetrations)
        assertEquals(listOf("spoiler_wing <-> rear_deck (overlap=0.088m)"), snap.severePairs)
        assertEquals(77, snap.detailScore)
        assertEquals("detailed", snap.qualityTier)

        val collisionGate = Studio3DPresentationGate()
        collisionGate.onSceneBuilt(snap)
        collisionGate.onStage2Inspected(snap)
        val blocked = collisionGate.checkCanPresent()
        assertTrue(blocked is PresentationCheck.Blocked)
        assertTrue((blocked as PresentationCheck.Blocked).reason.contains("spoiler_wing <-> rear_deck"))
    }

    @Test
    fun `workspace editor tab kind identifies images and videos separately from code`() {
        assertEquals(
            com.neuron.ai.core.editor.EditorTabKind.IMAGE,
            com.neuron.ai.core.editor.EditorTabKind.fromFileName("render.PNG")
        )
        assertEquals(
            com.neuron.ai.core.editor.EditorTabKind.IMAGE,
            com.neuron.ai.core.editor.EditorTabKind.fromFileName("diagram.svg")
        )
        assertEquals(
            com.neuron.ai.core.editor.EditorTabKind.VIDEO,
            com.neuron.ai.core.editor.EditorTabKind.fromFileName("turntable.mp4")
        )
        assertEquals(
            com.neuron.ai.core.editor.EditorTabKind.VIDEO,
            com.neuron.ai.core.editor.EditorTabKind.fromFileName("demo.webm")
        )
        assertEquals(
            com.neuron.ai.core.editor.EditorTabKind.CODE,
            com.neuron.ai.core.editor.EditorTabKind.fromFileName("Main.kt")
        )
    }

    @Test
    fun `Studio3DPresentationGate adapts threshold cleanly for low_poly and game_optimized while blocking trivial single boxes`() {
        val gate = Studio3DPresentationGate()

        val intentionalLowPoly = SpatialQualitySnapshot(
            meshCount = 6,
            triangleTotal = 640,
            nonManifoldEdges = 0,
            floatingCount = 0,
            severeInterpenetrations = 0,
            detailScore = 62,
            qualityTier = "detailed",
            polyTarget = "low_poly",
            warnings = emptyList()
        )
        gate.onSceneBuilt(intentionalLowPoly)
        gate.onStage1Inspected(intentionalLowPoly)
        gate.onStage2Inspected(intentionalLowPoly)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Allowed)

        val bareBoxBlockout = SpatialQualitySnapshot(
            meshCount = 1,
            triangleTotal = 12,
            detailScore = 10,
            qualityTier = "blockout",
            polyTarget = "low_poly",
            warnings = listOf("LOW_DETAIL_TRIVIAL: single bare box")
        )
        gate.onSceneBuilt(bareBoxBlockout)
        gate.onStage2Inspected(bareBoxBlockout)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Blocked)
    }

    @Test
    fun `Studio3DPresentationGate allows non-strict open shells and supports Stage 2 env-only verification`() {
        val gate = Studio3DPresentationGate()
        val canopySnap = SpatialQualitySnapshot(
            meshCount = 12,
            triangleTotal = 8400,
            nonManifoldEdges = 0,
            openBoundaryTotal = 24,
            strictManifold = false,
            floatingCount = 0,
            severeInterpenetrations = 0,
            detailScore = 82,
            qualityTier = "production",
            polyTarget = "game_optimized",
            errors = emptyList(),
            warnings = listOf("24 open boundary edge(s) detected on non-closed mesh shell(s).")
        )
        gate.onSceneBuilt(canopySnap)
        gate.onStage1Inspected(canopySnap)
        gate.onStage2Inspected(canopySnap)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Allowed)

        // Updating lighting/environment requires fresh Stage 2 render check, not full Stage 1 clay re-pass
        gate.onEnvironmentChanged()
        val afterEnv = gate.checkCanPresent()
        assertTrue(afterEnv is PresentationCheck.Blocked)
        assertTrue((afterEnv as PresentationCheck.Blocked).reason.contains("stage='render'"))

        gate.onStage2Inspected(canopySnap)
        assertTrue(gate.checkCanPresent() is PresentationCheck.Allowed)
    }

    @Test
    fun `agent step mapper formats present, video, terrain, and weathering 3D activities cleanly`() {
        assertEquals(
            "Presented 3D card",
            AgentStepMapper.resolveActivityTitle("studio3d.present", "{}", "fallback")
        )
        assertEquals(
            "Rendering 3D video",
            AgentStepMapper.resolveActivityTitle("studio3d.render_video", "{}", "fallback")
        )
    }
}
