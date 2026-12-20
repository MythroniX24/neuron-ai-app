package com.neuron.ai.core.diagram

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class NativeTransform(
    val translateX: Float = 0f,
    val translateY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotateDeg: Float = 0f,
    val rotateCx: Float = 0f,
    val rotateCy: Float = 0f
)

sealed class VectorPrimitive {
    abstract val opacity: Float

    data class PathShape(
        val d: String,
        val fill: String?,
        val stroke: String?,
        val strokeWidth: Float = 2f,
        val dashArray: List<Float> = emptyList(),
        val arrowEnd: Boolean = false,
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()

    data class RectShape(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rx: Float = 0f,
        val ry: Float = 0f,
        val fill: String?,
        val stroke: String?,
        val strokeWidth: Float = 2f,
        val dashArray: List<Float> = emptyList(),
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()

    data class CircleShape(
        val cx: Float,
        val cy: Float,
        val r: Float,
        val fill: String?,
        val stroke: String?,
        val strokeWidth: Float = 2f,
        val dashArray: List<Float> = emptyList(),
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()

    data class EllipseShape(
        val cx: Float,
        val cy: Float,
        val rx: Float,
        val ry: Float,
        val fill: String?,
        val stroke: String?,
        val strokeWidth: Float = 2f,
        val dashArray: List<Float> = emptyList(),
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()

    data class LineShape(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val stroke: String?,
        val strokeWidth: Float = 2f,
        val dashArray: List<Float> = emptyList(),
        val arrowEnd: Boolean = false,
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()

    data class PolyShape(
        val points: List<Pair<Float, Float>>,
        val closed: Boolean,
        val fill: String?,
        val stroke: String?,
        val strokeWidth: Float = 2f,
        val dashArray: List<Float> = emptyList(),
        val arrowEnd: Boolean = false,
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()

    data class TextShape(
        val x: Float,
        val y: Float,
        val text: String,
        val fontSize: Float = 13f,
        val fill: String? = "currentColor",
        val anchor: String = "start",
        val bold: Boolean = false,
        val italic: Boolean = false,
        override val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    ) : VectorPrimitive()
}

data class NativeVectorScene(
    val title: String? = null,
    val viewBoxX: Float = 0f,
    val viewBoxY: Float = 0f,
    val viewBoxWidth: Float = 400f,
    val viewBoxHeight: Float = 260f,
    val shapes: List<VectorPrimitive> = emptyList()
)

/**
 * Pure-Kotlin Vector & Mermaid Diagram Parser so the AI can render arbitrary diagrams
 * (physics, biology, circuits, optics, SVG illustrations, Mermaid flowcharts & sequence diagrams)
 * offline directly on Jetpack Compose Canvas matching Neuron's native theme.
 */
object NativeVectorDiagramParser {

    fun parse(kind: String, raw: String): NativeVectorScene? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = kind.lowercase().trim()
        if (lower in setOf("mermaid", "mmd") || isMermaidSource(trimmed)) {
            return parseMermaid(trimmed)
        }
        return parseSvg(trimmed)
    }

    private fun isMermaidSource(s: String): Boolean {
        val firstLine = s.lineSequence().map { it.trim().lowercase() }.firstOrNull { it.isNotEmpty() && !it.startsWith("%%") } ?: return false
        return firstLine.startsWith("flowchart") ||
            firstLine.startsWith("graph ") ||
            firstLine.startsWith("sequencediagram")
    }

    // ---- Universal SVG Parser ----------------------------------------------------------

    private data class GroupStyle(
        val fill: String? = null,
        val stroke: String? = null,
        val strokeWidth: Float? = null,
        val fontSize: Float? = null,
        val opacity: Float = 1f,
        val transform: NativeTransform = NativeTransform()
    )

    private val tagRegex = Regex("""<(\/?)([A-Za-z][A-Za-z0-9:-]*)([^>]*?)(\/?)>|([^<]+)""", RegexOption.DOT_MATCHES_ALL)
    private val attrRegex = Regex("""([A-Za-z_:][A-Za-z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    fun parseSvg(raw: String): NativeVectorScene? {
        val svgStart = raw.indexOf("<svg", ignoreCase = true)
        val content = if (svgStart >= 0) raw.substring(svgStart) else return null

        var title: String? = null
        var vbX = 0f
        var vbY = 0f
        var vbW = 400f
        var vbH = 260f
        var viewBoxExplicit = false

        val shapes = mutableListOf<VectorPrimitive>()
        val styleStack = ArrayDeque<GroupStyle>().apply { addLast(GroupStyle()) }
        var inDefs = false
        var textCollector: StringBuilder? = null
        var pendingTextAttrs: Map<String, String>? = null
        var pendingTextStyle: GroupStyle? = null
        var inTitleTag = false
        val titleBuilder = StringBuilder()

        for (m in tagRegex.findAll(content)) {
            val isClosing = m.groupValues[1] == "/"
            val tagName = m.groupValues[2].lowercase()
            val attrRaw = m.groupValues[3]
            val isSelfClosing = m.groupValues[4] == "/"
            val textNode = m.groupValues[5]

            if (tagName.isEmpty()) {
                if (inTitleTag) titleBuilder.append(textNode)
                else textCollector?.append(textNode)
                continue
            }

            if (isClosing) {
                when (tagName) {
                    "defs", "marker", "style" -> inDefs = false
                    "g", "svg" -> if (styleStack.size > 1) styleStack.removeLast()
                    "title" -> {
                        inTitleTag = false
                        val t = titleBuilder.toString().trim()
                        if (t.isNotEmpty() && title == null) title = t
                    }
                    "text", "tspan" -> {
                        val collected = textCollector?.toString()?.trim().orEmpty()
                        val attrs = pendingTextAttrs
                        val st = pendingTextStyle
                        if (collected.isNotEmpty() && attrs != null && st != null && !inDefs) {
                            val x = numAttr(attrs["x"], 0f)
                            val y = numAttr(attrs["y"], 0f)
                            val fSize = numAttr(attrs["font-size"] ?: styleProp(attrs, "font-size"), st.fontSize ?: 13f)
                            val fill = resolvePaint(attrs["fill"] ?: styleProp(attrs, "fill") ?: st.fill, defaultVal = "currentColor")
                            val anchor = (attrs["text-anchor"] ?: "start").lowercase()
                            val fw = (attrs["font-weight"] ?: styleProp(attrs, "font-weight") ?: "").lowercase()
                            val fs = (attrs["font-style"] ?: styleProp(attrs, "font-style") ?: "").lowercase()
                            val tTf = combineTransform(st.transform, parseTransform(attrs["transform"]))
                            shapes += VectorPrimitive.TextShape(
                                x = x, y = y, text = decodeXmlEntities(collected),
                                fontSize = fSize, fill = fill, anchor = anchor,
                                bold = fw.contains("bold") || fw == "600" || fw == "700",
                                italic = fs == "italic",
                                opacity = st.opacity * numAttr(attrs["opacity"], 1f),
                                transform = tTf
                            )
                        }
                        if (tagName == "text") {
                            textCollector = null
                            pendingTextAttrs = null
                            pendingTextStyle = null
                        }
                    }
                }
                continue
            }

            val attrs = parseAttributes(attrRaw)
            val parent = styleStack.last()
            val curStyle = GroupStyle(
                fill = attrs["fill"] ?: styleProp(attrs, "fill") ?: parent.fill,
                stroke = attrs["stroke"] ?: styleProp(attrs, "stroke") ?: parent.stroke,
                strokeWidth = attrs["stroke-width"]?.let { numAttr(it, parent.strokeWidth ?: 2f) }
                    ?: styleProp(attrs, "stroke-width")?.let { numAttr(it, parent.strokeWidth ?: 2f) }
                    ?: parent.strokeWidth,
                fontSize = attrs["font-size"]?.let { numAttr(it, parent.fontSize ?: 13f) } ?: parent.fontSize,
                opacity = parent.opacity * numAttr(attrs["opacity"], 1f),
                transform = combineTransform(parent.transform, parseTransform(attrs["transform"]))
            )

            when (tagName) {
                "defs", "marker", "style" -> {
                    if (!isSelfClosing) inDefs = true
                }
                "title" -> if (!isSelfClosing) {
                    inTitleTag = true
                    titleBuilder.setLength(0)
                }
                "svg" -> {
                    val vb = attrs["viewbox"] ?: attrs["viewBox"]
                    if (!vb.isNullOrBlank()) {
                        val nums = vb.trim().split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
                        if (nums.size >= 4) {
                            vbX = nums[0]; vbY = nums[1]; vbW = max(10f, nums[2]); vbH = max(10f, nums[3])
                            viewBoxExplicit = true
                        }
                    }
                    if (!viewBoxExplicit) {
                        attrs["width"]?.let { vbW = max(40f, numAttr(it, vbW)) }
                        attrs["height"]?.let { vbH = max(40f, numAttr(it, vbH)) }
                    }
                    if (!isSelfClosing) styleStack.addLast(curStyle)
                }
                "g" -> if (!isSelfClosing) styleStack.addLast(curStyle)
                "text" -> if (!isSelfClosing && !inDefs) {
                    textCollector = StringBuilder()
                    pendingTextAttrs = attrs
                    pendingTextStyle = curStyle
                }
                "path" -> if (!inDefs) {
                    val d = attrs["d"]?.trim().orEmpty()
                    if (d.isNotEmpty()) {
                        val explicitStroke = resolvePaint(attrs["stroke"] ?: styleProp(attrs, "stroke"), defaultVal = null)
                        val stroke = explicitStroke ?: resolvePaint(curStyle.stroke, defaultVal = null)
                        val explicitFill = attrs["fill"] ?: styleProp(attrs, "fill")
                        val isClosedPath = d.endsWith("z", ignoreCase = true) || Regex("""[Zz]\s*$""").containsMatchIn(d)
                        val resolvedExplicitFill = resolvePaint(explicitFill, defaultVal = null)
                        // Never inherit parent `<svg>`/`<g>` fill onto stroked wireframes or open paths (causes black blobs on circuits/zigzags!)
                        val fill = when {
                            explicitFill != null -> {
                                if (!isClosedPath && stroke != null && resolvedExplicitFill == stroke) null
                                else resolvedExplicitFill
                            }
                            stroke != null -> null
                            else -> resolvePaint(curStyle.fill, defaultVal = "currentColor")
                        }
                        shapes += VectorPrimitive.PathShape(
                            d = d,
                            fill = fill,
                            stroke = stroke,
                            strokeWidth = curStyle.strokeWidth ?: 2f,
                            dashArray = parseDash(attrs["stroke-dasharray"] ?: styleProp(attrs, "stroke-dasharray")),
                            arrowEnd = !attrs["marker-end"].isNullOrBlank(),
                            opacity = curStyle.opacity,
                            transform = curStyle.transform
                        )
                    }
                }
                "rect" -> if (!inDefs) {
                    val w = numAttr(attrs["width"], 0f)
                    val h = numAttr(attrs["height"], 0f)
                    if (w > 0f && h > 0f) {
                        val stroke = resolvePaint(attrs["stroke"] ?: styleProp(attrs, "stroke") ?: curStyle.stroke, defaultVal = null)
                        val explicitFill = attrs["fill"] ?: styleProp(attrs, "fill")
                        val fill = if (explicitFill != null) {
                            resolvePaint(explicitFill, defaultVal = null)
                        } else if (stroke != null) {
                            null
                        } else {
                            resolvePaint(curStyle.fill, defaultVal = "currentColor")
                        }
                        val rx = numAttr(attrs["rx"], numAttr(attrs["ry"], 0f))
                        val ry = numAttr(attrs["ry"], rx)
                        shapes += VectorPrimitive.RectShape(
                            x = numAttr(attrs["x"], 0f),
                            y = numAttr(attrs["y"], 0f),
                            width = w,
                            height = h,
                            rx = rx,
                            ry = ry,
                            fill = fill,
                            stroke = stroke,
                            strokeWidth = curStyle.strokeWidth ?: 2f,
                            dashArray = parseDash(attrs["stroke-dasharray"] ?: styleProp(attrs, "stroke-dasharray")),
                            opacity = curStyle.opacity,
                            transform = curStyle.transform
                        )
                    }
                }
                "circle" -> if (!inDefs) {
                    val r = numAttr(attrs["r"], 0f)
                    if (r > 0f) {
                        val stroke = resolvePaint(attrs["stroke"] ?: styleProp(attrs, "stroke") ?: curStyle.stroke, defaultVal = null)
                        val explicitFill = attrs["fill"] ?: styleProp(attrs, "fill")
                        val fill = if (explicitFill != null) {
                            resolvePaint(explicitFill, defaultVal = null)
                        } else if (stroke != null) {
                            null
                        } else {
                            resolvePaint(curStyle.fill, defaultVal = "currentColor")
                        }
                        shapes += VectorPrimitive.CircleShape(
                            cx = numAttr(attrs["cx"], 0f),
                            cy = numAttr(attrs["cy"], 0f),
                            r = r,
                            fill = fill,
                            stroke = stroke,
                            strokeWidth = curStyle.strokeWidth ?: 2f,
                            dashArray = parseDash(attrs["stroke-dasharray"] ?: styleProp(attrs, "stroke-dasharray")),
                            opacity = curStyle.opacity,
                            transform = curStyle.transform
                        )
                    }
                }
                "ellipse" -> if (!inDefs) {
                    val rx = numAttr(attrs["rx"], 0f)
                    val ry = numAttr(attrs["ry"], 0f)
                    if (rx > 0f && ry > 0f) {
                        val stroke = resolvePaint(attrs["stroke"] ?: styleProp(attrs, "stroke") ?: curStyle.stroke, defaultVal = null)
                        val explicitFill = attrs["fill"] ?: styleProp(attrs, "fill")
                        val fill = if (explicitFill != null) {
                            resolvePaint(explicitFill, defaultVal = null)
                        } else if (stroke != null) {
                            null
                        } else {
                            resolvePaint(curStyle.fill, defaultVal = "currentColor")
                        }
                        shapes += VectorPrimitive.EllipseShape(
                            cx = numAttr(attrs["cx"], 0f),
                            cy = numAttr(attrs["cy"], 0f),
                            rx = rx,
                            ry = ry,
                            fill = fill,
                            stroke = stroke,
                            strokeWidth = curStyle.strokeWidth ?: 2f,
                            dashArray = parseDash(attrs["stroke-dasharray"] ?: styleProp(attrs, "stroke-dasharray")),
                            opacity = curStyle.opacity,
                            transform = curStyle.transform
                        )
                    }
                }
                "line" -> if (!inDefs) {
                    val stroke = resolvePaint(attrs["stroke"] ?: styleProp(attrs, "stroke") ?: curStyle.stroke, defaultVal = "currentColor")
                    shapes += VectorPrimitive.LineShape(
                        x1 = numAttr(attrs["x1"], 0f),
                        y1 = numAttr(attrs["y1"], 0f),
                        x2 = numAttr(attrs["x2"], 0f),
                        y2 = numAttr(attrs["y2"], 0f),
                        stroke = stroke,
                        strokeWidth = curStyle.strokeWidth ?: 2f,
                        dashArray = parseDash(attrs["stroke-dasharray"] ?: styleProp(attrs, "stroke-dasharray")),
                        arrowEnd = !attrs["marker-end"].isNullOrBlank(),
                        opacity = curStyle.opacity,
                        transform = curStyle.transform
                    )
                }
                "polygon", "polyline" -> if (!inDefs) {
                    val pts = parsePoints(attrs["points"].orEmpty())
                    if (pts.size >= 2) {
                        val closed = tagName == "polygon"
                        val stroke = resolvePaint(attrs["stroke"] ?: styleProp(attrs, "stroke") ?: curStyle.stroke, defaultVal = if (!closed) "currentColor" else null)
                        val explicitFill = attrs["fill"] ?: styleProp(attrs, "fill")
                        val fill = if (!closed) {
                            null
                        } else if (explicitFill != null) {
                            resolvePaint(explicitFill, defaultVal = null)
                        } else if (stroke != null) {
                            null
                        } else {
                            resolvePaint(curStyle.fill, defaultVal = "currentColor")
                        }
                        shapes += VectorPrimitive.PolyShape(
                            points = pts,
                            closed = closed,
                            fill = fill,
                            stroke = stroke,
                            strokeWidth = curStyle.strokeWidth ?: 2f,
                            dashArray = parseDash(attrs["stroke-dasharray"] ?: styleProp(attrs, "stroke-dasharray")),
                            arrowEnd = !attrs["marker-end"].isNullOrBlank(),
                            opacity = curStyle.opacity,
                            transform = curStyle.transform
                        )
                    }
                }
            }
        }

        if (shapes.isEmpty()) return null
        // Pad viewBox gently when text/edge primitives sit near the SVG border so labels never clip
        val textMinX = shapes.filterIsInstance<VectorPrimitive.TextShape>().minOfOrNull { it.x - 22f } ?: vbX
        val textMaxX = shapes.filterIsInstance<VectorPrimitive.TextShape>().maxOfOrNull { it.x + 22f } ?: (vbX + vbW)
        val textMinY = shapes.filterIsInstance<VectorPrimitive.TextShape>().minOfOrNull { it.y - 16f } ?: vbY
        val textMaxY = shapes.filterIsInstance<VectorPrimitive.TextShape>().maxOfOrNull { it.y + 16f } ?: (vbY + vbH)
        val finalMinX = min(vbX, textMinX)
        val finalMinY = min(vbY, textMinY)
        val finalMaxX = max(vbX + vbW, textMaxX)
        val finalMaxY = max(vbY + vbH, textMaxY)
        return NativeVectorScene(
            title = title,
            viewBoxX = finalMinX,
            viewBoxY = finalMinY,
            viewBoxWidth = max(10f, finalMaxX - finalMinX),
            viewBoxHeight = max(10f, finalMaxY - finalMinY),
            shapes = shapes
        )
    }

    // ---- Native Mermaid Flowchart & Sequence Parser ------------------------------------

    private fun parseMermaid(raw: String): NativeVectorScene? {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("%%") }
        if (lines.isEmpty()) return null
        val header = lines.first().lowercase()
        return when {
            header.startsWith("sequencediagram") -> parseMermaidSequence(lines.drop(1))
            header.startsWith("flowchart") || header.startsWith("graph") -> {
                val isHorizontal = header.contains(" lr") || header.contains(" rl")
                parseMermaidFlowchart(lines.drop(1), isHorizontal)
            }
            else -> null
        }
    }

    private data class MerNode(
        val id: String,
        var label: String,
        var kind: String = "rect" // rect | round | diamond | circle
    )

    private data class MerEdge(
        val from: String,
        val to: String,
        val label: String = "",
        val dashed: Boolean = false,
        val thick: Boolean = false,
        val arrow: Boolean = true
    )

    private fun parseMermaidFlowchart(lines: List<String>, horizontal: Boolean): NativeVectorScene? {
        val nodes = linkedMapOf<String, MerNode>()
        val edges = mutableListOf<MerEdge>()

        fun parseNodeToken(tok: String): MerNode {
            val t = tok.trim()
            val shapes = listOf(
                Triple("""^([A-Za-z0-9_.-]+)\(\((.+)\)\)$""".toRegex(), "circle", 0),
                Triple("""^([A-Za-z0-9_.-]+)\(\[(.+)\]\)$""".toRegex(), "round", 0),
                Triple("""^([A-Za-z0-9_.-]+)\{(.+)\}$""".toRegex(), "diamond", 0),
                Triple("""^([A-Za-z0-9_.-]+)\((.+)\)$""".toRegex(), "round", 0),
                Triple("""^([A-Za-z0-9_.-]+)\[(.+)\]$""".toRegex(), "rect", 0)
            )
            for ((rx, kind, _) in shapes) {
                val m = rx.find(t)
                if (m != null) {
                    val id = m.groupValues[1]
                    val lbl = m.groupValues[2].trim().trim('"', '\'')
                    return nodes.getOrPut(id) { MerNode(id, lbl, kind) }.also {
                        it.label = lbl
                        it.kind = kind
                    }
                }
            }
            val cleanId = t.takeWhile { it.isLetterOrDigit() || it == '_' || it == '-' }
                .ifBlank { t }
            return nodes.getOrPut(cleanId) { MerNode(cleanId, cleanId, "rect") }
        }

        val edgeRegex = Regex("""^(.+?)\s*(-->|---|-\.->|-\.-|==>|<-->)(?:\|([^|]+)\|)?\s*(.+?)$""")
        for (line in lines) {
            if (line.startsWith("subgraph", true) || line.equals("end", true) ||
                line.startsWith("style ", true) || line.startsWith("classDef", true) || line.startsWith("class ", true)
            ) continue
            val m = edgeRegex.find(line)
            if (m != null) {
                val left = parseNodeToken(m.groupValues[1])
                val op = m.groupValues[2]
                val lbl = m.groupValues[3].trim()
                val right = parseNodeToken(m.groupValues[4])
                edges += MerEdge(
                    from = left.id,
                    to = right.id,
                    label = lbl,
                    dashed = op.contains("."),
                    thick = op.contains("="),
                    arrow = op.contains(">")
                )
            } else if (!line.contains(":")) {
                parseNodeToken(line)
            }
        }
        if (nodes.isEmpty()) return null

        // Topological rank assignment
        val inDegree = nodes.keys.associateWith { 0 }.toMutableMap()
        edges.forEach { e -> if (e.from != e.to) inDegree[e.to] = (inDegree[e.to] ?: 0) + 1 }
        val rank = nodes.keys.associateWith { 0 }.toMutableMap()
        val queue = ArrayDeque(inDegree.filterValues { it == 0 }.keys.ifEmpty { listOf(nodes.keys.first()) })
        val visited = mutableSetOf<String>()
        while (queue.isNotEmpty()) {
            val u = queue.removeFirst()
            if (!visited.add(u)) continue
            for (e in edges.filter { it.from == u }) {
                rank[e.to] = max(rank[e.to] ?: 0, (rank[u] ?: 0) + 1)
                queue.addLast(e.to)
            }
        }

        val layers = nodes.values.groupBy { rank[it.id] ?: 0 }.toSortedMap()
        val boxW = 128f
        val boxH = 44f
        val gapMajor = 56f
        val gapMinor = 28f
        val pad = 24f

        val maxLayerSize = layers.values.maxOfOrNull { it.size } ?: 1
        val numLayers = layers.size.coerceAtLeast(1)

        val totalW = if (horizontal) pad * 2 + numLayers * boxW + (numLayers - 1) * gapMajor
        else pad * 2 + maxLayerSize * boxW + (maxLayerSize - 1) * gapMinor
        val totalH = if (horizontal) pad * 2 + maxLayerSize * boxH + (maxLayerSize - 1) * gapMinor
        else pad * 2 + numLayers * boxH + (numLayers - 1) * gapMajor

        val pos = mutableMapOf<String, Pair<Float, Float>>()
        layers.entries.forEachIndexed { layerIdx, (_, layerNodes) ->
            layerNodes.forEachIndexed { idxInLayer, node ->
                val span = layerNodes.size
                if (horizontal) {
                    val x = pad + layerIdx * (boxW + gapMajor) + boxW / 2f
                    val groupH = span * boxH + (span - 1) * gapMinor
                    val startY = (totalH - groupH) / 2f
                    val y = startY + idxInLayer * (boxH + gapMinor) + boxH / 2f
                    pos[node.id] = x to y
                } else {
                    val y = pad + layerIdx * (boxH + gapMajor) + boxH / 2f
                    val groupW = span * boxW + (span - 1) * gapMinor
                    val startX = (totalW - groupW) / 2f
                    val x = startX + idxInLayer * (boxW + gapMinor) + boxW / 2f
                    pos[node.id] = x to y
                }
            }
        }

        val shapes = mutableListOf<VectorPrimitive>()
        // Edges first
        edges.forEach { edge ->
            val p1 = pos[edge.from] ?: return@forEach
            val p2 = pos[edge.to] ?: return@forEach
            val dx = p2.first - p1.first
            val dy = p2.second - p1.second
            val sx: Float; val sy: Float; val ex: Float; val ey: Float
            if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                val sign = if (dx >= 0f) 1f else -1f
                sx = p1.first + sign * (boxW / 2f)
                sy = p1.second
                ex = p2.first - sign * (boxW / 2f)
                ey = p2.second
            } else {
                val sign = if (dy >= 0f) 1f else -1f
                sx = p1.first
                sy = p1.second + sign * (boxH / 2f)
                ex = p2.first
                ey = p2.second - sign * (boxH / 2f)
            }
            shapes += VectorPrimitive.LineShape(
                x1 = sx, y1 = sy, x2 = ex, y2 = ey,
                stroke = "accent",
                strokeWidth = if (edge.thick) 2.8f else 1.8f,
                dashArray = if (edge.dashed) listOf(6f, 4f) else emptyList(),
                arrowEnd = edge.arrow
            )
            if (edge.label.isNotBlank()) {
                val mx = (sx + ex) / 2f
                val my = (sy + ey) / 2f - 6f
                shapes += VectorPrimitive.TextShape(
                    x = mx, y = my, text = edge.label,
                    fontSize = 11f, fill = "muted", anchor = "middle", bold = true
                )
            }
        }

        // Nodes
        nodes.values.forEach { node ->
            val (cx, cy) = pos[node.id] ?: return@forEach
            when (node.kind) {
                "diamond" -> shapes += VectorPrimitive.PolyShape(
                    points = listOf(cx to (cy - boxH * 0.56f), (cx + boxW * 0.54f) to cy, cx to (cy + boxH * 0.56f), (cx - boxW * 0.54f) to cy),
                    closed = true, fill = "surface", stroke = "accent", strokeWidth = 1.8f
                )
                "circle" -> shapes += VectorPrimitive.CircleShape(
                    cx = cx, cy = cy, r = boxH * 0.55f,
                    fill = "surface", stroke = "accent", strokeWidth = 1.8f
                )
                else -> shapes += VectorPrimitive.RectShape(
                    x = cx - boxW / 2f, y = cy - boxH / 2f, width = boxW, height = boxH,
                    rx = if (node.kind == "round") 20f else 10f,
                    ry = if (node.kind == "round") 20f else 10f,
                    fill = "surface", stroke = "accent", strokeWidth = 1.8f
                )
            }
            shapes += VectorPrimitive.TextShape(
                x = cx, y = cy, text = node.label,
                fontSize = 12f, fill = "currentColor", anchor = "middle", bold = true
            )
        }

        return NativeVectorScene(
            viewBoxWidth = totalW,
            viewBoxHeight = totalH,
            shapes = shapes
        )
    }

    private fun parseMermaidSequence(lines: List<String>): NativeVectorScene? {
        val participants = linkedMapOf<String, String>()
        data class SeqMsg(val from: String, val to: String, val text: String, val dashed: Boolean)
        val messages = mutableListOf<SeqMsg>()

        val partRx = Regex("""^(?:participant|actor)\s+([A-Za-z0-9_.-]+)(?:\s+as\s+(.+))?$""", RegexOption.IGNORE_CASE)
        val msgRx = Regex("""^([A-Za-z0-9_.-]+)\s*(->>|-->>|->|-->)\s*([A-Za-z0-9_.-]+)\s*:\s*(.+)$""")

        for (l in lines) {
            val pm = partRx.find(l)
            if (pm != null) {
                val id = pm.groupValues[1]
                participants[id] = pm.groupValues[2].trim().ifBlank { id }
                continue
            }
            val mm = msgRx.find(l)
            if (mm != null) {
                val from = mm.groupValues[1]
                val op = mm.groupValues[2]
                val to = mm.groupValues[3]
                val text = mm.groupValues[4].trim()
                participants.putIfAbsent(from, from)
                participants.putIfAbsent(to, to)
                messages += SeqMsg(from, to, text, op.startsWith("--"))
            }
        }
        if (participants.isEmpty()) return null

        val pList = participants.entries.toList()
        val colW = 132f
        val rowH = 44f
        val topY = 54f
        val pad = 20f
        val totalW = max(320f, pad * 2 + (pList.size - 1) * colW + 100f)
        val totalH = topY + 28f + messages.size * rowH + 24f

        val xById = pList.mapIndexed { idx, (id, _) ->
            id to (pad + 50f + idx * colW)
        }.toMap()

        val shapes = mutableListOf<VectorPrimitive>()
        pList.forEach { (id, label) ->
            val x = xById[id] ?: return@forEach
            shapes += VectorPrimitive.RectShape(
                x = x - 48f, y = 12f, width = 96f, height = 34f,
                rx = 8f, ry = 8f, fill = "surface", stroke = "accent", strokeWidth = 1.6f
            )
            shapes += VectorPrimitive.TextShape(
                x = x, y = 29f, text = label, fontSize = 12f, fill = "currentColor", anchor = "middle", bold = true
            )
            shapes += VectorPrimitive.LineShape(
                x1 = x, y1 = 46f, x2 = x, y2 = totalH - 12f,
                stroke = "muted", strokeWidth = 1.3f, dashArray = listOf(4f, 4f)
            )
        }

        messages.forEachIndexed { idx, msg ->
            val y = topY + 22f + idx * rowH
            val x1 = xById[msg.from] ?: return@forEachIndexed
            val x2 = xById[msg.to] ?: return@forEachIndexed
            shapes += VectorPrimitive.LineShape(
                x1 = x1, y1 = y, x2 = x2, y2 = y,
                stroke = "accent", strokeWidth = 1.8f,
                dashArray = if (msg.dashed) listOf(5f, 4f) else emptyList(),
                arrowEnd = true
            )
            shapes += VectorPrimitive.TextShape(
                x = (x1 + x2) / 2f, y = y - 8f, text = msg.text,
                fontSize = 11f, fill = "currentColor", anchor = "middle"
            )
        }

        return NativeVectorScene(viewBoxWidth = totalW, viewBoxHeight = totalH, shapes = shapes)
    }

    // ---- Helpers -----------------------------------------------------------------------

    private fun parseAttributes(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (m in attrRegex.findAll(raw)) {
            val k = m.groupValues[1]
            val v = m.groupValues[2].ifEmpty { m.groupValues[3] }
            out[k] = v
        }
        return out
    }

    private fun styleProp(attrs: Map<String, String>, key: String): String? {
        val st = attrs["style"] ?: return null
        return st.split(';').firstNotNullOfOrNull { decl ->
            val parts = decl.split(':', limit = 2)
            if (parts.size == 2 && parts[0].trim().equals(key, true)) parts[1].trim() else null
        }
    }

    private fun numAttr(raw: String?, fallback: Float): Float {
        if (raw.isNullOrBlank()) return fallback
        val cleaned = raw.trim().removeSuffix("px").removeSuffix("pt").removeSuffix("dp")
        return cleaned.toFloatOrNull() ?: fallback
    }

    private fun parseDash(raw: String?): List<Float> {
        if (raw.isNullOrBlank() || raw.equals("none", true)) return emptyList()
        return raw.trim().split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
    }

    private fun parsePoints(raw: String): List<Pair<Float, Float>> {
        val nums = raw.trim().split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
        val pts = mutableListOf<Pair<Float, Float>>()
        var i = 0
        while (i + 1 < nums.size) {
            pts += nums[i] to nums[i + 1]
            i += 2
        }
        return pts
    }

    private fun resolvePaint(raw: String?, defaultVal: String?): String? {
        val v = raw?.trim() ?: return defaultVal
        if (v.isEmpty()) return defaultVal
        if (v.equals("none", true) || v.equals("transparent", true)) return null
        return v
    }

    private fun parseTransform(raw: String?): NativeTransform {
        if (raw.isNullOrBlank()) return NativeTransform()
        var tx = 0f; var ty = 0f; var sx = 1f; var sy = 1f; var rDeg = 0f; var rCx = 0f; var rCy = 0f
        Regex("""translate\(\s*([^)]+)\)""").find(raw)?.let { m ->
            val nums = m.groupValues[1].split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
            if (nums.isNotEmpty()) tx = nums[0]
            if (nums.size >= 2) ty = nums[1]
        }
        Regex("""scale\(\s*([^)]+)\)""").find(raw)?.let { m ->
            val nums = m.groupValues[1].split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
            if (nums.isNotEmpty()) { sx = nums[0]; sy = nums.getOrElse(1) { sx } }
        }
        Regex("""rotate\(\s*([^)]+)\)""").find(raw)?.let { m ->
            val nums = m.groupValues[1].split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
            if (nums.isNotEmpty()) rDeg = nums[0]
            if (nums.size >= 3) { rCx = nums[1]; rCy = nums[2] }
        }
        return NativeTransform(tx, ty, sx, sy, rDeg, rCx, rCy)
    }

    private fun combineTransform(a: NativeTransform, b: NativeTransform): NativeTransform = NativeTransform(
        translateX = a.translateX + b.translateX,
        translateY = a.translateY + b.translateY,
        scaleX = a.scaleX * b.scaleX,
        scaleY = a.scaleY * b.scaleY,
        rotateDeg = a.rotateDeg + b.rotateDeg,
        rotateCx = if (b.rotateDeg != 0f) b.rotateCx else a.rotateCx,
        rotateCy = if (b.rotateDeg != 0f) b.rotateCy else a.rotateCy
    )

    private fun decodeXmlEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&deg;", "°")
        .replace("&times;", "×")
        .replace("&rarr;", "→")
}
