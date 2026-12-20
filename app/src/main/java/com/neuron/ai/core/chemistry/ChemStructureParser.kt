package com.neuron.ai.core.chemistry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class ChemBondOrder {
    SINGLE,
    DOUBLE,
    TRIPLE,
    WEDGE,
    DASH,
    AROMATIC,
    DATIVE
}

data class ChemNode(
    val id: String,
    val label: String = "",
    val x: Float,
    val y: Float,
    val charge: String? = null,
    val colorHex: String? = null
)

data class ChemBond(
    val fromId: String,
    val toId: String,
    val order: ChemBondOrder = ChemBondOrder.SINGLE,
    val colorHex: String? = null
)

data class ChemRing(
    val cx: Float,
    val cy: Float,
    val radius: Float = 0.95f,
    val sides: Int = 6,
    val aromatic: Boolean = true,
    val rotationDeg: Float = -90f
)

data class ChemCurvedArrow(
    val fromId: String,
    val toId: String,
    val label: String? = null
)

sealed class ChemEquationItem {
    data class Molecule(
        val nodes: List<ChemNode>,
        val bonds: List<ChemBond> = emptyList(),
        val rings: List<ChemRing> = emptyList(),
        val arrows: List<ChemCurvedArrow> = emptyList(),
        val label: String? = null
    ) : ChemEquationItem()

    data class Operator(
        val symbol: String,
        val above: String? = null,
        val below: String? = null
    ) : ChemEquationItem()
}

data class ChemStructureDiagram(
    val title: String? = null,
    val items: List<ChemEquationItem> = emptyList(),
    val notes: String? = null
)

/**
 * Pure-Kotlin 2D Chemical Structure & Reaction Parser.
 * Supports:
 * 1) Full general JSON (`atoms`/`nodes`, `bonds` with single/double/triple/wedge/dash/aromatic/dative,
 *    polygon/aromatic `rings`, curved mechanism `arrows`, and multi-step `reaction`/`species` with
 *    reagents above/below arrows).
 * 2) Structural/SMILES-style shorthand & common formulas (`benzene`, `phenol`, `toluene`,
 *    `benzoic acid`, `aspirin`, `naphthalene`, `cyclohexane`, `c1ccccc1-OH`, `CH3-CH=CH-COOH`,
 *    `CH3-C(=O)-OH`, `H-C≡C-H`, plus reaction equations with `+` and `->`).
 */
object ChemStructureParser {

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    fun parse(rawInput: String): ChemStructureDiagram? {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return null

        val unwrapped = if (raw.startsWith("\\chemfig{") && raw.endsWith("}")) {
            raw.removePrefix("\\chemfig{").dropLast(1).trim()
        } else {
            raw
        }

        if (unwrapped.startsWith("{")) {
            parseJson(unwrapped)?.let { return it }
        }
        return parseShorthand(unwrapped)
    }

    private fun parseJson(text: String): ChemStructureDiagram? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val title = root.str("title")
        val notes = root.str("notes") ?: root.str("note")

        val items = mutableListOf<ChemEquationItem>()
        val seq = (root["species"] ?: root["reaction"] ?: root["steps"] ?: root["equation"]) as? JsonArray
        if (seq != null) {
            seq.forEach { entry ->
                when (entry) {
                    is JsonPrimitive -> {
                        val s = entry.content.trim()
                        if (s.isNotEmpty()) {
                            if (s in setOf("+", "->", "→", "<=>", "⇌", "=")) {
                                items += ChemEquationItem.Operator(normalizeArrow(s))
                            } else {
                                parseSingleShorthand(s)?.let { items += it }
                            }
                        }
                    }
                    is JsonObject -> {
                        val op = entry.str("operator") ?: entry.str("arrow") ?: entry.str("op")
                        if (!op.isNullOrBlank()) {
                            items += ChemEquationItem.Operator(
                                symbol = normalizeArrow(op),
                                above = entry.str("above") ?: entry.str("reagent"),
                                below = entry.str("below") ?: entry.str("condition")
                            )
                        } else {
                            parseMoleculeObject(entry)?.let { items += it }
                        }
                    }
                    else -> Unit
                }
            }
        } else {
            parseMoleculeObject(root)?.let { items += it }
        }
        if (items.isEmpty()) return null
        return ChemStructureDiagram(title = title, items = items, notes = notes)
    }

    private fun parseMoleculeObject(obj: JsonObject): ChemEquationItem.Molecule? {
        val nodesArr = (obj["nodes"] ?: obj["atoms"]) as? JsonArray
        val ringsArr = obj["rings"] as? JsonArray
        if (nodesArr == null && ringsArr == null) {
            val formula = obj.str("formula") ?: obj.str("smiles") ?: return null
            return parseSingleShorthand(formula)?.copy(label = obj.str("label") ?: obj.str("caption"))
        }

        val rawNodes = (nodesArr ?: JsonArray(emptyList())).mapIndexedNotNull { idx, el ->
            val nObj = el as? JsonObject ?: return@mapIndexedNotNull null
            val id = nObj.str("id") ?: "n$idx"
            ChemNode(
                id = id,
                label = nObj.str("label") ?: nObj.str("symbol") ?: nObj.str("group") ?: "",
                x = nObj.float("x") ?: Float.NaN,
                y = nObj.float("y") ?: Float.NaN,
                charge = nObj.str("charge"),
                colorHex = nObj.str("color")
            )
        }

        val bonds = ((obj["bonds"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { el ->
            val bObj = el as? JsonObject ?: return@mapNotNull null
            val from = bObj.str("from") ?: return@mapNotNull null
            val to = bObj.str("to") ?: return@mapNotNull null
            val order = parseBondOrder(bObj.str("type") ?: bObj.str("order"), bObj.int("order"))
            ChemBond(from, to, order, bObj.str("color"))
        }

        val rings = ((obj["rings"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { el ->
            val rObj = el as? JsonObject ?: return@mapNotNull null
            ChemRing(
                cx = rObj.float("cx") ?: 0f,
                cy = rObj.float("cy") ?: 0f,
                radius = (rObj.float("radius") ?: 1.0f).coerceIn(0.45f, 2.5f),
                sides = (rObj.int("sides") ?: 6).coerceIn(3, 8),
                aromatic = rObj.bool("aromatic") ?: true,
                rotationDeg = rObj.float("rotationDeg") ?: -90f
            )
        }

        val arrows = ((obj["arrows"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { el ->
            val aObj = el as? JsonObject ?: return@mapNotNull null
            val from = aObj.str("from") ?: return@mapNotNull null
            val to = aObj.str("to") ?: return@mapNotNull null
            ChemCurvedArrow(from, to, aObj.str("label"))
        }

        // If rings given without explicit nodes/bonds, expand polygon vertices cleanly
        val (finalNodes, finalBonds, finalRings) = if (rawNodes.isEmpty() && rings.isNotEmpty()) {
            val genNodes = mutableListOf<ChemNode>()
            val genBonds = mutableListOf<ChemBond>()
            val ringSpecs = ((obj["rings"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { it as? JsonObject }
            val keptCircles = mutableListOf<ChemRing>()
            rings.forEachIndexed { rIdx, r ->
                val isKekule = ringSpecs.getOrNull(rIdx)?.bool("kekule") == true
                val ringNodeIds = (0 until r.sides).map { i ->
                    val ang = Math.toRadians((r.rotationDeg + i * (360.0 / r.sides)))
                    val nid = "r${rIdx}_$i"
                    genNodes += ChemNode(nid, "", r.cx + (r.radius * cos(ang)).toFloat(), r.cy + (r.radius * sin(ang)).toFloat())
                    nid
                }
                for (i in 0 until r.sides) {
                    val nxt = (i + 1) % r.sides
                    genBonds += ChemBond(
                        ringNodeIds[i],
                        ringNodeIds[nxt],
                        if (r.aromatic && isKekule && i % 2 == 0) ChemBondOrder.DOUBLE else ChemBondOrder.SINGLE
                    )
                }
                // Never draw BOTH Kekule double bonds AND an inner aromatic circle on the same ring
                if (r.aromatic && !isKekule && r.sides == 6) {
                    keptCircles += r
                }
            }
            Triple(genNodes, genBonds, keptCircles)
        } else {
            val laidOut = layoutMissingCoords(rawNodes, bonds)
            // If explicit double bonds already form an aromatic ring, suppress redundant overlapping circle
            val hasExplicitDoubleBonds = bonds.any { it.order == ChemBondOrder.DOUBLE }
            val keptCircles = if (hasExplicitDoubleBonds) emptyList() else rings
            Triple(laidOut, bonds, keptCircles)
        }

        if (finalNodes.isEmpty() && finalRings.isEmpty()) return null
        return ChemEquationItem.Molecule(
            nodes = finalNodes,
            bonds = finalBonds,
            rings = finalRings,
            arrows = arrows,
            label = obj.str("label") ?: obj.str("caption")
        )
    }

    private fun layoutMissingCoords(nodes: List<ChemNode>, bonds: List<ChemBond>): List<ChemNode> {
        if (nodes.all { !it.x.isNaN() && !it.y.isNaN() }) return nodes
        if (nodes.isEmpty()) return nodes
        val span = ((nodes.size - 1) * 1.25f) / 2f
        return nodes.mapIndexed { idx, n ->
            val zigY = if (bonds.isNotEmpty() && idx % 2 == 1) -0.36f else 0.2f
            n.copy(
                x = if (n.x.isNaN()) -span + idx * 1.25f else n.x,
                y = if (n.y.isNaN()) zigY else n.y
            )
        }
    }

    private fun parseShorthand(input: String): ChemStructureDiagram? {
        val norm = input
            .replace("<=>", " ⇌ ")
            .replace("-->", " → ")
            .replace("->", " → ")
        val arrowRe = Regex("""\s*(→|⇌|\s\+\s)\s*""")
        if (arrowRe.containsMatchIn(norm)) {
            val items = mutableListOf<ChemEquationItem>()
            var last = 0
            for (m in arrowRe.findAll(norm)) {
                val seg = norm.substring(last, m.range.first).trim()
                if (seg.isNotEmpty()) {
                    parseSingleShorthand(seg)?.let { items += it }
                }
                items += ChemEquationItem.Operator(m.groupValues[1].trim())
                last = m.range.last + 1
            }
            val tail = norm.substring(last).trim()
            if (tail.isNotEmpty()) {
                parseSingleShorthand(tail)?.let { items += it }
            }
            if (items.any { it is ChemEquationItem.Molecule }) {
                return ChemStructureDiagram(items = items)
            }
        }
        val single = parseSingleShorthand(input.trim()) ?: return null
        return ChemStructureDiagram(items = listOf(single))
    }

    private fun parseSingleShorthand(expr: String): ChemEquationItem.Molecule? {
        val clean = expr.trim()
        val lower = clean.lowercase()
        // Built-in clean cyclic ring builder for benzene / derivatives / cyclohexane / naphthalene
        when {
            lower == "benzene" || lower == "c6h6" || lower == "c1ccccc1" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = emptyMap(), caption = "Benzene")
            lower == "cyclohexane" || lower == "c6h12" || lower == "c1ccccc1_sat" ->
                return buildSubstitutedRing(6, aromatic = false, substituents = emptyMap(), caption = "Cyclohexane")
            lower == "cyclopentane" || lower == "c5h10" ->
                return buildSubstitutedRing(5, aromatic = false, substituents = emptyMap(), caption = "Cyclopentane")
            lower == "phenol" || lower == "c6h5oh" || lower == "c1ccccc1-oh" || lower == "c1ccccc1oh" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "OH"), caption = "Phenol")
            lower == "toluene" || lower == "c6h5ch3" || lower == "c1ccccc1-ch3" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "CH₃"), caption = "Toluene")
            lower == "aniline" || lower == "c6h5nh2" || lower == "c1ccccc1-nh2" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "NH₂"), caption = "Aniline")
            lower == "benzoic acid" || lower == "c6h5cooh" || lower == "c1ccccc1-cooh" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "COOH"), caption = "Benzoic Acid")
            lower == "benzaldehyde" || lower == "c6h5cho" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "CHO"), caption = "Benzaldehyde")
            lower == "nitrobenzene" || lower == "c6h5no2" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "NO₂"), caption = "Nitrobenzene")
            lower == "aspirin" ->
                return buildSubstitutedRing(6, aromatic = true, substituents = mapOf(1 to "COOH", 2 to "OCOCH₃"), caption = "Aspirin")
            lower == "naphthalene" || lower == "c10h8" ->
                return buildFusedDoubleHexRing()
        }

        // General chain + carbonyl branch shorthand parser: e.g. `CH3-CH=CH-COOH`, `CH3-C(=O)-OH`, `H-C≡N`
        if (clean.contains("-") || clean.contains("=") || clean.contains("≡")) {
            val parts = Regex("""([A-Za-z0-9()₀-₉⁺⁻]+)\s*(≡|===|==|=|--|-)\s*""").let { rx ->
                val groups = mutableListOf<String>()
                val orders = mutableListOf<ChemBondOrder>()
                var cursor = 0
                for (m in rx.findAll(clean)) {
                    if (m.range.first != cursor) break
                    groups += m.groupValues[1]
                    orders += parseBondOrder(m.groupValues[2], null)
                    cursor = m.range.last + 1
                }
                if (cursor in 1 until clean.length && groups.size == orders.size) {
                    val tail = clean.substring(cursor).trim()
                    if (tail.isNotEmpty()) {
                        groups += tail
                        groups to orders
                    } else null
                } else null
            }
            if (parts != null) {
                val (groups, orders) = parts
                val nodes = mutableListOf<ChemNode>()
                val bonds = mutableListOf<ChemBond>()
                val startX = -((groups.size - 1) * 1.15f) / 2f
                groups.forEachIndexed { idx, grp ->
                    // Handle inline branch like `C(=O)` or `CH(CH3)`
                    val branchMatch = Regex("""^([A-Za-z0-9]+)\((=|≡|-)?([^)]+)\)$""").find(grp)
                    val mainLabel = branchMatch?.groupValues?.get(1) ?: grp
                    val branchOrder = branchMatch?.groupValues?.get(2)?.takeIf { it.isNotBlank() }?.let {
                        parseBondOrder(it, null)
                    } ?: ChemBondOrder.SINGLE
                    val branchGroup = branchMatch?.groupValues?.get(3)

                    val x = startX + idx * 1.15f
                    val y = if (idx % 2 == 1) -0.28f else 0.28f
                    val mainId = "g$idx"
                    nodes += ChemNode(mainId, formatFormulaSubscripts(mainLabel), x, y)
                    if (idx > 0) {
                        bonds += ChemBond("g${idx - 1}", mainId, orders[idx - 1])
                    }
                    if (!branchGroup.isNullOrBlank()) {
                        val bId = "b$idx"
                        val by = if (y < 0f) y - 0.95f else y + 0.95f
                        nodes += ChemNode(bId, formatFormulaSubscripts(branchGroup), x, by)
                        bonds += ChemBond(mainId, bId, branchOrder)
                    }
                }
                return ChemEquationItem.Molecule(nodes = nodes, bonds = bonds)
            }
        }
        return null
    }

    private fun buildSubstitutedRing(
        sides: Int,
        aromatic: Boolean,
        substituents: Map<Int, String>,
        caption: String?
    ): ChemEquationItem.Molecule {
        val r = 0.96f
        val nodes = mutableListOf<ChemNode>()
        val bonds = mutableListOf<ChemBond>()
        for (i in 0 until sides) {
            val ang = -PI / 2.0 + (2.0 * PI * i / sides)
            val id = "c$i"
            nodes += ChemNode(id, "", (r * cos(ang)).toFloat(), (r * sin(ang)).toFloat())
        }
        for (i in 0 until sides) {
            val nxt = (i + 1) % sides
            bonds += ChemBond("c$i", "c$nxt", ChemBondOrder.SINGLE)
        }
        substituents.forEach { (idx, groupLabel) ->
            val vIdx = idx.coerceIn(0, sides - 1)
            val ang = -PI / 2.0 + (2.0 * PI * vIdx / sides)
            val sid = "sub_$vIdx"
            nodes += ChemNode(sid, groupLabel, ((r + 0.95f) * cos(ang)).toFloat(), ((r + 0.95f) * sin(ang)).toFloat())
            bonds += ChemBond("c$vIdx", sid, ChemBondOrder.SINGLE)
        }
        val rings = if (aromatic) listOf(ChemRing(0f, 0f, radius = r, sides = sides, aromatic = true)) else emptyList()
        return ChemEquationItem.Molecule(nodes = nodes, bonds = bonds, rings = rings, label = caption)
    }

    private fun buildFusedDoubleHexRing(): ChemEquationItem.Molecule {
        val r = 0.92f
        val nodes = mutableListOf<ChemNode>()
        val bonds = mutableListOf<ChemBond>()
        val dx = (r * cos(PI / 6.0)).toFloat()
        val ring1Cx = -dx
        val ring2Cx = dx
        for (i in 0 until 6) {
            val ang = -PI / 2.0 + (2.0 * PI * i / 6)
            nodes += ChemNode("a$i", "", ring1Cx + (r * cos(ang)).toFloat(), (r * sin(ang)).toFloat())
        }
        for (i in 0 until 6) {
            bonds += ChemBond("a$i", "a${(i + 1) % 6}", ChemBondOrder.SINGLE)
        }
        // Right ring shares vertices a1 (top-right) and a2 (bottom-right)
        for (i in listOf(0, 3, 4, 5)) {
            val ang = -PI / 2.0 + (2.0 * PI * i / 6)
            nodes += ChemNode("b$i", "", ring2Cx + (r * cos(ang)).toFloat(), (r * sin(ang)).toFloat())
        }
        val rightCycle = listOf("b0", "b5" /* wait order */, "b4", "b3", "a2", "a1")
        listOf("a1" to "b0", "b0" to "b5", "b5" to "b4", "b4" to "b3", "b3" to "a2").forEach { (u, v) ->
            bonds += ChemBond(u, v, ChemBondOrder.SINGLE)
        }
        return ChemEquationItem.Molecule(
            nodes = nodes,
            bonds = bonds,
            rings = listOf(
                ChemRing(ring1Cx, 0f, radius = r, sides = 6, aromatic = true),
                ChemRing(ring2Cx, 0f, radius = r, sides = 6, aromatic = true)
            ),
            label = "Naphthalene"
        )
    }

    private fun parseBondOrder(raw: String?, intOrder: Int?): ChemBondOrder {
        when (intOrder) {
            2 -> return ChemBondOrder.DOUBLE
            3 -> return ChemBondOrder.TRIPLE
        }
        return when (raw?.trim()?.lowercase()) {
            "2", "=", "==", "double" -> ChemBondOrder.DOUBLE
            "3", "≡", "===", "triple" -> ChemBondOrder.TRIPLE
            "wedge", "solid_wedge" -> ChemBondOrder.WEDGE
            "dash", "dashed_wedge", "hash" -> ChemBondOrder.DASH
            "aromatic", "1.5" -> ChemBondOrder.AROMATIC
            "dative", "coordinate", "->" -> ChemBondOrder.DATIVE
            else -> ChemBondOrder.SINGLE
        }
    }

    private fun normalizeArrow(op: String): String = when (op.trim()) {
        "->", "-->", "yields", "to" -> "→"
        "<=>", "<->", "eq" -> "⇌"
        else -> op.trim()
    }

    private fun formatFormulaSubscripts(raw: String): String {
        val sub = mapOf(
            '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
            '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉'
        )
        return Regex("""([A-Za-z)\]])(\d+)""").replace(raw) { m ->
            m.groupValues[1] + m.groupValues[2].map { sub[it] ?: it }.joinToString("")
        }
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.float(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull
}
