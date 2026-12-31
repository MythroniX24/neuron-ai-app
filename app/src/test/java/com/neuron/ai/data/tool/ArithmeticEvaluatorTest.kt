package com.neuron.ai.data.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests the recursive-descent arithmetic evaluator backing the calculator tool. */
class ArithmeticEvaluatorTest {

    @Test
    fun `evaluates basic operations`() {
        assertEquals(5.0, SafeTools.ArithmeticEvaluator.evaluate("2 + 3"), 1e-9)
        assertEquals(6.0, SafeTools.ArithmeticEvaluator.evaluate("2 * 3"), 1e-9)
        assertEquals(2.5, SafeTools.ArithmeticEvaluator.evaluate("5 / 2"), 1e-9)
        assertEquals(1.0, SafeTools.ArithmeticEvaluator.evaluate("5 % 2"), 1e-9)
        assertEquals(-4.0, SafeTools.ArithmeticEvaluator.evaluate("2 - 6"), 1e-9)
    }

    @Test
    fun `respects operator precedence and parentheses`() {
        assertEquals(14.0, SafeTools.ArithmeticEvaluator.evaluate("2 + 3 * 4"), 1e-9)
        assertEquals(20.0, SafeTools.ArithmeticEvaluator.evaluate("(2 + 3) * 4"), 1e-9)
        assertEquals(8.0, SafeTools.ArithmeticEvaluator.evaluate("2 ** 3"), 1e-9)
        assertEquals(1.0, SafeTools.ArithmeticEvaluator.evaluate("2 ** 3 % 7"), 1e-9)
    }

    @Test
    fun `supports unary minus and floats`() {
        assertEquals(-3.5, SafeTools.ArithmeticEvaluator.evaluate("-3.5"), 1e-9)
        assertEquals(-9.0, SafeTools.ArithmeticEvaluator.evaluate("3 * -(3)"), 1e-9)
        assertEquals(0.5, SafeTools.ArithmeticEvaluator.evaluate("1e-1 * 5"), 1e-9)
    }

    @Test
    fun `supports scientific functions constants and carets`() {
        assertEquals(12.0, SafeTools.ArithmeticEvaluator.evaluate("Math.sqrt(144)"), 1e-9)
        assertEquals(4.0, SafeTools.ArithmeticEvaluator.evaluate("sqrt(16)"), 1e-9)
        assertEquals(32.0, SafeTools.ArithmeticEvaluator.evaluate("pow(2, 5)"), 1e-9)
        assertEquals(36.0, SafeTools.ArithmeticEvaluator.evaluate("sqrt(16) + pow(2, 5)"), 1e-9)
        assertEquals(1024.0, SafeTools.ArithmeticEvaluator.evaluate("2^10"), 1e-9)
        assertEquals(9.0, SafeTools.ArithmeticEvaluator.evaluate("max(3, 9, 4)"), 1e-9)
        assertEquals(Math.PI, SafeTools.ArithmeticEvaluator.evaluate("pi"), 1e-9)
        assertEquals(Math.E, SafeTools.ArithmeticEvaluator.evaluate("e"), 1e-9)
        assertEquals(5.0, SafeTools.ArithmeticEvaluator.evaluate("hypot(3, 4)"), 1e-9)
        assertEquals(0.0, SafeTools.ArithmeticEvaluator.evaluate("abs(-5) - 5"), 1e-9)
    }

    @Test
    fun `rejects malformed and unsafe input`() {
        assertFails("2 +")
        assertFails("(1 + 2")
        assertFails("")
        // Unknown symbols must fail strictly instead of silently stripping letters.
        assertFails("abc3")
        assertFails("foo(5)")
        assertFails("sqrt(1, 2)")
        // A bare operator is not evaluable.
        assertFails("*")
    }

    private fun assertFails(expression: String) {
        val error = runCatching { SafeTools.ArithmeticEvaluator.evaluate(expression) }.exceptionOrNull()
        assertNotNull("Expected '$expression' to fail", error)
    }
}
