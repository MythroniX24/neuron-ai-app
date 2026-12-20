package com.neuron.ai.core.chemistry

import com.neuron.ai.core.editor.UniversalCodeSyntaxChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElectronDotAndSyntaxCheckerTest {

    @Test
    fun `ElectronDotParser builds covalent double triple and ionic compounds accurately`() {
        val co2 = ElectronDotParser.parse("CO2")
        assertNotNull(co2)
        val co2Mol = co2!!.elements.single() as ElectronDotElement.Molecule
        assertEquals(3, co2Mol.atoms.size)
        assertTrue(co2Mol.bonds.all { it.order == 2 && it.sharedMarks.size == 4 })

        val n2 = ElectronDotParser.parse("N2")
        val n2Mol = n2!!.elements.single() as ElectronDotElement.Molecule
        assertEquals(1, n2Mol.bonds.size)
        assertEquals(3, n2Mol.bonds.single().order)
        assertEquals(6, n2Mol.bonds.single().sharedMarks.size)

        val mgCl2 = ElectronDotParser.parse("MgCl2")
        val mgMol = mgCl2!!.elements.single() as ElectronDotElement.Molecule
        assertEquals("Mg", mgMol.atoms[0].symbol)
        assertEquals("2+", mgMol.atoms[0].charge)
        assertEquals("Cl", mgMol.atoms[1].symbol)
        assertEquals("-", mgMol.atoms[1].charge)
        assertEquals("2", mgMol.atoms[1].coefficient)
        assertTrue(mgMol.atoms[1].bracket)
    }

    @Test
    fun `ElectronDotParser parses reaction equations and custom Bohr-overlap JSON`() {
        val rxn = ElectronDotParser.parse("""\lewis{Na + Cl -> [Na]+ [Cl]-}""")
        assertNotNull(rxn)
        assertTrue(rxn!!.elements.any { it is ElectronDotElement.Operator && it.symbol == "→" })
        assertTrue(rxn.elements.any { it is ElectronDotElement.Molecule && it.atoms.any { a -> a.bracket } })

        val customJson = """
            {
              "title": "Water Bonding",
              "showShells": true,
              "species": [
                {
                  "atoms": [
                    {"id": "H1", "symbol": "H", "dots": {}},
                    {"id": "O", "symbol": "O", "dots": {"t": "dd", "b": "dd"}},
                    {"id": "H2", "symbol": "H", "dots": {}}
                  ],
                  "bonds": [
                    {"from": "H1", "to": "O", "order": 1, "marks": "xd"},
                    {"from": "O", "to": "H2", "order": 1, "marks": "dx"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = ElectronDotParser.parse(customJson)
        assertNotNull(parsed)
        assertEquals("Water Bonding", parsed!!.title)
        assertEquals(ElectronDotStyle.BOHR_OVERLAP, parsed.style)
        val mol = parsed.elements.single() as ElectronDotElement.Molecule
        assertEquals(2, mol.bonds.size)
        assertEquals(ElectronKind.CROSS, mol.bonds[0].sharedMarks[0].kind)
        assertEquals(ElectronKind.DOT, mol.bonds[0].sharedMarks[1].kind)
    }

    @Test
    fun `UniversalCodeSyntaxChecker passes valid polyglot programs without false positives`() {
        val pyValid = """
            def greet(
                name: str,
                count: int = 1
            ):
                # comment with unclosed ( bracket!
                msg = "Hello {world} ("
                return f"{msg} {name}"
        """.trimIndent()
        assertTrue(UniversalCodeSyntaxChecker.checkCode(pyValid, "python").isEmpty())

        val bashValid = """
            if [ -f "/tmp/test" ]; then
              case "${'$'}1" in
                start) echo "starting" ;;
                stop) echo "stopping" ;;
              esac
            fi
        """.trimIndent()
        assertTrue(UniversalCodeSyntaxChecker.checkCode(bashValid, "bash").isEmpty())

        val rustValid = """
            fn first<'a>(s: &'a str) -> &'a str {
                /* nested /* comment */ still ok */
                s
            }
        """.trimIndent()
        assertTrue(UniversalCodeSyntaxChecker.checkCode(rustValid, "rust").isEmpty())

        val htmlValid = """
            <!DOCTYPE html>
            <html>
              <body>
                <img src="a.png"><br>
                <script>
                  const ok = (1 < 2) ? [1, 2] : [];
                </script>
              </body>
            </html>
        """.trimIndent()
        assertTrue(UniversalCodeSyntaxChecker.checkCode(htmlValid, "html").isEmpty())
    }

    @Test
    fun `UniversalCodeSyntaxChecker detects real syntax errors across languages and chat fences`() {
        val pyBroken = """
            def broken(x)
                return x + 1
        """.trimIndent()
        val pyIssues = UniversalCodeSyntaxChecker.checkCode(pyBroken, "python")
        assertTrue("Expected missing colon error: $pyIssues", pyIssues.any { it.message.contains(":") })

        val jsBroken = """
            function calc(a) {
              const s = "unclosed string
              return a + 1;
            }
        """.trimIndent()
        val jsIssues = UniversalCodeSyntaxChecker.checkCode(jsBroken, "javascript")
        assertTrue(jsIssues.isNotEmpty())

        val htmlAppBroken = """
            ```html_app
            <!DOCTYPE html>
            <html><body><div><span>Oops</div></body></html>
            ```
        """.trimIndent()
        val fenceReports = UniversalCodeSyntaxChecker.inspectFencedCodeBlocks(htmlAppBroken)
        assertEquals(1, fenceReports.size)
        assertTrue(fenceReports[0].issues.any { it.message.contains("span") })

        // UI / chemistry fences must not produce false-positive syntax failures
        val uiReply = """
            ```electron_dot
            CO2
            ```
        """.trimIndent()
        assertTrue(UniversalCodeSyntaxChecker.inspectFencedCodeBlocks(uiReply).isEmpty())

        val chemAndAtomReply = """
            ```chem_structure
            benzene
            ```
            ```atom
            Na+
            ```
        """.trimIndent()
        assertTrue(UniversalCodeSyntaxChecker.inspectFencedCodeBlocks(chemAndAtomReply).isEmpty())
    }

    @Test
    fun `ChemStructureParser builds organic rings, chains and reactions with reagents`() {
        val benzene = ChemStructureParser.parse("""\chemfig{benzene}""")
        assertNotNull(benzene)
        val benMol = benzene!!.items.single() as ChemEquationItem.Molecule
        assertTrue(benMol.rings.any { it.aromatic && it.sides == 6 })
        assertTrue(benMol.bonds.none { it.order == ChemBondOrder.DOUBLE })

        val ringNoOverlap = ChemStructureParser.parse("""{"rings":[{"sides":6,"aromatic":true}]}""")
        val ringMol = ringNoOverlap!!.items.single() as ChemEquationItem.Molecule
        assertEquals(1, ringMol.rings.size)
        assertTrue(ringMol.bonds.none { it.order == ChemBondOrder.DOUBLE })

        val kekuleRing = ChemStructureParser.parse("""{"rings":[{"sides":6,"aromatic":true,"kekule":true}]}""")
        val kekMol = kekuleRing!!.items.single() as ChemEquationItem.Molecule
        assertTrue(kekMol.rings.isEmpty())
        assertEquals(3, kekMol.bonds.count { it.order == ChemBondOrder.DOUBLE })

        val acetic = ChemStructureParser.parse("CH3-C(=O)-OH")
        assertNotNull(acetic)
        val aceticMol = acetic!!.items.single() as ChemEquationItem.Molecule
        assertTrue(aceticMol.nodes.any { it.label == "CH3" || it.label == "CH₃" })
        assertTrue(aceticMol.bonds.any { it.order == ChemBondOrder.DOUBLE })

        val rxnJson = """
            {
              "title": "Esterification",
              "reaction": [
                {"shorthand": "CH3-C(=O)-OH"},
                {"op": "+", "above": "", "below": ""},
                {"atoms": [{"id": "O", "label": "C₂H₅OH", "x": 0, "y": 0}]},
                {"op": "->", "above": "H₂SO₄", "below": "Δ"},
                {"shorthand": "aspirin"}
              ]
            }
        """.trimIndent()
        val rxn = ChemStructureParser.parse(rxnJson)
        assertNotNull(rxn)
        assertEquals("Esterification", rxn!!.title)
        val arrow = rxn.items.filterIsInstance<ChemEquationItem.Operator>().firstOrNull { it.symbol == "→" }
        assertNotNull(arrow)
        assertEquals("H₂SO₄", arrow!!.above)
        assertEquals("Δ", arrow.below)
    }

    @Test
    fun `AtomStructureParser resolves elements ions isotopes and custom JSON`() {
        val carbon14 = AtomStructureParser.parse("""\atom{C-14}""")
        assertNotNull(carbon14)
        assertEquals("C", carbon14!!.symbol)
        assertEquals(6, carbon14.atomicNumber)
        assertEquals(8, carbon14.neutrons)
        assertEquals(listOf(2, 4), carbon14.shells)

        val naPlus = AtomStructureParser.parse("Na+")
        assertNotNull(naPlus)
        assertEquals(11, naPlus!!.atomicNumber)
        assertEquals("+", naPlus.charge)
        assertEquals(listOf(2, 8), naPlus.shells)

        val clMinus = AtomStructureParser.parse("Cl-")
        assertNotNull(clMinus)
        assertEquals(17, clMinus!!.atomicNumber)
        assertEquals("-", clMinus.charge)
        assertEquals(listOf(2, 8, 8), clMinus.shells)
    }
}
