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

    @Test
    fun testParse3DConeAndFrustumWithSlicePlaneAndSliders() {
        val coneJson = """
            {
                "type": "cone",
                "dimension": "3d",
                "title": "Right Circular Cone",
                "radius": 3.0,
                "height": 4.0,
                "renderStyle": "shaded",
                "camera": {"yaw": 30, "pitch": 20, "zoom": 1.2, "autoRotate": true},
                "sliders": [
                    {"id": "r", "label": "Radius", "min": 1, "max": 8, "value": 3, "step": 0.5, "unit": "cm"}
                ]
            }
        """.trimIndent()

        val coneSpec = DiagramParser.parse("3d", coneJson)
        assertNotNull(coneSpec)
        assertEquals("3d", coneSpec!!.dimension)
        assertNotNull(coneSpec.scene3d)
        assertEquals("cone", coneSpec.scene3d!!.solidPreset)
        assertEquals("shaded", coneSpec.scene3d!!.renderStyle)
        assertEquals(3f, coneSpec.scene3d!!.radius, 0.01f)
        assertEquals(4f, coneSpec.scene3d!!.height, 0.01f)
        assertTrue(coneSpec.scene3d!!.camera.autoRotate)
        assertEquals(1, coneSpec.sliders.size)
        assertEquals("r", coneSpec.sliders[0].id)

        val frustumJson = """
            {
                "type": "frustum",
                "title": "Cone Frustum",
                "radius": 5.0,
                "topRadius": 2.5,
                "height": 6.0,
                "slicePlane": {"axis": "y", "offset": 0.3, "label": "Cut"}
            }
        """.trimIndent()

        val frustumSpec = DiagramParser.parse("geometry", frustumJson)
        assertNotNull(frustumSpec)
        assertEquals("3d", frustumSpec!!.dimension)
        assertNotNull(frustumSpec.scene3d)
        assertEquals("frustum", frustumSpec.scene3d!!.solidPreset)
        assertNotNull(frustumSpec.scene3d!!.slicePlane)
        assertEquals(0.3f, frustumSpec.scene3d!!.slicePlane!!.offset, 0.01f)

        val mesh = Geometry3DEngine.buildMesh(frustumSpec.scene3d!!)
        assertTrue(mesh.vertices.isNotEmpty())
        assertTrue(mesh.faces.isNotEmpty())
        assertTrue(mesh.sliceRings.isNotEmpty())
    }

    @Test
    fun testParse2DFunctionsAndProofSteps() {
        val json = """
            {
                "type": "coordinate_plane",
                "dimension": "2d",
                "title": "Parabola and Sine",
                "functions": [
                    {"expr": "a*x^2 - 2", "label": "y = ax² - 2", "color": "#2563EB", "xMin": -5, "xMax": 5},
                    {"expr": "sin(x)", "label": "sin(x)"}
                ],
                "sliders": [
                    {"id": "a", "label": "Scale a", "min": 0.5, "max": 3.0, "value": 1.0}
                ],
                "steps": [
                    {"title": "Step 1", "description": "Vertex is at (0, -2)", "highlightIds": ["V"]}
                ]
            }
        """.trimIndent()

        val spec = DiagramParser.parse("geometry", json)
        assertNotNull(spec)
        assertEquals("2d", spec!!.dimension)
        assertEquals(2, spec.functions.size)
        assertEquals(1, spec.steps.size)
        assertEquals(1, spec.sliders.size)
        assertTrue(spec.options.showAxes)

        val yVal = Geometry3DEngine.evalMath("a*x^2 - 2", 3f, mapOf("a" to 2f))
        assertNotNull(yVal)
        assertEquals(16f, yVal!!, 0.001f)

        val sinHalfPi = Geometry3DEngine.evalMath("sin(x)", (Math.PI / 2.0).toFloat())
        assertNotNull(sinHalfPi)
        assertEquals(1f, sinHalfPi!!, 0.001f)
    }

    @Test
    fun testGeometry3DEngineProjectionZOrderAndMetrics() {
        val cubeSpec = Scene3DSpec(solidPreset = "cube", width = 4f)
        val mesh = Geometry3DEngine.buildMesh(cubeSpec)
        assertEquals(8, mesh.vertices.size)
        assertEquals(6, mesh.faces.size)
        assertEquals(12, mesh.edges.size)

        val projected = mesh.vertices.mapValues { (_, v) ->
            Geometry3DEngine.projectPoint(v, yawDeg = 35f, pitchDeg = 22f, centerX = 200f, centerY = 200f, scalePx = 30f, fov = 5f)
        }
        val resolved = Geometry3DEngine.resolveFaces(mesh.faces, projected)
        assertEquals(6, resolved.size)
        // Painter's algorithm: farthest (+Z) first, descending avgZ
        for (i in 0 until resolved.size - 1) {
            assertTrue(resolved[i].avgZ >= resolved[i + 1].avgZ)
        }

        val cubeMetrics = Geometry3DEngine.computeMetrics(cubeSpec)
        assertTrue(cubeMetrics.any { it.startsWith("V = 64") })
        assertTrue(cubeMetrics.any { it.startsWith("TSA = 96") })

        val coneMetrics = Geometry3DEngine.computeMetrics(Scene3DSpec(solidPreset = "cone", radius = 3f, height = 4f))
        assertTrue(coneMetrics.any { it.startsWith("l = 5") })

        val sliderConeMetrics = Geometry3DEngine.computeMetrics(
            Scene3DSpec(solidPreset = "cone", radius = 3f, height = 4f),
            sliderOverrides = mapOf("r" to 6f, "h" to 8f)
        )
        assertTrue(sliderConeMetrics.any { it.startsWith("l = 10") })
    }
}
