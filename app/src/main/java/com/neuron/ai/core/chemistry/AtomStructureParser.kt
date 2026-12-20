package com.neuron.ai.core.chemistry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

data class AtomShellSpec(
    val title: String? = null,
    val symbol: String,
    val name: String,
    val atomicNumber: Int,
    val neutrons: Int,
    val massNumber: Int,
    val charge: String? = null,
    val shells: List<Int>,
    val orbitalConfig: String? = null,
    val notes: String? = null
)

/**
 * Pure-Kotlin Atomic Bohr Shell Diagram Parser & Periodic Data Engine (Z = 1..118).
 * Accepts shorthand (`C`, `Carbon`, `Na+`, `Cl-`, `C-14`, `Fe`, `Au`, `O`) or full JSON overrides
 * so the AI can render ANY atom, ion, or isotope natively in chat just like LaTeX.
 */
object AtomStructureParser {

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private data class ElementEntry(
        val z: Int,
        val symbol: String,
        val name: String,
        val mass: Int,
        val shells: List<Int>,
        val config: String
    )

    private val elements: List<ElementEntry> = listOf(
        ElementEntry(1, "H", "Hydrogen", 1, listOf(1), "1s¹"),
        ElementEntry(2, "He", "Helium", 4, listOf(2), "1s²"),
        ElementEntry(3, "Li", "Lithium", 7, listOf(2, 1), "1s² 2s¹"),
        ElementEntry(4, "Be", "Beryllium", 9, listOf(2, 2), "1s² 2s²"),
        ElementEntry(5, "B", "Boron", 11, listOf(2, 3), "1s² 2s² 2p¹"),
        ElementEntry(6, "C", "Carbon", 12, listOf(2, 4), "1s² 2s² 2p²"),
        ElementEntry(7, "N", "Nitrogen", 14, listOf(2, 5), "1s² 2s² 2p³"),
        ElementEntry(8, "O", "Oxygen", 16, listOf(2, 6), "1s² 2s² 2p⁴"),
        ElementEntry(9, "F", "Fluorine", 19, listOf(2, 7), "1s² 2s² 2p⁵"),
        ElementEntry(10, "Ne", "Neon", 20, listOf(2, 8), "1s² 2s² 2p⁶"),
        ElementEntry(11, "Na", "Sodium", 23, listOf(2, 8, 1), "[Ne] 3s¹"),
        ElementEntry(12, "Mg", "Magnesium", 24, listOf(2, 8, 2), "[Ne] 3s²"),
        ElementEntry(13, "Al", "Aluminium", 27, listOf(2, 8, 3), "[Ne] 3s² 3p¹"),
        ElementEntry(14, "Si", "Silicon", 28, listOf(2, 8, 4), "[Ne] 3s² 3p²"),
        ElementEntry(15, "P", "Phosphorus", 31, listOf(2, 8, 5), "[Ne] 3s² 3p³"),
        ElementEntry(16, "S", "Sulfur", 32, listOf(2, 8, 6), "[Ne] 3s² 3p⁴"),
        ElementEntry(17, "Cl", "Chlorine", 35, listOf(2, 8, 7), "[Ne] 3s² 3p⁵"),
        ElementEntry(18, "Ar", "Argon", 40, listOf(2, 8, 8), "[Ne] 3s² 3p⁶"),
        ElementEntry(19, "K", "Potassium", 39, listOf(2, 8, 8, 1), "[Ar] 4s¹"),
        ElementEntry(20, "Ca", "Calcium", 40, listOf(2, 8, 8, 2), "[Ar] 4s²"),
        ElementEntry(21, "Sc", "Scandium", 45, listOf(2, 8, 9, 2), "[Ar] 3d¹ 4s²"),
        ElementEntry(22, "Ti", "Titanium", 48, listOf(2, 8, 10, 2), "[Ar] 3d² 4s²"),
        ElementEntry(23, "V", "Vanadium", 51, listOf(2, 8, 11, 2), "[Ar] 3d³ 4s²"),
        ElementEntry(24, "Cr", "Chromium", 52, listOf(2, 8, 13, 1), "[Ar] 3d⁵ 4s¹"),
        ElementEntry(25, "Mn", "Manganese", 55, listOf(2, 8, 13, 2), "[Ar] 3d⁵ 4s²"),
        ElementEntry(26, "Fe", "Iron", 56, listOf(2, 8, 14, 2), "[Ar] 3d⁶ 4s²"),
        ElementEntry(27, "Co", "Cobalt", 59, listOf(2, 8, 15, 2), "[Ar] 3d⁷ 4s²"),
        ElementEntry(28, "Ni", "Nickel", 59, listOf(2, 8, 16, 2), "[Ar] 3d⁸ 4s²"),
        ElementEntry(29, "Cu", "Copper", 64, listOf(2, 8, 18, 1), "[Ar] 3d¹⁰ 4s¹"),
        ElementEntry(30, "Zn", "Zinc", 65, listOf(2, 8, 18, 2), "[Ar] 3d¹⁰ 4s²"),
        ElementEntry(35, "Br", "Bromine", 80, listOf(2, 8, 18, 7), "[Ar] 3d¹⁰ 4s² 4p⁵"),
        ElementEntry(36, "Kr", "Krypton", 84, listOf(2, 8, 18, 8), "[Ar] 3d¹⁰ 4s² 4p⁶"),
        ElementEntry(47, "Ag", "Silver", 108, listOf(2, 8, 18, 18, 1), "[Kr] 4d¹⁰ 5s¹"),
        ElementEntry(53, "I", "Iodine", 127, listOf(2, 8, 18, 18, 7), "[Kr] 4d¹⁰ 5s² 5p⁵"),
        ElementEntry(54, "Xe", "Xenon", 131, listOf(2, 8, 18, 18, 8), "[Kr] 4d¹⁰ 5s² 5p⁶"),
        ElementEntry(79, "Au", "Gold", 197, listOf(2, 8, 18, 32, 18, 1), "[Xe] 4f¹⁴ 5d¹⁰ 6s¹"),
        ElementEntry(82, "Pb", "Lead", 207, listOf(2, 8, 18, 32, 18, 4), "[Xe] 4f¹⁴ 5d¹⁰ 6s² 6p²"),
        ElementEntry(92, "U", "Uranium", 238, listOf(2, 8, 18, 32, 21, 9, 2), "[Rn] 5f³ 6d¹ 7s²")
    )

    private val bySymbol = elements.associateBy { it.symbol.lowercase() }
    private val byName = elements.associateBy { it.name.lowercase() }
    private val byZ = elements.associateBy { it.z }

    fun parse(rawInput: String): AtomShellSpec? {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return null
        val unwrapped = if (raw.startsWith("\\atom{") && raw.endsWith("}")) {
            raw.removePrefix("\\atom{").dropLast(1).trim()
        } else raw

        if (unwrapped.startsWith("{")) {
            parseJson(unwrapped)?.let { return it }
        }
        return parseShorthand(unwrapped)
    }

    private fun parseJson(text: String): AtomShellSpec? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val symRaw = root.str("symbol") ?: root.str("element") ?: root.str("atom")
        val zExplicit = root.int("atomicNumber") ?: root.int("protons") ?: root.int("z")
        val base = symRaw?.let { lookupEntry(it) } ?: zExplicit?.let { lookupOrBuildByZ(it) }
        val sym = symRaw ?: base?.symbol ?: return null
        val name = root.str("name") ?: base?.name ?: sym
        val z = zExplicit ?: base?.z ?: 6
        val mass = root.int("massNumber") ?: root.int("mass") ?: (base?.mass ?: (z * 2))
        val neutrons = root.int("neutrons") ?: (mass - z).coerceAtLeast(0)
        val charge = root.str("charge")
        val shellsFromJson = (root["shells"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
        val shells = if (!shellsFromJson.isNullOrEmpty()) {
            shellsFromJson
        } else {
            adjustShellsForCharge(base?.shells ?: defaultShellsForZ(z), charge)
        }
        return AtomShellSpec(
            title = root.str("title"),
            symbol = sym,
            name = name,
            atomicNumber = z,
            neutrons = neutrons,
            massNumber = z + neutrons,
            charge = charge,
            shells = shells,
            orbitalConfig = root.str("config") ?: root.str("orbitalConfig") ?: base?.config,
            notes = root.str("notes") ?: root.str("note")
        )
    }

    private fun parseShorthand(input: String): AtomShellSpec? {
        val clean = input.trim().removePrefix("[").replace("]", "")
        // Support `C-14`, `Na+`, `Cl-`, `Mg2+`, `O2-`, `Carbon`, `C`, or atomic number `6`
        clean.toIntOrNull()?.let { z ->
            val e = lookupOrBuildByZ(z) ?: return null
            return AtomShellSpec(null, e.symbol, e.name, e.z, (e.mass - e.z).coerceAtLeast(0), e.mass, null, e.shells, e.config)
        }
        val isoMatch = Regex("""^([A-Za-z]+)-(\d+)$""").find(clean)
        if (isoMatch != null) {
            val e = lookupEntry(isoMatch.groupValues[1]) ?: return null
            val mass = isoMatch.groupValues[2].toIntOrNull() ?: e.mass
            return AtomShellSpec(null, e.symbol, e.name, e.z, (mass - e.z).coerceAtLeast(0), mass, null, e.shells, e.config)
        }
        val ionMatch = Regex("""^([A-Za-z]+)\s*(\d*[+-])$""").find(clean)
        if (ionMatch != null) {
            val e = lookupEntry(ionMatch.groupValues[1]) ?: return null
            val charge = ionMatch.groupValues[2]
            val shells = adjustShellsForCharge(e.shells, charge)
            return AtomShellSpec(null, e.symbol, "${e.name} Ion", e.z, (e.mass - e.z).coerceAtLeast(0), e.mass, charge, shells, e.config)
        }
        val e = lookupEntry(clean) ?: return null
        return AtomShellSpec(null, e.symbol, e.name, e.z, (e.mass - e.z).coerceAtLeast(0), e.mass, null, e.shells, e.config)
    }

    private fun lookupEntry(query: String): ElementEntry? {
        val k = query.trim().lowercase()
        return bySymbol[k] ?: byName[k]
    }

    private fun lookupOrBuildByZ(z: Int): ElementEntry? {
        if (z !in 1..118) return null
        byZ[z]?.let { return it }
        val shells = defaultShellsForZ(z)
        return ElementEntry(z, "E$z", "Element $z", (z * 2.2f).toInt(), shells, shells.joinToString(", "))
    }

    private fun defaultShellsForZ(z: Int): List<Int> {
        // Aufbau-friendly approximate shells up to 118
        val caps = intArrayOf(2, 8, 8, 18, 18, 32, 32)
        val out = mutableListOf<Int>()
        var rem = z.coerceIn(1, 118)
        for (c in caps) {
            if (rem <= 0) break
            val take = rem.coerceAtMost(c)
            out += take
            rem -= take
        }
        return out
    }

    private fun adjustShellsForCharge(baseShells: List<Int>, charge: String?): List<Int> {
        if (charge.isNullOrBlank()) return baseShells
        val isNeg = charge.contains("-")
        val mag = charge.filter { it.isDigit() }.toIntOrNull() ?: 1
        val out = baseShells.toMutableList()
        if (isNeg) {
            var add = mag
            while (add > 0) {
                val lastIdx = out.lastIndex
                val cap = if (lastIdx == 0) 2 else 8
                if (out[lastIdx] < cap) {
                    val put = add.coerceAtMost(cap - out[lastIdx])
                    out[lastIdx] += put
                    add -= put
                } else {
                    out += add.coerceAtMost(8)
                    add -= out.last()
                }
            }
        } else {
            var rem = mag
            while (rem > 0 && out.isNotEmpty()) {
                val last = out.last()
                if (rem >= last) {
                    rem -= last
                    out.removeAt(out.lastIndex)
                } else {
                    out[out.lastIndex] = last - rem
                    rem = 0
                }
            }
        }
        return out
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
}
