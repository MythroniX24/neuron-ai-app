package com.neuron.ai.ui.chat.diagram

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class DiagramPoint(
    val id: String,
    var label: String,
    var x: Float,
    var y: Float,
    val color: String? = null
)

data class DiagramLine(
    val from: String,
    val to: String,
    var label: String? = null,
    var length: String? = null,
    val isDashed: Boolean = false,
    val color: String? = null
)

data class DiagramAngle(
    val vertex: String,
    val p1: String,
    val p2: String,
    var label: String? = null,
    var degrees: Float? = null,
    val isRightAngle: Boolean = false
)

data class DiagramCircle(
    val center: String,
    var radius: Float = 90f,
    var radiusY: Float? = null,
    var cx: Float? = null,
    var cy: Float? = null,
    var radiusLabel: String? = null,
    val showChord: Boolean = false,
    val chordP1: String? = null,
    val chordP2: String? = null,
    val showRadius: Boolean = true,
    val filled: Boolean = true,
    val fillColor: String? = null,
    val strokeColor: String? = null,
    val isDashed: Boolean = false,
    val cutout: Boolean = false
)

data class DiagramArc(
    val center: String? = null,
    val cx: Float? = null,
    val cy: Float? = null,
    val radius: Float = 80f,
    val radiusY: Float? = null,
    val startAngle: Float = 0f,
    val sweepAngle: Float = 90f,
    val useCenter: Boolean = false,
    val filled: Boolean = true,
    val color: String? = null,
    val isDashed: Boolean = false,
    val label: String? = null
)

data class DiagramPolygon(
    val pointIds: List<String> = emptyList(),
    val vertices: List<Pair<Float, Float>> = emptyList(),
    val filled: Boolean = true,
    val fillColor: String? = null,
    val strokeColor: String? = null,
    val strokeWidth: Float = 2.2f
)

data class DiagramVectorPath(
    val d: String,
    val filled: Boolean = true,
    val evenOdd: Boolean = true,
    val fillColor: String? = null,
    val strokeColor: String? = null,
    val strokeWidth: Float = 2.4f
)

data class DiagramVector(
    val from: String,
    val to: String,
    val label: String? = null,
    val color: String? = null
)

data class DiagramFunctionCurve(
    val expression: String,
    val label: String? = null,
    val color: String? = null,
    val minX: Float = -6f,
    val maxX: Float = 6f,
    val dashed: Boolean = false
)

data class DiagramSlider(
    val id: String,
    val label: String,
    val min: Float,
    val max: Float,
    val initial: Float,
    val step: Float = 0.1f,
    val unit: String = ""
)

data class DiagramStep(
    val title: String,
    val caption: String,
    val highlightIds: List<String> = emptyList()
)

// ---- 3D Models -------------------------------------------------------------------------

data class Vec3(
    val id: String = "",
    val label: String? = null,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val color: String? = null,
    val showDot: Boolean = false
)

data class Face3D(
    val vertexIds: List<String>,
    val color: String? = null,
    val opacity: Float = 0.86f,
    val label: String? = null
)

data class Edge3D(
    val from: String,
    val to: String,
    val color: String? = null,
    val isDashed: Boolean = false,
    val label: String? = null,
    val thickness: Float = 2.1f
)

data class Vector3D(
    val from: Vec3,
    val to: Vec3,
    val label: String? = null,
    val color: String? = null
)

data class DimensionLabel3D(
    val from: Vec3,
    val to: Vec3,
    val label: String,
    val color: String? = null,
    val isDashed: Boolean = true
)

data class SlicePlane3D(
    val axis: String = "y",
    val offset: Float = 0f,
    val color: String? = "#F59E0B",
    val label: String? = null
)

data class Camera3DSpec(
    val yawDeg: Float = -34f,
    val pitchDeg: Float = 22f,
    val zoom: Float = 1.0f,
    val fov: Float = 520f,
    val autoRotate: Boolean = false
)

data class Part3DSpec(
    val solidPreset: String = "cylinder",
    val radius: Float = 1.0f,
    val topRadius: Float = 0.55f,
    val innerRadius: Float = 0.45f,
    val height: Float = 1.6f,
    val width: Float = 1.6f,
    val depth: Float = 1.4f,
    val tubeRadius: Float = 0.35f,
    val sides: Int = 6,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val offsetZ: Float = 0f,
    val color: String? = null,
    val profile: List<Pair<Float, Float>> = emptyList()
)

data class Scene3DSpec(
    val solidPreset: String = "cube",
    val radius: Float = 1.25f,
    val topRadius: Float = 0.65f,
    val innerRadius: Float = 0.55f,
    val height: Float = 2.2f,
    val width: Float = 2.0f,
    val depth: Float = 1.6f,
    val sides: Int = 4,
    val tubeRadius: Float = 0.42f,
    /** `"shaded"`, `"xray"`, `"wireframe"`, `"cutaway"` */
    val renderStyle: String = "shaded",
    val showAxes: Boolean = false,
    val showHiddenEdges: Boolean = true,
    val showDimensions: Boolean = true,
    val showBaseShadow: Boolean = true,
    val camera: Camera3DSpec = Camera3DSpec(),
    val vertices: List<Vec3> = emptyList(),
    val faces: List<Face3D> = emptyList(),
    val edges: List<Edge3D> = emptyList(),
    val vectors: List<Vector3D> = emptyList(),
    val dimensions: List<DimensionLabel3D> = emptyList(),
    val slicePlane: SlicePlane3D? = null,
    val formulas: List<String> = emptyList(),
    val profile: List<Pair<Float, Float>> = emptyList(),
    val parts: List<Part3DSpec> = emptyList()
)

/**
 * AI-controlled visual & geometry toggles: lets the model decide what annotations,
 * dimension mode, render style, and theme belong on the shape cleanly.
 */
data class DiagramDisplayOptions(
    val showGrid: Boolean = true,
    val showAxes: Boolean = false,
    val showPointDots: Boolean = true,
    val showPointLabels: Boolean = true,
    val showSideLengths: Boolean = true,
    val showAngles: Boolean = true,
    val showFooter: Boolean = true,
    val showFill: Boolean = true,
    val snapToGrid: Boolean = false,
    val primaryColor: String? = null,
    val accentColor: String? = null,
    val theme: String = "clean",
    val showFormulas: Boolean = true,
    val showAreaPerimeter: Boolean = false
)

data class DiagramTreeNode(
    val id: String,
    var label: String,
    var value: String? = null,
    val children: MutableList<DiagramTreeNode> = mutableListOf()
)

data class DiagramSpec(
    val type: String,
    var title: String,
    val description: String? = null,
    /** `"2d"` or `"3d"` — chosen autonomously by AI from prompt & geometry type. */
    val dimension: String = "2d",
    val points: MutableList<DiagramPoint> = mutableListOf(),
    val lines: MutableList<DiagramLine> = mutableListOf(),
    val angles: MutableList<DiagramAngle> = mutableListOf(),
    val circle: DiagramCircle? = null,
    val circles: MutableList<DiagramCircle> = mutableListOf(),
    val arcs: MutableList<DiagramArc> = mutableListOf(),
    val polygons: MutableList<DiagramPolygon> = mutableListOf(),
    val paths: MutableList<DiagramVectorPath> = mutableListOf(),
    val vectors: MutableList<DiagramVector> = mutableListOf(),
    val functions: MutableList<DiagramFunctionCurve> = mutableListOf(),
    val sliders: MutableList<DiagramSlider> = mutableListOf(),
    val steps: MutableList<DiagramStep> = mutableListOf(),
    val scene3d: Scene3DSpec? = null,
    val options: DiagramDisplayOptions = DiagramDisplayOptions(),
    val treeRoot: DiagramTreeNode? = null
)

object DiagramParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val SOLID_3D_PRESETS = setOf(
        "cube", "cuboid", "box", "rectangular_prism",
        "sphere", "hemisphere", "globe", "ellipsoid", "oval",
        "cylinder", "cone", "frustum", "capsule", "pill",
        "hollow_cylinder", "pipe", "washer", "revolve", "lathe", "dome", "composite",
        "prism", "triangular_prism", "hexagonal_prism", "pentagonal_prism",
        "pyramid", "square_pyramid", "triangular_pyramid",
        "tetrahedron", "octahedron", "torus", "donut3d",
        "axes3d", "vectors3d", "3d", "solid3d", "custom3d", "custom", "mesh", "polyhedron"
    )

    private fun JsonObject.boolOpt(vararg keys: String): Boolean? =
        keys.firstNotNullOfOrNull { k ->
            val el = this[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            el.contentOrNull?.lowercase()?.toBooleanStrictOrNull()
        }

    private fun JsonObject.strOpt(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } }

    private fun JsonObject.floatOpt(vararg keys: String): Float? =
        keys.firstNotNullOfOrNull { k -> this[k]?.jsonPrimitive?.floatOrNull }

    private fun JsonObject.intOpt(vararg keys: String): Int? =
        keys.firstNotNullOfOrNull { k -> this[k]?.jsonPrimitive?.intOrNull }

    private fun parseVec3(obj: JsonObject, fallbackId: String = ""): Vec3 = Vec3(
        id = obj.strOpt("id") ?: fallbackId,
        label = obj.strOpt("label"),
        x = obj.floatOpt("x") ?: 0f,
        y = obj.floatOpt("y") ?: 0f,
        z = obj.floatOpt("z") ?: 0f,
        color = obj.strOpt("color"),
        showDot = obj.boolOpt("showDot", "dot") ?: false
    )

    private fun parseProfilePairs(arr: JsonArray?): List<Pair<Float, Float>> =
        arr?.mapNotNull { el ->
            when (el) {
                is JsonArray -> {
                    val r = (el.getOrNull(0) as? JsonPrimitive)?.floatOrNull ?: return@mapNotNull null
                    val y = (el.getOrNull(1) as? JsonPrimitive)?.floatOrNull ?: return@mapNotNull null
                    r to y
                }
                is JsonObject -> {
                    val r = el.floatOpt("r", "radius", "x") ?: return@mapNotNull null
                    val y = el.floatOpt("y", "h", "height") ?: return@mapNotNull null
                    r to y
                }
                else -> null
            }
        }.orEmpty()

    fun parse(typeHint: String, rawContent: String): DiagramSpec? = runCatching {
        var trimmed = rawContent.trim()
        val unescapedColon = Regex("""(?<!\\)":""")
        if (trimmed.startsWith("{\\\"") || (trimmed.contains("\\\"") && !unescapedColon.containsMatchIn(trimmed))) {
            trimmed = trimmed.replace("\\\"", "\"").replace("\\n", "\n")
        }
        val root = json.parseToJsonElement(trimmed).jsonObject

        val hintLower = typeHint.lowercase().trim()
        val rawType = (root.strOpt("type", "shapeType", "shape", "preset", "solid3d") ?: hintLower).lowercase().trim()
        val presetName = (root.strOpt("solid3d", "preset", "shape") ?: rawType).lowercase().trim()
        val dimRaw = root.strOpt("dimension", "mode")?.lowercase()?.trim()
        val has3dFields = root.containsKey("scene3d") ||
            root.containsKey("vertices3d") ||
            root.containsKey("vectors3d") ||
            root.containsKey("solid3d") ||
            presetName in SOLID_3D_PRESETS ||
            hintLower in setOf("3d", "3d_shape", "solid", "solid3d")
        val is3D = dimRaw == "3d" || (dimRaw != "2d" && has3dFields)

        val sideCountFromName = if (!is3D) {
            namedPolygonSides(presetName) ?: root.intOpt("sides", "verticesCount", "n")
        } else null

        val isArtisticPreset = !is3D && presetName in setOf(
            "crescent", "moon", "star", "heart", "ring", "annulus", "ellipse", "oval", "wave", "sine"
        )

        val defaultTitle = when {
            is3D -> pretty3DTitle(presetName)
            presetName in setOf("crescent", "moon") -> "Interactive Crescent"
            presetName == "star" -> "Interactive Star"
            presetName == "heart" -> "Interactive Heart"
            sideCountFromName != null -> "Interactive ${polygonNameForSides(sideCountFromName)}"
            rawType == "triangle" -> "Interactive Triangle"
            rawType == "circle" -> "Interactive Circle"
            rawType == "tree" -> "Hierarchical Tree"
            rawType == "coordinate_plane" || root.containsKey("functions") -> "Coordinate Plane"
            else -> "Interactive Shape"
        }
        val title = root.strOpt("title") ?: defaultTitle
        val description = root.strOpt("description", "subtitle")

        val optObj = (root["options"] as? JsonObject) ?: root
        fun resolveOpt(defaultVal: Boolean, vararg keys: String): Boolean =
            optObj.boolOpt(*keys) ?: root.boolOpt(*keys) ?: defaultVal

        val defaultShowGeometryMeta = !isArtisticPreset
        val options = DiagramDisplayOptions(
            showGrid = resolveOpt(!isArtisticPreset, "showGrid", "grid"),
            showAxes = resolveOpt(
                rawType == "coordinate_plane" || root.containsKey("functions") || presetName == "axes3d",
                "showAxes", "axes"
            ),
            showPointDots = resolveOpt(defaultShowGeometryMeta, "showPointDots", "showPoints", "pointsVisible", "draggablePoints"),
            showPointLabels = resolveOpt(defaultShowGeometryMeta, "showPointLabels", "showLabels"),
            showSideLengths = resolveOpt(defaultShowGeometryMeta, "showSideLengths", "showLengths", "showMeasurements"),
            showAngles = resolveOpt(defaultShowGeometryMeta && sideCountFromName == null, "showAngles", "anglesVisible"),
            showFooter = resolveOpt(defaultShowGeometryMeta, "showFooter", "showMetrics"),
            showFill = resolveOpt(true, "showFill", "filled"),
            snapToGrid = resolveOpt(false, "snapToGrid"),
            primaryColor = optObj.strOpt("primaryColor", "color", "fillColor") ?: root.strOpt("primaryColor", "color"),
            accentColor = optObj.strOpt("accentColor", "strokeColor") ?: root.strOpt("accentColor"),
            theme = (optObj.strOpt("theme") ?: root.strOpt("theme"))?.lowercase()?.trim() ?: "clean",
            showFormulas = resolveOpt(true, "showFormulas", "showFormulaBar", "formulas"),
            showAreaPerimeter = resolveOpt(rawType in setOf("triangle", "polygon", "circle"), "showAreaPerimeter", "showArea")
        )

        val sliders = (root["sliders"] ?: root["controls"])?.let { arr ->
            (arr as? JsonArray)?.mapIndexedNotNull { idx, el ->
                val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                val id = obj.strOpt("id") ?: "p$idx"
                val lbl = obj.strOpt("label", "name") ?: id
                val min = obj.floatOpt("min") ?: 0.5f
                val max = (obj.floatOpt("max") ?: 10f).coerceAtLeast(min + 0.1f)
                val initial = (obj.floatOpt("value", "initial", "default") ?: ((min + max) / 2f)).coerceIn(min, max)
                val step = obj.floatOpt("step") ?: 0.1f
                DiagramSlider(id, lbl, min, max, initial, step, obj.strOpt("unit").orEmpty())
            }
        }.orEmpty()

        val steps = (root["steps"] ?: root["proofSteps"])?.let { arr ->
            (arr as? JsonArray)?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val stTitle = obj.strOpt("title") ?: "Step"
                val stCaption = obj.strOpt("caption", "text", "description") ?: ""
                val hIds = (obj["highlight"] ?: obj["showIds"])?.let { ha ->
                    (ha as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                }.orEmpty()
                DiagramStep(stTitle, stCaption, hIds)
            }
        }.orEmpty()

        // Parse 3D Scene when dimension == 3d
        val scene3d = if (is3D) {
            val sObj = (root["scene3d"] as? JsonObject) ?: root
            val camObj = sObj["camera"] as? JsonObject ?: root["camera"] as? JsonObject
            val camera = Camera3DSpec(
                yawDeg = camObj?.floatOpt("yaw", "yawDeg") ?: -34f,
                pitchDeg = (camObj?.floatOpt("pitch", "pitchDeg") ?: 22f).coerceIn(-85f, 85f),
                zoom = (camObj?.floatOpt("zoom", "scale") ?: 1.0f).coerceIn(0.45f, 2.5f),
                fov = camObj?.floatOpt("fov") ?: 520f,
                autoRotate = camObj?.boolOpt("autoRotate", "spin") ?: sObj.boolOpt("autoRotate") ?: false
            )
            val verts3d = (sObj["vertices3d"] ?: sObj["vertices"])?.let { arr ->
                (arr as? JsonArray)?.mapIndexedNotNull { idx, el ->
                    (el as? JsonObject)?.let { parseVec3(it, "v$idx") }
                }
            }.orEmpty()
            val faces3d = (sObj["faces3d"] ?: sObj["faces"])?.let { arr ->
                (arr as? JsonArray)?.mapNotNull { el ->
                    val fObj = el as? JsonObject ?: return@mapNotNull null
                    val vIds = (fObj["vertices"] ?: fObj["vertexIds"] ?: fObj["points"])?.let { va ->
                        (va as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    }.orEmpty()
                    if (vIds.size < 3) return@mapNotNull null
                    Face3D(
                        vertexIds = vIds,
                        color = fObj.strOpt("color", "fillColor"),
                        opacity = fObj.floatOpt("opacity", "alpha") ?: 0.86f,
                        label = fObj.strOpt("label")
                    )
                }
            }.orEmpty()
            val edges3d = (sObj["edges3d"] ?: sObj["edges"])?.let { arr ->
                (arr as? JsonArray)?.mapNotNull { el ->
                    val eObj = el as? JsonObject ?: return@mapNotNull null
                    val from = eObj.strOpt("from", "a") ?: return@mapNotNull null
                    val to = eObj.strOpt("to", "b") ?: return@mapNotNull null
                    Edge3D(
                        from = from,
                        to = to,
                        color = eObj.strOpt("color"),
                        isDashed = eObj.boolOpt("isDashed", "dashed") ?: false,
                        label = eObj.strOpt("label"),
                        thickness = eObj.floatOpt("thickness") ?: 2.1f
                    )
                }
            }.orEmpty()
            val vectors3d = (sObj["vectors3d"] ?: sObj["vectors"])?.let { arr ->
                (arr as? JsonArray)?.mapNotNull { el ->
                    val vObj = el as? JsonObject ?: return@mapNotNull null
                    val toObj = vObj["to"] as? JsonObject ?: vObj["tip"] as? JsonObject ?: return@mapNotNull null
                    val fromObj = vObj["from"] as? JsonObject ?: vObj["origin"] as? JsonObject
                    val fromVec = if (fromObj != null) parseVec3(fromObj) else Vec3(x = 0f, y = 0f, z = 0f)
                    Vector3D(
                        from = fromVec,
                        to = parseVec3(toObj),
                        label = vObj.strOpt("label"),
                        color = vObj.strOpt("color")
                    )
                }
            }.orEmpty()
            val dims3d = (sObj["dimensions"] ?: sObj["dimensions3d"])?.let { arr ->
                (arr as? JsonArray)?.mapNotNull { el ->
                    val dObj = el as? JsonObject ?: return@mapNotNull null
                    val fObj = dObj["from"] as? JsonObject ?: return@mapNotNull null
                    val tObj = dObj["to"] as? JsonObject ?: return@mapNotNull null
                    val lbl = dObj.strOpt("label") ?: return@mapNotNull null
                    DimensionLabel3D(
                        from = parseVec3(fObj),
                        to = parseVec3(tObj),
                        label = lbl,
                        color = dObj.strOpt("color"),
                        isDashed = dObj.boolOpt("isDashed", "dashed") ?: true
                    )
                }
            }.orEmpty()
            val sliceObj = (sObj["slicePlane"] ?: root["slicePlane"]) as? JsonObject
            val slicePlane = sliceObj?.let { sp ->
                SlicePlane3D(
                    axis = sp.strOpt("axis")?.lowercase() ?: "y",
                    offset = sp.floatOpt("offset", "y", "height") ?: 0f,
                    color = sp.strOpt("color") ?: "#F59E0B",
                    label = sp.strOpt("label")
                )
            }
            val formulas = (sObj["formulas"] ?: root["formulas"])?.let { arr ->
                (arr as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            }.orEmpty()

            val normPreset = when (val sp = (sObj.strOpt("solidPreset", "solid3d", "preset", "shape") ?: presetName).lowercase().trim()) {
                "box", "rectangular_prism" -> "cuboid"
                "triangular_prism" -> "prism"
                "hexagonal_prism" -> "prism"
                "pentagonal_prism" -> "prism"
                "square_pyramid", "triangular_pyramid" -> "pyramid"
                "donut3d" -> "torus"
                "globe" -> "sphere"
                "oval" -> "ellipsoid"
                "pill" -> "capsule"
                "pipe", "washer" -> "hollow_cylinder"
                "lathe" -> "revolve"
                "custom3d", "mesh", "polyhedron" -> "custom"
                else -> if (verts3d.isNotEmpty() && faces3d.isNotEmpty() && sp !in SOLID_3D_PRESETS) "custom" else sp
            }
            val presetSides = when (presetName) {
                "triangular_prism", "triangular_pyramid" -> 3
                "pentagonal_prism" -> 5
                "hexagonal_prism" -> 6
                else -> sObj.intOpt("sides", "n") ?: root.intOpt("sides", "n") ?: 4
            }
            val topProfile = parseProfilePairs((sObj["profile"] ?: root["profile"]) as? JsonArray)
            val parsedParts = ((sObj["parts"] ?: root["parts"]) as? JsonArray)?.mapNotNull { el ->
                val pObj = el as? JsonObject ?: return@mapNotNull null
                val offArr = pObj["offset"] as? JsonArray
                val ox = (offArr?.getOrNull(0) as? JsonPrimitive)?.floatOrNull ?: pObj.floatOpt("offsetX", "x") ?: 0f
                val oy = (offArr?.getOrNull(1) as? JsonPrimitive)?.floatOrNull ?: pObj.floatOpt("offsetY", "y") ?: 0f
                val oz = (offArr?.getOrNull(2) as? JsonPrimitive)?.floatOrNull ?: pObj.floatOpt("offsetZ", "z") ?: 0f
                Part3DSpec(
                    solidPreset = (pObj.strOpt("solid3d", "solidPreset", "preset", "shape") ?: "cylinder").lowercase().trim(),
                    radius = (pObj.floatOpt("radius", "r") ?: 1.0f).coerceIn(0.15f, 6f),
                    topRadius = (pObj.floatOpt("topRadius", "r2") ?: 0.55f).coerceIn(0.05f, 5f),
                    innerRadius = (pObj.floatOpt("innerRadius", "ri") ?: 0.45f).coerceIn(0.05f, 5f),
                    height = (pObj.floatOpt("height", "h") ?: 1.6f).coerceIn(0.2f, 8f),
                    width = (pObj.floatOpt("width", "w", "a") ?: 1.6f).coerceIn(0.2f, 8f),
                    depth = (pObj.floatOpt("depth", "d", "b") ?: 1.4f).coerceIn(0.2f, 8f),
                    tubeRadius = (pObj.floatOpt("tubeRadius", "tr") ?: 0.35f).coerceIn(0.08f, 2f),
                    sides = (pObj.intOpt("sides", "n") ?: 6).coerceIn(3, 16),
                    offsetX = ox,
                    offsetY = oy,
                    offsetZ = oz,
                    color = pObj.strOpt("color", "fillColor"),
                    profile = parseProfilePairs(pObj["profile"] as? JsonArray)
                )
            }.orEmpty()

            Scene3DSpec(
                solidPreset = if (parsedParts.isNotEmpty()) "composite" else normPreset,
                radius = (sObj.floatOpt("radius", "r") ?: root.floatOpt("radius", "r") ?: 1.25f).coerceIn(0.25f, 6f),
                topRadius = (sObj.floatOpt("topRadius", "r2", "upperRadius") ?: root.floatOpt("topRadius", "r2") ?: 0.65f).coerceIn(0.1f, 5f),
                innerRadius = (sObj.floatOpt("innerRadius", "ri") ?: root.floatOpt("innerRadius", "ri") ?: 0.55f).coerceIn(0.1f, 5f),
                height = (sObj.floatOpt("height", "h") ?: root.floatOpt("height", "h") ?: 2.2f).coerceIn(0.3f, 8f),
                width = (sObj.floatOpt("width", "w", "a") ?: root.floatOpt("width", "w") ?: 2.0f).coerceIn(0.3f, 8f),
                depth = (sObj.floatOpt("depth", "d", "b") ?: root.floatOpt("depth", "d") ?: 1.6f).coerceIn(0.3f, 8f),
                sides = presetSides.coerceIn(3, 16),
                tubeRadius = (sObj.floatOpt("tubeRadius", "innerR") ?: 0.42f).coerceIn(0.1f, 2f),
                renderStyle = (sObj.strOpt("renderStyle", "style") ?: root.strOpt("renderStyle", "style") ?: "shaded").lowercase(),
                showAxes = sObj.boolOpt("showAxes", "axes") ?: options.showAxes,
                showHiddenEdges = sObj.boolOpt("showHiddenEdges", "hiddenEdges") ?: true,
                showDimensions = sObj.boolOpt("showDimensions", "showMeasurements") ?: options.showSideLengths,
                showBaseShadow = sObj.boolOpt("showBaseShadow", "shadow") ?: true,
                camera = camera,
                vertices = verts3d,
                faces = faces3d,
                edges = edges3d,
                vectors = vectors3d,
                dimensions = dims3d,
                slicePlane = slicePlane,
                formulas = formulas,
                profile = topProfile,
                parts = parsedParts
            )
        } else null

        // Parse 2D points
        val points = mutableListOf<DiagramPoint>()
        if (!is3D) {
            root["points"]?.jsonArray?.forEach { el ->
                val obj = el.jsonObject
                val id = obj.strOpt("id") ?: "p${points.size + 1}"
                val label = obj.strOpt("label") ?: id
                val x = obj.floatOpt("x") ?: 160f
                val y = obj.floatOpt("y") ?: 140f
                val color = obj.strOpt("color")
                points.add(DiagramPoint(id, label, x, y, color))
            }
        }

        // Parse lines
        val lines = mutableListOf<DiagramLine>()
        root["lines"]?.jsonArray?.forEach { el ->
            val obj = el.jsonObject
            val from = obj.strOpt("from") ?: return@forEach
            val to = obj.strOpt("to") ?: return@forEach
            lines.add(
                DiagramLine(
                    from = from,
                    to = to,
                    label = obj.strOpt("label"),
                    length = obj.strOpt("length"),
                    isDashed = obj.boolOpt("isDashed", "dashed") ?: false,
                    color = obj.strOpt("color")
                )
            )
        }

        // Parse angles
        val angles = mutableListOf<DiagramAngle>()
        root["angles"]?.jsonArray?.forEach { el ->
            val obj = el.jsonObject
            val vertex = obj.strOpt("vertex") ?: return@forEach
            val p1 = obj.strOpt("p1") ?: return@forEach
            val p2 = obj.strOpt("p2") ?: return@forEach
            angles.add(
                DiagramAngle(
                    vertex = vertex,
                    p1 = p1,
                    p2 = p2,
                    label = obj.strOpt("label"),
                    degrees = obj.floatOpt("degrees"),
                    isRightAngle = obj.boolOpt("isRightAngle", "rightAngle") ?: false
                )
            )
        }

        // Parse single or multiple circles
        val circles = mutableListOf<DiagramCircle>()
        fun parseCircleObj(obj: JsonObject, fallbackCenter: String): DiagramCircle = DiagramCircle(
            center = obj.strOpt("center") ?: fallbackCenter,
            radius = obj.floatOpt("radius", "r") ?: 90f,
            radiusY = obj.floatOpt("radiusY", "ry"),
            cx = obj.floatOpt("cx"),
            cy = obj.floatOpt("cy"),
            radiusLabel = obj.strOpt("radiusLabel", "label"),
            showChord = obj.boolOpt("showChord") ?: false,
            chordP1 = obj.strOpt("chordP1"),
            chordP2 = obj.strOpt("chordP2"),
            showRadius = obj.boolOpt("showRadius", "showRadiusLine") ?: true,
            filled = obj.boolOpt("filled") ?: true,
            fillColor = obj.strOpt("fillColor", "color"),
            strokeColor = obj.strOpt("strokeColor"),
            isDashed = obj.boolOpt("isDashed", "dashed") ?: false,
            cutout = obj.boolOpt("cutout") ?: false
        )
        (root["circles"] as? JsonArray)?.forEach { el ->
            val obj = el.jsonObject
            circles += parseCircleObj(obj, points.firstOrNull()?.id ?: "O")
        }
        val legacyCircleObj = root["circle"] as? JsonObject
        val legacyCircle = if (legacyCircleObj != null) {
            parseCircleObj(legacyCircleObj, points.firstOrNull()?.id ?: "O").also {
                if (circles.isEmpty()) circles += it
            }
        } else null

        // Parse arcs / pie sectors
        val arcs = mutableListOf<DiagramArc>()
        (root["arcs"] as? JsonArray)?.forEach { el ->
            val obj = el.jsonObject
            arcs += DiagramArc(
                center = obj.strOpt("center"),
                cx = obj.floatOpt("cx"),
                cy = obj.floatOpt("cy"),
                radius = obj.floatOpt("radius", "r") ?: 80f,
                radiusY = obj.floatOpt("radiusY", "ry"),
                startAngle = obj.floatOpt("startAngle", "start") ?: 0f,
                sweepAngle = obj.floatOpt("sweepAngle", "sweep") ?: 90f,
                useCenter = obj.boolOpt("useCenter", "sector") ?: false,
                filled = obj.boolOpt("filled") ?: true,
                color = obj.strOpt("color", "fillColor"),
                isDashed = obj.boolOpt("isDashed", "dashed") ?: false,
                label = obj.strOpt("label")
            )
        }

        // Parse polygons
        val polygons = mutableListOf<DiagramPolygon>()
        (root["polygons"] as? JsonArray)?.forEach { el ->
            val obj = el.jsonObject
            val pIds = (obj["pointIds"] ?: obj["points"])?.let { arr ->
                (arr as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            }.orEmpty()
            val verts = (obj["vertices"] as? JsonArray)?.mapNotNull { v ->
                val vObj = v as? JsonObject ?: return@mapNotNull null
                val vx = vObj.floatOpt("x") ?: return@mapNotNull null
                val vy = vObj.floatOpt("y") ?: return@mapNotNull null
                vx to vy
            }.orEmpty()
            polygons += DiagramPolygon(
                pointIds = pIds,
                vertices = verts,
                filled = obj.boolOpt("filled") ?: true,
                fillColor = obj.strOpt("fillColor", "color"),
                strokeColor = obj.strOpt("strokeColor"),
                strokeWidth = obj.floatOpt("strokeWidth") ?: 2.2f
            )
        }

        // Parse vector paths (SVG path commands)
        val paths = mutableListOf<DiagramVectorPath>()
        (root["paths"] as? JsonArray)?.forEach { el ->
            val obj = el.jsonObject
            val d = obj.strOpt("d", "path") ?: return@forEach
            paths += DiagramVectorPath(
                d = d,
                filled = obj.boolOpt("filled") ?: true,
                evenOdd = obj.boolOpt("evenOdd") ?: true,
                fillColor = obj.strOpt("fillColor", "color"),
                strokeColor = obj.strOpt("strokeColor"),
                strokeWidth = obj.floatOpt("strokeWidth") ?: 2.4f
            )
        }

        // Parse 2D vectors (arrows)
        val vectors = mutableListOf<DiagramVector>()
        if (!is3D) {
            (root["vectors"] as? JsonArray)?.forEach { el ->
                val obj = el.jsonObject
                val from = obj.strOpt("from") ?: return@forEach
                val to = obj.strOpt("to") ?: return@forEach
                vectors += DiagramVector(from, to, obj.strOpt("label"), obj.strOpt("color"))
            }
        }

        // Parse 2D mathematical function curves
        val functions = (root["functions"] ?: root["curves"])?.let { arr ->
            (arr as? JsonArray)?.mapNotNull { el ->
                val fObj = el as? JsonObject ?: return@mapNotNull null
                val expr = fObj.strOpt("expression", "expr", "fn", "y") ?: return@mapNotNull null
                DiagramFunctionCurve(
                    expression = expr,
                    label = fObj.strOpt("label"),
                    color = fObj.strOpt("color"),
                    minX = fObj.floatOpt("minX", "min") ?: -6f,
                    maxX = fObj.floatOpt("maxX", "max") ?: 6f,
                    dashed = fObj.boolOpt("isDashed", "dashed") ?: false
                )
            }
        }.orEmpty()

        // Smart Procedural 2D Preset Generators
        val regularFlag = root.boolOpt("regular") ?: false
        if (!is3D) {
            when {
                presetName in setOf("crescent", "moon") && paths.isEmpty() -> {
                    points.clear(); lines.clear(); angles.clear(); circles.clear()
                    val moonColor = options.primaryColor ?: "#F59E0B"
                    paths += DiagramVectorPath(
                        d = "M 195 45 C 120 45 75 105 75 160 C 75 215 120 275 195 275 C 145 255 125 212 125 160 C 125 108 145 65 195 45 Z",
                        filled = true,
                        evenOdd = true,
                        fillColor = moonColor,
                        strokeColor = options.accentColor ?: "#D97706",
                        strokeWidth = 2.6f
                    )
                }
                presetName == "heart" && paths.isEmpty() -> {
                    points.clear(); lines.clear(); angles.clear()
                    val heartColor = options.primaryColor ?: "#EC4899"
                    paths += DiagramVectorPath(
                        d = "M 170 258 C 170 258 68 192 68 122 C 68 86 96 62 126 62 C 147 62 162 74 170 90 C 178 74 193 62 214 62 C 244 62 272 86 272 122 C 272 192 170 258 170 258 Z",
                        filled = true,
                        evenOdd = false,
                        fillColor = heartColor,
                        strokeColor = options.accentColor ?: "#BE185D",
                        strokeWidth = 2.6f
                    )
                }
                presetName == "star" && points.isEmpty() && polygons.isEmpty() && paths.isEmpty() -> {
                    val starPoints = (root.intOpt("starPoints", "pointsCount") ?: 5).coerceIn(4, 12)
                    val outerR = root.floatOpt("radius", "outerRadius") ?: 105f
                    val innerR = root.floatOpt("innerRadius") ?: (outerR * 0.42f)
                    val verts = buildStarVertices(170f, 155f, outerR, innerR, starPoints)
                    polygons += DiagramPolygon(
                        vertices = verts,
                        filled = true,
                        fillColor = options.primaryColor ?: "#F59E0B",
                        strokeColor = options.accentColor ?: "#D97706",
                        strokeWidth = 2.4f
                    )
                }
                (presetName == "ring" || presetName == "annulus") && circles.isEmpty() && paths.isEmpty() -> {
                    val outerR = root.floatOpt("outerRadius", "radius") ?: 105f
                    val innerR = root.floatOpt("innerRadius") ?: 55f
                    points += DiagramPoint("O", "O", 170f, 155f)
                    circles += DiagramCircle(center = "O", radius = outerR, showRadius = false, filled = true, fillColor = options.primaryColor)
                    circles += DiagramCircle(center = "O", radius = innerR, showRadius = false, filled = true, cutout = true)
                }
                (presetName == "ellipse" || presetName == "oval") && circles.isEmpty() -> {
                    val rx = root.floatOpt("rx", "radiusX", "radius") ?: 120f
                    val ry = root.floatOpt("ry", "radiusY") ?: 75f
                    points += DiagramPoint("O", "O", 170f, 155f)
                    circles += DiagramCircle(center = "O", radius = rx, radiusY = ry, showRadius = false, filled = true)
                }
                (sideCountFromName != null && (points.isEmpty() || regularFlag)) -> {
                    val n = sideCountFromName.coerceIn(3, 24)
                    points.clear(); lines.clear(); angles.clear()
                    val r = 105f
                    val cx = 170f
                    val cy = 155f
                    for (i in 0 until n) {
                        val theta = -PI / 2.0 + (2.0 * PI * i / n)
                        val px = (cx + r * cos(theta)).toFloat()
                        val py = (cy + r * sin(theta)).toFloat()
                        val label = if (n <= 8) ('A' + i).toString() else (i + 1).toString()
                        points += DiagramPoint(id = "P$i", label = label, x = px, y = py)
                    }
                    for (i in 0 until n) {
                        val prev = (i + n - 1) % n
                        val next = (i + 1) % n
                        lines += DiagramLine(from = points[i].id, to = points[next].id)
                        angles += DiagramAngle(vertex = points[i].id, p1 = points[prev].id, p2 = points[next].id)
                    }
                }
            }

            if ((rawType == "triangle" || rawType == "geometry") &&
                points.isEmpty() && circles.isEmpty() && arcs.isEmpty() && polygons.isEmpty() && paths.isEmpty() && functions.isEmpty()
            ) {
                points.add(DiagramPoint("A", "A", 180f, 60f))
                points.add(DiagramPoint("B", "B", 70f, 250f))
                points.add(DiagramPoint("C", "C", 290f, 250f))
            } else if (rawType == "circle" && circles.isEmpty()) {
                if (points.isEmpty()) {
                    points.add(DiagramPoint("O", "O", 170f, 155f))
                    points.add(DiagramPoint("P", "P", 260f, 155f))
                }
                val centerId = points.first().id
                circles += DiagramCircle(center = centerId, radius = 90f, radiusLabel = "r")
            } else if (rawType == "circle" && points.isEmpty()) {
                val c0 = circles.first()
                val cx = c0.cx ?: 170f
                val cy = c0.cy ?: 155f
                points.add(DiagramPoint(c0.center, c0.center, cx, cy))
                points.add(DiagramPoint("P", "P", cx + c0.radius, cy))
            }

            if (rawType == "triangle" && lines.isEmpty() && points.size >= 3) {
                lines.add(DiagramLine(points[0].id, points[1].id, label = "c"))
                lines.add(DiagramLine(points[1].id, points[2].id, label = "a"))
                lines.add(DiagramLine(points[2].id, points[0].id, label = "b"))
            }
            if (rawType == "triangle" && angles.isEmpty() && points.size >= 3) {
                angles.add(DiagramAngle(points[0].id, points[1].id, points[2].id, label = "A"))
                angles.add(DiagramAngle(points[1].id, points[0].id, points[2].id, label = "B"))
                angles.add(DiagramAngle(points[2].id, points[0].id, points[1].id, label = "C"))
            }

            if (sideCountFromName != null && points.size >= 3 && lines.isEmpty() && paths.isEmpty()) {
                for (i in points.indices) {
                    lines.add(DiagramLine(points[i].id, points[(i + 1) % points.size].id))
                }
            }
        }

        val treeRootObj = root["treeRoot"]?.jsonObject ?: root["root"]?.jsonObject
        val treeRoot = if (!is3D && (treeRootObj != null || rawType == "tree")) {
            parseTreeNode(treeRootObj ?: root)
        } else null

        val primaryCircle = legacyCircle ?: circles.firstOrNull()

        DiagramSpec(
            type = rawType,
            title = title,
            description = description,
            dimension = if (is3D) "3d" else "2d",
            points = points,
            lines = lines,
            angles = angles,
            circle = primaryCircle,
            circles = circles,
            arcs = arcs,
            polygons = polygons,
            paths = paths,
            vectors = vectors,
            functions = functions.toMutableList(),
            sliders = sliders.toMutableList(),
            steps = steps.toMutableList(),
            scene3d = scene3d,
            options = options,
            treeRoot = treeRoot
        )
    }.getOrNull()

    private fun pretty3DTitle(preset: String): String = when (preset) {
        "cube" -> "3D Cube"
        "cuboid", "box", "rectangular_prism" -> "3D Cuboid"
        "sphere", "globe" -> "3D Sphere"
        "hemisphere" -> "3D Hemisphere"
        "cylinder" -> "3D Cylinder"
        "cone" -> "3D Cone"
        "frustum" -> "3D Cone Frustum"
        "prism", "triangular_prism", "pentagonal_prism", "hexagonal_prism" -> "3D Prism"
        "pyramid", "square_pyramid", "triangular_pyramid" -> "3D Pyramid"
        "tetrahedron" -> "Regular Tetrahedron"
        "octahedron" -> "Regular Octahedron"
        "torus", "donut3d" -> "3D Torus"
        "axes3d", "vectors3d" -> "3D Coordinate & Vector Space"
        else -> "Interactive 3D Geometry"
    }

    private fun namedPolygonSides(name: String): Int? = when {
        "pentagon" in name -> 5
        "hexagon" in name -> 6
        "heptagon" in name || "septagon" in name -> 7
        "octagon" in name -> 8
        "nonagon" in name || "enneagon" in name -> 9
        "decagon" in name -> 10
        "hendecagon" in name -> 11
        "dodecagon" in name -> 12
        else -> null
    }

    private fun polygonNameForSides(sides: Int): String = when (sides) {
        3 -> "Triangle"
        4 -> "Square"
        5 -> "Pentagon"
        6 -> "Hexagon"
        7 -> "Heptagon"
        8 -> "Octagon"
        9 -> "Nonagon"
        10 -> "Decagon"
        11 -> "Hendecagon"
        12 -> "Dodecagon"
        else -> "$sides-Sided Polygon"
    }

    private fun buildStarVertices(
        cx: Float,
        cy: Float,
        outerRadius: Float,
        innerRadius: Float,
        starPoints: Int
    ): List<Pair<Float, Float>> {
        val total = starPoints * 2
        return (0 until total).map { i ->
            val r = if (i % 2 == 0) outerRadius else innerRadius
            val angle = -PI / 2.0 + (PI * i / starPoints)
            (cx + r * cos(angle)).toFloat() to (cy + r * sin(angle)).toFloat()
        }
    }

    private fun parseTreeNode(obj: JsonObject): DiagramTreeNode {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "node_${System.nanoTime()}"
        val label = obj["label"]?.jsonPrimitive?.contentOrNull ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: "Root"
        val value = obj["value"]?.jsonPrimitive?.contentOrNull
        val children = mutableListOf<DiagramTreeNode>()
        obj["children"]?.jsonArray?.forEach { el ->
            if (el is JsonObject) {
                children.add(parseTreeNode(el))
            }
        }
        return DiagramTreeNode(id, label, value, children)
    }

    fun calculateAngle(vertex: DiagramPoint, p1: DiagramPoint, p2: DiagramPoint): Float {
        val v1x = p1.x - vertex.x
        val v1y = p1.y - vertex.y
        val v2x = p2.x - vertex.x
        val v2y = p2.y - vertex.y

        val dot = v1x * v2x + v1y * v2y
        val mag1 = sqrt(v1x * v1x + v1y * v1y)
        val mag2 = sqrt(v2x * v2x + v2y * v2y)
        if (mag1 == 0f || mag2 == 0f) return 0f

        val cosTheta = (dot / (mag1 * mag2)).coerceIn(-1f, 1f)
        return (acos(cosTheta) * (180.0 / Math.PI)).toFloat()
    }

    fun calculateDistance(p1: DiagramPoint, p2: DiagramPoint): Float {
        val dx = p2.x - p1.x
        val dy = p2.y - p1.y
        return sqrt(dx * dx + dy * dy)
    }
}
