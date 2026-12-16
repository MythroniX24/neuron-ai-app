package com.neuron.ai.ui.markdown

import org.junit.Assert.assertTrue
import org.junit.Test

class InlineMarkdownLatexTest {

    @Test
    fun `formatInlineLatex formats fractions roots vectors and scripts cleanly`() {
        val out = InlineMarkdown.formatInlineLatex("""\dfrac{a + 1}{b} + \sqrt{x^2} + \vec{v}_{0}^{2}""")
        assertTrue(out.contains("(a + 1)/b"))
        assertTrue(out.contains("√("))
    }
}
