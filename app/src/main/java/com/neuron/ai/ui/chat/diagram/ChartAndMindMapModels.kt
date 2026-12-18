package com.neuron.ai.ui.chat.diagram

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class ChartKind {
    BAR,
    HORIZONTAL_BAR,
    STACKED_BAR,
    LINE,
    AREA,
    PIE,
    DONUT,
    RADAR,
    SCATTER
}

data class ChartReferenceLine(
    val value: Float,
    val label: String? = null,
    val colorHex: String? = null
)

data class ChartSeries(
    val name: String,
    val values: List<Float>,
    val colorHex: String? = null,
    val dashed: Boolean = false,
    val points: List<Pair<Float, Float>>? = null
)

data class ChartSpec(
    val kind: ChartKind,
    val title: String,
    val subtitle: String? = null,
    val unit: String = "",
    val xLabel: String? = null,
    val yLabel: String? = null,
    val labels: List<String>,
    val series: List<ChartSeries>,
    val pointColors: List<String?> = emptyList(),
    val showGrid: Boolean = true,
    val showLegend: Boolean = true,
    val showValues: Boolean = false,
    val smooth: Boolean = true,
    val minValue: Float? = null,
    val maxValue: Float? = null,
    val referenceLine: ChartReferenceLine? = null,
    val heightDp: Int? = null
)

enum class MindMapLayoutMode { HORIZONTAL, VERTICAL, RADIAL, FREE }

data class MindMapEdge(
    val fromId: String,
    val toId: String,
    val label: String? = null,
    val colorHex: String? = null,
    /** `"solid"`, `"dashed"`, `"dotted"` */
    val style: String = "solid",
    /** `"bezier"`, `"straight"`, `"step"` */
    val curve: String = "bezier",
    val thicknessDp: Float = 2f,
    val arrow: Boolean = false
)

data class MindMapNode(
    val id: String,
    val label: String,
    val note: String? = null,
    val colorHex: String? = null,
    val bgColorHex: String? = null,
    val textColorHex: String? = null,
    val borderColorHex: String? = null,
    val borderWidthDp: Float? = null,
    val badge: String? = null,
    val icon: String? = null,
    /** `"rounded"`, `"pill"`, `"card"`, `"diamond"`, `"hexagon"`, `"circle"` */
    val shape: String = "rounded",
    /** Optional AI-defined coordinate (dp space around origin, or normalized 0..1000 in free layout). */
    val x: Float? = null,
    val y: Float? = null,
    val widthDp: Float? = null,
    val heightDp: Float? = null,
    val fontSizeSp: Float? = null,
    val dashedBorder: Boolean = false,
    val collapsed: Boolean = false,
    val children: List<MindMapNode> = emptyList()
)

data class MindMapSpec(
    val title: String,
    val subtitle: String? = null,
    val layout: MindMapLayoutMode = MindMapLayoutMode.HORIZONTAL,
    val backgroundColorHex: String? = null,
    val gridStyle: String = "dots",
    val lineColorHex: String? = null,
    val defaultEdgeStyle: String = "solid",
    val defaultEdgeCurve: String = "bezier",
    val root: MindMapNode? = null,
    val nodes: List<MindMapNode> = emptyList(),
    val edges: List<MindMapEdge> = emptyList()
)

/**
 * Tolerant JSON parser for AI-controlled `chart` and `mindmap` markdown blocks so
 * rich styling, custom node coordinates, edges, chart palettes, and types render cleanly.
 */
object ChartAndMindMapParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseChart(typeHint: String, raw: String): ChartSpec? = runCatching {
        val root = json.parseToJsonElement(raw.trim()).jsonObject
        val rawType = (root["type"] ?: root["chartType"])?.jsonPrimitive?.contentOrNull
            ?: typeHint
        val kind = when (rawType.lowercase().trim().replace('-', '_').replace(' ', '_')) {
            "horizontal_bar", "hbar", "horizontalbar", "bar_horizontal" -> ChartKind.HORIZONTAL_BAR
            "stacked_bar", "stacked", "stackedbar", "bar_stacked" -> ChartKind.STACKED_BAR
            "area", "areachart", "area_chart" -> ChartKind.AREA
            "line", "linechart", "line_chart" -> ChartKind.LINE
            "pie", "piechart", "pie_chart" -> ChartKind.PIE
            "donut", "doughnut", "donutchart" -> ChartKind.DONUT
            "radar", "spider", "spiderweb", "web" -> ChartKind.RADAR
            "scatter", "bubble", "points" -> ChartKind.SCATTER
            else -> ChartKind.BAR
        }
        val title = root["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Chart"
        val subtitle = root["subtitle"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val unit = root["unit"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val xLabel = (root["xLabel"] ?: root["xAxisLabel"])?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val yLabel = (root["yLabel"] ?: root["yAxisLabel"])?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val showGrid = root["showGrid"]?.jsonPrimitive?.booleanOrNull ?: true
        val showLegend = root["showLegend"]?.jsonPrimitive?.booleanOrNull ?: true
        val showValues = (root["showValues"] ?: root["showLabels"])?.jsonPrimitive?.booleanOrNull ?: false
        val smooth = root["smooth"]?.jsonPrimitive?.booleanOrNull ?: true
        val minValue = (root["min"] ?: root["yMin"])?.jsonPrimitive?.floatOrNull
        val maxValue = (root["max"] ?: root["yMax"])?.jsonPrimitive?.floatOrNull
        val heightDp = root["height"]?.jsonPrimitive?.intOrNull?.coerceIn(160, 460)

        val rootPalette = (root["colors"] as? JsonArray)?.map {
            it.jsonPrimitive.contentOrNull
        }.orEmpty()

        val labels = mutableListOf<String>()
        val pointColors = mutableListOf<String?>()
        val seriesList = mutableListOf<ChartSeries>()

        val rawCategories = (root["labels"] ?: root["categories"] ?: root["xAxis"]) as? JsonArray
        rawCategories?.forEach { el ->
            labels += el.jsonPrimitive.contentOrNull.orEmpty()
        }

        // Shape 1: `series: [{"name":"Sales","values":[10,20],"color":"#..."}]`
        val rawSeries = (root["series"] ?: root["datasets"]) as? JsonArray
        if (rawSeries != null && rawSeries.isNotEmpty()) {
            rawSeries.forEachIndexed { idx, el ->
                val sObj = el as? JsonObject ?: return@forEachIndexed
                val sName = (sObj["name"] ?: sObj["label"])?.jsonPrimitive?.contentOrNull ?: "Series ${idx + 1}"
                val sColor = (sObj["color"] ?: sObj["stroke"] ?: sObj["fill"])?.jsonPrimitive?.contentOrNull
                    ?: rootPalette.getOrNull(idx)
                val dashed = sObj["dashed"]?.jsonPrimitive?.booleanOrNull ?: false

                val arr = (sObj["values"] ?: sObj["data"] ?: sObj["points"]) as? JsonArray
                val vals = mutableListOf<Float>()
                val xyPts = mutableListOf<Pair<Float, Float>>()
                arr?.forEachIndexed { pIdx, pEl ->
                    when (pEl) {
                        is JsonObject -> {
                            val px = (pEl["x"])?.jsonPrimitive?.floatOrNull ?: pIdx.toFloat()
                            val py = (pEl["y"] ?: pEl["value"])?.jsonPrimitive?.floatOrNull ?: 0f
                            vals += py
                            xyPts += px to py
                            if (labels.size <= pIdx) {
                                labels += pEl["label"]?.jsonPrimitive?.contentOrNull ?: px.let {
                                    if (it % 1f == 0f) it.toInt().toString() else it.toString()
                                }
                            }
                        }
                        else -> {
                            val v = runCatching { pEl.jsonPrimitive.floatOrNull }.getOrNull() ?: 0f
                            vals += v
                            xyPts += pIdx.toFloat() to v
                        }
                    }
                }
                if (vals.isNotEmpty()) {
                    seriesList += ChartSeries(
                        name = sName,
                        values = vals,
                        colorHex = sColor,
                        dashed = dashed,
                        points = if (kind == ChartKind.SCATTER) xyPts else null
                    )
                }
            }
        }

        // Shape 2: `data: [{"label":"A","value":40,"color":"#..."}]` or `items`
        if (seriesList.isEmpty()) {
            val dataArr = (root["data"] ?: root["items"] ?: root["points"]) as? JsonArray
            val singleValues = mutableListOf<Float>()
            val xyPts = mutableListOf<Pair<Float, Float>>()
            dataArr?.forEachIndexed { idx, el ->
                val obj = el as? JsonObject ?: return@forEachIndexed
                val lbl = obj["label"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: obj["x"]?.jsonPrimitive?.contentOrNull
                    ?: "Item ${idx + 1}"
                val xNum = obj["x"]?.jsonPrimitive?.floatOrNull ?: idx.toFloat()
                val v = obj["value"]?.jsonPrimitive?.floatOrNull
                    ?: obj["y"]?.jsonPrimitive?.floatOrNull
                    ?: obj["count"]?.jsonPrimitive?.floatOrNull
                    ?: 0f
                val clr = obj["color"]?.jsonPrimitive?.contentOrNull ?: rootPalette.getOrNull(idx)
                if (labels.size <= idx) labels += lbl
                pointColors += clr
                singleValues += v
                xyPts += xNum to v
            }
            if (singleValues.isNotEmpty()) {
                seriesList += ChartSeries(
                    name = root["seriesName"]?.jsonPrimitive?.contentOrNull ?: title,
                    values = singleValues,
                    colorHex = root["color"]?.jsonPrimitive?.contentOrNull,
                    points = if (kind == ChartKind.SCATTER) xyPts else null
                )
            }
        }

        // Shape 3: `values: [10, 20, 30]`
        if (seriesList.isEmpty()) {
            val valuesArr = root["values"] as? JsonArray
            val vals = valuesArr?.mapNotNull { runCatching { it.jsonPrimitive.floatOrNull }.getOrNull() }.orEmpty()
            if (vals.isNotEmpty()) {
                seriesList += ChartSeries(
                    name = title,
                    values = vals,
                    colorHex = root["color"]?.jsonPrimitive?.contentOrNull ?: rootPalette.firstOrNull()
                )
            }
        }

        if (pointColors.isEmpty() && rootPalette.isNotEmpty()) {
            pointColors += rootPalette
        }

        val refObj = root["referenceLine"] as? JsonObject
        val refLine = refObj?.let { r ->
            r["value"]?.jsonPrimitive?.floatOrNull?.let { v ->
                ChartReferenceLine(
                    value = v,
                    label = r["label"]?.jsonPrimitive?.contentOrNull,
                    colorHex = r["color"]?.jsonPrimitive?.contentOrNull
                )
            }
        }

        if (seriesList.isEmpty()) return@runCatching null
        val maxLen = seriesList.maxOf { it.values.size }
        while (labels.size < maxLen) {
            labels += "${labels.size + 1}"
        }

        ChartSpec(
            kind = kind,
            title = title,
            subtitle = subtitle,
            unit = unit,
            xLabel = xLabel,
            yLabel = yLabel,
            labels = labels.take(maxLen),
            series = seriesList,
            pointColors = pointColors,
            showGrid = showGrid,
            showLegend = showLegend,
            showValues = showValues,
            smooth = smooth,
            minValue = minValue,
            maxValue = maxValue,
            referenceLine = refLine,
            heightDp = heightDp
        )
    }.getOrNull()

    fun parseMindMap(raw: String): MindMapSpec? = runCatching {
        val rootObj = json.parseToJsonElement(raw.trim()).jsonObject
        val title = rootObj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Mind Map"
        val subtitle = rootObj["subtitle"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val backgroundColorHex = (rootObj["backgroundColor"] ?: rootObj["bgColor"])?.jsonPrimitive?.contentOrNull
        val gridStyle = (rootObj["gridStyle"] ?: rootObj["grid"])?.jsonPrimitive?.contentOrNull
            ?.lowercase()?.trim()?.takeIf { it in setOf("dots", "grid", "none") } ?: "dots"
        val lineColorHex = (rootObj["lineColor"] ?: rootObj["edgeColor"])?.jsonPrimitive?.contentOrNull
        val defaultEdgeStyle = rootObj["edgeStyle"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "solid"
        val defaultEdgeCurve = rootObj["edgeCurve"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "bezier"

        val flatNodesArr = rootObj["nodes"] as? JsonArray
        val flatNodes = flatNodesArr?.mapIndexedNotNull { idx, el ->
            (el as? JsonObject)?.let { parseNode(it, "node", idx) }
        }.orEmpty()

        val customEdges = (rootObj["edges"] ?: rootObj["links"] ?: rootObj["connections"])
            ?.let { it as? JsonArray }
            ?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val from = (obj["from"] ?: obj["source"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val to = (obj["to"] ?: obj["target"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                MindMapEdge(
                    fromId = from,
                    toId = to,
                    label = obj["label"]?.jsonPrimitive?.contentOrNull,
                    colorHex = obj["color"]?.jsonPrimitive?.contentOrNull,
                    style = obj["style"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: defaultEdgeStyle,
                    curve = obj["curve"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: defaultEdgeCurve,
                    thicknessDp = obj["thickness"]?.jsonPrimitive?.floatOrNull ?: 2f,
                    arrow = obj["arrow"]?.jsonPrimitive?.booleanOrNull ?: false
                )
            }.orEmpty()

        val rootNodeEl = rootObj["root"]
            ?: rootObj["mindmapRoot"]
            ?: rootObj["treeRoot"]
            ?: rootObj["node"]
            ?: if (flatNodes.isEmpty()) rootObj else null
        val parsedRoot = rootNodeEl?.let { (it as? JsonObject)?.let { obj -> parseNode(obj, "root", 0) } }

        val hasExplicitCoords = flatNodes.any { it.x != null && it.y != null } ||
            (parsedRoot != null && hasAnyExplicitCoords(parsedRoot))

        val layoutRaw = rootObj["layout"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
        val layout = when (layoutRaw) {
            "vertical", "top_down", "topdown", "tree", "org" -> MindMapLayoutMode.VERTICAL
            "radial", "center", "sunburst", "spider" -> MindMapLayoutMode.RADIAL
            "free", "custom", "canvas", "manual", "positioned" -> MindMapLayoutMode.FREE
            "horizontal", "flow" -> MindMapLayoutMode.HORIZONTAL
            else -> if (hasExplicitCoords || (flatNodes.isNotEmpty() && parsedRoot == null)) {
                MindMapLayoutMode.FREE
            } else {
                MindMapLayoutMode.HORIZONTAL
            }
        }

        if (parsedRoot == null && flatNodes.isEmpty()) return@runCatching null

        MindMapSpec(
            title = title,
            subtitle = subtitle,
            layout = layout,
            backgroundColorHex = backgroundColorHex,
            gridStyle = gridStyle,
            lineColorHex = lineColorHex,
            defaultEdgeStyle = defaultEdgeStyle,
            defaultEdgeCurve = defaultEdgeCurve,
            root = parsedRoot,
            nodes = flatNodes,
            edges = customEdges
        )
    }.getOrNull()

    private fun hasAnyExplicitCoords(node: MindMapNode): Boolean {
        if (node.x != null && node.y != null) return true
        return node.children.any { hasAnyExplicitCoords(it) }
    }

    private fun parseNode(obj: JsonObject, fallbackId: String, counter: Int): MindMapNode {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "${fallbackId}_$counter"
        val label = obj["label"]?.jsonPrimitive?.contentOrNull
            ?: obj["title"]?.jsonPrimitive?.contentOrNull
            ?: obj["name"]?.jsonPrimitive?.contentOrNull
            ?: "Topic"
        val note = obj["note"]?.jsonPrimitive?.contentOrNull
            ?: obj["description"]?.jsonPrimitive?.contentOrNull
        val color = obj["color"]?.jsonPrimitive?.contentOrNull
        val bgColor = (obj["bgColor"] ?: obj["fill"] ?: obj["backgroundColor"])?.jsonPrimitive?.contentOrNull
        val textColor = obj["textColor"]?.jsonPrimitive?.contentOrNull
        val borderColor = obj["borderColor"]?.jsonPrimitive?.contentOrNull
        val borderWidth = obj["borderWidth"]?.jsonPrimitive?.floatOrNull?.coerceIn(0.5f, 6f)
        val badge = obj["badge"]?.jsonPrimitive?.contentOrNull
        val icon = obj["icon"]?.jsonPrimitive?.contentOrNull
        val shape = obj["shape"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "rounded"
        val x = obj["x"]?.jsonPrimitive?.floatOrNull
        val y = obj["y"]?.jsonPrimitive?.floatOrNull
        val widthDp = (obj["width"] ?: obj["w"])?.jsonPrimitive?.floatOrNull?.coerceIn(72f, 340f)
        val heightDp = (obj["height"] ?: obj["h"])?.jsonPrimitive?.floatOrNull?.coerceIn(32f, 220f)
        val fontSize = obj["fontSize"]?.jsonPrimitive?.floatOrNull?.coerceIn(9f, 22f)
        val dashedBorder = (obj["dashed"] ?: obj["dashedBorder"])?.jsonPrimitive?.booleanOrNull ?: false
        val collapsed = obj["collapsed"]?.jsonPrimitive?.booleanOrNull ?: false
        val childrenArr = (obj["children"] ?: obj["branches"]) as? JsonArray
        val children = childrenArr?.mapIndexedNotNull { idx, el ->
            (el as? JsonObject)?.let { parseNode(it, id, idx) }
        }.orEmpty()
        return MindMapNode(
            id = id,
            label = label,
            note = note,
            colorHex = color,
            bgColorHex = bgColor,
            textColorHex = textColor,
            borderColorHex = borderColor,
            borderWidthDp = borderWidth,
            badge = badge,
            icon = icon,
            shape = shape,
            x = x,
            y = y,
            widthDp = widthDp,
            heightDp = heightDp,
            fontSizeSp = fontSize,
            dashedBorder = dashedBorder,
            collapsed = collapsed,
            children = children
        )
    }
}
