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
import java.util.Locale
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
    val strokeWidth: Float = 2.2f
)

data class DiagramVector(
    val from: String,
    val to: String,
    val label: String? = null,
    val color: String? = null
)

/**
 * AI-controlled visual & geometry toggles: lets the model decide what annotations
 * belong on the shape (e.g., hide points/lengths/angles on decorative shapes like moons or stars,
 * or show axes/grid/measurements on geometry proofs).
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
    val accentColor: String? = null
)

data class DiagramTreeNode(
    val id: String,
    var label: String,
    var value: String? = null,
    val children: MutableList<DiagramTreeNode> = mutableListOf()
)

data class DiagramSpec(
    val type: String, // "triangle", "circle", "geometry", "polygon", "crescent", "star", "heart", "tree", "coordinate_plane", etc.
    var title: String,
    val description: String? = null,
    val points: MutableList<DiagramPoint> = mutableListOf(),
    val lines: MutableList<DiagramLine> = mutableListOf(),
    val angles: MutableList<DiagramAngle> = mutableListOf(),
    val circle: DiagramCircle? = null,
    val circles: MutableList<DiagramCircle> = mutableListOf(),
    val arcs: MutableList<DiagramArc> = mutableListOf(),
    val polygons: MutableList<DiagramPolygon> = mutableListOf(),
    val paths: MutableList<DiagramVectorPath> = mutableListOf(),
    val vectors: MutableList<DiagramVector> = mutableListOf(),
    val options: DiagramDisplayOptions = DiagramDisplayOptions(),
    val treeRoot: DiagramTreeNode? = null
)

object DiagramParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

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

    fun parse(typeHint: String, rawContent: String): DiagramSpec? = runCatching {
        val trimmed = rawContent.trim()
        val root = json.parseToJsonElement(trimmed).jsonObject

        val rawType = (root.strOpt("type", "shapeType", "shape", "preset") ?: typeHint).lowercase()
        val presetName = root.strOpt("preset", "shape")?.lowercase() ?: rawType

        val sideCountFromName = namedPolygonSides(presetName)
            ?: root.intOpt("sides", "verticesCount", "n")

        val isArtisticPreset = presetName in setOf(
            "crescent", "moon", "star", "heart", "ring", "annulus", "ellipse", "oval", "wave", "sine"
        )

        val defaultTitle = when {
            presetName in setOf("crescent", "moon") -> "Interactive Crescent"
            presetName == "star" -> "Interactive Star"
            presetName == "heart" -> "Interactive Heart"
            sideCountFromName != null -> "Interactive ${polygonNameForSides(sideCountFromName)}"
            rawType == "triangle" -> "Interactive Triangle"
            rawType == "circle" -> "Interactive Circle"
            rawType == "tree" -> "Hierarchical Tree"
            rawType == "coordinate_plane" -> "Coordinate Plane"
            else -> "Interactive Shape"
        }
        val title = root.strOpt("title") ?: defaultTitle
        val description = root.strOpt("description")

        // Parse AI-controlled display options (either under "options" object or top-level keys)
        val optObj = (root["options"] as? JsonObject) ?: root
        fun resolveOpt(defaultVal: Boolean, vararg keys: String): Boolean =
            optObj.boolOpt(*keys) ?: root.boolOpt(*keys) ?: defaultVal

        val defaultShowGeometryMeta = !isArtisticPreset
        val options = DiagramDisplayOptions(
            showGrid = resolveOpt(!isArtisticPreset, "showGrid", "grid"),
            showAxes = resolveOpt(rawType == "coordinate_plane", "showAxes", "axes"),
            showPointDots = resolveOpt(defaultShowGeometryMeta, "showPointDots", "showPoints", "pointsVisible", "draggablePoints"),
            showPointLabels = resolveOpt(defaultShowGeometryMeta, "showPointLabels", "showLabels"),
            showSideLengths = resolveOpt(defaultShowGeometryMeta, "showSideLengths", "showLengths", "showMeasurements"),
            showAngles = resolveOpt(defaultShowGeometryMeta && sideCountFromName == null, "showAngles", "anglesVisible"),
            showFooter = resolveOpt(defaultShowGeometryMeta, "showFooter", "showMetrics"),
            showFill = resolveOpt(true, "showFill", "filled"),
            snapToGrid = resolveOpt(false, "snapToGrid"),
            primaryColor = optObj.strOpt("primaryColor", "color", "fillColor") ?: root.strOpt("primaryColor", "color"),
            accentColor = optObj.strOpt("accentColor", "strokeColor") ?: root.strOpt("accentColor")
        )

        // Parse explicit points
        val points = mutableListOf<DiagramPoint>()
        root["points"]?.jsonArray?.forEach { el ->
            val obj = el.jsonObject
            val id = obj.strOpt("id") ?: "p${points.size + 1}"
            val label = obj.strOpt("label") ?: id
            val x = obj.floatOpt("x") ?: 160f
            val y = obj.floatOpt("y") ?: 140f
            val color = obj.strOpt("color")
            points.add(DiagramPoint(id, label, x, y, color))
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

        // Parse vectors (arrows)
        val vectors = mutableListOf<DiagramVector>()
        (root["vectors"] as? JsonArray)?.forEach { el ->
            val obj = el.jsonObject
            val from = obj.strOpt("from") ?: return@forEach
            val to = obj.strOpt("to") ?: return@forEach
            vectors += DiagramVector(from, to, obj.strOpt("label"), obj.strOpt("color"))
        }

        // Smart Procedural Preset Generators (fires when primitives are omitted OR preset requires curves/regularity)
        val regularFlag = root.boolOpt("regular") ?: false
        when {
            presetName in setOf("crescent", "moon") && paths.isEmpty() -> {
                points.clear()
                lines.clear()
                angles.clear()
                circles.clear()
                val moonColor = options.primaryColor ?: "#F59E0B"
                paths += DiagramVectorPath(
                    // Crisp waxing crescent moon using two smooth cubic/quadratic arcs inside EvenOdd contour
                    d = "M 195 45 C 120 45 75 105 75 160 C 75 215 120 275 195 275 C 145 255 125 212 125 160 C 125 108 145 65 195 45 Z",
                    filled = true,
                    evenOdd = true,
                    fillColor = moonColor,
                    strokeColor = options.accentColor ?: "#D97706",
                    strokeWidth = 2.6f
                )
            }
            presetName == "heart" && paths.isEmpty() -> {
                points.clear()
                lines.clear()
                angles.clear()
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
                points.clear()
                lines.clear()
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
                angles.clear()
                for (i in 0 until n) {
                    val prev = (i + n - 1) % n
                    val next = (i + 1) % n
                    lines += DiagramLine(from = points[i].id, to = points[next].id)
                    angles += DiagramAngle(
                        vertex = points[i].id,
                        p1 = points[prev].id,
                        p2 = points[next].id
                    )
                }
            }
        }

        // Legacy fallbacks when minimal JSON was supplied
        if ((rawType == "triangle" || rawType == "geometry") &&
            points.isEmpty() && circles.isEmpty() && arcs.isEmpty() && polygons.isEmpty() && paths.isEmpty()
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

        // Auto-close explicit polygon points if model supplied points but forgot lines on a polygon-named shape
        if (sideCountFromName != null && points.size >= 3 && lines.isEmpty() && paths.isEmpty()) {
            for (i in points.indices) {
                lines.add(DiagramLine(points[i].id, points[(i + 1) % points.size].id))
            }
        }

        // Parse tree
        val treeRootObj = root["treeRoot"]?.jsonObject ?: root["root"]?.jsonObject
        val treeRoot = if (treeRootObj != null || rawType == "tree") {
            parseTreeNode(treeRootObj ?: root)
        } else null

        val primaryCircle = legacyCircle ?: circles.firstOrNull()

        DiagramSpec(
            type = rawType,
            title = title,
            description = description,
            points = points,
            lines = lines,
            angles = angles,
            circle = primaryCircle,
            circles = circles,
            arcs = arcs,
            polygons = polygons,
            paths = paths,
            vectors = vectors,
            options = options,
            treeRoot = treeRoot
        )
    }.getOrNull()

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

    /** Calculates angle in degrees at vertex between p1 and p2 */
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

    /** Calculates distance between two points */
    fun calculateDistance(p1: DiagramPoint, p2: DiagramPoint): Float {
        val dx = p2.x - p1.x
        val dy = p2.y - p1.y
        return sqrt(dx * dx + dy * dy)
    }
}
