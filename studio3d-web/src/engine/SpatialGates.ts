import * as THREE from 'three';
import { MeshBVH } from 'three-mesh-bvh';
import type { SpatialPartSummary, SpatialReport, Vec3Tuple } from '../types/studio';

/**
 * Spatial & Mesh Quality Gates inspired by img2threejs/forge/stage4_review:
 * 1) Topology & Edge Integrity (boundary / non-manifold edge count + triangle budget)
 * 2) Pairwise Mesh Interpenetration (BVH + deterministic multi-ray parity check)
 * 3) Floating-part & ground-contact check
 */
const AUDIT_RAYS = [
  new THREE.Vector3(0.5773502691896258, 0.5773502691896258, 0.5773502691896258),
  new THREE.Vector3(-0.8017837257372732, 0.5345224838248488, 0.2672612419124244),
  new THREE.Vector3(0.2672612419124244, -0.8017837257372732, 0.5345224838248488)
];

function edgeStats(geo: THREE.BufferGeometry): { boundaryEdges: number; nonManifoldEdges: number; triangles: number } {
  const pos = geo.getAttribute('position');
  if (!pos) return { boundaryEdges: 0, nonManifoldEdges: 0, triangles: 0 };
  const idx = geo.index;
  const triCount = idx ? Math.floor(idx.count / 3) : Math.floor(pos.count / 3);
  if (triCount > 65_000) {
    // Fast bound on very high-poly CAD meshes to keep Stage 1 inspection smooth
    return { boundaryEdges: 0, nonManifoldEdges: 0, triangles: triCount };
  }

  const keyFor = (vi: number): string =>
    `${Math.round(pos.getX(vi) * 1e4)}_${Math.round(pos.getY(vi) * 1e4)}_${Math.round(pos.getZ(vi) * 1e4)}`;

  const edges = new Map<string, number>();
  for (let t = 0; t < triCount; t++) {
    const a = idx ? idx.getX(t * 3) : t * 3;
    const b = idx ? idx.getX(t * 3 + 1) : t * 3 + 1;
    const c = idx ? idx.getX(t * 3 + 2) : t * 3 + 2;
    const ka = keyFor(a), kb = keyFor(b), kc = keyFor(c);
    for (const [p, q] of [[ka, kb], [kb, kc], [kc, ka]] as const) {
      const k = p <= q ? `${p}|${q}` : `${q}|${p}`;
      edges.set(k, (edges.get(k) ?? 0) + 1);
    }
  }
  let boundaryEdges = 0;
  let nonManifoldEdges = 0;
  for (const cnt of edges.values()) {
    if (cnt === 1) boundaryEdges++;
    else if (cnt > 2) nonManifoldEdges++;
  }
  return { boundaryEdges, nonManifoldEdges, triangles: triCount };
}

function isPointInsideWorldMesh(
  worldPt: THREE.Vector3,
  bvh: MeshBVH,
  invMat: THREE.Matrix4
): boolean {
  const localPt = worldPt.clone().applyMatrix4(invMat);
  let insideVotes = 0;
  for (const dir of AUDIT_RAYS) {
    const localDir = dir.clone().transformDirection(invMat).normalize();
    const ray = new THREE.Ray(localPt, localDir);
    const hit = bvh.raycastFirst(ray, THREE.DoubleSide);
    if (hit && hit.face && localDir.dot(hit.face.normal) > 0) {
      insideVotes++;
    }
  }
  return insideVotes >= 2;
}

const SCULPTED_METHODS = new Set([
  'nurbs_loft',
  'loft',
  'coons_patch',
  'spline_extrude',
  'sweep',
  'subd',
  'lathe',
  'sdf_surface',
  'csg',
  'kit_part',
  'beveled_solid',
  'vehicle_body',
  'smart_poly'
]);

export function runSpatialGates(scene: THREE.Scene): SpatialReport {
  scene.updateMatrixWorld(true);
  const parts: SpatialPartSummary[] = [];
  const meshes: Array<{
    name: string;
    mesh: THREE.Mesh;
    box: THREE.Box3;
    bvh?: MeshBVH;
    invWorld: THREE.Matrix4;
  }> = [];

  let triangleTotal = 0;
  let nonManifoldEdges = 0;
  let boundaryEdges = 0;
  let rawBoxCount = 0;
  let lowPolyPrimCount = 0;
  let curvedPartCount = 0;
  const materialSignatures = new Set<string>();
  const globalBox = new THREE.Box3();
  const warnings: string[] = [];

  scene.traverse((obj) => {
    if (obj.name.startsWith('__studio_')) return;
    const mesh = obj as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    const stats = edgeStats(mesh.geometry);
    triangleTotal += stats.triangles;
    nonManifoldEdges += stats.nonManifoldEdges;
    boundaryEdges += stats.boundaryEdges;
    const method = String(mesh.geometry.userData?.sculptMethod ?? '');
    const isGenuineSculpt = SCULPTED_METHODS.has(method) || (method === '' && stats.triangles > 96);
    if (method === 'raw_primitive' || stats.triangles <= 24) rawBoxCount++;
    if (!isGenuineSculpt || stats.triangles <= 48) lowPolyPrimCount++;
    if (isGenuineSculpt && stats.triangles > 48) curvedPartCount++;

    const box = new THREE.Box3().setFromObject(mesh);
    if (!box.isEmpty()) globalBox.union(box);
    const minT = box.min.toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple;
    const maxT = box.max.toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple;
    const centerT = box.getCenter(new THREE.Vector3()).toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple;
    const sizeT = box.getSize(new THREE.Vector3()).toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple;
    const mat = Array.isArray(mesh.material) ? mesh.material[0] : mesh.material;
    const matPreset = String(mat?.userData?.preset ?? 'default');
    const matColor = (mat as THREE.MeshStandardMaterial | undefined)?.color?.getHexString?.() ?? '';
    materialSignatures.add(`${matPreset}:${matColor}`);

    parts.push({
      name: mesh.name || `part_${parts.length}`,
      type: mesh.type,
      triangleCount: stats.triangles,
      vertexCount: mesh.geometry.getAttribute('position')?.count ?? 0,
      boundsMin: minT,
      boundsMax: maxT,
      center: centerT,
      size: sizeT,
      materialPreset: String(mat?.userData?.preset ?? 'default')
    });

    meshes.push({
      name: mesh.name || `part_${parts.length}`,
      mesh,
      box,
      invWorld: mesh.matrixWorld.clone().invert()
    });
  });

  // Pairwise AABB + sampled vertex inside-BVH overlap detection (capped for speed)
  const interpenetrations: SpatialReport['interpenetrations'] = [];
  const sampleVertexLimit = 64;
  for (let i = 0; i < meshes.length; i++) {
    for (let j = i + 1; j < meshes.length; j++) {
      const a = meshes[i];
      const b = meshes[j];
      if (!a.box.intersectsBox(b.box)) continue;

      const inter = a.box.clone().intersect(b.box);
      const overlapDims = inter.getSize(new THREE.Vector3());
      const minOverlap = Math.min(overlapDims.x, overlapDims.y, overlapDims.z);
      if (minOverlap < 0.005) continue;

      if (!b.bvh) {
        try {
          b.bvh = new MeshBVH(b.mesh.geometry);
        } catch {
          continue;
        }
      }
      const posA = a.mesh.geometry.getAttribute('position');
      if (!posA) continue;
      const stride = Math.max(1, Math.floor(posA.count / sampleVertexLimit));
      let insideHits = 0;
      const pt = new THREE.Vector3();
      for (let v = 0; v < posA.count; v += stride) {
        pt.fromBufferAttribute(posA, v).applyMatrix4(a.mesh.matrixWorld);
        if (b.box.containsPoint(pt) && isPointInsideWorldMesh(pt, b.bvh, b.invWorld)) {
          insideHits++;
        }
      }

      if (insideHits > 0) {
        const severity: 'touching' | 'minor' | 'severe' =
          minOverlap > 0.075 ? 'severe' : minOverlap > 0.025 ? 'minor' : 'touching';
        if (severity !== 'touching') {
          interpenetrations.push({
            partA: a.name,
            partB: b.name,
            overlapDepth: Number(minOverlap.toFixed(3)),
            severity
          });
        }
      }
    }
  }

  // Floating part check: find lowest global Y and detect disconnected parts hovering cleanly above everything else
  const groundContactY = globalBox.isEmpty() ? 0 : Number(globalBox.min.y.toFixed(3));
  const floatingParts: string[] = [];
  if (meshes.length > 1) {
    for (let i = 0; i < meshes.length; i++) {
      const m = meshes[i];
      if (m.box.min.y <= groundContactY + 0.04) continue;
      let supported = false;
      for (let j = 0; j < meshes.length; j++) {
        if (i === j) continue;
        const expanded = meshes[j].box.clone().expandByScalar(0.06);
        if (expanded.intersectsBox(m.box)) {
          supported = true;
          break;
        }
      }
      if (!supported) floatingParts.push(m.name);
    }
  }

  if (nonManifoldEdges > 0) warnings.push(`${nonManifoldEdges} non-manifold edge(s) detected.`);
  if (interpenetrations.some((p) => p.severity === 'severe')) {
    warnings.push('Severe part interpenetration detected — check alignment.');
  }
  if (floatingParts.length > 0) {
    warnings.push(`Potentially floating part(s): ${floatingParts.slice(0, 5).join(', ')}`);
  }
  // Compute holistic Geometry Sophistication & Smart-Poly Detail Score (0..100)
  const curveFrac = parts.length > 0 ? curvedPartCount / parts.length : 0;
  const lowPolyFrac = parts.length > 0 ? lowPolyPrimCount / parts.length : 1;
  const triScore = Math.min(30, Math.round((triangleTotal / 20_000) * 30));
  const partScore = Math.min(25, Math.round((parts.length / 28) * 25));
  const curveScore = Math.min(25, Math.round(curveFrac * 25));
  const matScore = Math.min(20, materialSignatures.size * 4);
  const rawPenalty =
    (parts.length >= 2 && lowPolyFrac > 0.55 ? 25 : 0) +
    (parts.length >= 3 && curvedPartCount < 2 ? 22 : 0);
  const rawCap = parts.length >= 3 && curvedPartCount < 2 ? 54 : 100;
  const detailScore = Math.max(0, Math.min(rawCap, triScore + partScore + curveScore + matScore - rawPenalty));
  const qualityTier: 'blockout' | 'basic' | 'detailed' | 'production' =
    detailScore >= 78 ? 'production' : detailScore >= 58 ? 'detailed' : detailScore >= 34 ? 'basic' : 'blockout';

  if (
    parts.length >= 2 &&
    ((rawBoxCount >= Math.ceil(parts.length * 0.5) && triangleTotal < 2400) ||
      (lowPolyFrac > 0.6 && curvedPartCount < 3))
  ) {
    warnings.push(
      `LOW_DETAIL_PRIMITIVE_BLOCKOUT (score=${detailScore}/100, tier=${qualityTier}): ${lowPolyPrimCount}/${parts.length} parts (${triangleTotal} tris total) lack true sculpted NURBS/SDF/Lathe/CSG geometry! Use studio.sculpt.completeVehicle/characterRig/productShell, studio.sdf, studio.nurbsLoft, studio.coonsPatch, studio.extrudeSpline, studio.subd, Manifold CSG, and studio.kit.* + studio.detail.* assemblies.`
    );
  } else if (parts.length >= 2 && detailScore < 52) {
    warnings.push(
      `LOW_TERTIARY_DETAIL (score=${detailScore}/100, tier=${qualityTier}, meshes=${parts.length}, tris=${triangleTotal}): Add secondary sculpted panels, recesses, trim, vents (studio.detail.ventLouvers/fastenerRow/wireHarness), multi-part studio.kit.* assemblies, and finer silhouette detail before presenting.`
    );
  }
  if (parts.length >= 4 && materialSignatures.size <= 1) {
    warnings.push(
      'MONOTONE_MATERIALS: Scene uses only 1 material/color across 4+ parts. Assign varied PBR presets (car_paint, tinted_glass, chrome, tire_tread, metal, emissive, leather, wood) to create realism.'
    );
  }

  return {
    triangleTotal,
    meshCount: parts.length,
    nonManifoldEdges,
    boundaryEdges,
    floatingParts,
    interpenetrations,
    boundsMin: globalBox.isEmpty() ? [0, 0, 0] : (globalBox.min.toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple),
    boundsMax: globalBox.isEmpty() ? [0, 0, 0] : (globalBox.max.toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple),
    groundContactY,
    parts,
    rawBoxCount,
    curvedPartCount,
    uniqueMaterialCount: materialSignatures.size,
    detailScore,
    qualityTier,
    warnings
  };
}
