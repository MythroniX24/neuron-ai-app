package com.neuron.ai.ui.markdown

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import com.neuron.ai.core.diagram.NativeVectorDiagramParser
import com.neuron.ai.core.diagram.VectorPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineMarkdownLatexTest {

    @Test
    fun `formatInlineLatex formats fractions roots vectors and scripts cleanly`() {
        val out = InlineMarkdown.formatInlineLatex("""\dfrac{a + 1}{b} + \sqrt{x^2} + \vec{v}_{0}^{2}""")
        assertTrue(out.contains("(a + 1)/b"))
        assertTrue(out.contains("√("))
    }

    @Test
    fun `formatInlineLatex handles left right and nested frac without le corruption`() {
        val leftExpr = InlineMarkdown.formatInlineLatex("""\pi r^2 \left(h_1 + \frac{h_2}{3}\right)""")
        assertFalse("Should not corrupt \\left into ≤ft: $leftExpr", leftExpr.contains("≤ft"))
        assertFalse("Should not contain ≤ in left expression: $leftExpr", leftExpr.contains("≤"))
        assertTrue("Expected cleaned left/right expression in: $leftExpr", leftExpr.contains("(h₁ + (h₂)/3)"))

        val nestedFrac = InlineMarkdown.formatInlineLatex("""\frac{V_{\text{sphere}}}{V_{\text{box}}} = \frac{\pi}{6}""")
        assertFalse("Should not leave raw frac: $nestedFrac", nestedFrac.contains("frac"))
        assertTrue("Expected nested numerator/denominator in: $nestedFrac", nestedFrac.contains("(V_sphere)/(V_box)"))
        assertTrue(nestedFrac.contains("π/6"))
    }

    @Test
    fun `formatInlineLatex cleans percentages units integrals and trig operators`() {
        assertEquals("52.36%", InlineMarkdown.formatInlineLatex("""52.36\%"""))
        assertEquals("6.59 cm³", InlineMarkdown.formatInlineLatex("""6.59\text{ cm}^3"""))

        val integral = InlineMarkdown.formatInlineLatex("""\int_0^1 x\,dx""")
        assertFalse("Should not replace \\in inside \\int: $integral", integral.contains("∈"))
        assertTrue(integral.contains("∫"))

        val trig = InlineMarkdown.formatInlineLatex("""x = r\cos\theta,\ z = r\sin\theta""")
        assertFalse(trig.contains("\\"))
        assertTrue(trig.contains("cosθ") || trig.contains("cos θ"))
        assertTrue(trig.contains("sinθ") || trig.contains("sin θ"))
    }

    @Test
    fun `buildFormattedAnnotatedString renders math nested inside bold and strips raw dollar delimiters`() {
        val d = "$"
        val sample = "**${d}6.59\\text{ cm}^3$d** and **Box Volume (${d}V_{\\text{box}}$d)**"
        val boldMath = InlineMarkdown.buildFormattedAnnotatedString(text = sample)
        assertFalse("Raw dollar signs leaked: ${boldMath.text}", boldMath.text.contains("$"))
        assertFalse("Raw braces/text leaked: ${boldMath.text}", boldMath.text.contains("\\text"))
        assertTrue("Expected 6.59 cm³ in: ${boldMath.text}", boldMath.text.contains("6.59 cm³"))
        assertFalse("Underscore should not leak into BaselineShift subscript: ${boldMath.text}", boldMath.text.contains("_"))
        assertTrue("Expected Box Volume (Vbox) in: ${boldMath.text}", boldMath.text.contains("Box Volume (Vbox)"))
        assertTrue(
            "Expected BaselineShift.Subscript span for box",
            boldMath.spanStyles.any { it.item.baselineShift == BaselineShift.Subscript }
        )
        assertTrue(
            boldMath.spanStyles.any {
                it.item.fontWeight == FontWeight.SemiBold || it.item.fontWeight == FontWeight.Bold
            }
        )
    }

    @Test
    fun `formatInlineLatex handles physics units cdotm solar odot and markdown escaped stars`() {
        val grav = InlineMarkdown.formatInlineLatex("""6.674 \times 10^{-11} N\cdotm^2/kg^2""")
        assertFalse("Should not leak \\cdot: $grav", grav.contains("cdot"))
        assertTrue("Expected ·m² in: $grav", grav.contains("·m²"))

        val astro = InlineMarkdown.formatInlineLatex("""4.297 \times 10^6 M_\odot""")
        assertFalse("Should not leak \\odot: $astro", astro.contains("odot"))
        assertTrue("Expected solar symbol ⊙ in: $astro", astro.contains("⊙"))

        val escapedText = InlineMarkdown.buildFormattedAnnotatedString("""Sagittarius A\* is at 8,277 pc""")
        assertFalse("Escaped asterisk should unescape cleanly: ${escapedText.text}", escapedText.text.contains("\\*"))
        assertTrue(escapedText.text.contains("Sagittarius A* is at 8,277 pc"))

        val displayPrep = normalizeDisplayLatexForJLatexMath("""\ce{N2 + 3H2 -> 2NH3} \cdot 26\text{ ly}""")
        assertTrue(displayPrep.contains("\\rightarrow"))
        assertTrue(displayPrep.contains("\\cdot"))
    }

    @Test
    fun `inline and display latex handle degrees angstroms subscripts mhchem pu roots and sets`() {
        val d = "$"
        assertEquals("120°", InlineMarkdown.formatInlineLatex("""120^\circ"""))
        assertEquals("120°", InlineMarkdown.formatInlineLatex("""120^{\circ}"""))
        assertEquals("1.39 Å", InlineMarkdown.formatInlineLatex("""1.39 \AA"""))
        assertEquals("∛8 + C(n, k) ∈ ℝ", InlineMarkdown.formatInlineLatex("""\sqrt[3]{8} + \binom{n}{k} \in \mathbb{R}"""))

        val chem = InlineMarkdown.formatInlineLatex("""\ce{N2 + 3H2 <=>[Fe][450] 2NH3}""")
        assertTrue("Expected reversible reaction arrow in: $chem", chem.contains("⇌[Fe/450]"))
        assertTrue(chem.contains("N₂") && chem.contains("H₂") && chem.contains("NH₃"))

        val unit = InlineMarkdown.formatInlineLatex("""\pu{25 kJ/mol}""")
        assertEquals("25 kJ/mol", unit)

        val pz = InlineMarkdown.buildFormattedAnnotatedString("Orbital ${d}p_z$d with angle ${d}120^\\circ$d and bond ${d}1.39 \\AA${d}")
        assertFalse("Should not contain raw underscore in p_z: ${pz.text}", pz.text.contains("_"))
        assertFalse("Should not contain raw caret in 120^°: ${pz.text}", pz.text.contains("^"))
        assertTrue("Expected Å in: ${pz.text}", pz.text.contains("1.39 Å"))
        assertTrue(
            "Expected BaselineShift.Subscript for z in p_z",
            pz.spanStyles.any { it.item.baselineShift == BaselineShift.Subscript }
        )

        val bracketMath = MarkdownParser.parse("\\[\nE = mc^2\n\\]")
        assertEquals(1, bracketMath.filterIsInstance<MdBlock.LatexBlock>().size)

        val alignedEnv = MarkdownParser.parse("\\begin{aligned}\na &= b + c \\\\\nd &= e\n\\end{aligned}")
        assertEquals(1, alignedEnv.filterIsInstance<MdBlock.LatexBlock>().size)
    }

    @Test
    fun `MarkdownParser and NativeVectorDiagramParser render SVG and Mermaid diagrams offline`() {
        val svgMd = """
            ```svg
            <svg viewBox="0 0 300 180">
              <title>Optics Lens</title>
              <line x1="20" y1="90" x2="280" y2="90" stroke="currentColor" marker-end="url(#arrow)" />
              <ellipse cx="150" cy="90" rx="18" ry="60" fill="none" stroke="accent" />
              <text x="150" y="165" text-anchor="middle">Convex Lens</text>
            </svg>
            ```
        """.trimIndent()
        val svgBlock = MarkdownParser.parse(svgMd).single() as MdBlock.VectorDiagramBlock
        val svgScene = NativeVectorDiagramParser.parse(svgBlock.kind, svgBlock.content)
        assertNotNull(svgScene)
        assertEquals("Optics Lens", svgScene!!.title)
        assertEquals(3, svgScene.shapes.size)

        val merMd = """
            ```mermaid
            flowchart LR
              A[Input] -->|Parse| B{Valid?}
              B -->|Yes| C((Render))
            ```
        """.trimIndent()
        val merBlock = MarkdownParser.parse(merMd).single() as MdBlock.VectorDiagramBlock
        val merScene = NativeVectorDiagramParser.parse(merBlock.kind, merBlock.content)
        assertNotNull(merScene)
        assertTrue(merScene!!.shapes.isNotEmpty())

        // Regression: parent `<svg fill="currentColor">` must never fill stroked wire paths/boxes solid black
        val circuitSvg = """
            <svg viewBox="0 0 320 200" fill="currentColor">
              <path d="M 40 80 L 90 80 L 100 65 L 115 95 L 130 65 L 145 95 L 155 80 L 240 80 L 240 160 L 40 160" stroke="currentColor" stroke-width="2" />
              <rect x="180" y="90" width="80" height="50" stroke="currentColor" stroke-width="2" />
            </svg>
        """.trimIndent()
        val circuitScene = NativeVectorDiagramParser.parse("svg", circuitSvg)!!
        val wirePath = circuitScene.shapes.filterIsInstance<VectorPrimitive.PathShape>().single()
        val boxRect = circuitScene.shapes.filterIsInstance<VectorPrimitive.RectShape>().single()
        assertEquals(null, wirePath.fill)
        assertEquals(null, boxRect.fill)
    }
}
