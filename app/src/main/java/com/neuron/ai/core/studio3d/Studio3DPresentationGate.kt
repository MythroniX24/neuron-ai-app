package com.neuron.ai.core.studio3d

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Pure JVM snapshot of SpatialGates metrics emitted by StudioKernel.
 */
data class SpatialQualitySnapshot(
    val meshCount: Int = 0,
    val triangleTotal: Int = 0,
    val budgetMax: Int = 250_000,
    val nonManifoldEdges: Int = 0,
    val openBoundaryTotal: Int = 0,
    val degenerateTris: Int = 0,
    val strictManifold: Boolean = false,
    val floatingCount: Int = 0,
    val severeInterpenetrations: Int = 0,
    val severePairs: List<String> = emptyList(),
    val detailScore: Int = 0,
    val qualityTier: String = "blockout",
    val polyTarget: String = "high_poly",
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    companion object {
        fun fromJson(spatial: JsonObject?): SpatialQualitySnapshot? {
            if (spatial == null) return null
            val meshCount = (spatial["meshCount"] as? JsonPrimitive)?.intOrNull ?: 0
            val triangleTotal = (spatial["triangleTotal"] as? JsonPrimitive)?.intOrNull ?: 0
            val budgetMax = (spatial["budgetMax"] as? JsonPrimitive)?.intOrNull ?: 250_000
            val nonManifold = (spatial["nonManifoldEdges"] as? JsonPrimitive)?.intOrNull ?: 0
            val openBoundary = (spatial["openBoundaryTotal"] as? JsonPrimitive)?.intOrNull
                ?: (spatial["boundaryEdges"] as? JsonPrimitive)?.intOrNull ?: 0
            val degenerateTris = (spatial["degenerateTris"] as? JsonPrimitive)?.intOrNull ?: 0
            val strictManifold = (spatial["strictManifold"] as? JsonPrimitive)?.booleanOrNull ?: false
            val floatingCount = (spatial["floatingParts"] as? JsonArray)?.size ?: 0
            val interArr = spatial["interpenetrations"] as? JsonArray
            val severeEntries = interArr?.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                if ((obj["severity"] as? JsonPrimitive)?.contentOrNull != "severe") return@mapNotNull null
                val a = (obj["partA"] as? JsonPrimitive)?.contentOrNull ?: "partA"
                val b = (obj["partB"] as? JsonPrimitive)?.contentOrNull ?: "partB"
                val depth = (obj["overlapDepth"] as? JsonPrimitive)?.contentOrNull
                val nudge = obj["suggestedNudgeB"]?.toString()
                buildString {
                    append("$a <-> $b")
                    if (!depth.isNullOrBlank()) append(" (overlap=${depth}m")
                    if (!nudge.isNullOrBlank()) append(", nudgeB=$nudge")
                    if (!depth.isNullOrBlank()) append(")")
                }
            }.orEmpty()
            val severeCount = severeEntries.size
            val detailScore = (spatial["detailScore"] as? JsonPrimitive)?.intOrNull ?: 0
            val qualityTier = (spatial["qualityTier"] as? JsonPrimitive)?.contentOrNull ?: "blockout"
            val polyTarget = (spatial["polyTarget"] as? JsonPrimitive)?.contentOrNull ?: "high_poly"
            val errors = (spatial["errors"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: emptyList()
            val warnings = (spatial["warnings"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: emptyList()
            return SpatialQualitySnapshot(
                meshCount = meshCount,
                triangleTotal = triangleTotal,
                budgetMax = budgetMax,
                nonManifoldEdges = nonManifold,
                openBoundaryTotal = openBoundary,
                degenerateTris = degenerateTris,
                strictManifold = strictManifold,
                floatingCount = floatingCount,
                severeInterpenetrations = severeCount,
                severePairs = severeEntries,
                detailScore = detailScore,
                qualityTier = qualityTier,
                polyTarget = polyTarget,
                errors = errors,
                warnings = warnings
            )
        }
    }
}

sealed interface PresentationCheck {
    data object Allowed : PresentationCheck
    data class Blocked(val reason: String) : PresentationCheck
}

/**
 * Anti-garbage presentation gate that guarantees:
 * 1) Every built or imported 3D revision is visually inspected before `studio3d.present`.
 * 2) Built 3D models complete Stage 1 geometry preview AND Stage 2 lit PBR inspection.
 * 3) Low-detail blockouts (`detailScore < minDetailScore`), broken topology (`nonManifoldEdges > 0`),
 *    floating parts, or severe part interpenetrations are rejected with actionable repair guidance.
 */
class Studio3DPresentationGate(
    val minDetailScore: Int = DEFAULT_MIN_DETAIL_SCORE
) {
    companion object {
        const val DEFAULT_MIN_DETAIL_SCORE = 76

        fun minScoreForTarget(polyTarget: String, overrideMin: Int = DEFAULT_MIN_DETAIL_SCORE): Int = when (polyTarget) {
            "low_poly" -> minOf(overrideMin, 55)
            "game_optimized" -> minOf(overrideMin, 64)
            else -> overrideMin
        }
    }

    private var buildRevision: Long = 0L
    private var envRevision: Long = 0L
    private var inspectedRevision: Long = 0L
    private var stage2InspectedRevision: Long = 0L
    private var isImportedExternal: Boolean = false
    private var lastQuality: SpatialQualitySnapshot? = null

    @Synchronized
    fun onSceneBuilt(snapshot: SpatialQualitySnapshot?) {
        buildRevision++
        isImportedExternal = false
        lastQuality = snapshot
    }

    @Synchronized
    fun onEnvironmentChanged() {
        if (buildRevision > 0L) {
            envRevision = maxOf(envRevision + 1L, buildRevision + 1L)
        }
    }

    @Synchronized
    fun onSceneAnimated() {
        if (buildRevision > 0L) {
            buildRevision++
        }
    }

    @Synchronized
    fun onModelImported(snapshot: SpatialQualitySnapshot?) {
        buildRevision++
        isImportedExternal = true
        lastQuality = snapshot
    }

    @Synchronized
    fun onStage1Inspected(snapshot: SpatialQualitySnapshot?) {
        if (buildRevision == 0L) buildRevision = 1L
        inspectedRevision = buildRevision
        if (snapshot != null) lastQuality = snapshot
    }

    @Synchronized
    fun onStage2Inspected(snapshot: SpatialQualitySnapshot?) {
        if (buildRevision == 0L) buildRevision = 1L
        inspectedRevision = buildRevision
        stage2InspectedRevision = maxOf(buildRevision, envRevision)
        if (snapshot != null) lastQuality = snapshot
    }

    @Synchronized
    fun reset() {
        buildRevision = 0L
        envRevision = 0L
        inspectedRevision = 0L
        stage2InspectedRevision = 0L
        isImportedExternal = false
        lastQuality = null
    }

    @Synchronized
    fun checkCanPresent(isVideo: Boolean = false): PresentationCheck {
        if (buildRevision == 0L) {
            return PresentationCheck.Blocked(
                "Build or import a 3D scene before calling `studio3d.present`."
            )
        }
        if (inspectedRevision < buildRevision) {
            return PresentationCheck.Blocked(
                "Inspect the latest 3D geometry before presenting: call `studio3d.inspect(stage='geometry_preview')` first to check proportions, silhouette, and alignment."
            )
        }
        val q = lastQuality ?: return PresentationCheck.Allowed

        if (!isImportedExternal) {
            val effectiveMin = minScoreForTarget(q.polyTarget, minDetailScore)
            val hasBlockingWarning = q.warnings.any {
                it.startsWith("LOW_DETAIL") ||
                    it.startsWith("LOW_TERTIARY") ||
                    it.startsWith("MONOTONE_MATERIALS")
            }
            if (hasBlockingWarning) {
                return PresentationCheck.Blocked(
                    "Scene quality check blocked presentation (${q.polyTarget}): ${q.warnings.first()}. " +
                        "Upgrade silhouette, materials & geometry cleanly for your selected polyTarget, then re-inspect."
                )
            }
            if (q.meshCount >= 2 && q.detailScore < effectiveMin) {
                return PresentationCheck.Blocked(
                    "3D model detailScore=${q.detailScore}/100 (target=${q.polyTarget}, tier=${q.qualityTier}) is below threshold ($effectiveMin). " +
                        "Refine geometry/materials or choose the matching polyTarget before re-inspecting and presenting."
                )
            }
            val singleMinTris = if (q.polyTarget == "low_poly") 120 else 600
            if (q.meshCount == 1 && q.triangleTotal < singleMinTris && q.detailScore < effectiveMin) {
                return PresentationCheck.Blocked(
                    "Single low-poly primitive (${q.triangleTotal} tris, target=${q.polyTarget}, detailScore=${q.detailScore}/100) cannot be presented. " +
                        "Build a multi-part sculpted/faceted assembly first."
                )
            }
        }

        if (q.nonManifoldEdges > 0) {
            return PresentationCheck.Blocked(
                "Geometry has ${q.nonManifoldEdges} non-manifold edge(s). Fix shell/CSG closure before presenting."
            )
        }
        if (q.severeInterpenetrations > 0) {
            val pairDetails = if (q.severePairs.isNotEmpty()) {
                ": ${q.severePairs.take(6).joinToString("; ")}"
            } else {
                ""
            }
            return PresentationCheck.Blocked(
                "Scene has ${q.severeInterpenetrations} severe part interpenetration(s)$pairDetails. Adjust part placement/clearance before presenting."
            )
        }
        if (q.floatingCount > 0) {
            val floatingError = q.errors.firstOrNull { it.startsWith("Disconnected floating") }
                ?: "Scene has ${q.floatingCount} floating part(s)"
            return PresentationCheck.Blocked(
                "$floatingError. Connect or seat floating components cleanly (or snap via `studio.attach(...)`) before presenting."
            )
        }
        val requiredStage2Rev = maxOf(buildRevision, envRevision)
        if (!isImportedExternal && stage2InspectedRevision < requiredStage2Rev) {
            return PresentationCheck.Blocked(
                "Verify the lit PBR render before presenting: call `studio3d.inspect(stage='render', engine='pbr')` to confirm material finish, reflections, wheel clearance, seams, and lighting."
            )
        }

        if (isVideo && stage2InspectedRevision < buildRevision && inspectedRevision < buildRevision) {
            return PresentationCheck.Blocked(
                "Inspect the animated 3D scene (`pose_strip` or `render`) before presenting video."
            )
        }

        return PresentationCheck.Allowed
    }
}
