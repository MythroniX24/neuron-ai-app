package com.neuron.ai.core.chemistry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class ElectronKind {
    DOT,
    CROSS
}

enum class ElectronDotStyle {
    LEWIS,
    BOHR_OVERLAP,
    IONIC
}

data class ElectronMark(
    val kind: ElectronKind = ElectronKind.DOT,
    val colorHex: String? = null
)

data class DotAtom(
    val id: String,
    val symbol: String,
    val x: Float,
    val y: Float,
    val top: List<ElectronMark> = emptyList(),
    val right: List<ElectronMark> = emptyList(),
    val bottom: List<ElectronMark> = emptyList(),
    val left: List<ElectronMark> = emptyList(),
    val bracket: Boolean = false,
    val charge: String? = null,
    val coefficient: String? = null,
    val colorHex: String? = null,
    val showShell: Boolean = false
)

data class DotBond(
    val fromId: String,
    val toId: String,
    val order: Int = 1,
    val sharedMarks: List<ElectronMark> = emptyList(),
    val dative: Boolean = false,
    val showSharedLoop: Boolean = false
)

data class ElectronTransfer(
    val fromId: String,
    val toId: String,
    val label: String? = null,
    val colorHex: String? = null
)

sealed class ElectronDotElement {
    data class Molecule(
        val atoms: List<DotAtom>,
        val bonds: List<DotBond> = emptyList(),
        val transfers: List<ElectronTransfer> = emptyList(),
        val showShells: Boolean = false,
        val caption: String? = null
    ) : ElectronDotElement()

    data class Operator(val symbol: String) : ElectronDotElement()
}

data class ElectronDotDiagram(
    val title: String? = null,
    val subtitle: String? = null,
    val style: ElectronDotStyle = ElectronDotStyle.LEWIS,
    val elements: List<ElectronDotElement> = emptyList(),
    val notes: String? = null
)

/**
 * Pure-Kotlin parser supporting:
 * 1) Full JSON specs (` ```electron_dot `, ` ```lewis `) with arbitrary atoms, dot-and-cross marks,
 *    single/double/triple/dative bonds, Bohr overlap shells, ionic brackets/charges, transfer arrows,
 *    and multi-species chemical equations (`+`, `→`, `⇌`).
 * 2) Compact Lewis / LaTeX DSL (`\lewis{O(t:dd,b:dd) - C - O(t:dd,b:dd)}`, `\lewis{H2O}`,
 *    `\lewis{CO2}`, `\lewis{NaCl}`, `[Na]+ [:Cl:]-`, `H-O-H`, etc.) driven by real periodic-table
 *    valence counts (1..86) so ANY common atom/molecule renders like a crisp textbook diagram.
 */
object ElectronDotParser {

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private val valenceElectrons: Map<String, Int> = mapOf(
        "H" to 1, "He" to 2,
        "Li" to 1, "Be" to 2, "B" to 3, "C" to 4, "N" to 5, "O" to 6, "F" to 7, "Ne" to 8,
        "Na" to 1, "Mg" to 2, "Al" to 3, "Si" to 4, "P" to 5, "S" to 6, "Cl" to 7, "Ar" to 8,
        "K" to 1, "Ca" to 2, "Ga" to 3, "Ge" to 4, "As" to 5, "Se" to 6, "Br" to 7, "Kr" to 8,
        "Rb" to 1, "Sr" to 2, "In" to 3, "Sn" to 4, "Sb" to 5, "Te" to 6, "I" to 7, "Xe" to 8,
        "Cs" to 1, "Ba" to 2, "Tl" to 3, "Pb" to 4, "Bi" to 5, "Po" to 6, "At" to 7, "Rn" to 8
    )

    private val metalsForIonic = setOf(
        "Li", "Na", "K", "Rb", "Cs", "Be", "Mg", "Ca", "Sr", "Ba", "Al"
    )

    fun parse(rawInput: String): ElectronDotDiagram? {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return null

        val unwrapped = if (raw.startsWith("\\lewis{") && raw.endsWith("}")) {
            raw.removePrefix("\\lewis{").dropLast(1).trim()
        } else if (raw.startsWith("\\electron{") && raw.endsWith("}")) {
            raw.removePrefix("\\electron{").dropLast(1).trim()
        } else {
            raw
        }

        if (unwrapped.startsWith("{")) {
            parseJson(unwrapped)?.let { return it }
        }
        return parseDsl(unwrapped)
    }

    private fun parseJson(text: String): ElectronDotDiagram? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val title = root.str("title")
        val subtitle = root.str("subtitle")
        val notes = root.str("notes") ?: root.str("note")
        val showShellsGlobal = root.bool("showShells") ?: false
        val style = when (root.str("style")?.lowercase()) {
            "bohr", "bohr_overlap", "overlap", "shells" -> ElectronDotStyle.BOHR_OVERLAP
            "ionic", "transfer" -> ElectronDotStyle.IONIC
            else -> if (showShellsGlobal) ElectronDotStyle.BOHR_OVERLAP else ElectronDotStyle.LEWIS
        }

        val speciesArr = (root["species"] ?: root["steps"] ?: root["equation"]) as? JsonArray
        val elements = mutableListOf<ElectronDotElement>()
        if (speciesArr != null) {
            speciesArr.forEach { entry ->
                when (entry) {
                    is JsonPrimitive -> {
                        val op = entry.content.trim()
                        if (op.isNotEmpty()) elements += ElectronDotElement.Operator(normalizeOp(op))
                    }
                    is JsonObject -> {
                        val opSym = entry.str("operator") ?: entry.str("op")
                        if (!opSym.isNullOrBlank()) {
                            elements += ElectronDotElement.Operator(normalizeOp(opSym))
                        } else {
                            parseMoleculeObject(entry, defaultShells = showShellsGlobal)?.let {
                                elements += it
                            }
                        }
                    }
                    else -> Unit
                }
            }
        } else {
            parseMoleculeObject(root, defaultShells = showShellsGlobal)?.let {
                elements += it
            }
        }

        if (elements.isEmpty()) return null
        return ElectronDotDiagram(
            title = title,
            subtitle = subtitle,
            style = style,
            elements = elements,
            notes = notes
        )
    }

    private fun parseMoleculeObject(obj: JsonObject, defaultShells: Boolean): ElectronDotElement.Molecule? {
        val atomsArr = obj["atoms"] as? JsonArray ?: return null
        val showShells = obj.bool("showShells") ?: defaultShells
        val rawAtoms = atomsArr.mapIndexedNotNull { idx, el ->
            val atomObj = el as? JsonObject ?: return@mapIndexedNotNull null
            val symbol = atomObj.str("symbol") ?: atomObj.str("element") ?: return@mapIndexedNotNull null
            val id = atomObj.str("id") ?: "${symbol}_$idx"
            val explicitX = atomObj.float("x")
            val explicitY = atomObj.float("y")
            val dotsObj = atomObj["dots"]
            val (top, right, bottom, left) = parseAtomEdges(atomObj, dotsObj)
            DotAtom(
                id = id,
                symbol = symbol,
                x = explicitX ?: Float.NaN,
                y = explicitY ?: Float.NaN,
                top = top,
                right = right,
                bottom = bottom,
                left = left,
                bracket = atomObj.bool("bracket") ?: (atomObj.str("charge") != null),
                charge = atomObj.str("charge"),
                coefficient = atomObj.str("coeff") ?: atomObj.str("coefficient"),
                colorHex = atomObj.str("color"),
                showShell = atomObj.bool("showShell") ?: showShells
            )
        }
        if (rawAtoms.isEmpty()) return null

        val bonds = ((obj["bonds"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { el ->
            val bObj = el as? JsonObject ?: return@mapNotNull null
            val from = bObj.str("from") ?: return@mapNotNull null
            val to = bObj.str("to") ?: return@mapNotNull null
            val order = (bObj.int("order") ?: when (bObj.str("type")?.lowercase()) {
                "double", "=" -> 2
                "triple", "≡" -> 3
                else -> 1
            }).coerceIn(1, 3)
            val shared = parseMarkList(bObj["marks"] ?: bObj["shared"], defaultCount = order * 2, alternating = true)
            DotBond(
                fromId = from,
                toId = to,
                order = order,
                sharedMarks = shared,
                dative = bObj.bool("dative") ?: (bObj.str("type")?.lowercase() == "dative"),
                showSharedLoop = bObj.bool("overlap") ?: showShells
            )
        }

        val transfers = ((obj["transfers"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { el ->
            val tObj = el as? JsonObject ?: return@mapNotNull null
            val from = tObj.str("from") ?: return@mapNotNull null
            val to = tObj.str("to") ?: return@mapNotNull null
            ElectronTransfer(
                fromId = from,
                toId = to,
                label = tObj.str("label") ?: "e⁻",
                colorHex = tObj.str("color")
            )
        }

        val laidOutAtoms = autoLayoutIfMissingCoordinates(rawAtoms, bonds)
        return ElectronDotElement.Molecule(
            atoms = laidOutAtoms,
            bonds = bonds,
            transfers = transfers,
            showShells = showShells,
            caption = obj.str("caption") ?: obj.str("label")
        )
    }

    private data class EdgeBundle(
        val top: List<ElectronMark>,
        val right: List<ElectronMark>,
        val bottom: List<ElectronMark>,
        val left: List<ElectronMark>
    )

    private fun parseAtomEdges(atomObj: JsonObject, dotsEl: JsonElement?): EdgeBundle {
        val defaultKind = if (atomObj.str("mark")?.lowercase() == "cross" || atomObj.str("kind")?.lowercase() == "cross") {
            ElectronKind.CROSS
        } else {
            ElectronKind.DOT
        }
        val color = atomObj.str("dotColor") ?: atomObj.str("markColor")

        fun parseSide(el: JsonElement?): List<ElectronMark> {
            if (el == null) return emptyList()
            return parseMarkList(el, defaultCount = 0, alternating = false, defaultKind = defaultKind, colorHex = color)
        }

        if (dotsEl is JsonObject) {
            return EdgeBundle(
                top = parseSide(dotsEl["top"] ?: dotsEl["t"]),
                right = parseSide(dotsEl["right"] ?: dotsEl["r"]),
                bottom = parseSide(dotsEl["bottom"] ?: dotsEl["b"]),
                left = parseSide(dotsEl["left"] ?: dotsEl["l"])
            )
        }
        val hasDirectSides = atomObj.containsKey("top") || atomObj.containsKey("right") ||
            atomObj.containsKey("bottom") || atomObj.containsKey("left")
        if (hasDirectSides) {
            return EdgeBundle(
                top = parseSide(atomObj["top"]),
                right = parseSide(atomObj["right"]),
                bottom = parseSide(atomObj["bottom"]),
                left = parseSide(atomObj["left"])
            )
        }

        val count = (dotsEl as? JsonPrimitive)?.intOrNull
            ?: atomObj.int("valence")
            ?: 0
        return distributeAroundSides(count.coerceIn(0, 8), defaultKind, color)
    }

    private fun distributeAroundSides(
        count: Int,
        kind: ElectronKind,
        colorHex: String?
    ): EdgeBundle {
        val sides = Array(4) { mutableListOf<ElectronMark>() }
        // First one per side (0=top, 1=right, 2=bottom, 3=left), then pair up
        for (i in 0 until count) {
            sides[i % 4] += ElectronMark(kind, colorHex)
        }
        return EdgeBundle(sides[0], sides[1], sides[2], sides[3])
    }

    private fun parseMarkList(
        el: JsonElement?,
        defaultCount: Int,
        alternating: Boolean,
        defaultKind: ElectronKind = ElectronKind.DOT,
        colorHex: String? = null
    ): List<ElectronMark> {
        if (el == null) {
            return List(defaultCount) { idx ->
                val k = if (alternating && idx % 2 == 1) ElectronKind.CROSS else defaultKind
                ElectronMark(k, colorHex)
            }
        }
        if (el is JsonPrimitive) {
            el.intOrNull?.let { n ->
                return List(n.coerceIn(0, 6)) { idx ->
                    val k = if (alternating && idx % 2 == 1) ElectronKind.CROSS else defaultKind
                    ElectronMark(k, colorHex)
                }
            }
            val code = el.content.trim().lowercase()
            return parseMarkCodeString(code, colorHex)
        }
        if (el is JsonArray) {
            return el.mapNotNull { item ->
                when (item) {
                    is JsonPrimitive -> {
                        val s = item.content.trim().lowercase()
                        val k = if (s == "x" || s == "cross" || s == "×") ElectronKind.CROSS else ElectronKind.DOT
                        ElectronMark(k, colorHex)
                    }
                    is JsonObject -> {
                        val s = (item.str("kind") ?: item.str("type") ?: "dot").lowercase()
                        val k = if (s == "x" || s == "cross" || s == "×") ElectronKind.CROSS else ElectronKind.DOT
                        ElectronMark(k, item.str("color") ?: colorHex)
                    }
                    else -> null
                }
            }
        }
        return emptyList()
    }

    private fun parseMarkCodeString(code: String, colorHex: String?): List<ElectronMark> {
        if (code.isEmpty()) return emptyList()
        val out = mutableListOf<ElectronMark>()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (c.isDigit()) {
                val count = c.digitToInt().coerceIn(0, 6)
                val next = code.getOrNull(i + 1)
                val k = if (next == 'x' || next == '×') {
                    i += 2
                    ElectronKind.CROSS
                } else {
                    if (next == 'd' || next == '•' || next == '.') i += 2 else i++
                    ElectronKind.DOT
                }
                repeat(count) { out += ElectronMark(k, colorHex) }
            } else {
                when (c) {
                    'x', '×' -> out += ElectronMark(ElectronKind.CROSS, colorHex)
                    'd', '•', '.' -> out += ElectronMark(ElectronKind.DOT, colorHex)
                }
                i++
            }
        }
        return out
    }

    private fun autoLayoutIfMissingCoordinates(atoms: List<DotAtom>, bonds: List<DotBond>): List<DotAtom> {
        if (atoms.all { !it.x.isNaN() && !it.y.isNaN() }) return atoms
        if (atoms.size == 1) {
            return listOf(atoms[0].copy(x = 0f, y = 0f))
        }
        val byId = atoms.associateBy { it.id }
        val degree = mutableMapOf<String, MutableList<String>>()
        bonds.forEach { b ->
            if (b.fromId in byId && b.toId in byId) {
                degree.getOrPut(b.fromId) { mutableListOf() }.add(b.toId)
                degree.getOrPut(b.toId) { mutableListOf() }.add(b.fromId)
            }
        }

        // Hub-and-spoke layout for a central atom with >= 2 neighbors & no cycles
        val hub = atoms.maxByOrNull { degree[it.id]?.size ?: 0 }
        val hubDeg = if (hub != null) (degree[hub.id]?.size ?: 0) else 0
        if (hub != null && hubDeg >= 2 && hubDeg == atoms.size - 1 && bonds.size == atoms.size - 1) {
            val placed = mutableMapOf<String, Pair<Float, Float>>()
            placed[hub.id] = 0f to 0f
            val neighbors = degree[hub.id].orEmpty()
            val dirAngles = when (neighbors.size) {
                2 -> listOf(180.0, 0.0)
                3 -> listOf(-90.0, 30.0, 150.0)
                4 -> listOf(180.0, -90.0, 0.0, 90.0)
                else -> neighbors.indices.map { i -> (360.0 * i / neighbors.size) - 90.0 }
            }
            neighbors.forEachIndexed { idx, nid ->
                val rad = Math.toRadians(dirAngles[idx])
                placed[nid] = (cos(rad).toFloat() * 1.45f) to (sin(rad).toFloat() * 1.45f)
            }
            return atoms.map { a ->
                val (px, py) = placed[a.id] ?: (0f to 0f)
                a.copy(
                    x = if (a.x.isNaN()) px else a.x,
                    y = if (a.y.isNaN()) py else a.y
                )
            }
        }

        // Linear horizontal spacing fallback
        val startX = -((atoms.size - 1) * 1.4f) / 2f
        return atoms.mapIndexed { idx, a ->
            a.copy(
                x = if (a.x.isNaN()) startX + idx * 1.4f else a.x,
                y = if (a.y.isNaN()) 0f else a.y
            )
        }
    }

    /**
     * Parses compact chemistry/Lewis shorthand such as:
     * - `O = C = O`, `H - O - H`, `N ≡ N`, `H - C ≡ N`
     * - `CO2`, `H2O`, `CH4`, `NH3`, `O2`, `N2`, `H2`, `Cl2`, `C2H4`, `C2H2`, `NaCl`, `MgCl2`, `CaO`
     * - Equations separated by `+`, `->`, `→`, `<=>`, `⇌`: `Na + Cl -> [Na]+ [Cl]-`
     */
    private fun parseDsl(input: String): ElectronDotDiagram? {
        val text = input.trim()
        if (text.isEmpty()) return null

        // Split top-level equation tokens if arrows/+ appear outside brackets
        val normalizedEq = text
            .replace("<=>", " ⇌ ")
            .replace("->", " → ")
            .replace("-->", " → ")

        val rawTokens = splitEquationParts(normalizedEq)
        if (rawTokens.size > 1) {
            val elements = rawTokens.mapNotNull { tok ->
                when (tok) {
                    "+", "→", "⇌", "=" -> ElectronDotElement.Operator(normalizeOp(tok))
                    else -> parseSingleSpeciesDsl(tok)
                }
            }
            if (elements.any { it is ElectronDotElement.Molecule }) {
                val style = if (text.contains("[") && (text.contains("+") || text.contains("-"))) {
                    ElectronDotStyle.IONIC
                } else {
                    ElectronDotStyle.LEWIS
                }
                return ElectronDotDiagram(style = style, elements = elements)
            }
        }

        val single = parseSingleSpeciesDsl(text) ?: return null
        val style = if (single.atoms.any { it.bracket }) ElectronDotStyle.IONIC else ElectronDotStyle.LEWIS
        return ElectronDotDiagram(style = style, elements = listOf(single))
    }

    private fun splitEquationParts(text: String): List<String> {
        val hasEqOp = text.contains("→") || text.contains("⇌") || text.contains(" + ")
        if (!hasEqOp) return listOf(text)
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var bracketDepth = 0
        var parenDepth = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when (ch) {
                '[' -> { bracketDepth++; cur.append(ch) }
                ']' -> { bracketDepth = (bracketDepth - 1).coerceAtLeast(0); cur.append(ch) }
                '(' -> { parenDepth++; cur.append(ch) }
                ')' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); cur.append(ch) }
                '→', '⇌' -> if (bracketDepth == 0 && parenDepth == 0) {
                    if (cur.isNotBlank()) out += cur.toString().trim()
                    out += ch.toString()
                    cur.clear()
                } else cur.append(ch)
                '+' -> if (bracketDepth == 0 && parenDepth == 0 &&
                    (i == 0 || text[i - 1].isWhitespace()) &&
                    (i + 1 >= text.length || text[i + 1].isWhitespace())
                ) {
                    if (cur.isNotBlank()) out += cur.toString().trim()
                    out += "+"
                    cur.clear()
                } else cur.append(ch)
                else -> cur.append(ch)
            }
            i++
        }
        if (cur.isNotBlank()) out += cur.toString().trim()
        return out
    }

    private fun parseSingleSpeciesDsl(token: String): ElectronDotElement.Molecule? {
        val t = token.trim()
        if (t.isEmpty()) return null

        // Check bracketed ionic pair like `[Na]+ [:Cl:]-` or `2[:Cl:]-`
        val ionRegex = Regex("""(\d*)\s*\[([A-Za-z0-9:.•×()\s]+)\]\s*([0-9]*[+-]|[+-][0-9]*)?""")
        val ionMatches = ionRegex.findAll(t).toList()
        if (ionMatches.isNotEmpty()) {
            val atoms = ionMatches.mapIndexed { idx, m ->
                val coeff = m.groupValues[1].ifBlank { null }
                val inner = m.groupValues[2].trim()
                val charge = m.groupValues[3].ifBlank { null }
                val sym = Regex("""[A-Z][a-z]?""").find(inner)?.value ?: inner
                val dotCount = when {
                    inner.contains(":") || inner.contains("•") || inner.contains("×") -> {
                        val c = inner.count { it == ':' } * 2 + inner.count { it == '•' || it == '·' || it == '×' }
                        c.coerceIn(0, 8)
                    }
                    sym in metalsForIonic -> 0
                    else -> 8
                }
                val isAnion = charge?.contains("-") == true || sym !in metalsForIonic
                val edgeMarks = if (isAnion && dotCount == 8) {
                    // Show 7 dots + 1 cross or 6 dots + 2 crosses depending on valence so transfer is crystal clear
                    val v = (valenceElectrons[sym] ?: 7).coerceIn(1, 8)
                    val gained = (8 - v).coerceIn(0, 4)
                    val totalMarks = MutableList(8) { idxMark ->
                        ElectronMark(if (idxMark >= 8 - gained) ElectronKind.CROSS else ElectronKind.DOT)
                    }
                    EdgeBundle(
                        top = totalMarks.subList(0, 2),
                        right = totalMarks.subList(2, 4),
                        bottom = totalMarks.subList(4, 6),
                        left = totalMarks.subList(6, 8)
                    )
                } else {
                    distributeAroundSides(dotCount, ElectronKind.DOT, null)
                }
                DotAtom(
                    id = "ion_$idx",
                    symbol = sym,
                    x = idx * 1.9f - ((ionMatches.size - 1) * 1.9f) / 2f,
                    y = 0f,
                    top = edgeMarks.top,
                    right = edgeMarks.right,
                    bottom = edgeMarks.bottom,
                    left = edgeMarks.left,
                    bracket = true,
                    charge = charge,
                    coefficient = coeff
                )
            }
            return ElectronDotElement.Molecule(atoms = atoms)
        }

        // Check explicit chain syntax: e.g. `O(t:dd,b:dd) = C = O(t:dd,b:dd)` or `H - O - H` or `N ≡ N`
        if (t.contains("-") || t.contains("=") || t.contains("≡") || t.contains(":")) {
            val parts = Regex("""([A-Z][a-z]?(?:\([^)]+\))?)\s*(---|===|≡|==|=|--|-|:)\s*""").let { rx ->
                val foundAtoms = mutableListOf<String>()
                val foundOrders = mutableListOf<Int>()
                var cursor = 0
                for (m in rx.findAll(t)) {
                    if (m.range.first != cursor) break
                    foundAtoms += m.groupValues[1]
                    foundOrders += when (m.groupValues[2]) {
                        "≡", "===", "---" -> 3
                        "=", "==" -> 2
                        else -> 1
                    }
                    cursor = m.range.last + 1
                }
                if (cursor in 1 until t.length && foundAtoms.size == foundOrders.size) {
                    val last = t.substring(cursor).trim()
                    if (Regex("""^[A-Z][a-z]?(?:\([^)]+\))?$""").matches(last)) {
                        foundAtoms += last
                        foundAtoms to foundOrders
                    } else null
                } else null
            }
            if (parts != null) {
                val (atomSpecs, orders) = parts
                val rawAtoms = atomSpecs.mapIndexed { idx, spec ->
                    val sym = spec.substringBefore("(").trim()
                    val args = if (spec.contains("(")) spec.substringAfter("(").substringBeforeLast(")") else ""
                    val v = valenceElectrons[sym] ?: 4
                    val bondsAtAtom = (if (idx > 0) orders[idx - 1] else 0) + (if (idx < orders.size) orders[idx] else 0)
                    val targetOctet = if (sym == "H" || sym == "He") 2 else 8
                    val loneCount = (targetOctet - bondsAtAtom * 2).coerceIn(0, (v - bondsAtAtom).coerceAtLeast(0).let { targetOctet - bondsAtAtom * 2 })
                    val parsedEdges = parseInlineParenArgs(args, defaultLoneCount = loneCount, symIdx = idx, hasLeftBond = idx > 0, hasRightBond = idx < atomSpecs.lastIndex)
                    DotAtom(
                        id = "a$idx",
                        symbol = sym,
                        x = idx * 1.45f - ((atomSpecs.size - 1) * 1.45f) / 2f,
                        y = 0f,
                        top = parsedEdges.top,
                        right = parsedEdges.right,
                        bottom = parsedEdges.bottom,
                        left = parsedEdges.left
                    )
                }
                val bonds = orders.mapIndexed { idx, order ->
                    DotBond(
                        fromId = "a$idx",
                        toId = "a${idx + 1}",
                        order = order,
                        sharedMarks = List(order * 2) { mIdx ->
                            ElectronMark(if (mIdx % 2 == 1) ElectronKind.CROSS else ElectronKind.DOT)
                        }
                    )
                }
                return ElectronDotElement.Molecule(atoms = rawAtoms, bonds = bonds)
            }
        }

        // Chemical formula auto-builder (e.g. CO2, H2O, CH4, NH3, N2, O2, Cl2, H2, C2H4, C2H2, NaCl, MgCl2)
        return buildFormulaMolecule(t)
    }

    private fun parseInlineParenArgs(
        args: String,
        defaultLoneCount: Int,
        symIdx: Int,
        hasLeftBond: Boolean,
        hasRightBond: Boolean
    ): EdgeBundle {
        val kind = if (symIdx % 2 == 0) ElectronKind.DOT else ElectronKind.CROSS
        if (args.isBlank()) {
            val freeSides = mutableListOf<Int>()
            freeSides += 0 // top
            freeSides += 2 // bottom
            if (!hasRightBond) freeSides += 1
            if (!hasLeftBond) freeSides += 3
            val buckets = Array(4) { mutableListOf<ElectronMark>() }
            var remaining = defaultLoneCount
            var sIdx = 0
            while (remaining > 0 && freeSides.isNotEmpty()) {
                val side = freeSides[sIdx % freeSides.size]
                buckets[side] += ElectronMark(kind)
                remaining--
                if (buckets[side].size >= 2 || remaining == 0) sIdx++
            }
            return EdgeBundle(buckets[0], buckets[1], buckets[2], buckets[3])
        }
        val map = mutableMapOf<String, List<ElectronMark>>()
        args.split(",").forEach { part ->
            val kv = part.split(":", limit = 2)
            if (kv.size == 2) {
                map[kv[0].trim().lowercase()] = parseMarkCodeString(kv[1].trim().lowercase(), null)
            }
        }
        return EdgeBundle(
            top = map["t"] ?: map["top"] ?: emptyList(),
            right = map["r"] ?: map["right"] ?: emptyList(),
            bottom = map["b"] ?: map["bottom"] ?: emptyList(),
            left = map["l"] ?: map["left"] ?: emptyList()
        )
    }

    private fun buildFormulaMolecule(formula: String): ElectronDotElement.Molecule? {
        val clean = formula.trim()
        val tokenRegex = Regex("""([A-Z][a-z]?)(\d*)""")
        val chunks = tokenRegex.findAll(clean).toList()
        if (chunks.isEmpty() || chunks.sumOf { it.value.length } != clean.length) return null

        val expanded = mutableListOf<String>()
        chunks.forEach { m ->
            val sym = m.groupValues[1]
            if (sym !in valenceElectrons) return null
            val cnt = m.groupValues[2].toIntOrNull() ?: 1
            repeat(cnt.coerceIn(1, 12)) { expanded += sym }
        }
        if (expanded.isEmpty()) return null

        // Single atom Lewis dot symbol (e.g. `C`, `O`, `Na`, `Cl`)
        if (expanded.size == 1) {
            val sym = expanded[0]
            val v = valenceElectrons[sym] ?: return null
            val edges = distributeAroundSides(v, ElectronKind.DOT, null)
            return ElectronDotElement.Molecule(
                atoms = listOf(DotAtom("a0", sym, 0f, 0f, edges.top, edges.right, edges.bottom, edges.left))
            )
        }

        // Binary ionic compound detection (metal + non-metal)
        val uniqueSyms = expanded.distinct()
        if (uniqueSyms.size == 2 && uniqueSyms.any { it in metalsForIonic } && uniqueSyms.any { it !in metalsForIonic }) {
            val metal = uniqueSyms.first { it in metalsForIonic }
            val nonMetal = uniqueSyms.first { it !in metalsForIonic }
            val mCount = expanded.count { it == metal }
            val nmCount = expanded.count { it == nonMetal }
            val mCharge = valenceElectrons[metal] ?: 1
            val nmGained = 8 - (valenceElectrons[nonMetal] ?: 7)
            val mIonCharge = if (mCharge == 1) "+" else "$mCharge+"
            val nmIonCharge = if (nmGained == 1) "-" else "$nmGained-"
            val anionDots = MutableList(8) { i ->
                ElectronMark(if (i >= 8 - nmGained) ElectronKind.CROSS else ElectronKind.DOT)
            }
            return ElectronDotElement.Molecule(
                atoms = listOf(
                    DotAtom(
                        id = "m0",
                        symbol = metal,
                        x = -1.0f,
                        y = 0f,
                        bracket = true,
                        charge = mIonCharge,
                        coefficient = mCount.takeIf { it > 1 }?.toString()
                    ),
                    DotAtom(
                        id = "nm0",
                        symbol = nonMetal,
                        x = 1.0f,
                        y = 0f,
                        top = anionDots.subList(0, 2),
                        right = anionDots.subList(2, 4),
                        bottom = anionDots.subList(4, 6),
                        left = anionDots.subList(6, 8),
                        bracket = true,
                        charge = nmIonCharge,
                        coefficient = nmCount.takeIf { it > 1 }?.toString()
                    )
                )
            )
        }

        // Homonuclear diatomic (H2, O2, N2, F2, Cl2, Br2, I2)
        if (expanded.size == 2 && expanded[0] == expanded[1]) {
            val sym = expanded[0]
            val v = valenceElectrons[sym] ?: return null
            val needed = if (sym == "H") 1 else (8 - v).coerceIn(1, 3)
            val lone = (v - needed).coerceIn(0, 6)
            fun makeSideDots(isRightSide: Boolean, kind: ElectronKind): EdgeBundle {
                val outer = lone.coerceAtMost(2)
                val tb = (lone - outer)
                val top = List((tb + 1) / 2) { ElectronMark(kind) }
                val bot = List(tb / 2) { ElectronMark(kind) }
                val outerList = List(outer) { ElectronMark(kind) }
                return if (isRightSide) EdgeBundle(top, outerList, bot, emptyList()) else EdgeBundle(top, emptyList(), bot, outerList)
            }
            val lEdge = makeSideDots(isRightSide = false, kind = ElectronKind.DOT)
            val rEdge = makeSideDots(isRightSide = true, kind = ElectronKind.CROSS)
            val a0 = DotAtom("a0", sym, -0.78f, 0f, lEdge.top, lEdge.right, lEdge.bottom, lEdge.left, showShell = true)
            val a1 = DotAtom("a1", sym, 0.78f, 0f, rEdge.top, rEdge.right, rEdge.bottom, rEdge.left, showShell = true)
            val bondMarks = List(needed * 2) { i -> ElectronMark(if (i % 2 == 0) ElectronKind.DOT else ElectronKind.CROSS) }
            return ElectronDotElement.Molecule(
                atoms = listOf(a0, a1),
                bonds = listOf(DotBond("a0", "a1", order = needed, sharedMarks = bondMarks, showSharedLoop = true)),
                showShells = true
            )
        }

        // Central atom + peripheral atoms (H2O, CO2, CH4, NH3, SO2, PCl3, SF4, BF3, etc.)
        val nonH = expanded.filter { it != "H" }
        val centralSym = nonH.minByOrNull { sym ->
            val v = valenceElectrons[sym] ?: 4
            // Least electronegative / highest bonding capacity becomes center (C before O, N before O, S before O)
            when (sym) {
                "C" -> 0
                "Si" -> 1
                "N", "P" -> 2
                "S", "B" -> 3
                else -> 10 - (8 - v)
            }
        } ?: expanded.first()

        val peripheral = expanded.toMutableList().apply { remove(centralSym) }
        val centerNeed = if (centralSym == "B") 3 else (8 - (valenceElectrons[centralSym] ?: 4)).coerceAtLeast(peripheral.size)
        val periphNeeds = peripheral.map { sym ->
            if (sym == "H") 1 else (8 - (valenceElectrons[sym] ?: 7)).coerceIn(1, 3)
        }
        val bondOrders = if (periphNeeds.sum() <= centerNeed && peripheral.size <= 3) {
            periphNeeds
        } else {
            List(peripheral.size) { 1 }
        }
        val totalSharedByCenter = bondOrders.sum()
        val centerValence = valenceElectrons[centralSym] ?: 4
        val centerLone = (centerValence - totalSharedByCenter).coerceIn(0, 6)

        val dirAngles = when (peripheral.size) {
            1 -> listOf(0.0)
            2 -> listOf(180.0, 0.0)
            3 -> listOf(180.0, 0.0, 90.0)
            4 -> listOf(180.0, -90.0, 0.0, 90.0)
            else -> peripheral.indices.map { i -> (360.0 * i / peripheral.size) - 90.0 }
        }
        // Put center lone pairs on unoccupied cardinal sides
        val occupiedDirs = dirAngles.map { ang ->
            val norm = ((ang % 360) + 360) % 360
            when {
                norm in 45.0..135.0 -> 2 // bottom
                norm in 135.0..225.0 -> 3 // left
                norm in 225.0..315.0 -> 0 // top
                else -> 1 // right
            }
        }.toSet()
        val centerBuckets = Array(4) { mutableListOf<ElectronMark>() }
        val freeCenterSides = (0..3).filter { it !in occupiedDirs }.ifEmpty { listOf(0, 2) }
        for (i in 0 until centerLone) {
            val side = freeCenterSides[i % freeCenterSides.size]
            centerBuckets[side] += ElectronMark(ElectronKind.DOT)
        }

        val atoms = mutableListOf(
            DotAtom(
                id = "center",
                symbol = centralSym,
                x = 0f,
                y = 0f,
                top = centerBuckets[0],
                right = centerBuckets[1],
                bottom = centerBuckets[2],
                left = centerBuckets[3],
                showShell = true
            )
        )
        val bonds = mutableListOf<DotBond>()
        peripheral.forEachIndexed { idx, sym ->
            val angleDeg = dirAngles[idx]
            val rad = angleDeg * PI / 180.0
            val px = (cos(rad) * 1.48).toFloat()
            val py = (sin(rad) * 1.48).toFloat()
            val order = bondOrders[idx]
            val pValence = valenceElectrons[sym] ?: 1
            val pLone = (pValence - order).coerceIn(0, 6)
            val norm = ((angleDeg % 360) + 360) % 360
            // Side facing toward center stays empty for shared bond pair
            val inwardSide = when {
                norm in 45.0..135.0 -> 0 // atom at bottom -> top faces center
                norm in 135.0..225.0 -> 1 // atom at left -> right faces center
                norm in 225.0..315.0 -> 2 // atom at top -> bottom faces center
                else -> 3 // atom at right -> left faces center
            }
            val freePSides = (0..3).filter { it != inwardSide }
            val pBuckets = Array(4) { mutableListOf<ElectronMark>() }
            for (k in 0 until pLone) {
                pBuckets[freePSides[k % freePSides.size]] += ElectronMark(ElectronKind.CROSS)
            }
            val id = "p$idx"
            atoms += DotAtom(
                id = id,
                symbol = sym,
                x = px,
                y = py,
                top = pBuckets[0],
                right = pBuckets[1],
                bottom = pBuckets[2],
                left = pBuckets[3],
                showShell = true
            )
            bonds += DotBond(
                fromId = "center",
                toId = id,
                order = order,
                sharedMarks = List(order * 2) { mIdx ->
                    ElectronMark(if (mIdx % 2 == 0) ElectronKind.DOT else ElectronKind.CROSS)
                },
                showSharedLoop = true
            )
        }
        return ElectronDotElement.Molecule(atoms = atoms, bonds = bonds, showShells = true)
    }

    private fun normalizeOp(op: String): String = when (op.trim()) {
        "->", "-->", "yields", "to" -> "→"
        "<=>", "<->", "eq", "equilibrium" -> "⇌"
        else -> op.trim()
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.float(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull
}
