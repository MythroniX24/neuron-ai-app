package com.neuron.ai.ui.markdown

import androidx.compose.ui.graphics.Color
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
        assertTrue(leftExpr.contains("(h₁ + h₂/3)"))

        val nestedFrac = InlineMarkdown.formatInlineLatex("""\frac{V_{\text{sphere}}}{V_{\text{box}}} = \frac{\pi}{6}""")
        assertFalse("Should not leave raw frac: $nestedFrac", nestedFrac.contains("frac"))
        assertTrue("Expected nested numerator/denominator in $nestedFrac", nestedFrac.contains("V_sphere/V_box"))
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
    fun `toAnnotatedString renders math nested inside bold and strips raw dollar delimiters`() {
        val boldMath = InlineMarkdown.toAnnotatedString(
            text = """**$6.59\text{ cm}^3$** and **Box Volume ($V_{\text{box}}$)**""",
            codeColor = Color.Blue,
            linkColor = Color.Cyan,
            inlineCodeBackground = Color.LightGray,
        )
        assertFalse("Raw dollar signs leaked: ${boldMath.text}", boldMath.text.contains("$"))
        assertFalse("Raw braces/text leaked: ${boldMath.text}", boldMath.text.contains("\\text"))
        assertTrue(boldMath.text.contains("6.59 cm³"))
        assertTrue(boldMath.text.contains("Box Volume (V_box)"))
        assertTrue(
            boldMath.spanStyles.any {
                it.item.fontWeight == FontWeight.SemiBold || it.item.fontWeight == FontWeight.Bold
            }
        )
    }
}
