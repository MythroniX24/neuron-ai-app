package com.neuron.ai.ui.chat.diagram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ChartAndMindMapParserTest {

    @Test
    fun `parseChart parses multi-series bar and line charts cleanly`() {
        val raw = """
            {
              "type": "line",
              "title": "Monthly Usage",
              "unit": "k",
              "labels": ["Jan", "Feb", "Mar"],
              "series": [
                {"name": "Cloud", "values": [12, 18, 25]},
                {"name": "Local", "values": [8, 15, 30]}
              ]
            }
        """.trimIndent()

        val spec = ChartAndMindMapParser.parseChart("chart", raw)
        assertNotNull(spec)
        assertEquals(ChartKind.LINE, spec!!.kind)
        assertEquals("Monthly Usage", spec.title)
        assertEquals("k", spec.unit)
        assertEquals(listOf("Jan", "Feb", "Mar"), spec.labels)
        assertEquals(2, spec.series.size)
        assertEquals(listOf(8f, 15f, 30f), spec.series[1].values)
    }

    @Test
    fun `parseChart parses simple data item list for donut charts`() {
        val raw = """
            {
              "type": "donut",
              "title": "Storage Split",
              "data": [
                {"label": "Models", "value": 45},
                {"label": "Cache", "value": 15}
              ]
            }
        """.trimIndent()

        val spec = ChartAndMindMapParser.parseChart("donut", raw)
        assertNotNull(spec)
        assertEquals(ChartKind.DONUT, spec!!.kind)
        assertEquals(listOf("Models", "Cache"), spec.labels)
        assertEquals(listOf(45f, 15f), spec.series.first().values)
    }

    @Test
    fun `parseMindMap builds nested hierarchy with notes`() {
        val raw = """
            {
              "title": "Android Architecture",
              "mindmapRoot": {
                "id": "root",
                "label": "Neuron-AI",
                "children": [
                  {"id": "c1", "label": "Core", "note": "Pure Kotlin"},
                  {"id": "c2", "label": "Data", "children": [{"id": "c3", "label": "Room"}]}
                ]
              }
            }
        """.trimIndent()

        val map = ChartAndMindMapParser.parseMindMap(raw)
        assertNotNull(map)
        assertEquals("Android Architecture", map!!.title)
        assertEquals(2, map.root!!.children.size)
        assertEquals("Pure Kotlin", map.root!!.children[0].note)
        assertEquals("Room", map.root!!.children[1].children[0].label)
    }

    @Test
    fun `handles negative values, pie shape, standalone values, and malformed json safely`() {
        val pie = ChartAndMindMapParser.parseChart(
            "pie",
            """{"title":"Budget","labels":["Rent","Food"],"values":[65.5,34.5]}"""
        )
        assertNotNull(pie)
        assertEquals(ChartKind.PIE, pie!!.kind)
        assertEquals(listOf("Rent", "Food"), pie.labels)

        val negBar = ChartAndMindMapParser.parseChart(
            "bar",
            """{"categories":["Q1","Q2"],"series":[{"name":"Delta","data":[-12,24]}]}"""
        )
        assertNotNull(negBar)
        assertEquals(listOf(-12f, 24f), negBar!!.series.first().values)

        assertEquals(null, ChartAndMindMapParser.parseChart("bar", "{bad json"))
        assertEquals(null, ChartAndMindMapParser.parseChart("bar", """{"title":"Empty"}"""))
        assertEquals(null, ChartAndMindMapParser.parseMindMap("not json"))
    }
}
