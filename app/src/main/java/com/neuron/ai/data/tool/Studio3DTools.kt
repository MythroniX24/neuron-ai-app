package com.neuron.ai.data.tool

import android.content.Context
import android.util.Base64
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.studio3d.PresentationCheck
import com.neuron.ai.core.studio3d.SpatialQualitySnapshot
import com.neuron.ai.core.studio3d.Studio3DAssetPayload
import com.neuron.ai.core.studio3d.Studio3DPresentationGate
import com.neuron.ai.core.studio3d.Studio3DFormats
import com.neuron.ai.core.studio3d.Studio3DMarkers
import com.neuron.ai.data.studio3d.Studio3DEngineManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.UUID

/**
 * Headless AI-First 3D Modeling, Animation, Path-Tracing, Ocean Water,
 * Jolt Physics & Video Studio toolset (`studio3d.*`).
 */
object Studio3DTools {

    const val TOOL_BUILD_SCENE = "studio3d.build_scene"
    const val TOOL_SET_ENVIRONMENT = "studio3d.set_environment"
    const val TOOL_PHYSICS_ANIMATE = "studio3d.physics_and_animate"
    const val TOOL_INSPECT = "studio3d.inspect"
    const val TOOL_RENDER_VIDEO = "studio3d.render_video"
    const val TOOL_IMPORT_EXPORT = "studio3d.import_export"
    const val TOOL_PRESENT = "studio3d.present"

    val ALL_TOOL_IDS: Set<String> = setOf(
        TOOL_BUILD_SCENE,
        TOOL_SET_ENVIRONMENT,
        TOOL_PHYSICS_ANIMATE,
        TOOL_INSPECT,
        TOOL_RENDER_VIDEO,
        TOOL_IMPORT_EXPORT,
        TOOL_PRESENT
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun all(
        context: Context,
        engine: Studio3DEngineManager,
        workspaceDirProvider: suspend () -> File,
        externalStorageRootProvider: () -> File?
    ): List<Tool> = listOf(
        BuildScene(engine, workspaceDirProvider),
        SetEnvironment(engine, workspaceDirProvider),
        PhysicsAndAnimate(engine, workspaceDirProvider),
        InspectScene(engine, workspaceDirProvider),
        RenderVideo(engine, workspaceDirProvider),
        ImportExportModel(context, engine, workspaceDirProvider, externalStorageRootProvider),
        PresentAsset(engine, workspaceDirProvider)
    )

    private suspend fun resolveSaveDir(workspaceDirProvider: suspend () -> File): File =
        runCatching { workspaceDirProvider() }.getOrNull() ?: java.io.File("/tmp")

    private fun parseArgs(raw: String): JsonObject =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrDefault(JsonObject(emptyMap()))

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.intVal(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.doubleVal(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private suspend fun exportGlbAndThumbnail(
        engine: Studio3DEngineManager,
        saveDir: File,
        sceneName: String,
        reuseThumbFile: File? = null
    ): Triple<File?, File?, Pair<Int, Int>> {
        val expEnv = engine.executeCommand("export_model", """{"format":"glb"}""", timeoutMs = 35_000L)
        val expRes = expEnv["result"] as? JsonObject
        val glbB64 = (expRes?.get("dataBase64") as? JsonPrimitive)?.contentOrNull
        val glbFile = if (!glbB64.isNullOrBlank()) {
            engine.saveOutputFile(saveDir, sceneName, "glb", glbB64)
        } else null

        var previewFile = reuseThumbFile
        var prevRes: JsonObject? = null
        if (previewFile == null || !previewFile.exists()) {
            val prevEnv = engine.executeCommand(
                "render_stage2",
                """{"engine":"pbr","width":768,"height":576,"multiAngle":false,"fitMarginScale":1.48}""",
                timeoutMs = 35_000L
            )
            prevRes = prevEnv["result"] as? JsonObject
            val pngB64 = (prevRes?.get("pngBase64") as? JsonPrimitive)?.contentOrNull
            previewFile = if (!pngB64.isNullOrBlank()) {
                engine.saveOutputFile(saveDir, "${sceneName}_thumb", "png", pngB64)
            } else null
        }

        var spatial = prevRes?.get("spatial") as? JsonObject
        if (spatial == null) {
            val spEnv = engine.executeCommand("inspect_spatial", "{}", timeoutMs = 15_000L)
            spatial = spEnv["result"] as? JsonObject
        }
        val meshes = (spatial?.get("meshCount") as? JsonPrimitive)?.intOrNull ?: 0
        val tris = (spatial?.get("triangleTotal") as? JsonPrimitive)?.intOrNull ?: 0
        return Triple(glbFile, previewFile, meshes to tris)
    }

    private fun formatSpatialSummary(spatial: JsonObject?): String {
        if (spatial == null) return "Spatial check unavailable."
        val meshes = (spatial["meshCount"] as? JsonPrimitive)?.intOrNull ?: 0
        val tris = (spatial["triangleTotal"] as? JsonPrimitive)?.intOrNull ?: 0
        val budgetMax = (spatial["budgetMax"] as? JsonPrimitive)?.intOrNull
        val nonManifold = (spatial["nonManifoldEdges"] as? JsonPrimitive)?.intOrNull ?: 0
        val openBoundary = (spatial["openBoundaryTotal"] as? JsonPrimitive)?.intOrNull
            ?: (spatial["boundaryEdges"] as? JsonPrimitive)?.intOrNull ?: 0
        val degTris = (spatial["degenerateTris"] as? JsonPrimitive)?.intOrNull ?: 0
        val rawBoxes = (spatial["rawBoxCount"] as? JsonPrimitive)?.intOrNull ?: 0
        val curved = (spatial["curvedPartCount"] as? JsonPrimitive)?.intOrNull ?: 0
        val uniqMats = (spatial["uniqueMaterialCount"] as? JsonPrimitive)?.intOrNull ?: 0
        val score = (spatial["detailScore"] as? JsonPrimitive)?.intOrNull
        val tier = (spatial["qualityTier"] as? JsonPrimitive)?.contentOrNull
        val target = (spatial["polyTarget"] as? JsonPrimitive)?.contentOrNull ?: "high_poly"
        val bMin = spatial["boundsMin"]?.toString() ?: "[]"
        val bMax = spatial["boundsMax"]?.toString() ?: "[]"
        val floatingDetails = (spatial["floatingDetails"] as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val n = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val gap = (obj["gapM"] as? JsonPrimitive)?.contentOrNull ?: "?"
            val nearest = (obj["nearestPart"] as? JsonPrimitive)?.contentOrNull ?: "ground"
            val snap = obj["snapDelta"]?.toString() ?: "[]"
            "$n (gap=${gap}m from $nearest, snapDelta=$snap)"
        }.orEmpty()
        val floating = if (floatingDetails.isNotEmpty()) floatingDetails else {
            (spatial["floatingParts"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        }
        val errors = (spatial["errors"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val warnings = (spatial["warnings"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val severePairs = (spatial["interpenetrations"] as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            if ((obj["severity"] as? JsonPrimitive)?.contentOrNull != "severe") return@mapNotNull null
            val partA = (obj["partA"] as? JsonPrimitive)?.contentOrNull ?: "partA"
            val partB = (obj["partB"] as? JsonPrimitive)?.contentOrNull ?: "partB"
            val depth = (obj["overlapDepth"] as? JsonPrimitive)?.contentOrNull
            val nudge = obj["suggestedNudgeB"]?.toString()
            buildString {
                append("$partA <-> $partB")
                if (!depth.isNullOrBlank()) append(" (${depth}m")
                if (!nudge.isNullOrBlank()) append(", nudgeB=$nudge")
                if (!depth.isNullOrBlank()) append(")")
            }
        }.orEmpty()
        val topHeavy = (spatial["topHeavyParts"] as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val n = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val t = (obj["triangleCount"] as? JsonPrimitive)?.intOrNull ?: 0
            "$n ($t)"
        }.orEmpty()
        val perPartIssues = (spatial["perPartIssues"] as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val n = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val nm = (obj["nonManifold"] as? JsonPrimitive)?.intOrNull ?: 0
            val ob = (obj["openBoundary"] as? JsonPrimitive)?.intOrNull ?: 0
            if (nm == 0 && ob == 0) return@mapNotNull null
            "$n[nm=$nm,open=$ob]"
        }.orEmpty()
        return buildString {
            val scoreStr = if (score != null) " | detailScore=$score/100 ($tier, target=$target)" else ""
            val budgetStr = if (budgetMax != null) "/$budgetMax" else ""
            appendLine("Scene metrics: $meshes mesh(es), $tris$budgetStr tris$scoreStr (curvedParts=$curved, rawBoxes=$rawBoxes, distinctMaterials=$uniqMats), bounds=$bMin..$bMax, nonManifold=$nonManifold, openBoundary=$openBoundary, degTris=$degTris")
            if (topHeavy.isNotEmpty()) appendLine("Top heavy meshes: ${topHeavy.joinToString(", ")}")
            if (perPartIssues.isNotEmpty()) appendLine("Per-part topology issues: ${perPartIssues.take(8).joinToString(", ")}")
            if (floating.isNotEmpty()) appendLine("Floating parts: ${floating.joinToString("; ")}")
            if (severePairs.isNotEmpty()) appendLine("Severe colliding pairs: ${severePairs.take(8).joinToString("; ")}")
            if (errors.isNotEmpty()) appendLine("BLOCKING ERRORS: ${errors.joinToString(" | ")}")
            if (warnings.isNotEmpty()) appendLine("ADVISORY WARNINGS: ${warnings.joinToString(" | ")}")
            val parts = (spatial["parts"] as? JsonArray).orEmpty().take(16)
            if (parts.isNotEmpty()) {
                appendLine("Parts:")
                parts.forEach { el ->
                    val p = el as? JsonObject ?: return@forEach
                    val name = (p["name"] as? JsonPrimitive)?.contentOrNull ?: "part"
                    val center = p["center"]?.toString() ?: "[]"
                    val size = p["size"]?.toString() ?: "[]"
                    val mat = (p["materialPreset"] as? JsonPrimitive)?.contentOrNull ?: "default"
                    appendLine("  - $name: center=$center size=$size mat=$mat")
                }
            }
        }.trim()
    }

    class BuildScene(
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File
    ) : Tool {
        override val id = TOOL_BUILD_SCENE
        override val title = "Build 3D scene"
        override val description =
            "Build high-detail, curved, CAD/Blender-grade 3D models & scenes using NURBS lofts, Coons patches, splined extrusions, Catmull-Clark SubD, Manifold boolean CSG, procedural automotive/mechanical assemblies (`studio.kit.*`), and multi-layer PBR materials. NEVER build vehicles, characters, or realistic props out of flat raw boxes."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 60_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "sceneName": {"type": "string", "description": "Short slug for saved 3D files (e.g. 'sports_car', 'ocean_lighthouse')"},
            "polyTarget": {"type": "string", "enum": ["low_poly", "game_optimized", "high_poly"], "description": "AI-chosen poly/texture/animation budget based on user intent: 'low_poly' (crisp flat-shaded faceted style, 128px maps, light animated hierarchies, 300-4.5k tris), 'game_optimized' (balanced 60fps PBR game asset, 256px maps, smooth rigs, 2k-22k tris), or 'high_poly' (default hero showcase, 512px maps & maximum sculpt/curve fidelity, 12k+ tris). Use `studio.seg(n)` in scripts to auto-scale segments."},
            "clearFirst": {"type": "boolean", "description": "Clear existing scene before building (default true for new models, false when refining/editing)"},
            "undo": {"type": "boolean", "description": "Set true to undo the last modeling step"},
            "finalize": {"type": "boolean", "description": "Default true exports staged GLB+thumbnail. Set false during intermediate build iterations to skip slow GLB serialization until final refinement/present."},
            "autoInspect": {"type": "string", "enum": ["none", "geometry_preview", "render", "both"], "description": "Mega-batch option: run Stage 1 clay/wireframe and/or Stage 2 PBR inspection immediately in the same tool call and attach vision PNGs."},
            "referenceImagePath": {"type": "string", "description": "Optional workspace image path whose width/height/aspect ratio is measured as a proportion guide before building."},
            "environment": {
              "type": "object",
              "description": "Mega-batch environment config applied immediately after build ({hdriPreset, water:{enabled,mode,levelY,windSpeed,waveScale}, groundPlane:{enabled,mirror}, shadows, ao, bloom, ssr, camera:{preset,fitScene}}).",
              "properties": {
                "hdriPreset": {"type": "string"},
                "shadows": {"type": "string"},
                "ao": {"type": "boolean"},
                "bloom": {"type": "boolean"},
                "ssr": {"type": "boolean"},
                "exposure": {"type": "number"},
                "groundPlane": {
                  "type": "object",
                  "properties": {
                    "enabled": {"type": "boolean"},
                    "mirror": {"type": "boolean"},
                    "size": {"type": "number"},
                    "y": {"type": "number"}
                  }
                },
                "water": {
                  "type": "object",
                  "properties": {
                    "enabled": {"type": "boolean"},
                    "mode": {"type": "string"},
                    "levelY": {"type": "number"},
                    "windSpeed": {"type": "number"},
                    "waveScale": {"type": "number"}
                  }
                },
                "camera": {
                  "type": "object",
                  "properties": {
                    "preset": {"type": "string"},
                    "fitScene": {"type": "boolean"},
                    "fov": {"type": "number"}
                  }
                }
              }
            },
            "script": {
              "type": "string",
              "description": "PREFERRED for hero-grade models. Async JS receiving (THREE, studio, scene, Manifold, feral). Axes: +Y up, Y=0 ground, +Z front, +X right. (1) PARAMETRIC SCULPTORS (studio.sculpt.*): completeVehicle, vehicleShell, spacecraft({style:'fighter'|'interceptor'|'shuttle'|'freighter',hullColor,canopyColor,accentColor,weaponLoadout}), characterRig, productShell, archBay, weaponProp({style:'rifle'|'blaster'|'sword'}), furniture({style:'ergonomic_chair'|'lounge_sofa'|'modern_desk'|'table_lamp'}), wingAirfoil, gear, tree. (2) WATER-TIGHT CAD, WEATHERING, DECALS, TERRAIN & VFX: studio.loftWatertight / studio.nurbsLoft / studio.taperedLathe / studio.coonsPatch / studio.extrudeSpline / studio.sweep / studio.subd / studio.roundedBox / studio.sdf.create(...); studio.mat.weathering(obj,{edgeWear,cavityAO}); await studio.decal(target,{position,size,text,shape}); studio.terrain({width,depth,amplitude,biome}); studio.instancedScatter({prototype,surface,count,alignToNormal}); studio.anim.preset(node,'hover_idle'|'turntable'|'wheel_roll'|'rotor_spin'); studio.ik.solve(upper,lower,targetPos); studio.vfx({preset:'thruster'|'smoke'|'sparks'|'wake',position}); studio.annotate(part,label,detail). (3) SOCKET ATTACHMENT & OPEN SHELLS: `studio.attach(child, parent, {socket, embedDepth})`; `studio.allowOpenShell(mesh)`. (4) KITS & MATERIALS: studio.kit.*, studio.detail.*, studio.tex.*, studio.material(preset, color). Call `studio.add(group)`."
            },
            "patch": {
              "type": "array",
              "description": "ULTRA-FAST (<30ms) incremental patch list skipping script re-execution & textures: array of {target, position:[x,y,z], translate:[dx,dy,dz], rotationDeg:[rx,ry,rz], scale:[sx,sy,sz], visible:boolean, material:{...}, mirrorSync:boolean}. Auto-mirrors *_L/*_R pairs unless mirrorSync:false.",
              "items": {
                "type": "object",
                "properties": {
                  "target": {"type": "string"},
                  "position": {"type": "array", "items": {"type": "number"}},
                  "translate": {"type": "array", "items": {"type": "number"}},
                  "rotationDeg": {"type": "array", "items": {"type": "number"}},
                  "scale": {"type": "array", "items": {"type": "number"}},
                  "visible": {"type": "boolean"},
                  "mirrorSync": {"type": "boolean"},
                  "material": {
                    "type": "object",
                    "properties": {
                      "preset": {"type": "string"},
                      "color": {"type": "string"},
                      "roughness": {"type": "number"},
                      "metalness": {"type": "number"},
                      "opacity": {"type": "number"}
                    },
                    "additionalProperties": true
                  }
                }
              }
            },
            "autoFix": {
              "type": "object",
              "description": "Optional pre-inspection auto-cleanup: {removeDegenerateTris:true, capOpenBoundaryLoops:boolean, fixInvertedNormals:boolean, seatRootOnGroundY:0, decimateIfOverBudget:true}",
              "properties": {
                "removeDegenerateTris": {"type": "boolean"},
                "capOpenBoundaryLoops": {"type": "boolean"},
                "fixInvertedNormals": {"type": "boolean"},
                "seatRootOnGroundY": {"type": "boolean"},
                "decimateIfOverBudget": {"type": "boolean"}
              }
            },
            "ops": {
              "type": "array",
              "description": "Optional declarative JSON ops for simple edits or primitives: create_rounded_box, create_nurbs_loft, create_loft, create_subd, create_csg, feral_edit, create_lathe, create_extrude (curveMode:'fillet'|'spline'), create_tube, create_primitive, create_group, mirror_x, transform, set_material, duplicate, scatter, repair_mesh, delete",
              "items": {
                "type": "object",
                "properties": {
                  "op": {"type": "string"},
                  "target": {"type": "string"},
                  "name": {"type": "string"}
                },
                "additionalProperties": true
              }
            }
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val sceneName = args.str("sceneName") ?: "model_3d"

            if (args.bool("undo") == true) {
                val res = engine.executeCommand("undo", "{}")
                val ok = (res["ok"] as? JsonPrimitive)?.booleanOrNull == true
                if (!ok) {
                    return ToolResult.Failure((res["error"] as? JsonPrimitive)?.contentOrNull ?: "Undo failed")
                }
                engine.recordBuildSpatial(null)
                return ToolResult.Success("Undid last 3D Studio operation cleanly. Inspect updated scene before presenting.")
            }

            val clearFirst = args.bool("clearFirst") ?: false
            val explicitPoly = args.str("polyTarget")?.lowercase()?.takeIf {
                it in setOf("low_poly", "game_optimized", "high_poly")
            }
            val polyTarget = explicitPoly ?: engine.activePolyTarget
            engine.activePolyTarget = polyTarget
            val finalize = args.bool("finalize") ?: true
            val autoInspect = args.str("autoInspect")?.lowercase() ?: "none"
            val refImagePath = args.str("referenceImagePath")
            val envBatch = args["environment"] as? JsonObject
            val script = args.str("script")
            val opsArr = args["ops"] as? JsonArray
            val patchArr = args["patch"] as? JsonArray
            val autoFixObj = args["autoFix"] as? JsonObject

            if (script.isNullOrBlank() && opsArr == null && patchArr == null && autoFixObj == null) {
                return ToolResult.Failure("Provide 'script', 'ops', 'patch', or 'autoFix'.")
            }

            val saveDir = resolveSaveDir(workspaceDirProvider)
            var refAspectNote: String? = null
            if (!refImagePath.isNullOrBlank()) {
                val rf = File(refImagePath).let { if (it.isAbsolute) it else File(saveDir.parentFile ?: saveDir, refImagePath) }
                if (rf.exists() && rf.isFile) {
                    val b64 = Base64.encodeToString(rf.readBytes(), Base64.NO_WRAP)
                    val arEnv = engine.executeCommand("inspect_image_aspect", """{"dataBase64":${org.json.JSONObject.quote(b64)}}""", timeoutMs = 10_000L)
                    val arRes = arEnv["result"] as? JsonObject
                    val rw = (arRes?.get("width") as? JsonPrimitive)?.intOrNull
                    val rh = (arRes?.get("height") as? JsonPrimitive)?.intOrNull
                    val label = (arRes?.get("aspectLabel") as? JsonPrimitive)?.contentOrNull
                    if (rw != null && rh != null) {
                        refAspectNote = "Reference image guide (${rf.name}): ${rw}x${rh}px (aspect $label, ${arRes["orientation"]})"
                    }
                }
            }

            val bridgeEnvelope = when {
                patchArr != null -> {
                    val payload = buildJsonObjectString(
                        "patch" to patchArr,
                        "autoFix" to autoFixObj
                    )
                    engine.executeCommand("patch_parts", payload, timeoutMs = 25_000L)
                }
                !script.isNullOrBlank() -> {
                    val payload = buildJsonObjectString(
                        "script" to JsonPrimitive(script),
                        "clearFirst" to JsonPrimitive(clearFirst),
                        "polyTarget" to JsonPrimitive(polyTarget),
                        "autoFix" to autoFixObj
                    )
                    engine.executeCommand("run_script", payload, timeoutMs = 45_000L)
                }
                opsArr != null -> {
                    val payload = buildJsonObjectString(
                        "clearFirst" to JsonPrimitive(clearFirst),
                        "fitCamera" to JsonPrimitive(true),
                        "polyTarget" to JsonPrimitive(polyTarget),
                        "ops" to opsArr,
                        "autoFix" to autoFixObj
                    )
                    engine.executeCommand("scene_ops", payload, timeoutMs = 45_000L)
                }
                else -> {
                    val payload = buildJsonObjectString("autoFix" to autoFixObj)
                    engine.executeCommand("auto_fix", payload, timeoutMs = 30_000L)
                }
            }

            val ok = (bridgeEnvelope["ok"] as? JsonPrimitive)?.booleanOrNull == true
            if (!ok) {
                val errMsg = (bridgeEnvelope["error"] as? JsonPrimitive)?.contentOrNull ?: "Unknown 3D build error"
                return ToolResult.Failure("3D build failed: $errMsg")
            }

            val resultObj = bridgeEnvelope["result"] as? JsonObject
            var spatial = resultObj?.get("spatial") as? JsonObject

            // Optional mega-batch environment setup in the same tool call
            if (envBatch != null) {
                val envMutable = envBatch.toMutableMap()
                val waterObj = envMutable.remove("water") as? JsonObject
                val camObj = envMutable.remove("camera") as? JsonObject
                if (envMutable.isNotEmpty()) {
                    engine.executeCommand("set_environment", JsonObject(envMutable).toString())
                    engine.recordEnvironmentChange()
                }
                if (waterObj != null) {
                    engine.executeCommand("set_water", waterObj.toString(), timeoutMs = 45_000L)
                }
                if (camObj != null) {
                    engine.executeCommand("set_camera", camObj.toString())
                }
            }

            // Optional mega-batch inspection(s) right inside build_scene
            val inspectAttachments = mutableListOf<com.neuron.ai.core.conversation.Attachment>()
            val inspectNotes = mutableListOf<String>()
            var reusablePbrThumb: File? = null
            if (autoInspect == "geometry_preview" || autoInspect == "both") {
                val s1Env = engine.executeCommand("inspect_stage1", """{"style":"clay","multiAngle":true,"width":768,"height":576}""", timeoutMs = 40_000L)
                val s1Res = s1Env["result"] as? JsonObject
                val b64 = (s1Res?.get("pngBase64") as? JsonPrimitive)?.contentOrNull
                if (!b64.isNullOrBlank()) {
                    val (att, vf) = engine.saveVisionAttachment(b64, "stage1_clay")
                    inspectAttachments += att
                    val s1Spatial = s1Res?.get("spatial") as? JsonObject ?: spatial
                    spatial = s1Spatial
                    engine.recordInspectSpatial("geometry_preview", s1Spatial)
                    inspectNotes += "Stage 1 clay contact sheet attached (${vf.name})."
                    inspectNotes += Studio3DMarkers.encodeVisionMarker(vf.absolutePath)
                }
            }
            if (autoInspect == "render" || autoInspect == "both") {
                val s2Env = engine.executeCommand("render_stage2", """{"engine":"pbr","width":768,"height":576,"multiAngle":false,"fitMarginScale":1.48}""", timeoutMs = 40_000L)
                val s2Res = s2Env["result"] as? JsonObject
                val b64 = (s2Res?.get("pngBase64") as? JsonPrimitive)?.contentOrNull
                if (!b64.isNullOrBlank()) {
                    val (att, vf) = engine.saveVisionAttachment(b64, "stage2_pbr")
                    inspectAttachments += att
                    reusablePbrThumb = engine.saveOutputFile(saveDir, "${sceneName}_thumb", "png", b64)
                    val s2Spatial = s2Res?.get("spatial") as? JsonObject ?: spatial
                    spatial = s2Spatial
                    engine.recordInspectSpatial("render", s2Spatial)
                    inspectNotes += "Stage 2 PBR render attached (${vf.name})."
                    inspectNotes += Studio3DMarkers.encodeVisionMarker(vf.absolutePath)
                }
            }

            val shouldExportGlb = finalize || !engine.hasStagedScene()
            val (glbFile, previewFile, meshTris) = if (shouldExportGlb) {
                exportGlbAndThumbnail(engine, saveDir, sceneName, reuseThumbFile = reusablePbrThumb)
            } else {
                val mCount = (spatial?.get("meshCount") as? JsonPrimitive)?.intOrNull ?: 0
                val tCount = (spatial?.get("triangleTotal") as? JsonPrimitive)?.intOrNull ?: 0
                Triple(null, reusablePbrThumb, mCount to tCount)
            }

            val assetId = "s3d-" + UUID.randomUUID().toString().take(8)
            val asset = Studio3DAssetPayload(
                assetId = assetId,
                title = sceneName.replace('_', ' ').replaceFirstChar { it.uppercase() },
                kind = "model",
                format = "glb",
                filePath = glbFile?.absolutePath ?: "",
                previewImagePath = previewFile?.absolutePath,
                modelGlbPath = glbFile?.absolutePath,
                mimeType = "model/gltf-binary",
                sizeBytes = glbFile?.length() ?: 0L,
                meshCount = meshTris.first,
                triangleCount = meshTris.second,
                summary = "${meshTris.first} parts · ${meshTris.second} tris"
            )

            engine.recordAsset(asset)
            engine.markSceneBuilt(sceneName, polyTarget, glbExported = glbFile != null)
            glbFile?.absolutePath?.let { engine.setActiveStagedGlb(it) }
            engine.recordBuildSpatial(spatial)
            val snap = SpatialQualitySnapshot.fromJson(spatial)
            val effectiveMin = snap?.let { Studio3DPresentationGate.minScoreForTarget(it.polyTarget) }
                ?: Studio3DPresentationGate.DEFAULT_MIN_DETAIL_SCORE
            val out = buildString {
                if (refAspectNote != null) appendLine(refAspectNote)
                appendLine("Built 3D scene '$sceneName' internally (assetId=${asset.assetId}, polyTarget=$polyTarget; NOT presented to the user yet).")
                appendLine(formatSpatialSummary(spatial))
                inspectNotes.forEach { appendLine(it) }
                if (snap != null && snap.detailScore < effectiveMin) {
                    appendLine("QUALITY NOTICE: detailScore=${snap.detailScore}/100 is below $effectiveMin for polyTarget=${snap.polyTarget}. Refine geometry, materials & silhouette details before presenting.")
                }
                if (glbFile != null) appendLine("Internal staging GLB: ${glbFile.length()} bytes (hidden from user until `studio3d_present`).")
                else appendLine("Skipped intermediate GLB serialization (finalize=false); will auto-export cleanly on `studio3d_present`.")
                append("Next: Inspect Stage 1 geometry (`studio3d_inspect(stage='geometry_preview')`), refine proportions/clipping if needed, inspect Stage 2 PBR (`studio3d_inspect(stage='render', engine='pbr')`), and call `studio3d_present` ONLY when perfected. Do NOT emit an A2UI FileCard for this model.")
            }
            return ToolResult.Success(out, attachments = inspectAttachments)
        }
    }

    class SetEnvironment(
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File
    ) : Tool {
        override val id = TOOL_SET_ENVIRONMENT
        override val title = "Configure 3D environment & water"
        override val description =
            "Set HDRI sky/lighting ('studio', 'golden_hour', 'sunny_sky', 'overcast', 'sunset', 'night_moon', 'warehouse', 'dramatic_rim', or custom .hdr/.exr path), Cascaded Shadows (CSM), planar mirror Reflector ground, SSR reflections, N8AO, bloom, AND realistic Ultra-Water FFT ocean waves / pool water."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 45_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "hdriPreset": {"type": "string", "enum": ["studio", "showroom_white", "golden_hour", "sunny_sky", "overcast", "sunset", "night_moon", "warehouse", "dramatic_rim"]},
            "hdriPath": {"type": "string", "description": "Optional workspace path to .hdr or .exr file"},
            "sunElevationDeg": {"type": "number"},
            "sunAzimuthDeg": {"type": "number"},
            "sunIntensity": {"type": "number"},
            "shadows": {"type": "string", "enum": ["standard", "csm", "off"]},
            "shadowQuality": {"type": "string", "enum": ["soft", "crisp"]},
            "ssr": {"type": "boolean"},
            "ao": {"type": "boolean"},
            "bloom": {"type": "boolean"},
            "exposure": {"type": "number"},
            "fogDensity": {"type": "number"},
            "groundPlane": {
              "type": "object",
              "description": "{enabled: boolean, size: number, y: number, mirror: boolean, material: {preset: 'asphalt'|'marble'|'wood'|'metal'|'default', color: '#...'}}",
              "properties": {
                "enabled": {"type": "boolean"},
                "size": {"type": "number"},
                "y": {"type": "number"},
                "mirror": {"type": "boolean"},
                "material": {
                  "type": "object",
                  "properties": {
                    "preset": {"type": "string"},
                    "color": {"type": "string"}
                  }
                }
              }
            },
            "water": {
              "type": "object",
              "description": "{enabled: boolean, mode: 'ocean'|'pool'|'calm', levelY: number, windSpeed: number, waveScale: number, waterColor: '#...', foamTint: '#...'}",
              "properties": {
                "enabled": {"type": "boolean"},
                "mode": {"type": "string", "enum": ["ocean", "pool", "calm"]},
                "levelY": {"type": "number"},
                "windSpeed": {"type": "number"},
                "waveScale": {"type": "number"},
                "waterColor": {"type": "string"},
                "foamTint": {"type": "string"}
              }
            },
            "camera": {
              "type": "object",
              "properties": {
                "preset": {"type": "string"},
                "position": {"type": "array", "items": {"type": "number"}},
                "target": {"type": "array", "items": {"type": "number"}},
                "fov": {"type": "number"},
                "fitScene": {"type": "boolean"}
              }
            }
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val saveDir = resolveSaveDir(workspaceDirProvider)
            val envMutable = args.toMutableMap()

            val hdriPath = args.str("hdriPath")
            if (!hdriPath.isNullOrBlank()) {
                val file = File(hdriPath).let { if (it.isAbsolute) it else File(saveDir.parentFile ?: saveDir, hdriPath) }
                if (file.exists()) {
                    val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                    envMutable["hdriDataBase64"] = JsonPrimitive(b64)
                    envMutable["hdriExtension"] = JsonPrimitive(file.extension)
                }
            }

            val waterObj = envMutable.remove("water") as? JsonObject
            val cameraObj = envMutable.remove("camera") as? JsonObject

            val envRes = engine.executeCommand("set_environment", JsonObject(envMutable).toString())
            if ((envRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                return ToolResult.Failure("Environment setup failed: ${(envRes["error"] as? JsonPrimitive)?.contentOrNull}")
            }
            engine.recordEnvironmentChange()

            val waterEnabled = (waterObj?.get("enabled") as? JsonPrimitive)?.booleanOrNull == true
            if (waterObj != null) {
                val wRes = engine.executeCommand("set_water", waterObj.toString(), timeoutMs = 45_000L)
                if ((wRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                    return ToolResult.Failure("Water system failed: ${(wRes["error"] as? JsonPrimitive)?.contentOrNull}")
                }
            }

            if (cameraObj != null) {
                engine.executeCommand("set_camera", cameraObj.toString())
            }

            return ToolResult.Success(
                buildString {
                    append("Updated 3D environment (HDRI/shadows/postFX")
                    if (waterEnabled) append(" + Ultra-Water ocean waves")
                    if (waterObj != null && !waterEnabled) append(" + water disabled")
                    if (cameraObj != null) append(" + camera framing")
                    append("). Call `studio3d_inspect` to view the updated scene.")
                }
            )
        }
    }

    class PhysicsAndAnimate(
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File
    ) : Tool {
        override val id = TOOL_PHYSICS_ANIMATE
        override val title = "Simulate physics & animate 3D scene"
        override val description =
            "Compile smooth keyframe animations & spline camera rails (with lookAt tracking & DOF), OR run JoltPhysics rigid-body collisions, hinges/sliders/constraints, and ocean buoyancy impulses baked cleanly into replayable keyframes."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 60_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "sceneName": {"type": "string"},
            "tracks": {
              "type": "array",
              "description": "Array of {targetName, loop, keyframes:[{time, position, rotationDeg, scale, easing}]}",
              "items": {
                "type": "object",
                "properties": {
                  "targetName": {"type": "string"},
                  "loop": {"type": "string", "enum": ["repeat", "once", "pingpong"]},
                  "keyframes": {
                    "type": "array",
                    "items": {
                      "type": "object",
                      "properties": {
                        "time": {"type": "number"},
                        "position": {"type": "array", "items": {"type": "number"}},
                        "rotationDeg": {"type": "array", "items": {"type": "number"}},
                        "scale": {"type": "array", "items": {"type": "number"}},
                        "easing": {"type": "string"}
                      }
                    }
                  }
                }
              }
            },
            "cameraRail": {
              "type": "object",
              "description": "{duration, points:[[x,y,z],...], lookAt:[x,y,z]|'partName', fovs:[45,35], closed:boolean}",
              "properties": {
                "duration": {"type": "number"},
                "points": {"type": "array", "items": {"type": "array", "items": {"type": "number"}}},
                "lookAt": {"type": "string"},
                "fovs": {"type": "array", "items": {"type": "number"}},
                "closed": {"type": "boolean"}
              }
            },
            "physics": {
              "type": "object",
              "description": "{gravity:[0,-9.81,0], durationSec:3.0, fps:30, bodies:[{nodeName, motionType:'dynamic|static|kinematic', shape:'auto_box|sphere|capsule|cylinder|mesh_convex|ground_plane', mass, restitution, friction, buoyancy, buoyancyStrength, initialVelocity}], constraints:[{type:'hinge|slider|distance|point|fixed', bodyA, bodyB, pivotA, pivotB, axis}]}",
              "properties": {
                "gravity": {"type": "array", "items": {"type": "number"}},
                "durationSec": {"type": "number"},
                "fps": {"type": "integer"},
                "bodies": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "nodeName": {"type": "string"},
                      "motionType": {"type": "string", "enum": ["dynamic", "static", "kinematic"]},
                      "shape": {"type": "string"},
                      "mass": {"type": "number"},
                      "restitution": {"type": "number"},
                      "friction": {"type": "number"},
                      "buoyancy": {"type": "boolean"},
                      "buoyancyStrength": {"type": "number"},
                      "initialVelocity": {"type": "array", "items": {"type": "number"}}
                    }
                  }
                },
                "constraints": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "type": {"type": "string"},
                      "bodyA": {"type": "string"},
                      "bodyB": {"type": "string"},
                      "pivotA": {"type": "array", "items": {"type": "number"}},
                      "pivotB": {"type": "array", "items": {"type": "number"}},
                      "axis": {"type": "array", "items": {"type": "number"}},
                      "minLimit": {"type": "number"},
                      "maxLimit": {"type": "number"},
                      "motorVelocity": {"type": "number"}
                    }
                  }
                }
              }
            }
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val sceneName = args.str("sceneName") ?: "animated_scene"
            val notes = mutableListOf<String>()

            val physObj = args["physics"] as? JsonObject
            if (physObj != null) {
                val pRes = engine.executeCommand("physics_simulate", physObj.toString(), timeoutMs = 55_000L)
                if ((pRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                    return ToolResult.Failure("Jolt Physics failed: ${(pRes["error"] as? JsonPrimitive)?.contentOrNull}")
                }
                val resData = pRes["result"] as? JsonObject
                notes += "Jolt Physics simulated ${resData?.get("steps")} steps (${resData?.get("durationSec")}s) and baked keyframes."
            }

            if (args["tracks"] != null || args["cameraRail"] != null) {
                val animPayload = buildJsonObjectString(
                    "tracks" to args["tracks"],
                    "cameraRail" to args["cameraRail"]
                )
                val aRes = engine.executeCommand("set_animation", animPayload)
                if ((aRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                    return ToolResult.Failure("Animation setup failed: ${(aRes["error"] as? JsonPrimitive)?.contentOrNull}")
                }
                val resData = aRes["result"] as? JsonObject
                notes += "Compiled animations (duration=${resData?.get("duration")}s)."
            }

            if (notes.isEmpty()) {
                return ToolResult.Failure("Provide 'physics', 'tracks', or 'cameraRail'.")
            }

            val saveDir = resolveSaveDir(workspaceDirProvider)
            val (glbFile, previewFile, meshTris) = exportGlbAndThumbnail(engine, saveDir, sceneName)
            val asset = Studio3DAssetPayload(
                assetId = "s3d-" + UUID.randomUUID().toString().take(8),
                title = sceneName.replace('_', ' ').replaceFirstChar { it.uppercase() },
                kind = if (physObj != null) "simulation" else "animation",
                format = "glb",
                filePath = glbFile?.absolutePath ?: "",
                previewImagePath = previewFile?.absolutePath,
                modelGlbPath = glbFile?.absolutePath,
                mimeType = "model/gltf-binary",
                sizeBytes = glbFile?.length() ?: 0L,
                meshCount = meshTris.first,
                triangleCount = meshTris.second,
                summary = notes.joinToString(" · ")
            )

            engine.recordAsset(asset)
            engine.recordAnimationUpdate()
            return ToolResult.Success(
                buildString {
                    appendLine(notes.joinToString("\n"))
                    if (glbFile != null) append("Updated internal 3D staging asset (assetId=${asset.assetId}, ${glbFile.length()} bytes; not shown to user yet). Call `studio3d_inspect` and then `studio3d_present` when finalized.")
                }
            )
        }
    }

    class InspectScene(
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File
    ) : Tool {
        override val id = TOOL_INSPECT
        override val title = "Inspect 3D render & geometry"
        override val description =
            "Two-stage visual inspection attached directly as image input for multimodal AI self-review: Stage 1 ('geometry_preview' — ultra-fast wireframe, clay 4-angle contact sheet, or animation pose_strip + spatial collision check) and Stage 2 ('render' — full lit PBR/SSR/N8AO or GPU BVH path-traced render)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 45_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "stage": {"type": "string", "enum": ["geometry_preview", "render"], "description": "Use 'geometry_preview' first ('bina render kiya' fast shape check), then 'render' ('render karne ke baad' lighting/material/pathtrace check)."},
            "style": {"type": "string", "enum": ["clay", "wireframe", "pose_strip"], "description": "Used when stage='geometry_preview'."},
            "engine": {"type": "string", "enum": ["pbr", "pathtracer"], "description": "Used when stage='render'. 'pathtracer' enables progressive BVH ray/path tracing."},
            "samples": {"type": "integer", "description": "Path tracer sample count (default 16)."},
            "multiAngle": {"type": "boolean", "description": "Capture 2x2 4-angle contact sheet (default true for geometry_preview)."},
            "durationSec": {"type": "number"},
            "width": {"type": "integer"},
            "height": {"type": "integer"}
          },
          "required": ["stage"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val stage = args.str("stage") ?: "geometry_preview"
            val style = args.str("style") ?: "clay"
            val defaultW = if (stage == "geometry_preview") 512 else 1024
            val defaultH = if (stage == "geometry_preview") 512 else 768
            val width = (args.intVal("width") ?: defaultW).coerceIn(320, 1440)
            val height = (args.intVal("height") ?: defaultH).coerceIn(240, 1080)

            val envRes = if (stage == "geometry_preview" && style == "pose_strip") {
                val dur = args.doubleVal("durationSec") ?: 3.0
                engine.executeCommand("inspect_pose_strip", """{"durationSec":$dur,"width":$width,"height":$height}""")
            } else if (stage == "geometry_preview") {
                val multi = args.bool("multiAngle") ?: true
                engine.executeCommand(
                    "inspect_stage1",
                    """{"style":"$style","multiAngle":$multi,"width":$width,"height":$height}"""
                )
            } else {
                val renderEngine = args.str("engine") ?: "pbr"
                val samples = (args.intVal("samples") ?: 16).coerceIn(2, 64)
                val multi = args.bool("multiAngle") ?: false
                engine.executeCommand(
                    "render_stage2",
                    """{"engine":"$renderEngine","samples":$samples,"multiAngle":$multi,"width":$width,"height":$height}""",
                    timeoutMs = 50_000L
                )
            }

            if ((envRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                return ToolResult.Failure("3D inspection failed: ${(envRes["error"] as? JsonPrimitive)?.contentOrNull}")
            }
            val resObj = envRes["result"] as? JsonObject ?: return ToolResult.Failure("Empty inspection result")
            val pngB64 = (resObj["pngBase64"] as? JsonPrimitive)?.contentOrNull
                ?: return ToolResult.Failure("Inspection did not emit PNG frame")

            val label = if (stage == "geometry_preview") "stage1_$style" else "stage2_${args.str("engine") ?: "pbr"}"
            val (attachment, visionFile) = engine.saveVisionAttachment(pngB64, label)
            val saveDir = resolveSaveDir(workspaceDirProvider)
            val savedPng = engine.saveOutputFile(saveDir, label, "png", pngB64)
            val spatial = resObj["spatial"] as? JsonObject
            engine.recordInspectSpatial(stage, spatial)

            val out = buildString {
                appendLine("3D Inspection ($label) captured and attached to vision input (${savedPng.absolutePath}).")
                appendLine(formatSpatialSummary(spatial))
                val samplesRendered = (resObj["samplesRendered"] as? JsonPrimitive)?.intOrNull
                val elapsedMs = (resObj["elapsedMs"] as? JsonPrimitive)?.intOrNull
                val fallbackUsed = (resObj["fallbackUsed"] as? JsonPrimitive)?.booleanOrNull == true
                if (samplesRendered != null) {
                    if (fallbackUsed) {
                        appendLine("Mobile PBR Render: captured cleanly (hardware path-tracer unavailable on mobile WebGL; ${elapsedMs ?: 0} ms).")
                    } else {
                        appendLine("Path Tracer: $samplesRendered samples in ${elapsedMs ?: 0}ms.")
                    }
                }
                append(Studio3DMarkers.encodeVisionMarker(visionFile.absolutePath))
            }
            return ToolResult.Success(out, attachments = listOf(attachment))
        }
    }

    class RenderVideo(
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File
    ) : Tool {
        override val id = TOOL_RENDER_VIDEO
        override val title = "Render 3D animation video"
        override val description =
            "Render deterministic smooth video (.mp4 via Mediabunny WebCodecs / .webm fallback) of the 3D scene, animations, camera rail, ocean waves, and physics."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 90_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "sceneName": {"type": "string"},
            "durationSec": {"type": "number", "description": "Duration in seconds (0.5 - 20s, default 4s)"},
            "fps": {"type": "integer", "description": "Frames per second (12 - 60, default 24)"},
            "width": {"type": "integer", "description": "Video width (default 720)"},
            "height": {"type": "integer", "description": "Video height (default 720)"}
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val sceneName = args.str("sceneName") ?: "render_3d"
            val dur = (args.doubleVal("durationSec") ?: 4.0).coerceIn(0.5, 20.0)
            val fps = (args.intVal("fps") ?: 24).coerceIn(12, 60)
            val width = (args.intVal("width") ?: 720).coerceIn(320, 1280)
            val height = (args.intVal("height") ?: 720).coerceIn(240, 1280)

            val resEnv = engine.executeCommand(
                "render_video",
                """{"durationSec":$dur,"fps":$fps,"width":$width,"height":$height}""",
                timeoutMs = 85_000L
            )
            if ((resEnv["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                return ToolResult.Failure("Video render failed: ${(resEnv["error"] as? JsonPrimitive)?.contentOrNull}")
            }
            val resObj = resEnv["result"] as? JsonObject ?: return ToolResult.Failure("Empty video response")
            val vidB64 = (resObj["videoBase64"] as? JsonPrimitive)?.contentOrNull
                ?: return ToolResult.Failure("Missing rendered video bytes")
            val ext = (resObj["extension"] as? JsonPrimitive)?.contentOrNull ?: "mp4"
            val mime = (resObj["mimeType"] as? JsonPrimitive)?.contentOrNull ?: "video/mp4"
            val encoder = (resObj["encoder"] as? JsonPrimitive)?.contentOrNull ?: "mp4"

            val saveDir = resolveSaveDir(workspaceDirProvider)
            val videoFile = engine.saveOutputFile(saveDir, sceneName, ext, vidB64)
            val (glbFile, thumbFile, meshTris) = exportGlbAndThumbnail(engine, saveDir, sceneName)

            val asset = Studio3DAssetPayload(
                assetId = "s3d-" + UUID.randomUUID().toString().take(8),
                title = "${sceneName.replace('_', ' ').replaceFirstChar { it.uppercase() }} (${dur.toInt()}s Video)",
                kind = "video",
                format = ext,
                filePath = videoFile.absolutePath,
                previewImagePath = thumbFile?.absolutePath,
                modelGlbPath = glbFile?.absolutePath,
                mimeType = mime,
                sizeBytes = videoFile.length(),
                meshCount = meshTris.first,
                triangleCount = meshTris.second,
                summary = "${dur}s · ${fps}fps · ${width}x${height} · $encoder"
            )

            engine.recordAsset(asset)
            engine.recordAnimationUpdate()
            return ToolResult.Success(
                buildString {
                    appendLine("Rendered 3D video internally ($encoder, assetId=${asset.assetId}, ${videoFile.length()} bytes; not shown to user yet).")
                    if (glbFile != null) append("Companion 3D scene staged (${glbFile.length()} bytes). Call `studio3d_present` when ready to show this video card in chat.")
                }
            )
        }
    }

    class ImportExportModel(
        private val context: Context,
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File,
        private val externalStorageRootProvider: () -> File?
    ) : Tool {
        override val id = TOOL_IMPORT_EXPORT
        override val title = "Import or export 3D model format"
        override val description =
            "Import any 3D file (.glb, .gltf, .obj, .stl, .ply, .usdz, .dae, .3mf, .fbx, .blend, .3ds, .lwo, etc.) into the studio scene OR export the current studio scene into any 3D extension (.glb, .gltf, .obj, .stl, .ply, .usdz, .dae, .3mf, .fbx, .off, .json)."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ, Capability.FILESYSTEM_WRITE)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 60_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "action": {"type": "string", "enum": ["import", "export"]},
            "path": {"type": "string", "description": "File path to import from (for action='import')"},
            "format": {"type": "string", "description": "Target export format: glb, gltf, obj, stl, ply, usdz, dae, 3mf, fbx, off, json"},
            "fileName": {"type": "string", "description": "Output filename stem (without extension)"}
          },
          "required": ["action"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val action = args.str("action")?.lowercase() ?: "export"
            val saveDir = resolveSaveDir(workspaceDirProvider)

            if (action == "import") {
                val rawPath = args.str("path") ?: return ToolResult.Failure("'path' is required for import")
                val resolved = resolveReadableFile(rawPath, saveDir)
                    ?: return ToolResult.Failure("3D model file not found: $rawPath")
                val ext = Studio3DFormats.normalizeExtension(resolved.extension)
                if (!Studio3DFormats.isImportSupported(ext)) {
                    return ToolResult.Failure("Unsupported 3D import format '.$ext'. Supported: ${Studio3DFormats.IMPORTABLE_FORMATS.sorted().joinToString()}")
                }
                val b64 = Base64.encodeToString(resolved.readBytes(), Base64.NO_WRAP)
                val mtlText = if (ext == "obj") {
                    val siblingMtl = File(resolved.parentFile, "${resolved.nameWithoutExtension}.mtl")
                    if (siblingMtl.exists() && siblingMtl.isFile) runCatching { siblingMtl.readText(Charsets.UTF_8) }.getOrNull() else null
                } else null
                val payload = buildString {
                    append("""{"fileName":${org.json.JSONObject.quote(resolved.name)},"dataBase64":${org.json.JSONObject.quote(b64)},"clearFirst":true""")
                    if (!mtlText.isNullOrBlank()) {
                        append(""","mtlText":${org.json.JSONObject.quote(mtlText)}""")
                    }
                    append("}")
                }
                val envRes = engine.executeCommand("import_model", payload, timeoutMs = 55_000L)
                if ((envRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                    return ToolResult.Failure("Import failed: ${(envRes["error"] as? JsonPrimitive)?.contentOrNull}")
                }
                val resObj = envRes["result"] as? JsonObject
                val spatial = resObj?.get("spatial") as? JsonObject
                if (ext == "glb" || ext == "gltf") {
                    engine.setActiveStagedGlb(resolved.absolutePath)
                }
                engine.recordImportSpatial(spatial)
                return ToolResult.Success(
                    buildString {
                        appendLine("Imported '${resolved.name}' via ${resObj?.get("importer")} (animations=${resObj?.get("animations")}).")
                        append(formatSpatialSummary(spatial))
                    }
                )
            }

            // Export (apply strict manifold hygiene automatically for 3D-print .stl/.3mf formats)
            val format = Studio3DFormats.normalizeExtension(args.str("format") ?: "glb")
            if (!Studio3DFormats.isExportSupported(format)) {
                return ToolResult.Failure("Unsupported export format '.$format'. Supported: ${Studio3DFormats.EXPORTABLE_FORMATS.sorted().joinToString()}")
            }
            if (format == "stl" || format == "3mf") {
                val fixRes = engine.executeCommand(
                    "auto_fix",
                    """{"autoFix":{"removeDegenerateTris":true,"capOpenBoundaryLoops":true,"fixInvertedNormals":true,"decimateIfOverBudget":false},"strictManifold":true}""",
                    timeoutMs = 30_000L
                )
                val fixSpatial = (fixRes["result"] as? JsonObject)?.get("spatial") as? JsonObject
                val errs = (fixSpatial?.get("errors") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                if (errs.isNotEmpty()) {
                    return ToolResult.Failure("Strict 3D-print manifold check failed for .$format export: ${errs.joinToString("; ")}. Repair geometry before exporting printable mesh.")
                }
            }
            val fileStem = args.str("fileName") ?: "export_3d"
            val expRes = engine.executeCommand(
                "export_model",
                """{"format":"$format","fileStem":${org.json.JSONObject.quote(fileStem)}}""",
                timeoutMs = 45_000L
            )
            if ((expRes["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
                return ToolResult.Failure("Export failed: ${(expRes["error"] as? JsonPrimitive)?.contentOrNull}")
            }
            val resObj = expRes["result"] as? JsonObject ?: return ToolResult.Failure("Empty export response")
            val b64 = (resObj["dataBase64"] as? JsonPrimitive)?.contentOrNull
                ?: return ToolResult.Failure("Missing exported bytes")
            val mtlText = (resObj["mtlText"] as? JsonPrimitive)?.contentOrNull
            val printCheck = resObj["printCheck"] as? JsonObject
            val decodedBytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
            if (decodedBytes == null || decodedBytes.isEmpty()) {
                return ToolResult.Failure("Export failed: exported $format file is empty (0 bytes).")
            }
            val outFile = engine.saveOutputFile(saveDir, fileStem, format, b64)
            val mtlFile = if (format == "obj" && !mtlText.isNullOrBlank()) {
                engine.saveCompanionTextFile(saveDir, fileStem, "mtl", mtlText)
            } else null
            val (glbFile, thumbFile, meshTris) = if (format == "glb") {
                val prev = exportGlbAndThumbnail(engine, saveDir, fileStem)
                Triple(outFile, prev.second, prev.third)
            } else {
                exportGlbAndThumbnail(engine, saveDir, fileStem)
            }
            if (glbFile != null && glbFile.exists() && glbFile.length() > 0L) {
                engine.setActiveStagedGlb(glbFile.absolutePath)
                engine.isGlbDirty = false
            }

            val asset = Studio3DAssetPayload(
                assetId = "s3d-" + UUID.randomUUID().toString().take(8),
                title = "$fileStem.${format}",
                kind = "model",
                format = format,
                filePath = outFile.absolutePath,
                previewImagePath = thumbFile?.absolutePath,
                modelGlbPath = glbFile?.absolutePath,
                mimeType = Studio3DFormats.mimeFor(format),
                sizeBytes = outFile.length(),
                meshCount = meshTris.first,
                triangleCount = meshTris.second,
                summary = "${format.uppercase()} · ${outFile.length()} bytes",
                exportedFormats = listOf(format)
            )

            engine.recordAsset(asset)
            engine.recordAnimationUpdate()
            return ToolResult.Success(
                buildString {
                    appendLine("Exported 3D model (assetId=${asset.assetId}) to ${outFile.absolutePath} (${outFile.length()} bytes)")
                    if (mtlFile != null) appendLine("Companion PBR material library saved: ${mtlFile.absolutePath}")
                    if (printCheck != null) {
                        val vol = printCheck["volumeCm3"]
                        val overhang = printCheck["overhangPercent"]
                        val supports = printCheck["needsSupports"]
                        val filament = printCheck["estimatedFilamentGrams"]
                        val boundsMm = printCheck["boundsMm"]
                        appendLine("3D-Print Check: bounds=${boundsMm}mm, volume=${vol}cm³, overhang=${overhang}% (supportsNeeded=$supports), estPLA=${filament}g")
                    }
                    append("Call `studio3d_present` at the end if you want to display this 3D file card in chat.")
                }
            )
        }

        private fun resolveReadableFile(rawPath: String, workspaceDir: File): File? {
            val clean = rawPath.trim().trim('"', '\'', '`')
            val direct = File(clean)
            if (direct.isAbsolute && direct.exists()) return direct
            val stripped = clean.removePrefix("/")
                .removePrefix("workspace/")
                .removePrefix("studio3d/")
            val candidates = buildList {
                add(File(workspaceDir, clean))
                add(File(workspaceDir, "studio3d/$clean"))
                add(File(workspaceDir, "studio3d/$stripped"))
                add(File(context.filesDir, clean))
                add(File(context.filesDir, "studio3d/$stripped"))
                add(File(context.filesDir, "workspace/$stripped"))
                externalStorageRootProvider()?.let { ext ->
                    add(File(ext, clean))
                    add(File(ext, "Download/$clean"))
                    add(File(ext, "Download/NeuronAI/$clean"))
                    add(File(ext, "Download/NeuronAI/studio3d/$stripped"))
                }
            }
            return candidates.firstOrNull { it.exists() && it.isFile }
        }
    }

    class PresentAsset(
        private val engine: Studio3DEngineManager,
        private val workspaceDirProvider: suspend () -> File
    ) : Tool {
        override val id = TOOL_PRESENT
        override val title = "Present 3D result card"
        override val description =
            "Display the finalized interactive 3D Model or MP4 Video preview card in the chat. Call this ONCE at the very end ONLY when the final model/render/video is finished and ready for the user."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 45_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "assetIdOrPath": {"type": "string", "description": "Optional assetId or saved file path; omit to present the most recent finalized 3D asset or video"},
            "title": {"type": "string", "description": "Clean card title shown to the user"},
            "summary": {"type": "string", "description": "Short subtitle describing the final model or video"}
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseArgs(argumentsJson)
            val query = args.str("assetIdOrPath")
                ?: args.str("assetId")
                ?: args.str("filePath")
                ?: args.str("path")
            var found = engine.findAssetForPresentation(query)
                ?: return ToolResult.Failure("No built or rendered 3D asset found to present yet.")

            when (val gate = engine.validateForPresentation(isVideo = (found.kind == "video"))) {
                is PresentationCheck.Blocked -> return ToolResult.Failure(gate.reason)
                PresentationCheck.Allowed -> Unit
            }

            // Lazy-GLB flush: if finalize=false was used during iterative builds, export GLB+thumbnail once now!
            if (found.kind == "model" && (engine.isGlbDirty || found.filePath.isBlank() || !File(found.filePath).exists())) {
                val saveDir = resolveSaveDir(workspaceDirProvider)
                val (glbFile, prevFile, meshTris) = exportGlbAndThumbnail(
                    engine,
                    saveDir,
                    engine.lastSceneName,
                    reuseThumbFile = found.previewImagePath?.let(::File)?.takeIf { it.exists() }
                )
                if (glbFile != null) {
                    engine.setActiveStagedGlb(glbFile.absolutePath)
                    engine.isGlbDirty = false
                    found = found.copy(
                        filePath = glbFile.absolutePath,
                        previewImagePath = prevFile?.absolutePath ?: found.previewImagePath,
                        modelGlbPath = glbFile.absolutePath,
                        sizeBytes = glbFile.length(),
                        meshCount = if (meshTris.first > 0) meshTris.first else found.meshCount,
                        triangleCount = if (meshTris.second > 0) meshTris.second else found.triangleCount
                    )
                    engine.recordAsset(found)
                }
            }

            val updated = found.copy(
                title = args.str("title") ?: found.title,
                summary = args.str("summary") ?: found.summary
            )
            return ToolResult.Success(
                buildString {
                    appendLine("Presented '${updated.title}' (${updated.format.uppercase()}, ${updated.filePath}) as an interactive 3D card in chat.")
                    append(Studio3DMarkers.encodeAssetMarker(updated))
                }
            )
        }
    }

    private fun buildJsonObjectString(vararg entries: Pair<String, kotlinx.serialization.json.JsonElement?>): String {
        val map = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        entries.forEach { (k, v) -> if (v != null) map[k] = v }
        return JsonObject(map).toString()
    }
}
