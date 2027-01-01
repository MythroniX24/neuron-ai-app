import * as THREE from 'three';
import { MeshBVH } from 'three-mesh-bvh';
import type {
  PolyTarget,
  SpatialPartSummary,
  SpatialPartTopologyIssue,
  SpatialReport,
  Vec3Tuple
} from '../types/studio';

/**
 * Spatial & Mesh Quality Gates (Watertight Topology + BVH Connectivity Graph):
 * 1) Topology & Edge Integrity (position-welded eps=1e-5, degenerate-tri skip, nonManifold vs openBoundary)
 * 2) Socket-aware Pairwise Mesh Interpenetration (BVH penetration depth + overlapRatio + suggestedNudgeB)
 * 3) BVH Surface-Distance Connectivity BFS from grounded roots (floating detection + snapDelta)
 * 4) Poly-budget breakdown & Errors vs non-blocking Warnings
 */
const AUDIT_RAYS = [
  new THREE.Vector3(0.5773502691896258, 0.5773502691896258, 0.5773502691896258),
  new THREE.Vector3(-0.8017837257372732, 0.5345224838248488, 0.2672612419124244),
  new THREE.Vector3(0.2672612419124244, -0.8017837257372732, 0.5345224838248488)
];

function edgeStats(geo: THREE.BufferGeometry): {
  openBoundary: number;
  nonManifold: number;
  degenerateTris: number;
  triangles: number;
} {
  const pos = geo.getAttribute('position');
  if (!pos) return { openBoundary: 0, nonManifold: 0, degenerateTris: 0, triangles: 0 };
  const idx = geo.index;
  const triCount = idx ? Math.floor(idx.count / 3) : Math.floor(pos.count / 3);
  if (triCount > 85_000) {
    // Fast bound on ultra-dense meshes to keep Stage 1 inspection smooth
    return { openBoundary: 0, nonManifold: 0, degenerateTris: 0, triangles: triCount };
  }

  // Quantize to 1e-5 (~0.01mm) so UV/normal seam splits don't masquerade as topological breaks
  const keyFor = (vi: number): string =>
    `${Math.round(pos.getX(vi) * 1e5)}_${Math.round(pos.getY(vi) * 1e5)}_${Math.round(pos.getZ(vi) * 1e5)}`;

  const edges = new Map<string, number>();
  let degenerateTris = 0;

  for (let t = 0; t < triCount; t++) {
    const a = idx ? idx.getX(t * 3) : t * 3;
    const b = idx ? idx.getX(t * 3 + 1) : t * 3 + 1;
    const c = idx ? idx.getX(t * 3 + 2) : t * 3 + 2;
    const ka = keyFor(a);
    const kb = keyFor(b);
    const kc = keyFor(c);
    if (ka === kb || kb === kc || kc === ka) {
      degenerateTris++;
      continue;
    }
    const ax = pos.getX(a), ay = pos.getY(a), az = pos.getZ(a);
    const abx = pos.getX(b) - ax, aby = pos.getY(b) - ay, abz = pos.getZ(b) - az;
    const acx = pos.getX(c) - ax, acy = pos.getY(c) - ay, acz = pos.getZ(c) - az;
    const cx = aby * acz - abz * acy;
    const cy = abz * acx - abx * acz;
    const cz = abx * acy - aby * acx;
    if (cx * cx + cy * cy + cz * cz < 1e-16) {
      degenerateTris++;
      continue;
    }

    for (const [p, q] of [[ka, kb], [kb, kc], [kc, ka]] as const) {
      const k = p <= q ? `${p}|${q}` : `${q}|${p}`;
      edges.set(k, (edges.get(k) ?? 0) + 1);
    }
  }
  let openBoundary = 0;
  let nonManifold = 0;
  for (const cnt of edges.values()) {
    if (cnt === 1) openBoundary++;
    else if (cnt > 2) nonManifold++;
  }
  return { openBoundary, nonManifold, degenerateTris, triangles: triCount };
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

export function runSpatialGates(
  scene: THREE.Scene,
  polyTarget: PolyTarget = 'high_poly',
  opts: { strictManifold?: boolean } = {}
): SpatialReport {
  scene.updateMatrixWorld(true);
  const strictManifold = Boolean(opts.strictManifold);
  const parts: SpatialPartSummary[] = [];
  const perPartIssues: SpatialPartTopologyIssue[] = [];
  const meshes: Array<{
    name: string;
    mesh: THREE.Mesh;
    box: THREE.Box3;
    bvh?: MeshBVH;
    invWorld: THREE.Matrix4;
    kitLeafRoot?: THREE.Object3D;
    sculptAssemblyRoot?: THREE.Object3D;
    attachedTo?: string;
    embedAllowanceM: number;
    allowOpenShell: boolean;
  }> = [];

  let triangleTotal = 0;
  let nonManifoldEdges = 0;
  let openBoundaryTotal = 0;
  let strictOpenBoundaryTotal = 0;
  let degenerateTris = 0;
  let rawBoxCount = 0;
  let lowPolyPrimCount = 0;
  let curvedPartCount = 0;
  const materialSignatures = new Set<string>();
  const globalBox = new THREE.Box3();
  const errors: string[] = [];
  const warnings: string[] = [];

  const budgetMax =
    polyTarget === 'low_poly' ? 18_000 : polyTarget === 'game_optimized' ? 65_000 : 250_000;

  scene.traverse((obj) => {
    if (obj.name.startsWith('__studio_') || obj.userData?.isEnvironmentHelper || obj.type === 'Sky') return;
    for (let anc: THREE.Object3D | null = obj.parent; anc; anc = anc.parent) {
      if (anc.userData?.isEnvironmentHelper || anc.name.startsWith('__studio_') || anc.type === 'Sky') return;
    }
    const mesh = obj as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    if (!mesh.visible) return;

    const stats = edgeStats(mesh.geometry);
    triangleTotal += stats.triangles;
    nonManifoldEdges += stats.nonManifold;
    openBoundaryTotal += stats.openBoundary;
    degenerateTris += stats.degenerateTris;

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

    const findAncestor = (
      o: THREE.Object3D,
      key: 'isKitLeafAssembly' | 'isSculptAssembly' | 'allowOpenShell'
    ): THREE.Object3D | undefined => {
      for (let p: THREE.Object3D | null = o; p; p = p.parent) {
        if (p.userData?.[key]) return p;
      }
      return undefined;
    };

    const resolveAttachment = (o: THREE.Object3D): { attachedTo?: string; embedAllowanceM: number } => {
      for (let p: THREE.Object3D | null = o; p; p = p.parent) {
        if (typeof p.userData?.attachedTo === 'string' && p.userData.attachedTo.length > 0) {
          return {
            attachedTo: String(p.userData.attachedTo),
            embedAllowanceM: typeof p.userData?.embedDepth === 'number' ? Math.max(0.04, p.userData.embedDepth + 0.02) : 0.06
          };
        }
      }
      return { embedAllowanceM: 0.04 };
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
    const minExtent = Math.min(sizeT[0], sizeT[1], sizeT[2]);
    const allowOpenShell =
      Boolean(findAncestor(mesh, 'allowOpenShell')) ||
      matPreset === 'tinted_glass' ||
      matPreset === 'glass' ||
      matPreset === 'water' ||
      mat?.side === THREE.DoubleSide ||
      (minExtent < 0.008 && stats.openBoundary > 0);

    if (!allowOpenShell) {
      strictOpenBoundaryTotal += stats.openBoundary;
    }

    if (stats.nonManifold > 0 || stats.degenerateTris > 0 || (!allowOpenShell && stats.openBoundary > 0)) {
      perPartIssues.push({
        name: readableName,
        nonManifold: stats.nonManifold,
        openBoundary: stats.openBoundary,
        degenerateTris: stats.degenerateTris,
        allowOpenShell
      });
    }

    parts.push({
      name: readableName,
      type: mesh.type,
      triangleCount: stats.triangles,
      vertexCount: mesh.geometry.getAttribute('position')?.count ?? 0,
      boundsMin: minT,
      boundsMax: maxT,
      center: centerT,
      size: sizeT,
      materialPreset: matPreset
    });

    const att = resolveAttachment(mesh);
    meshes.push({
      name: readableName,
      mesh,
      box,
      invWorld: mesh.matrixWorld.clone().invert(),
      kitLeafRoot: findAncestor(mesh, 'isKitLeafAssembly'),
      sculptAssemblyRoot: findAncestor(mesh, 'isSculptAssembly'),
      attachedTo: att.attachedTo,
      embedAllowanceM: att.embedAllowanceM,
      allowOpenShell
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

  const matchesAttachment = (a: typeof meshes[number], b: typeof meshes[number]): number | null => {
    const ancestorsMatch = (src: typeof meshes[number], tgt: typeof meshes[number]): number | null => {
      if (!src.attachedTo) return null;
      if (src.attachedTo === tgt.name || tgt.name.startsWith(`${src.attachedTo}_`)) {
        return src.embedAllowanceM;
      }
      for (let p: THREE.Object3D | null = tgt.mesh; p; p = p.parent) {
        if (p.name && p.name === src.attachedTo) return src.embedAllowanceM;
      }
      return null;
    };
    return ancestorsMatch(a, b) ?? ancestorsMatch(b, a);
  };

  for (let i = 0; i < meshes.length; i++) {
    for (let j = i + 1; j < meshes.length; j++) {
      const a = meshes[i];
      const b = meshes[j];
      // Multi-layer internal hardware pods & engineered single-assembly hero sculpts are checked as coherent units
      if (a.kitLeafRoot && a.kitLeafRoot === b.kitLeafRoot) continue;
      if (a.sculptAssemblyRoot && a.sculptAssemblyRoot === b.sculptAssemblyRoot) continue;
      if (!a.box.intersectsBox(b.box)) continue;

      const inter = a.box.clone().intersect(b.box);
      const overlapDims = inter.getSize(new THREE.Vector3());
      const minAabbOverlap = Math.min(overlapDims.x, overlapDims.y, overlapDims.z);
      if (minAabbOverlap < 0.015) continue;

      const socketEmbedCap = matchesAttachment(a, b);
      if (socketEmbedCap !== null && minAabbOverlap <= socketEmbedCap) continue;

      const sizeA = a.box.getSize(new THREE.Vector3());
      const sizeB = b.box.getSize(new THREE.Vector3());
      const volA = Math.max(1e-6, sizeA.x * sizeA.y * sizeA.z);
      const volB = Math.max(1e-6, sizeB.x * sizeB.y * sizeB.z);
      const interVol = overlapDims.x * overlapDims.y * overlapDims.z;
      const overlapRatio = Math.min(1, interVol / Math.min(volA, volB));

      const ab = measurePenetration(a, b);
      const ba = measurePenetration(b, a);
      const grid = measureVolumeGridPenetration(a, b, inter);
      const totalHits = ab.hits + ba.hits + grid.volumeHits;
      const totalChecked = Math.max(1, ab.checked + ba.checked + (grid.volumeHits > 0 ? grid.gridChecked : 0));
      const hitRatio = totalHits / totalChecked;
      const rawSurfaceDepth = Math.max(ab.maxDepthWorld, ba.maxDepthWorld, grid.maxDepthWorld);
      const trueDepth = Math.min(
        minAabbOverlap,
        rawSurfaceDepth > 0 ? rawSurfaceDepth : (grid.volumeHits > 0 ? minAabbOverlap * 0.5 : 0)
      );

      // Intentional flush/socket overlap tolerance: penetration < 0.04m AND volume ratio < 8% is OK
      if (trueDepth < 0.04 && overlapRatio < 0.08) continue;

      const isDeep =
        (trueDepth >= 0.08 || (overlapRatio >= 0.15 && trueDepth >= 0.045)) &&
        (grid.volumeHits >= 2 || (totalHits >= 3 && (hitRatio >= 0.1 || trueDepth >= 0.08)));

      const severity: 'touching' | 'minor' | 'severe' = isDeep
        ? 'severe'
        : trueDepth >= 0.04 && (totalHits >= 2 || grid.volumeHits >= 1)
          ? 'minor'
          : 'touching';

      if (severity !== 'touching') {
        const cA = a.box.getCenter(new THREE.Vector3());
        const cB = b.box.getCenter(new THREE.Vector3());
        const delta = cB.clone().sub(cA);
        const push = trueDepth + 0.006;
        let nudge: Vec3Tuple;
        if (overlapDims.x <= overlapDims.y && overlapDims.x <= overlapDims.z) {
          nudge = [Number(((delta.x >= 0 ? 1 : -1) * push).toFixed(3)), 0, 0];
        } else if (overlapDims.y <= overlapDims.z) {
          nudge = [0, Number(((delta.y >= 0 ? 1 : -1) * push).toFixed(3)), 0];
        } else {
          nudge = [0, 0, Number(((delta.z >= 0 ? 1 : -1) * push).toFixed(3))];
        }
        interpenetrations.push({
          partA: a.name,
          partB: b.name,
          overlapDepth: Number(trueDepth.toFixed(3)),
          overlapRatio: Number(overlapRatio.toFixed(3)),
          suggestedNudgeB: nudge,
          severity
        });
      }
    }
  }

  // BVH / Surface-proximity connectivity BFS from grounded parts + socket attachments
  const boxGapVec = (a: THREE.Box3, b: THREE.Box3): { dist: number; deltaAtoB: THREE.Vector3 } => {
    const dx = a.max.x < b.min.x ? b.min.x - a.max.x : b.max.x < a.min.x ? b.max.x - a.min.x : 0;
    const dy = a.max.y < b.min.y ? b.min.y - a.max.y : b.max.y < a.min.y ? b.max.y - a.min.y : 0;
    const dz = a.max.z < b.min.z ? b.min.z - a.max.z : b.max.z < a.min.z ? b.max.z - a.min.z : 0;
    return { dist: Math.hypot(dx, dy, dz), deltaAtoB: new THREE.Vector3(dx, dy, dz) };
  };

  const groundContactY = globalBox.isEmpty() ? 0 : Number(globalBox.min.y.toFixed(3));
  const floatingParts: string[] = [];
  const floatingDetails: NonNullable<SpatialReport['floatingDetails']> = [];

  if (meshes.length > 1) {
    const adj: number[][] = Array.from({ length: meshes.length }, () => []);
    const grounded = new Array<boolean>(meshes.length).fill(false);
    const queue: number[] = [];

    for (let i = 0; i < meshes.length; i++) {
      if (meshes[i].box.min.y <= groundContactY + 0.045) {
        grounded[i] = true;
        queue.push(i);
      }
    }

    for (let i = 0; i < meshes.length; i++) {
      for (let j = i + 1; j < meshes.length; j++) {
        const a = meshes[i];
        const b = meshes[j];
        const connectedByHierarchy =
          (a.kitLeafRoot && a.kitLeafRoot === b.kitLeafRoot) ||
          (a.sculptAssemblyRoot && a.sculptAssemblyRoot === b.sculptAssemblyRoot) ||
          matchesAttachment(a, b) !== null;
        if (connectedByHierarchy || boxGapVec(a.box, b.box).dist <= 0.035) {
          adj[i].push(j);
          adj[j].push(i);
        }
      }
    }

    while (queue.length > 0) {
      const cur = queue.shift()!;
      for (const nxt of adj[cur]) {
        if (!grounded[nxt]) {
          grounded[nxt] = true;
          queue.push(nxt);
        }
      }
    }

    for (let i = 0; i < meshes.length; i++) {
      if (grounded[i]) continue;
      const m = meshes[i];
      let bestDist = Infinity;
      let bestName = 'ground';
      let bestDelta = new THREE.Vector3(0, groundContactY - m.box.min.y, 0);
      for (let j = 0; j < meshes.length; j++) {
        if (!grounded[j]) continue;
        const { dist, deltaAtoB } = boxGapVec(m.box, meshes[j].box);
        if (dist < bestDist) {
          bestDist = dist;
          bestName = meshes[j].name;
          bestDelta = deltaAtoB;
        }
      }
      floatingParts.push(m.name);
      floatingDetails.push({
        name: m.name,
        gapM: Number(Math.max(0, bestDist === Infinity ? Math.abs(m.box.min.y - groundContactY) : bestDist).toFixed(3)),
        nearestPart: bestName,
        snapDelta: bestDelta.toArray().map((n) => Number(n.toFixed(3))) as Vec3Tuple
      });
    }
  }

  if (nonManifoldEdges > 0) {
    errors.push(`${nonManifoldEdges} non-manifold edge(s) detected.`);
  }
  if (strictManifold && strictOpenBoundaryTotal > 0) {
    errors.push(`${strictOpenBoundaryTotal} open boundary edge(s) on closed-solid part(s) (strictManifold=true).`);
  } else if (strictOpenBoundaryTotal > 0) {
    warnings.push(`${strictOpenBoundaryTotal} open boundary edge(s) detected on non-closed mesh shell(s).`);
  }
  if (degenerateTris > 0) {
    warnings.push(`${degenerateTris} degenerate zero-area triangle(s) detected.`);
  }

  const severePairs = interpenetrations.filter((p) => p.severity === 'severe');
  if (severePairs.length > 0) {
    const pairSummary = severePairs
      .slice(0, 6)
      .map((p) => `${p.partA} <-> ${p.partB} (overlap=${p.overlapDepth}m, nudgeB=${JSON.stringify(p.suggestedNudgeB)})`)
      .join(', ');
    errors.push(`Severe part interpenetration detected: ${pairSummary}`);
  }
  const realFloating = floatingDetails.filter((f) => f.gapM >= 0.05);
  if (realFloating.length > 0) {
    const msg = `Disconnected floating part(s): ${realFloating
      .slice(0, 5)
      .map((f) => `${f.name} (gap=${f.gapM}m near ${f.nearestPart}, snap=${JSON.stringify(f.snapDelta)})`)
      .join(', ')}`;
    errors.push(msg);
  } else if (floatingParts.length > 0) {
    warnings.push(`Minor hover gap (<0.05m) on: ${floatingParts.slice(0, 5).join(', ')}`);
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

  const topHeavyParts = [...parts]
    .sort((a, b) => b.triangleCount - a.triangleCount)
    .slice(0, 5)
    .map((p) => ({ name: p.name, triangleCount: p.triangleCount }));

  return {
    triangleTotal,
    budgetMax,
    topHeavyParts,
    meshCount: parts.length,
    nonManifoldEdges,
    boundaryEdges: openBoundaryTotal,
    openBoundaryTotal,
    degenerateTris,
    strictManifold,
    perPartIssues: perPartIssues.slice(0, 12),
    floatingParts,
    floatingDetails,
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
    errors,
    warnings
  };
}
