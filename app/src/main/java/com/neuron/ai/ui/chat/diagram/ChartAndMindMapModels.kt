package com.neuron.ai.ui.chat.diagram

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class ChartKind { BAR, LINE, PIE, DONUT }

data class ChartSeries(
    val name: String,
    val values: List<Float>,
    val colorHex: String? = null
)

data class ChartSpec(
    val kind: ChartKind,
    val title: String,
    val unit: String = "",
    val labels: List<String>,
    val series: List<ChartSeries>,
    val pointColors: List<String?> = emptyList()
)

enum class MindMapLayoutMode { HORIZONTAL, VERTICAL, RADIAL }

data class MindMapNode(
    val id: String,
    val label: String,
    val note: String? = null,
    val colorHex: String? = null,
    val badge: String? = null,
    val children: List<MindMapNode> = emptyList()
)

data class MindMapSpec(
    val title: String,
    val layout: MindMapLayoutMode = MindMapLayoutMode.HORIZONTAL,
    val root: MindMapNode
)

/**
 * Tolerant JSON parser for `chart` and `mindmap` markdown blocks so models
 * with slightly varying schemas still render cleanly as interactive native widgets.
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
        val kind = when (rawType.lowercase().trim()) {
            "line", "linechart", "area" -> ChartKind.LINE
            "pie", "piechart" -> ChartKind.PIE
            "donut", "doughnut" -> ChartKind.DONUT
            else -> ChartKind.BAR
        }
        val title = root["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Chart"
        val unit = root["unit"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val labels = mutableListOf<String>()
        val pointColors = mutableListOf<String?>()
        val seriesList = mutableListOf<ChartSeries>()

        // Shape 1: `series: [{"name":"Sales","values":[10,20]}]` + `labels`/`categories`
        val rawCategories = (root["labels"] ?: root["categories"] ?: root["xAxis"]) as? JsonArray
        rawCategories?.forEach { el ->
            labels += el.jsonPrimitive.contentOrNull.orEmpty()
        }

        val rawSeries = root["series"] as? JsonArray
        if (rawSeries != null && rawSeries.isNotEmpty()) {
            rawSeries.forEachIndexed { idx, el ->
                val sObj = el as? JsonObject ?: return@forEachIndexed
                val sName = sObj["name"]?.jsonPrimitive?.contentOrNull ?: "Series ${idx + 1}"
                val sColor = sObj["color"]?.jsonPrimitive?.contentOrNull
                val vals = (sObj["values"] ?: sObj["data"])?.jsonArray
                    ?.map { it.jsonPrimitive.floatOrNull ?: 0f }
                    .orEmpty()
                if (vals.isNotEmpty()) {
                    seriesList += ChartSeries(sName, vals, sColor)
                }
            }
        }

        // Shape 2: `data: [{"label":"A","value":40,"color":"#..."}]` or `items`
        if (seriesList.isEmpty()) {
            val dataArr = (root["data"] ?: root["items"] ?: root["points"]) as? JsonArray
            val singleValues = mutableListOf<Float>()
            dataArr?.forEachIndexed { idx, el ->
                val obj = el as? JsonObject ?: return@forEachIndexed
                val lbl = obj["label"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: obj["x"]?.jsonPrimitive?.contentOrNull
                    ?: "Item ${idx + 1}"
                val v = obj["value"]?.jsonPrimitive?.floatOrNull
                    ?: obj["y"]?.jsonPrimitive?.floatOrNull
                    ?: obj["count"]?.jsonPrimitive?.floatOrNull
                    ?: 0f
                val clr = obj["color"]?.jsonPrimitive?.contentOrNull
                if (labels.size <= idx) labels += lbl
                pointColors += clr
                singleValues += v
            }
            if (singleValues.isNotEmpty()) {
                seriesList += ChartSeries(
                    name = root["seriesName"]?.jsonPrimitive?.contentOrNull ?: title,
                    values = singleValues
                )
            }
        }

        // Shape 3: `values: [10, 20, 30]` + `labels`
        if (seriesList.isEmpty()) {
            val valuesArr = root["values"] as? JsonArray
            val vals = valuesArr?.map { it.jsonPrimitive.floatOrNull ?: 0f }.orEmpty()
            if (vals.isNotEmpty()) {
                seriesList += ChartSeries(title, vals)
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
            unit = unit,
            labels = labels.take(maxLen),
            series = seriesList,
            pointColors = pointColors
        )
    }.getOrNull()

    fun parseMindMap(raw: String): MindMapSpec? = runCatching {
        val rootObj = json.parseToJsonElement(raw.trim()).jsonObject
        val title = rootObj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Mind Map"
        val layoutRaw = rootObj["layout"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
        val layout = when (layoutRaw) {
            "vertical", "top_down", "topdown", "tree" -> MindMapLayoutMode.VERTICAL
            "radial", "center", "sunburst" -> MindMapLayoutMode.RADIAL
            else -> MindMapLayoutMode.HORIZONTAL
        }
        val rootNodeEl = rootObj["root"]
            ?: rootObj["mindmapRoot"]
            ?: rootObj["treeRoot"]
            ?: rootObj["node"]
            ?: rootObj
        val parsedRoot = parseNode(rootNodeEl.jsonObject, "root", 0)
        MindMapSpec(title = title, layout = layout, root = parsedRoot)
    }.getOrNull()

    private fun parseNode(obj: JsonObject, fallbackId: String, counter: Int): MindMapNode {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "${fallbackId}_$counter"
        val label = obj["label"]?.jsonPrimitive?.contentOrNull
            ?: obj["title"]?.jsonPrimitive?.contentOrNull
            ?: obj["name"]?.jsonPrimitive?.contentOrNull
            ?: "Topic"
        val note = obj["note"]?.jsonPrimitive?.contentOrNull
            ?: obj["description"]?.jsonPrimitive?.contentOrNull
        val color = obj["color"]?.jsonPrimitive?.contentOrNull
        val badge = obj["badge"]?.jsonPrimitive?.contentOrNull
        val childrenArr = (obj["children"] ?: obj["branches"] ?: obj["nodes"]) as? JsonArray
        val children = childrenArr?.mapIndexedNotNull { idx, el ->
            (el as? JsonObject)?.let { parseNode(it, id, idx) }
        }.orEmpty()
        return MindMapNode(id = id, label = label, note = note, colorHex = color, badge = badge, children = children)
    }
}
