package com.neuron.ai.ui.chat.diagram

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class ProjectedVertex3D(
    val id: String,
    val label: String?,
    val screenX: Float,
    val screenY: Float,
    val rotX: Float,
    val rotY: Float,
    val rotZ: Float,
    val worldX: Float,
    val worldY: Float,
    val worldZ: Float,
    val color: String?,
    val showDot: Boolean
)

data class ResolvedFace3D(
    val points: List<ProjectedVertex3D>,
    val avgZ: Float,
    val isFrontFacing: Boolean,
    val lightIntensity: Float,
    val color: String?,
    val opacity: Float,
    val label: String?
)

data class ResolvedEdge3D(
    val a: ProjectedVertex3D,
    val b: ProjectedVertex3D,
    val avgZ: Float,
    val isDashed: Boolean,
    val isArrow: Boolean,
    val color: String?,
    val label: String?,
    val thickness: Float
)

data class BuiltMesh3D(
    val vertices: Map<String, Vec3>,
    val faces: List<Face3D>,
    val edges: List<Edge3D>,
    val dimensions: List<DimensionLabel3D>,
    val vectors: List<Vector3D>,
    val sliceRings: List<List<Vec3>>,
    val boundingRadius: Float
)

/**
 * Pure Kotlin 3D software geometry engine + safe mathematical expression evaluator.
 * Powers AI-controlled 3D solids, frustums, polyhedra, 3D vectors, cross-sections,
 * directional shading, dashed hidden edges, and 2D function curves.
 */
object Geometry3DEngine {

    fun effectiveParams(spec: Scene3DSpec, sliderOverrides: Map<String, Float>): Scene3DSpec =
        spec.copy(
            radius = sliderOverrides["r"] ?: sliderOverrides["radius"] ?: spec.radius,
            topRadius = sliderOverrides["r2"] ?: sliderOverrides["topRadius"] ?: spec.topRadius,
            height = sliderOverrides["h"] ?: sliderOverrides["height"] ?: spec.height,
            width = sliderOverrides["w"] ?: sliderOverrides["width"] ?: sliderOverrides["a"] ?: spec.width,
            depth = sliderOverrides["d"] ?: sliderOverrides["depth"] ?: sliderOverrides["b"] ?: spec.depth,
            sides = (sliderOverrides["sides"] ?: sliderOverrides["n"])?.toInt()?.coerceIn(3, 16) ?: spec.sides,
            tubeRadius = sliderOverrides["tubeRadius"] ?: spec.tubeRadius,
            slicePlane = spec.slicePlane?.let { sp ->
                val sliceOff = sliderOverrides["slice"] ?: sliderOverrides["sliceOffset"]
                if (sliceOff != null) sp.copy(offset = sliceOff) else sp
            }
        )

    fun buildMesh(rawSpec: Scene3DSpec, sliderOverrides: Map<String, Float> = emptyMap()): BuiltMesh3D {
        val spec = effectiveParams(rawSpec, sliderOverrides)
        val verts = LinkedHashMap<String, Vec3>()
        val faces = mutableListOf<Face3D>()
        val edges = mutableListOf<Edge3D>()
        val dims = spec.dimensions.toMutableList()
        val vecs = spec.vectors.toMutableList()
        val sliceRings = mutableListOf<List<Vec3>>()

        fun addV(id: String, x: Float, y: Float, z: Float, label: String? = null, showDot: Boolean = false) {
            verts[id] = Vec3(id = id, label = label, x = x, y = y, z = z, showDot = showDot)
        }

        if (spec.vertices.isNotEmpty()) {
            spec.vertices.forEachIndexed { idx, v ->
                val id = v.id.ifBlank { "v$idx" }
                verts[id] = v.copy(id = id)
            }
            faces += spec.faces
            edges += spec.edges
            if (edges.isEmpty() && faces.isNotEmpty()) {
                val seen = linkedSetOf<String>()
                faces.forEach { f ->
                    val ids = f.vertexIds
                    for (i in ids.indices) {
                        val a = ids[i]
                        val b = ids[(i + 1) % ids.size]
                        val key = listOf(a, b).sorted().joinToString("|")
                        if (seen.add(key)) edges += Edge3D(a, b)
                    }
                }
            }
        } else {
            when (spec.solidPreset) {
                "cube", "cuboid" -> {
                    val hx = (if (spec.solidPreset == "cube") spec.width else spec.width) / 2f
                    val hy = (if (spec.solidPreset == "cube") spec.width else spec.height) / 2f
                    val hz = (if (spec.solidPreset == "cube") spec.width else spec.depth) / 2f
                    addV("A", -hx, -hy, hz, "A", true)
                    addV("B", hx, -hy, hz, "B", true)
                    addV("C", hx, hy, hz, "C", true)
                    addV("D", -hx, hy, hz, "D", true)
                    addV("E", -hx, -hy, -hz, "E", true)
                    addV("F", hx, -hy, -hz, "F", true)
                    addV("G", hx, hy, -hz, "G", true)
                    addV("H", -hx, hy, -hz, "H", true)

                    faces += Face3D(listOf("A", "B", "C", "D"), opacity = 0.72f)
                    faces += Face3D(listOf("F", "E", "H", "G"), opacity = 0.65f)
                    faces += Face3D(listOf("E", "A", "D", "H"), opacity = 0.68f)
                    faces += Face3D(listOf("B", "F", "G", "C"), opacity = 0.75f)
                    faces += Face3D(listOf("D", "C", "G", "H"), opacity = 0.80f)
                    faces += Face3D(listOf("E", "F", "B", "A"), opacity = 0.62f)

                    listOf(
                        "A" to "B", "B" to "C", "C" to "D", "D" to "A",
                        "E" to "F", "F" to "G", "G" to "H", "H" to "E",
                        "A" to "E", "B" to "F", "C" to "G", "D" to "H"
                    ).forEach { (u, v) -> edges += Edge3D(u, v) }

                    if (spec.showDimensions && dims.isEmpty()) {
                        if (spec.solidPreset == "cube") {
                            dims += DimensionLabel3D(Vec3(x = -hx, y = -hy - 0.18f, z = hz), Vec3(x = hx, y = -hy - 0.18f, z = hz), "a = ${fmt(hx * 2f)}", isDashed = false)
                        } else {
                            dims += DimensionLabel3D(Vec3(x = -hx, y = -hy - 0.18f, z = hz), Vec3(x = hx, y = -hy - 0.18f, z = hz), "w = ${fmt(hx * 2f)}", isDashed = false)
                            dims += DimensionLabel3D(Vec3(x = hx + 0.18f, y = -hy, z = hz), Vec3(x = hx + 0.18f, y = hy, z = hz), "h = ${fmt(hy * 2f)}", isDashed = false)
                            dims += DimensionLabel3D(Vec3(x = hx + 0.18f, y = -hy - 0.12f, z = hz), Vec3(x = hx + 0.18f, y = -hy - 0.12f, z = -hz), "d = ${fmt(hz * 2f)}", isDashed = true)
                        }
                    }
                    spec.slicePlane?.let { sp ->
                        val off = sp.offset.coerceIn(-hy * 0.9f, hy * 0.9f)
                        sliceRings += listOf(Vec3(x = -hx, y = off, z = hz), Vec3(x = hx, y = off, z = hz), Vec3(x = hx, y = off, z = -hz), Vec3(x = -hx, y = off, z = -hz))
                    }
                }

                "sphere", "hemisphere" -> {
                    val r = spec.radius
                    val latBands = if (spec.solidPreset == "hemisphere") 7 else 12
                    val lonSegs = 20
                    val maxTheta = if (spec.solidPreset == "hemisphere") PI / 2.0 else PI
                    for (i in 0..latBands) {
                        val theta = maxTheta * i / latBands
                        val sinT = sin(theta).toFloat()
                        val cosT = cos(theta).toFloat()
                        for (j in 0 until lonSegs) {
                            val phi = 2.0 * PI * j / lonSegs
                            val x = r * sinT * cos(phi).toFloat()
                            val y = r * cosT - if (spec.solidPreset == "hemisphere") r * 0.35f else 0f
                            val z = r * sinT * sin(phi).toFloat()
                            addV("s_${i}_$j", x, y, z)
                        }
                    }
                    for (i in 0 until latBands) {
                        for (j in 0 until lonSegs) {
                            val nextJ = (j + 1) % lonSegs
                            faces += Face3D(listOf("s_${i}_$j", "s_${i}_$nextJ", "s_${i + 1}_$nextJ", "s_${i + 1}_$j"), opacity = 0.78f)
                        }
                    }
                    // Equator & meridian wire arcs for visual clarity
                    val eqRow = if (spec.solidPreset == "hemisphere") latBands else latBands / 2
                    for (j in 0 until lonSegs) {
                        edges += Edge3D("s_${eqRow}_$j", "s_${eqRow}_${(j + 1) % lonSegs}")
                    }
                    if (spec.solidPreset == "hemisphere") {
                        val baseIds = (0 until lonSegs).map { j -> "s_${latBands}_$j" }
                        faces += Face3D(baseIds, opacity = 0.72f)
                    }
                    for (i in 0 until latBands) {
                        edges += Edge3D("s_${i}_0", "s_${i + 1}_0", isDashed = true)
                        edges += Edge3D("s_${i}_${lonSegs / 2}", "s_${i + 1}_${lonSegs / 2}", isDashed = true)
                    }
                    val baseOffset = if (spec.solidPreset == "hemisphere") -r * 0.35f else 0f
                    addV("O", 0f, baseOffset, 0f, "O", true)
                    addV("R_tip", r, baseOffset, 0f)
                    if (spec.showDimensions && dims.isEmpty()) {
                        dims += DimensionLabel3D(Vec3(x = 0f, y = baseOffset, z = 0f), Vec3(x = r, y = baseOffset, z = 0f), "r = ${fmt(r)}", isDashed = true)
                    }
                    spec.slicePlane?.let { sp ->
                        val off = sp.offset.coerceIn(-r * 0.9f, r * 0.9f)
                        val sr = sqrt((r * r - off * off).coerceAtLeast(0.01f))
                        sliceRings += (0 until 24).map { k ->
                            val a = 2.0 * PI * k / 24
                            Vec3(x = (sr * cos(a)).toFloat(), y = off + baseOffset, z = (sr * sin(a)).toFloat())
                        }
                    }
                }

                "cylinder" -> {
                    val r = spec.radius
                    val hy = spec.height / 2f
                    val segs = 24
                    for (i in 0 until segs) {
                        val a = 2.0 * PI * i / segs
                        val x = (r * cos(a)).toFloat()
                        val z = (r * sin(a)).toFloat()
                        addV("t_$i", x, hy, z)
                        addV("b_$i", x, -hy, z)
                    }
                    faces += Face3D((0 until segs).map { "t_$it" }, opacity = 0.85f)
                    faces += Face3D((segs - 1 downTo 0).map { "b_$it" }, opacity = 0.72f)
                    for (i in 0 until segs) {
                        val next = (i + 1) % segs
                        faces += Face3D(listOf("b_$i", "b_$next", "t_$next", "t_$i"), opacity = 0.78f)
                        edges += Edge3D("t_$i", "t_$next")
                        edges += Edge3D("b_$i", "b_$next")
                    }
                    edges += Edge3D("b_0", "t_0")
                    edges += Edge3D("b_${segs / 2}", "t_${segs / 2}")
                    addV("O_b", 0f, -hy, 0f, "O", true)
                    addV("O_t", 0f, hy, 0f, "O'", true)
                    if (spec.showDimensions && dims.isEmpty()) {
                        dims += DimensionLabel3D(Vec3(x = 0f, y = -hy, z = 0f), Vec3(x = r, y = -hy, z = 0f), "r = ${fmt(r)}", isDashed = true)
                        dims += DimensionLabel3D(Vec3(x = 0f, y = -hy, z = 0f), Vec3(x = 0f, y = hy, z = 0f), "h = ${fmt(spec.height)}", isDashed = true)
                    }
                    spec.slicePlane?.let { sp ->
                        val off = sp.offset.coerceIn(-hy * 0.9f, hy * 0.9f)
                        sliceRings += (0 until segs).map { i ->
                            val a = 2.0 * PI * i / segs
                            Vec3(x = (r * cos(a)).toFloat(), y = off, z = (r * sin(a)).toFloat())
                        }
                    }
                }

                "cone", "frustum" -> {
                    val rBot = spec.radius
                    val rTop = if (spec.solidPreset == "frustum") spec.topRadius else 0f
                    val hy = spec.height / 2f
                    val segs = 24
                    for (i in 0 until segs) {
                        val a = 2.0 * PI * i / segs
                        addV("b_$i", (rBot * cos(a)).toFloat(), -hy, (rBot * sin(a)).toFloat())
                        if (rTop > 0.01f) {
                            addV("t_$i", (rTop * cos(a)).toFloat(), hy, (rTop * sin(a)).toFloat())
                        }
                    }
                    if (rTop <= 0.01f) {
                        addV("apex", 0f, hy, 0f, "V", true)
                        faces += Face3D((segs - 1 downTo 0).map { "b_$it" }, opacity = 0.72f)
                        for (i in 0 until segs) {
                            val next = (i + 1) % segs
                            faces += Face3D(listOf("b_$i", "b_$next", "apex"), opacity = 0.80f)
                            edges += Edge3D("b_$i", "b_$next")
                        }
                        edges += Edge3D("b_0", "apex")
                        edges += Edge3D("b_${segs / 2}", "apex")
                    } else {
                        faces += Face3D((0 until segs).map { "t_$it" }, opacity = 0.86f)
                        faces += Face3D((segs - 1 downTo 0).map { "b_$it" }, opacity = 0.72f)
                        for (i in 0 until segs) {
                            val next = (i + 1) % segs
                            faces += Face3D(listOf("b_$i", "b_$next", "t_$next", "t_$i"), opacity = 0.78f)
                            edges += Edge3D("b_$i", "b_$next")
                            edges += Edge3D("t_$i", "t_$next")
                        }
                        edges += Edge3D("b_0", "t_0")
                        edges += Edge3D("b_${segs / 2}", "t_${segs / 2}")
                    }
                    addV("O_b", 0f, -hy, 0f, "O", true)
                    if (spec.showDimensions && dims.isEmpty()) {
                        dims += DimensionLabel3D(Vec3(x = 0f, y = -hy, z = 0f), Vec3(x = rBot, y = -hy, z = 0f), if (rTop > 0.01f) "R = ${fmt(rBot)}" else "r = ${fmt(rBot)}", isDashed = true)
                        dims += DimensionLabel3D(Vec3(x = 0f, y = -hy, z = 0f), Vec3(x = 0f, y = hy, z = 0f), "h = ${fmt(spec.height)}", isDashed = true)
                        if (rTop > 0.01f) {
                            dims += DimensionLabel3D(Vec3(x = 0f, y = hy, z = 0f), Vec3(x = rTop, y = hy, z = 0f), "r = ${fmt(rTop)}", isDashed = true)
                        } else {
                            val slant = hypot(rBot, spec.height)
                            dims += DimensionLabel3D(Vec3(x = rBot, y = -hy, z = 0f), Vec3(x = 0f, y = hy, z = 0f), "l = ${fmt(slant)}", isDashed = false)
                        }
                    }
                    spec.slicePlane?.let { sp ->
                        val off = sp.offset.coerceIn(-hy * 0.85f, hy * 0.85f)
                        val t = (off + hy) / (2f * hy)
                        val sr = rBot + (rTop - rBot) * t
                        sliceRings += (0 until segs).map { i ->
                            val a = 2.0 * PI * i / segs
                            Vec3(x = (sr * cos(a)).toFloat(), y = off, z = (sr * sin(a)).toFloat())
                        }
                    }
                }

                "prism", "pyramid" -> {
                    val n = spec.sides.coerceIn(3, 12)
                    val r = spec.radius
                    val hy = spec.height / 2f
                    val isPyramid = spec.solidPreset == "pyramid"
                    for (i in 0 until n) {
                        val a = -PI / 2.0 + 2.0 * PI * i / n
                        val lbl = if (n <= 6) ('A' + i).toString() else null
                        addV("b_$i", (r * cos(a)).toFloat(), -hy, (r * sin(a)).toFloat(), lbl, n <= 6)
                        if (!isPyramid) {
                            addV("t_$i", (r * cos(a)).toFloat(), hy, (r * sin(a)).toFloat(), if (n <= 6) "${'A' + i}'" else null, n <= 6)
                        }
                    }
                    if (isPyramid) {
                        addV("apex", 0f, hy, 0f, "V", true)
                        faces += Face3D((n - 1 downTo 0).map { "b_$it" }, opacity = 0.72f)
                        for (i in 0 until n) {
                            val next = (i + 1) % n
                            faces += Face3D(listOf("b_$i", "b_$next", "apex"), opacity = 0.80f)
                            edges += Edge3D("b_$i", "b_$next")
                            edges += Edge3D("b_$i", "apex")
                        }
                        if (spec.showDimensions && dims.isEmpty()) {
                            dims += DimensionLabel3D(Vec3(x = 0f, y = -hy, z = 0f), Vec3(x = 0f, y = hy, z = 0f), "h = ${fmt(spec.height)}", isDashed = true)
                        }
                    } else {
                        faces += Face3D((0 until n).map { "t_$it" }, opacity = 0.86f)
                        faces += Face3D((n - 1 downTo 0).map { "b_$it" }, opacity = 0.72f)
                        for (i in 0 until n) {
                            val next = (i + 1) % n
                            faces += Face3D(listOf("b_$i", "b_$next", "t_$next", "t_$i"), opacity = 0.78f)
                            edges += Edge3D("b_$i", "b_$next")
                            edges += Edge3D("t_$i", "t_$next")
                            edges += Edge3D("b_$i", "t_$i")
                        }
                        if (spec.showDimensions && dims.isEmpty()) {
                            dims += DimensionLabel3D(Vec3(x = 0f, y = -hy, z = 0f), Vec3(x = 0f, y = hy, z = 0f), "h = ${fmt(spec.height)}", isDashed = true)
                        }
                    }
                }

                "tetrahedron" -> {
                    val s = spec.radius
                    val h = s * sqrt(2f / 3f)
                    val baseR = s / sqrt(3f)
                    for (i in 0..2) {
                        val a = 2.0 * PI * i / 3.0
                        addV("v$i", (baseR * cos(a)).toFloat(), -h * 0.35f, (baseR * sin(a)).toFloat(), ('A' + i).toString(), true)
                    }
                    addV("v3", 0f, h * 0.65f, 0f, "D", true)
                    faces += Face3D(listOf("v0", "v2", "v1"), opacity = 0.72f)
                    faces += Face3D(listOf("v0", "v1", "v3"), opacity = 0.82f)
                    faces += Face3D(listOf("v1", "v2", "v3"), opacity = 0.82f)
                    faces += Face3D(listOf("v2", "v0", "v3"), opacity = 0.82f)
                    listOf("v0" to "v1", "v1" to "v2", "v2" to "v0", "v0" to "v3", "v1" to "v3", "v2" to "v3").forEach { (u, v) ->
                        edges += Edge3D(u, v)
                    }
                }

                "octahedron" -> {
                    val r = spec.radius
                    addV("top", 0f, r, 0f, "T", true)
                    addV("bot", 0f, -r, 0f, "B", true)
                    addV("px", r, 0f, 0f, "A", true)
                    addV("pz", 0f, 0f, r, "C", true)
                    addV("nx", -r, 0f, 0f, "D", true)
                    addV("nz", 0f, 0f, -r, "E", true)
                    val eq = listOf("px", "pz", "nx", "nz")
                    for (i in 0..3) {
                        val nxt = eq[(i + 1) % 4]
                        faces += Face3D(listOf(eq[i], nxt, "top"), opacity = 0.82f)
                        faces += Face3D(listOf(nxt, eq[i], "bot"), opacity = 0.74f)
                        edges += Edge3D(eq[i], nxt)
                        edges += Edge3D(eq[i], "top")
                        edges += Edge3D(eq[i], "bot")
                    }
                }

                "torus" -> {
                    val R = spec.radius
                    val tr = spec.tubeRadius.coerceAtMost(R * 0.65f)
                    val uSegs = 22
                    val vSegs = 12
                    for (i in 0 until uSegs) {
                        val u = 2.0 * PI * i / uSegs
                        val cu = cos(u).toFloat()
                        val su = sin(u).toFloat()
                        for (j in 0 until vSegs) {
                            val v = 2.0 * PI * j / vSegs
                            val cv = cos(v).toFloat()
                            val sv = sin(v).toFloat()
                            addV("t_${i}_$j", (R + tr * cv) * cu, tr * sv, (R + tr * cv) * su)
                        }
                    }
                    for (i in 0 until uSegs) {
                        val ni = (i + 1) % uSegs
                        for (j in 0 until vSegs) {
                            val nj = (j + 1) % vSegs
                            faces += Face3D(listOf("t_${i}_$j", "t_${ni}_$j", "t_${ni}_$nj", "t_${i}_$nj"), opacity = 0.80f)
                        }
                        edges += Edge3D("t_${i}_0", "t_${ni}_0")
                    }
                }

                "axes3d", "vectors3d" -> {
                    // Clean 3D origin + optional default vectors if none supplied
                    addV("O", 0f, 0f, 0f, "O", true)
                    if (vecs.isEmpty()) {
                        vecs += Vector3D(Vec3(), Vec3(x = 1.4f, y = 0.6f, z = 0.8f), "a", "#3B82F6")
                        vecs += Vector3D(Vec3(), Vec3(x = -0.6f, y = 1.3f, z = 0.9f), "b", "#10B981")
                    }
                }
            }
        }

        val maxDist = (verts.values.map { hypot(hypot(it.x, it.y), it.z) } +
            vecs.map { hypot(hypot(it.to.x, it.to.y), it.to.z) })
            .maxOrNull()?.coerceAtLeast(1.4f) ?: 1.8f

        return BuiltMesh3D(
            vertices = verts,
            faces = faces,
            edges = edges,
            dimensions = dims,
            vectors = vecs,
            sliceRings = sliceRings,
            boundingRadius = maxDist
        )
    }

    fun rotatePoint(p: Vec3, yawDeg: Float, pitchDeg: Float): Triple<Float, Float, Float> {
        val ry = yawDeg * (PI / 180.0)
        val rx = pitchDeg * (PI / 180.0)
        val cy = cos(ry); val sy = sin(ry)
        val cx = cos(rx); val sx = sin(rx)
        // Rotate around Y axis (yaw)
        val x1 = (p.x * cy - p.z * sy).toFloat()
        val z1 = (p.x * sy + p.z * cy).toFloat()
        // Rotate around X axis (pitch), flipping Y up cleanly for screen coordinates
        val y2 = (p.y * cx - z1 * sx).toFloat()
        val z2 = (p.y * sx + z1 * cx).toFloat()
        return Triple(x1, -y2, z2)
    }

    fun projectPoint(
        p: Vec3,
        yawDeg: Float,
        pitchDeg: Float,
        centerX: Float,
        centerY: Float,
        scalePx: Float,
        fov: Float
    ): ProjectedVertex3D {
        val (rx, ryScreen, rz) = rotatePoint(p, yawDeg, pitchDeg)
        val camDist = fov.coerceAtLeast(240f)
        val persp = (camDist / (camDist + rz * scalePx * 0.24f)).coerceIn(0.35f, 2.8f)
        return ProjectedVertex3D(
            id = p.id,
            label = p.label,
            screenX = centerX + rx * scalePx * persp,
            screenY = centerY + ryScreen * scalePx * persp,
            rotX = rx,
            rotY = ryScreen,
            rotZ = rz,
            worldX = p.x,
            worldY = p.y,
            worldZ = p.z,
            color = p.color,
            showDot = p.showDot
        )
    }

    fun resolveFaces(
        faces: List<Face3D>,
        projected: Map<String, ProjectedVertex3D>
    ): List<ResolvedFace3D> {
        val resolved = ArrayList<ResolvedFace3D>(faces.size)
        for (face in faces) {
            val pts = face.vertexIds.mapNotNull { projected[it] }
            if (pts.size < 3) continue
            val avgZ = pts.sumOf { it.rotZ.toDouble() }.toFloat() / pts.size
            // 3D normal in rotated space using first 3 vertices
            val p0 = pts[0]; val p1 = pts[1]; val p2 = pts[2]
            val ux = p1.rotX - p0.rotX; val uy = p1.rotY - p0.rotY; val uz = p1.rotZ - p0.rotZ
            val vx = p2.rotX - p0.rotX; val vy = p2.rotY - p0.rotY; val vz = p2.rotZ - p0.rotZ
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            // Viewer sits along -Z; front facing when nz < 0 (or screen CCW winding)
            val isFront = nz < 0f
            // Directional light from top-left-front (-0.4, -0.65, -0.65)
            val dotLight = ((nx / nLen) * -0.4f + (ny / nLen) * -0.65f + (nz / nLen) * -0.65f)
            val intensity = (0.42f + 0.58f * abs(dotLight)).coerceIn(0.30f, 1.0f)
            resolved += ResolvedFace3D(pts, avgZ, isFront, intensity, face.color, face.opacity, face.label)
        }
        // Painter's algorithm: farthest (+Z) first, closest (-Z) last
        resolved.sortByDescending { it.avgZ }
        return resolved
    }

    fun computeMetrics(rawSpec: Scene3DSpec, sliderOverrides: Map<String, Float> = emptyMap()): List<String> {
        if (rawSpec.formulas.isNotEmpty()) return rawSpec.formulas
        val s = effectiveParams(rawSpec, sliderOverrides)
        val r = s.radius
        val h = s.height
        return when (s.solidPreset) {
            "cube" -> {
                val a = s.width
                listOf("V = ${fmt(a * a * a)}", "TSA = ${fmt(6f * a * a)}", "d = ${fmt(a * sqrt(3f))}")
            }
            "cuboid" -> {
                val w = s.width; val d = s.depth
                listOf("V = ${fmt(w * h * d)}", "TSA = ${fmt(2f * (w * h + h * d + w * d))}")
            }
            "sphere" -> listOf(
                "V = ${fmt((4.0 / 3.0 * PI * r * r * r).toFloat())}",
                "SA = ${fmt((4.0 * PI * r * r).toFloat())}"
            )
            "hemisphere" -> listOf(
                "V = ${fmt((2.0 / 3.0 * PI * r * r * r).toFloat())}",
                "CSA = ${fmt((2.0 * PI * r * r).toFloat())}",
                "TSA = ${fmt((3.0 * PI * r * r).toFloat())}"
            )
            "cylinder" -> listOf(
                "V = ${fmt((PI * r * r * h).toFloat())}",
                "CSA = ${fmt((2.0 * PI * r * h).toFloat())}",
                "TSA = ${fmt((2.0 * PI * r * (r + h)).toFloat())}"
            )
            "cone" -> {
                val l = hypot(r, h)
                listOf(
                    "V = ${fmt((PI * r * r * h / 3.0).toFloat())}",
                    "l = ${fmt(l)}",
                    "TSA = ${fmt((PI * r * (r + l)).toFloat())}"
                )
            }
            "frustum" -> {
                val R = s.radius; val r2 = s.topRadius
                val l = hypot(abs(R - r2), h)
                val vol = (PI * h / 3.0 * (R * R + R * r2 + r2 * r2)).toFloat()
                val csa = (PI * (R + r2) * l).toFloat()
                listOf("V = ${fmt(vol)}", "l = ${fmt(l)}", "CSA = ${fmt(csa)}")
            }
            "torus" -> {
                val tr = s.tubeRadius
                listOf(
                    "V = ${fmt((2.0 * PI * PI * r * tr * tr).toFloat())}",
                    "SA = ${fmt((4.0 * PI * PI * r * tr).toFloat())}"
                )
            }
            "tetrahedron" -> {
                val a = s.radius
                listOf(
                    "V = ${fmt((a * a * a / (6.0 * sqrt(2.0))).toFloat())}",
                    "TSA = ${fmt((sqrt(3.0) * a * a).toFloat())}"
                )
            }
            else -> emptyList()
        }
    }

    /**
     * Safe recursive-descent math evaluator for 2D curves (`y = sin(x) + 0.5*x^2`, `sqrt(x)`, slider variables).
     */
    fun evalMath(expr: String, x: Float, params: Map<String, Float> = emptyMap()): Float? {
        val clean = expr.trim().substringAfter("=", expr.trim()).lowercase(Locale.US)
        if (clean.isBlank()) return null
        return runCatching {
            val parser = object {
                var pos = 0
                fun skipWs() { while (pos < clean.length && clean[pos].isWhitespace()) pos++ }
                fun parse(): Double {
                    val v = parseExpr()
                    skipWs()
                    return v
                }
                fun parseExpr(): Double {
                    var left = parseTerm()
                    while (true) {
                        skipWs()
                        left = when {
                            pos < clean.length && clean[pos] == '+' -> { pos++; left + parseTerm() }
                            pos < clean.length && clean[pos] == '-' -> { pos++; left - parseTerm() }
                            else -> return left
                        }
                    }
                }
                fun parseTerm(): Double {
                    var left = parsePower()
                    while (true) {
                        skipWs()
                        left = when {
                            pos < clean.length && clean[pos] == '*' -> { pos++; left * parsePower() }
                            pos < clean.length && clean[pos] == '/' -> { pos++; left / parsePower() }
                            // Implicit multiplication like 2x or 2sin(x) or 2(x+1)
                            pos < clean.length && (clean[pos].isLetter() || clean[pos] == '(') -> left * parsePower()
                            else -> return left
                        }
                    }
                }
                fun parsePower(): Double {
                    val base = parseUnary()
                    skipWs()
                    return if (pos < clean.length && clean[pos] == '^') {
                        pos++
                        base.pow(parsePower())
                    } else base
                }
                fun parseUnary(): Double {
                    skipWs()
                    if (pos < clean.length && clean[pos] == '+') { pos++; return parseUnary() }
                    if (pos < clean.length && clean[pos] == '-') { pos++; return -parseUnary() }
                    return parsePrimary()
                }
                fun parsePrimary(): Double {
                    skipWs()
                    if (pos >= clean.length) return Double.NaN
                    if (clean[pos] == '(') {
                        pos++
                        val v = parseExpr()
                        skipWs()
                        if (pos < clean.length && clean[pos] == ')') pos++
                        return v
                    }
                    val start = pos
                    if (clean[pos].isDigit() || clean[pos] == '.') {
                        while (pos < clean.length && (clean[pos].isDigit() || clean[pos] == '.')) pos++
                        return clean.substring(start, pos).toDouble()
                    }
                    if (clean[pos].isLetter()) {
                        while (pos < clean.length && (clean[pos].isLetterOrDigit() || clean[pos] == '_')) pos++
                        val ident = clean.substring(start, pos)
                        skipWs()
                        if (pos < clean.length && clean[pos] == '(') {
                            pos++
                            val arg = parseExpr()
                            skipWs()
                            if (pos < clean.length && clean[pos] == ')') pos++
                            return when (ident) {
                                "sin" -> sin(arg)
                                "cos" -> cos(arg)
                                "tan" -> tan(arg)
                                "sqrt" -> if (arg >= 0.0) sqrt(arg) else Double.NaN
                                "abs" -> abs(arg)
                                "ln" -> if (arg > 0.0) ln(arg) else Double.NaN
                                "log" -> if (arg > 0.0) log10(arg) else Double.NaN
                                "exp" -> exp(arg)
                                else -> Double.NaN
                            }
                        }
                        return when (ident) {
                            "x" -> x.toDouble()
                            "pi" -> PI
                            "e" -> kotlin.math.E
                            else -> params[ident]?.toDouble() ?: Double.NaN
                        }
                    }
                    return Double.NaN
                }
            }
            val result = parser.parse().toFloat()
            if (result.isFinite()) result else null
        }.getOrNull()
    }

    private fun fmt(v: Float): String =
        if (abs(v - v.toInt()) < 0.01f) v.toInt().toString()
        else String.format(Locale.US, "%.2f", v)
}
