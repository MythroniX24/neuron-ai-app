package com.neuron.ai.ui.markdown

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineLatexAndWorkspaceTest {

    @Test
    fun `inline latex renderer converts symbols bold vectors fractions and powers to unicode`() {
        val navier = InlineMarkdown.formatInlineLatex("""(\mathbf{u} \cdot \nabla)\mathbf{u}""")
        assertFalse(navier.contains("\\"))
        assertTrue(navier.contains("·"))
        assertTrue(navier.contains("∇"))

        val viscosity = InlineMarkdown.formatInlineLatex("""\nu""")
        assertTrue(viscosity == "ν")

        val frac = InlineMarkdown.formatInlineLatex("""\frac{\partial u}{\partial t} + x^2""")
        assertFalse(frac.contains("\\frac"))
        assertTrue(frac.contains("∂"))
        assertTrue(frac.contains("²"))
    }
}
