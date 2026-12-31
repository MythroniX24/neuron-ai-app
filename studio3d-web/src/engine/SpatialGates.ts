import * as THREE from 'three';
import { MeshBVH } from 'three-mesh-bvh';
import type { PolyTarget, SpatialPartSummary, SpatialReport, Vec3Tuple } from '../types/studio';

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

export function runSpatialGates(scene: THREE.Scene, polyTarget: PolyTarget = 'high_poly'): SpatialReport {
  scene.updateMatrixWorld(true);
  const parts: SpatialPartSummary[] = [];
  const meshes: Array<{
    name: string;
    mesh: THREE.Mesh;
    box: THREE.Box3;
    bvh?: MeshBVH;
    invWorld: THREE.Matrix4;
    kitLeafRoot?: THREE.Object3D;
    sculptAssemblyRoot?: THREE.Object3D;
    isGlassOrTrim: boolean;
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

    const findAncestor = (o: THREE.Object3D, key: 'isKitLeafAssembly' | 'isSculptAssembly'): THREE.Object3D | undefined => {
      for (let p: THREE.Object3D | null = o.parent; p; p = p.parent) {
        if (p.userData?.[key]) return p;
      }
      return undefined;
    };

    const resolveReadablePartName = (o: THREE.Mesh, fallbackIdx: number): string => {
      if (o.name && !o.name.startsWith('part_')) return o.name;
      for (let p: THREE.Object3D | null = o.parent; p; p = p.parent) {
        if (p.name && !p.name.startsWith('vehicle_shell_') && !p.name.startsWith('__')) {
          return `${p.name}_part_${fallbackIdx}`;
        }
      }
      return `part_${fallbackIdx}`;
    };

    const readableName = resolveReadablePartName(mesh, parts.length);

    parts.push({
      name: readableName,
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
      name: readableName,
      mesh,
      box,
      invWorld: mesh.matrixWorld.clone().invert(),
      kitLeafRoot: findAncestor(mesh, 'isKitLeafAssembly'),
      sculptAssemblyRoot: findAncestor(mesh, 'isSculptAssembly'),
      isGlassOrTrim: matPreset === 'tinted_glass' || matPreset === 'glass'
    });
  });

  // Pairwise AABB + true BVH closest-surface penetration depth check
  const interpenetrations: SpatialReport['interpenetrations'] = [];
  const sampleVertexLimit = 72;
  const closestTarget = { point: new THREE.Vector3(), distance: 0, faceIndex: 0 };

  const ensureBvh = (item: typeof meshes[number]): MeshBVH | null => {
    if (!item.bvh) {
      try {
        item.bvh = new MeshBVH(item.mesh.geometry);
      } catch {
        return null;
      }
    }
    return item.bvh;
  };

  const minScaleOf = (m: THREE.Mesh): number => {
    const worldScale = new THREE.Vector3();
    m.matrixWorld.decompose(new THREE.Vector3(), new THREE.Quaternion(), worldScale);
    return Math.min(Math.abs(worldScale.x), Math.abs(worldScale.y), Math.abs(worldScale.z)) || 1;
  };

  const measurePenetration = (
    src: typeof meshes[number],
    dst: typeof meshes[number]
  ): { hits: number; checked: number; maxDepthWorld: number } => {
    const pos = src.mesh.geometry.getAttribute('position');
    if (!pos) return { hits: 0, checked: 0, maxDepthWorld: 0 };
    const dstBvh = ensureBvh(dst);
    if (!dstBvh) return { hits: 0, checked: 0, maxDepthWorld: 0 };
    const minScale = minScaleOf(dst.mesh);
    const stride = Math.max(1, Math.floor(pos.count / sampleVertexLimit));
    let checked = 0;
    let hits = 0;
    let maxDepthWorld = 0;
    const worldPt = new THREE.Vector3();
    const localPt = new THREE.Vector3();
    for (let v = 0; v < pos.count; v += stride) {
      worldPt.fromBufferAttribute(pos, v).applyMatrix4(src.mesh.matrixWorld);
      if (!dst.box.containsPoint(worldPt)) continue;
      checked++;
      if (isPointInsideWorldMesh(worldPt, dstBvh, dst.invWorld)) {
        hits++;
        localPt.copy(worldPt).applyMatrix4(dst.invWorld);
        const hit = dstBvh.closestPointToPoint(localPt, closestTarget);
        const depthWorld = (hit ? hit.distance : 0) * minScale;
        if (depthWorld > maxDepthWorld) maxDepthWorld = depthWorld;
      }
    }
    return { hits, checked, maxDepthWorld };
  };

  // Sample strictly-interior points inside AABB intersection so coarse boxes/prisms with boundary-coincident
  // vertices still catch true volumetric collisions (both A and B contain the sample point).
  const measureVolumeGridPenetration = (
    a: typeof meshes[number],
    b: typeof meshes[number],
    inter: THREE.Box3
  ): { volumeHits: number; gridChecked: number; maxDepthWorld: number } => {
    const bvhA = ensureBvh(a);
    const bvhB = ensureBvh(b);
    if (!bvhA || !bvhB) return { volumeHits: 0, gridChecked: 0, maxDepthWorld: 0 };
    const scaleA = minScaleOf(a.mesh);
    const scaleB = minScaleOf(b.mesh);
    const fracs = [0.22, 0.5, 0.78];
    const size = inter.getSize(new THREE.Vector3());
    const pt = new THREE.Vector3();
    const localA = new THREE.Vector3();
    const localB = new THREE.Vector3();
    let volumeHits = 0;
    let gridChecked = 0;
    let maxDepthWorld = 0;
    for (const fx of fracs) {
      for (const fy of fracs) {
        for (const fz of fracs) {
          pt.set(inter.min.x + size.x * fx, inter.min.y + size.y * fy, inter.min.z + size.z * fz);
          gridChecked++;
          if (isPointInsideWorldMesh(pt, bvhA, a.invWorld) && isPointInsideWorldMesh(pt, bvhB, b.invWorld)) {
            volumeHits++;
            localA.copy(pt).applyMatrix4(a.invWorld);
            localB.copy(pt).applyMatrix4(b.invWorld);
            const hA = bvhA.closestPointToPoint(localA, closestTarget);
            const dA = (hA ? hA.distance : 0) * scaleA;
            const hB = bvhB.closestPointToPoint(localB, closestTarget);
            const dB = (hB ? hB.distance : 0) * scaleB;
            const depth = Math.min(dA, dB);
            if (depth > maxDepthWorld) maxDepthWorld = depth;
          }
        }
      }
    }
    return { volumeHits, gridChecked, maxDepthWorld };
  };

  for (let i = 0; i < meshes.length; i++) {
    for (let j = i + 1; j < meshes.length; j++) {
      const a = meshes[i];
      const b = meshes[j];
      // Multi-layer internal hardware pods & engineered single-assembly hero sculpts are checked as coherent
      // units against external parts/obstacles rather than failing on flush internal bumper/fascia mounts.
      if (a.kitLeafRoot && a.kitLeafRoot === b.kitLeafRoot) continue;
      if (a.sculptAssemblyRoot && a.sculptAssemblyRoot === b.sculptAssemblyRoot) continue;
      if (!a.box.intersectsBox(b.box)) continue;

      const inter = a.box.clone().intersect(b.box);
      const overlapDims = inter.getSize(new THREE.Vector3());
      const minAabbOverlap = Math.min(overlapDims.x, overlapDims.y, overlapDims.z);
      if (minAabbOverlap < 0.015) continue;

      const ab = measurePenetration(a, b);
      const ba = measurePenetration(b, a);
      const grid = measureVolumeGridPenetration(a, b, inter);
      const totalHits = ab.hits + ba.hits + grid.volumeHits;
      const totalChecked = Math.max(1, ab.checked + ba.checked + (grid.volumeHits > 0 ? grid.gridChecked : 0));
      const hitRatio = totalHits / totalChecked;
      const rawSurfaceDepth = Math.max(ab.maxDepthWorld, ba.maxDepthWorld, grid.maxDepthWorld);
      const trueDepth = Math.min(minAabbOverlap, rawSurfaceDepth > 0 ? rawSurfaceDepth : (grid.volumeHits > 0 ? minAabbOverlap * 0.5 : 0));

      const isDeep =
        trueDepth > 0.055 &&
        (grid.volumeHits >= 3 || (totalHits >= 3 && (hitRatio >= 0.1 || trueDepth > 0.09)));
      const severity: 'touching' | 'minor' | 'severe' = isDeep
        ? 'severe'
        : trueDepth > 0.025 && (totalHits >= 2 || grid.volumeHits >= 1)
          ? 'minor'
          : 'touching';
      if (severity !== 'touching') {
        interpenetrations.push({
          partA: a.name,
          partB: b.name,
          overlapDepth: Number(trueDepth.toFixed(3)),
          severity
        });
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
  const severePairs = interpenetrations.filter((p) => p.severity === 'severe');
  if (severePairs.length > 0) {
    const pairSummary = severePairs
      .slice(0, 6)
      .map((p) => `${p.partA} <-> ${p.partB} (overlap=${p.overlapDepth}m)`)
      .join(', ');
    warnings.push(`Severe part interpenetration detected: ${pairSummary} — adjust part placement/clearance.`);
  }
  if (floatingParts.length > 0) {
    warnings.push(`Potentially floating part(s): ${floatingParts.slice(0, 5).join(', ')}`);
  }
  // Compute holistic Geometry Sophistication & Adaptive Poly-Target Detail Score (0..100)
  const curveFrac = parts.length > 0 ? curvedPartCount / parts.length : 0;
  const lowPolyFrac = parts.length > 0 ? lowPolyPrimCount / parts.length : 1;
  const matScore = Math.min(20, materialSignatures.size * 4);

  let detailScore: number;
  if (polyTarget === 'low_poly') {
    // Low-poly target: reward clean multi-part composition + intentional silhouette + varied materials
    // without penalizing crisp flat-shaded facets; still reject trivial < 120-tri 1-2 box spam.
    const lpTriScore = Math.min(35, Math.round((triangleTotal / 1_600) * 35));
    const lpPartScore = Math.min(35, Math.round((parts.length / 8) * 35));
    const lpArtScore = parts.length >= 4 && triangleTotal >= 180 ? 15 : triangleTotal >= 350 ? 15 : 0;
    const lpTrivialPenalty =
      triangleTotal < 120 || (parts.length <= 2 && rawBoxCount === parts.length && triangleTotal < 250) ? 45 : 0;
    const lpBloatPenalty = triangleTotal > 18_000 ? 15 : 0;
    detailScore = Math.max(0, Math.min(100, lpTriScore + lpPartScore + matScore + lpArtScore - lpTrivialPenalty - lpBloatPenalty));
  } else if (polyTarget === 'game_optimized') {
    // Game-optimized target: efficient 2.5k–22k tris, clean modular PBR parts, smooth normals & UV textures.
    const gTriScore = Math.min(30, Math.round((triangleTotal / 7_500) * 30));
    const gPartScore = Math.min(28, Math.round((parts.length / 16) * 28));
    const gCurveScore = Math.min(22, Math.round(curveFrac * 22));
    const gPenalty =
      (parts.length >= 2 && rawBoxCount === parts.length && triangleTotal < 400 ? 35 : 0) +
      (triangleTotal > 65_000 ? 12 : 0);
    detailScore = Math.max(0, Math.min(100, gTriScore + gPartScore + gCurveScore + matScore - gPenalty));
  } else {
    const triScore = Math.min(30, Math.round((triangleTotal / 20_000) * 30));
    const partScore = Math.min(25, Math.round((parts.length / 28) * 25));
    const curveScore = Math.min(25, Math.round(curveFrac * 25));
    const rawPenalty =
      (parts.length >= 2 && lowPolyFrac > 0.55 ? 25 : 0) +
      (parts.length >= 3 && curvedPartCount < 2 ? 22 : 0);
    const rawCap = parts.length >= 3 && curvedPartCount < 2 ? 54 : 100;
    detailScore = Math.max(0, Math.min(rawCap, triScore + partScore + curveScore + matScore - rawPenalty));
  }

  const qualityTier: 'blockout' | 'basic' | 'detailed' | 'production' =
    detailScore >= 78 ? 'production' : detailScore >= 58 ? 'detailed' : detailScore >= 34 ? 'basic' : 'blockout';

  if (polyTarget === 'low_poly') {
    if (triangleTotal < 120 || (parts.length <= 2 && rawBoxCount === parts.length && triangleTotal < 250)) {
      warnings.push(
        `LOW_DETAIL_TRIVIAL (score=${detailScore}/100, tris=${triangleTotal}): Even for low_poly, build a recognizable multi-part faceted silhouette (>= 120 tris, distinct parts, varied materials) instead of 1-2 bare boxes.`
      );
    } else if (triangleTotal > 18_000) {
      warnings.push(
        `POLY_BUDGET_WARNING: low_poly target selected but scene uses ${triangleTotal} tris (> 18,000). Reduce segment counts with studio.seg(n) or switch polyTarget to 'game_optimized'/'high_poly'.`
      );
    }
  } else if (polyTarget === 'game_optimized') {
    if (parts.length >= 2 && rawBoxCount >= Math.ceil(parts.length * 0.75) && triangleTotal < 800) {
      warnings.push(
        `LOW_DETAIL_PRIMITIVE_BLOCKOUT (score=${detailScore}/100, tier=${qualityTier}): game_optimized assets need clean beveled/sculpted game silhouettes instead of raw boxes.`
      );
    } else if (triangleTotal > 65_000) {
      warnings.push(
        `POLY_BUDGET_WARNING: game_optimized target exceeded 65,000 tris (${triangleTotal}). Use studio.seg(n) or lower subdivision for real-time 60fps performance.`
      );
    }
  } else {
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
  }
  if (parts.length >= 4 && materialSignatures.size <= 1) {
    warnings.push(
      'MONOTONE_MATERIALS: Scene uses only 1 material/color across 4+ parts. Assign varied PBR presets (car_paint, tinted_glass, chrome, tire_tread, metal, emissive, leather, wood) to create realism.'
    );
  }

  // Wheel-arch clearance & grounding check for vehicles
  const chassisItem = meshes.find((m) => m.name === 'car_chassis_body');
  const wheelItems = meshes.filter((m) => /wheel|tire/i.test(m.name));
  if (chassisItem && wheelItems.length > 0 && Math.abs(groundContactY) > 0.04) {
    warnings.push(`GROUND_CONTACT_OFFSET: model min Y is ${groundContactY.toFixed(3)}m instead of 0.0m.`);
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
    polyTarget,
    warnings
  };
}
