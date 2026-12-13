package com.neuron.ai.ui.chat.diagram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagramParserTest {

    @Test
    fun testParseTriangleGeometry() {
        val json = """
            {
                "type": "triangle",
                "title": "Pythagorean Triangle",
                "points": [
                    {"id": "A", "label": "A", "x": 0.0, "y": 0.0},
                    {"id": "B", "label": "B", "x": 0.0, "y": 40.0},
                    {"id": "C", "label": "C", "x": 30.0, "y": 40.0}
                ],
                "lines": [
                    {"from": "A", "to": "B", "label": "c", "length": "4"},
                    {"from": "B", "to": "C", "label": "a", "length": "3"},
                    {"from": "C", "to": "A", "label": "b", "length": "5"}
                ],
                "angles": [
                    {"vertex": "B", "p1": "A", "p2": "C", "isRightAngle": true}
                ]
            }
        """.trimIndent()

        val spec = DiagramParser.parse("geometry", json)
        assertNotNull(spec)
        assertEquals("triangle", spec!!.type)
        assertEquals("Pythagorean Triangle", spec.title)
        assertEquals(3, spec.points.size)
        assertEquals(3, spec.lines.size)
        assertEquals(1, spec.angles.size)

        // Angle at B between A and C should be 90 degrees
        val pA = spec.points.first { it.id == "A" }
        val pB = spec.points.first { it.id == "B" }
        val pC = spec.points.first { it.id == "C" }
        val angleB = DiagramParser.calculateAngle(pB, pA, pC)
        assertEquals(90f, angleB, 0.1f)

        // Distances
        assertEquals(40f, DiagramParser.calculateDistance(pA, pB), 0.1f)
        assertEquals(30f, DiagramParser.calculateDistance(pB, pC), 0.1f)
        assertEquals(50f, DiagramParser.calculateDistance(pA, pC), 0.1f)
    }

    @Test
    fun testParseTreeDiagram() {
        val json = """
            {
                "type": "tree",
                "title": "Organization Chart",
                "root": {
                    "id": "ceo",
                    "label": "CEO",
                    "children": [
                        {"id": "cto", "label": "CTO"},
                        {"id": "cfo", "label": "CFO"}
                    ]
                }
            }
        """.trimIndent()

        val spec = DiagramParser.parse("tree", json)
        assertNotNull(spec)
        assertEquals("tree", spec!!.type)
        assertEquals("Organization Chart", spec.title)
        assertNotNull(spec.treeRoot)
        assertEquals("CEO", spec.treeRoot!!.label)
        assertEquals(2, spec.treeRoot!!.children.size)
    }

    @Test
    fun testCrescentPresetAndAiOptions() {
        val json = """
            {
                "type": "crescent",
                "preset": "crescent",
                "title": "Crescent Moon",
                "options": {
                    "showGrid": false,
                    "primaryColor": "#F59E0B"
                }
            }
        """.trimIndent()

        val spec = DiagramParser.parse("geometry", json)
        assertNotNull(spec)
        assertTrue(spec!!.paths.isNotEmpty())
        assertFalse(spec.options.showGrid)
        assertFalse(spec.options.showPointDots)
        assertFalse(spec.options.showSideLengths)
        assertFalse(spec.options.showFooter)
        assertEquals("#F59E0B", spec.options.primaryColor)
    }

    @Test
    fun testRegularNonagonPresetGeneratesNineEqualSides() {
        val json = """
            {
                "type": "polygon",
                "preset": "regular_polygon",
                "sides": 9,
                "title": "Regular Nonagon"
            }
        """.trimIndent()

        val spec = DiagramParser.parse("geometry", json)
        assertNotNull(spec)
        assertEquals(9, spec!!.points.size)
        assertEquals(9, spec.lines.size)
        assertEquals(9, spec.angles.size)
        assertFalse(spec.options.showAngles)

        // All edges around a regular nonagon must have identical Euclidean length
        val firstDist = DiagramParser.calculateDistance(spec.points[0], spec.points[1])
        for (i in 0 until 9) {
            val next = (i + 1) % 9
            val edgeDist = DiagramParser.calculateDistance(spec.points[i], spec.points[next])
            assertEquals(firstDist, edgeDist, 0.25f)
        }
    }

    @Test
    fun testVectorPrimitivesAndExplicitOptions() {
        val json = """
            {
                "type": "circle",
                "title": "Unit Circle",
                "points": [
                    {"id": "O", "label": "O", "x": 180, "y": 180},
                    {"id": "P", "label": "P", "x": 270, "y": 180}
                ],
                "circles": [
                    {"center": "O", "radius": 90, "filled": true, "radiusLabel": "r = 1"}
                ],
                "arcs": [
                    {"center": "O", "radius": 40, "startAngle": 0, "sweepAngle": 45}
                ],
                "vectors": [
                    {"from": "O", "to": "P", "label": "v"}
                ],
                "options": {
                    "showAxes": true,
                    "showFooter": false,
                    "showSideLengths": false
                }
            }
        """.trimIndent()

        val spec = DiagramParser.parse("geometry", json)
        assertNotNull(spec)
        assertEquals(1, spec!!.circles.size)
        assertEquals(1, spec.arcs.size)
        assertEquals(1, spec.vectors.size)
        assertTrue(spec.options.showAxes)
        assertFalse(spec.options.showFooter)
        assertFalse(spec.options.showSideLengths)
    }
}
