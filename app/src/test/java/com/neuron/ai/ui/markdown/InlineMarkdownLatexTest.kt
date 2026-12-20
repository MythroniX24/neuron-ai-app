package com.neuron.ai.ui.markdown

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue("Expected Box Volume (V_box) in: ${boldMath.text}", boldMath.text.contains("Box Volume (V_box)"))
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
}
