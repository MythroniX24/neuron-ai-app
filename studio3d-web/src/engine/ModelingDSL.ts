import * as THREE from 'three';
import { RoundedBoxGeometry } from 'three/examples/jsm/geometries/RoundedBoxGeometry.js';
import { NURBSSurface } from 'three/examples/jsm/curves/NURBSSurface.js';
import { mergeGeometries, mergeVertices, toCreasedNormals } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import { smoothMesh, repairMesh, type Mesh as FeralMesh } from '../vendor/feral-mesh/index';
import { toBufferGeometry } from '../vendor/feral-mesh/three/index';
import type { Vec3Tuple } from '../types/studio';

export function buildOpenUniformKnots(ctrlCount: number, degree: number): number[] {
  const knots: number[] = [];
  const span = Math.max(1, ctrlCount - degree);
  for (let i = 0; i <= degree; i++) knots.push(0);
  for (let j = 1; j < span; j++) knots.push(j / span);
  for (let i = 0; i <= degree; i++) knots.push(1);
  return knots;
}

export function ensureUvAttribute(geo: THREE.BufferGeometry): THREE.BufferGeometry {
  if (geo.getAttribute('uv')) return geo;
  const pos = geo.getAttribute('position');
  if (!pos) return geo;
  const uvs = new Float32Array(pos.count * 2);
  geo.computeBoundingBox();
  const bb = geo.boundingBox ?? new THREE.Box3();
  const sx = Math.max(1e-4, bb.max.x - bb.min.x);
  const sy = Math.max(1e-4, bb.max.y - bb.min.y);
  const sz = Math.max(1e-4, bb.max.z - bb.min.z);
  for (let i = 0; i < pos.count; i++) {
    const x = pos.getX(i);
    const y = pos.getY(i);
    const z = pos.getZ(i);
    uvs[i * 2] = (x - bb.min.x) / sx + (z - bb.min.z) / sz * 0.5;
    uvs[i * 2 + 1] = (y - bb.min.y) / sy;
  }
  geo.setAttribute('uv', new THREE.BufferAttribute(uvs, 2));
  return geo;
}

export function safeMergeGeometries(geos: THREE.BufferGeometry[], weldTol = 0): THREE.BufferGeometry {
  if (geos.length === 0) return new THREE.BufferGeometry();
  const normalized = geos.map((g) => {
    const nonIdx = g.index ? g.toNonIndexed() : g.clone();
    if (!nonIdx.getAttribute('normal')) nonIdx.computeVertexNormals();
    ensureUvAttribute(nonIdx);
    for (const key of Object.keys(nonIdx.attributes)) {
      if (key !== 'position' && key !== 'normal' && key !== 'uv') {
        nonIdx.deleteAttribute(key);
      }
    }
    return nonIdx;
  });
  const merged = mergeGeometries(normalized, false);
  normalized.forEach((n) => n.dispose());
  if (!merged) return geos[0].clone();
  if (weldTol > 0) {
    const welded = mergeVertices(merged, weldTol);
    merged.dispose();
    welded.computeVertexNormals();
    return welded;
  }
  merged.computeBoundingBox();
  merged.computeBoundingSphere();
  return merged;
}

export function flipGeometryWinding(geo: THREE.BufferGeometry): THREE.BufferGeometry {
  if (geo.index) {
    const idx = geo.index;
    for (let i = 0; i + 2 < idx.count; i += 3) {
      const b = idx.getX(i + 1);
      const c = idx.getX(i + 2);
      idx.setX(i + 1, c);
      idx.setX(i + 2, b);
    }
    idx.needsUpdate = true;
  } else {
    for (const attrName of ['position', 'normal', 'uv']) {
      const attr = geo.getAttribute(attrName);
      if (!attr) continue;
      const itemSize = attr.itemSize;
      for (let i = 0; i + 2 < attr.count; i += 3) {
        for (let k = 0; k < itemSize; k++) {
          const v1 = attr.array[(i + 1) * itemSize + k];
          const v2 = attr.array[(i + 2) * itemSize + k];
          (attr.array as Float32Array)[(i + 1) * itemSize + k] = v2;
          (attr.array as Float32Array)[(i + 2) * itemSize + k] = v1;
        }
      }
      attr.needsUpdate = true;
    }
  }
  geo.computeVertexNormals();
  return geo;
}

export function enforceOutwardWinding(geo: THREE.BufferGeometry): THREE.BufferGeometry {
  const pos = geo.getAttribute('position');
  if (!pos || pos.count < 3) return geo;
  const idx = geo.index;
  const triCount = idx ? Math.floor(idx.count / 3) : Math.floor(pos.count / 3);
  const a = new THREE.Vector3();
  const b = new THREE.Vector3();
  const c = new THREE.Vector3();
  const cross = new THREE.Vector3();
  let signedVol = 0;
  for (let t = 0; t < triCount; t++) {
    const i0 = idx ? idx.getX(t * 3) : t * 3;
    const i1 = idx ? idx.getX(t * 3 + 1) : t * 3 + 1;
    const i2 = idx ? idx.getX(t * 3 + 2) : t * 3 + 2;
    a.fromBufferAttribute(pos, i0);
    b.fromBufferAttribute(pos, i1);
    c.fromBufferAttribute(pos, i2);
    cross.crossVectors(b, c);
    signedVol += a.dot(cross) / 6;
  }
  if (signedVol < -1e-6) {
    flipGeometryWinding(geo);
  }
  return geo;
}

export function resamplePoints3D(pts: Vec3Tuple[], count: number, closed = false): THREE.Vector3[] {
  const vecs = pts.map(([x, y, z]) => new THREE.Vector3(x, y, z));
  if (vecs.length === 0) return [];
  if (vecs.length === 1) return Array.from({ length: count }, () => vecs[0].clone());
  if (vecs.length === 2) {
    return Array.from({ length: count }, (_, i) =>
      new THREE.Vector3().lerpVectors(vecs[0], vecs[1], count <= 1 ? 0 : i / (count - 1))
    );
  }
  const curve = new THREE.CatmullRomCurve3(vecs, closed, 'catmullrom', 0.45);
  const out: THREE.Vector3[] = [];
  for (let i = 0; i < count; i++) {
    const t = closed ? i / count : count <= 1 ? 0 : i / (count - 1);
    out.push(curve.getPoint(Math.min(1, Math.max(0, t))));
  }
  return out;
}

export function markSculptMethod(geo: THREE.BufferGeometry, method: string): THREE.BufferGeometry {
  geo.userData = { ...(geo.userData ?? {}), sculptMethod: method };
  return geo;
}

/**
 * Smart-Poly surface refinement: welds close seams, guarantees outward normals,
 * applies curvature-preserving crease splitting, and optionally bakes cavity AO.
 */
export function applySmartPoly(
  geo: THREE.BufferGeometry,
  opts: { creaseDeg?: number; weldTol?: number; aoIntensity?: number } = {}
): THREE.BufferGeometry {
  const srcMethod = geo.userData?.sculptMethod as string | undefined;
  const welded = opts.weldTol && opts.weldTol > 0 ? mergeVertices(geo, opts.weldTol) : geo.clone();
  enforceOutwardWinding(welded);
  ensureUvAttribute(welded);
  const creased = toCreasedNormals(welded, THREE.MathUtils.degToRad(opts.creaseDeg ?? 34));
  welded.dispose();
  if (opts.aoIntensity && opts.aoIntensity > 0) {
    bakeCavityAO(creased, opts.aoIntensity);
  }
  creased.computeBoundingBox();
  creased.computeBoundingSphere();
  return markSculptMethod(creased, srcMethod ?? 'smart_poly');
}

export function createRoundedBox(
  width = 1,
  height = 1,
  depth = 1,
  radius = 0.06,
  segments = 4
): THREE.BufferGeometry {
  const w = Math.max(1e-4, width);
  const h = Math.max(1e-4, height);
  const d = Math.max(1e-4, depth);
  const maxR = Math.min(w, h, d) * 0.46;
  const r = Math.max(0.001, Math.min(radius, maxR));
  const seg = Math.max(1, Math.min(8, Math.round(segments)));
  const geo = new RoundedBoxGeometry(w, h, d, seg, r);
  geo.computeBoundingBox();
  geo.computeBoundingSphere();
  return markSculptMethod(geo, 'beveled_solid');
}

export interface LoftOptions {
  resU?: number;
  resV?: number;
  degreeU?: number;
  degreeV?: number;
  closedLoop?: boolean;
  capEnds?: boolean;
  thickness?: number;
  mirrorX?: boolean;
  creaseAngleDeg?: number;
  weldTolerance?: number;
}

function addFanCap(
  positions: number[],
  uvs: number[],
  indices: number[],
  ringIndices: number[],
  reverse: boolean
) {
  if (ringIndices.length < 3) return;
  let cx = 0;
  let cy = 0;
  let cz = 0;
  for (const vi of ringIndices) {
    cx += positions[vi * 3];
    cy += positions[vi * 3 + 1];
    cz += positions[vi * 3 + 2];
  }
  cx /= ringIndices.length;
  cy /= ringIndices.length;
  cz /= ringIndices.length;
  const centerIdx = Math.floor(positions.length / 3);
  positions.push(cx, cy, cz);
  uvs.push(0.5, 0.5);

  for (let i = 0; i < ringIndices.length; i++) {
    const a = ringIndices[i];
    const b = ringIndices[(i + 1) % ringIndices.length];
    if (a === b) continue;
    if (reverse) indices.push(centerIdx, b, a);
    else indices.push(centerIdx, a, b);
  }
}

function buildSurfaceGridGeometry(
  grid: THREE.Vector3[][],
  opts: { capEnds?: boolean; closedLoop?: boolean; thickness?: number; creaseAngleDeg?: number }
): THREE.BufferGeometry {
  const rowsV = grid.length;
  const colsU = grid[0].length;
  const positions: number[] = [];
  const uvs: number[] = [];
  const indices: number[] = [];

  for (let v = 0; v < rowsV; v++) {
    for (let u = 0; u < colsU; u++) {
      const p = grid[v][u];
      positions.push(p.x, p.y, p.z);
      uvs.push(colsU > 1 ? u / (colsU - 1) : 0, rowsV > 1 ? v / (rowsV - 1) : 0);
    }
  }

  for (let v = 0; v < rowsV - 1; v++) {
    for (let u = 0; u < colsU - 1; u++) {
      const a = v * colsU + u;
      const b = v * colsU + (u + 1);
      const c = (v + 1) * colsU + (u + 1);
      const d = (v + 1) * colsU + u;
      indices.push(a, b, d);
      indices.push(b, c, d);
    }
    if (opts.closedLoop && colsU >= 3) {
      const a = v * colsU + (colsU - 1);
      const b = v * colsU;
      const c = (v + 1) * colsU;
      const d = (v + 1) * colsU + (colsU - 1);
      indices.push(a, b, d);
      indices.push(b, c, d);
    }
  }

  if (opts.capEnds && !opts.thickness) {
    const startRing = Array.from({ length: colsU }, (_, u) => u);
    const endRing = Array.from({ length: colsU }, (_, u) => (rowsV - 1) * colsU + u);
    addFanCap(positions, uvs, indices, startRing, true);
    addFanCap(positions, uvs, indices, endRing, false);
  }

  let geo = new THREE.BufferGeometry();
  geo.setAttribute('position', new THREE.Float32BufferAttribute(positions, 3));
  geo.setAttribute('uv', new THREE.Float32BufferAttribute(uvs, 2));
  geo.setIndex(indices);
  geo.computeVertexNormals();

  if (opts.thickness && opts.thickness > 1e-4) {
    geo = solidifyShellGeometry(grid, opts.thickness, Boolean(opts.closedLoop));
  } else if (opts.capEnds) {
    enforceOutwardWinding(geo);
  }

  const creaseRad = THREE.MathUtils.degToRad(opts.creaseAngleDeg ?? 44);
  const creased = toCreasedNormals(geo, creaseRad);
  geo.dispose();
  creased.computeBoundingBox();
  creased.computeBoundingSphere();
  return creased;
}

function solidifyShellGeometry(
  grid: THREE.Vector3[][],
  thickness: number,
  closedLoop: boolean
): THREE.BufferGeometry {
  const rowsV = grid.length;
  const colsU = grid[0].length;
  const outerGeo = new THREE.BufferGeometry();
  const basePos: number[] = [];
  const baseUv: number[] = [];
  const baseIdx: number[] = [];

  for (let v = 0; v < rowsV; v++) {
    for (let u = 0; u < colsU; u++) {
      const p = grid[v][u];
      basePos.push(p.x, p.y, p.z);
      baseUv.push(colsU > 1 ? u / (colsU - 1) : 0, rowsV > 1 ? v / (rowsV - 1) : 0);
    }
  }
  const uLimit = closedLoop ? colsU : colsU - 1;
  for (let v = 0; v < rowsV - 1; v++) {
    for (let u = 0; u < uLimit; u++) {
      const uNext = (u + 1) % colsU;
      const a = v * colsU + u;
      const b = v * colsU + uNext;
      const c = (v + 1) * colsU + uNext;
      const d = (v + 1) * colsU + u;
      baseIdx.push(a, b, d, b, c, d);
    }
  }
  outerGeo.setAttribute('position', new THREE.Float32BufferAttribute(basePos, 3));
  outerGeo.setAttribute('uv', new THREE.Float32BufferAttribute(baseUv, 2));
  outerGeo.setIndex(baseIdx);
  outerGeo.computeVertexNormals();

  const normAttr = outerGeo.getAttribute('normal');
  const vertCount = rowsV * colsU;
  const fullPos = new Float32Array(vertCount * 2 * 3);
  const fullUv = new Float32Array(vertCount * 2 * 2);
  for (let i = 0; i < vertCount; i++) {
    const x = basePos[i * 3];
    const y = basePos[i * 3 + 1];
    const z = basePos[i * 3 + 2];
    const nx = normAttr.getX(i);
    const ny = normAttr.getY(i);
    const nz = normAttr.getZ(i);
    fullPos[i * 3] = x;
    fullPos[i * 3 + 1] = y;
    fullPos[i * 3 + 2] = z;
    fullUv[i * 2] = baseUv[i * 2];
    fullUv[i * 2 + 1] = baseUv[i * 2 + 1];

    const j = vertCount + i;
    fullPos[j * 3] = x - nx * thickness;
    fullPos[j * 3 + 1] = y - ny * thickness;
    fullPos[j * 3 + 2] = z - nz * thickness;
    fullUv[j * 2] = baseUv[i * 2];
    fullUv[j * 2 + 1] = baseUv[i * 2 + 1];
  }
  outerGeo.dispose();

  const fullIdx: number[] = [...baseIdx];
  for (let t = 0; t + 2 < baseIdx.length; t += 3) {
    fullIdx.push(vertCount + baseIdx[t], vertCount + baseIdx[t + 2], vertCount + baseIdx[t + 1]);
  }
  const stitchEdge = (o0: number, o1: number) => {
    const i0 = vertCount + o0;
    const i1 = vertCount + o1;
    fullIdx.push(o0, i0, o1, o1, i0, i1);
  };
  for (let u = 0; u < uLimit; u++) {
    const uNext = (u + 1) % colsU;
    stitchEdge(u, uNext);
    stitchEdge((rowsV - 1) * colsU + uNext, (rowsV - 1) * colsU + u);
  }
  if (!closedLoop) {
    for (let v = 0; v < rowsV - 1; v++) {
      stitchEdge((v + 1) * colsU, v * colsU);
      stitchEdge(v * colsU + (colsU - 1), (v + 1) * colsU + (colsU - 1));
    }
  }

  const solid = new THREE.BufferGeometry();
  solid.setAttribute('position', new THREE.BufferAttribute(fullPos, 3));
  solid.setAttribute('uv', new THREE.BufferAttribute(fullUv, 2));
  solid.setIndex(fullIdx);
  solid.computeVertexNormals();
  enforceOutwardWinding(solid);
  return solid;
}

function assertArray(val: unknown, fnName: string, paramName: string): asserts val is unknown[] {
  if (!Array.isArray(val)) {
    throw new Error(`${fnName}: expected '${paramName}' to be an array, got ${val === null ? 'null' : typeof val}`);
  }
}

export function createNurbsLoft(sections: Vec3Tuple[][], opts: LoftOptions = {}): THREE.BufferGeometry {
  assertArray(sections, 'createNurbsLoft', 'sections');
  if (sections.length < 2) {
    return createRoundedBox(1, 0.5, 1, 0.08, 3);
  }
  sections.forEach((sec, idx) => assertArray(sec, 'createNurbsLoft', `sections[${idx}]`));
  const maxCols = Math.max(4, ...sections.map((s) => s.length));
  const resampled = sections.map((sec) => resamplePoints3D(sec, maxCols, Boolean(opts.closedLoop)));
  const numV = resampled.length;
  const numU = maxCols;
  const degU = Math.min(opts.degreeU ?? 3, numU - 1);
  const degV = Math.min(opts.degreeV ?? 3, numV - 1);

  const ctrl: THREE.Vector4[][] = Array.from({ length: numU }, (_, u) =>
    Array.from({ length: numV }, (__, v) => {
      const p = resampled[v][u];
      return new THREE.Vector4(p.x, p.y, p.z, 1);
    })
  );

  const knotsU = buildOpenUniformKnots(numU, degU);
  const knotsV = buildOpenUniformKnots(numV, degV);
  const surface = new NURBSSurface(degU, degV, knotsU, knotsV, ctrl);

  const resU = Math.max(10, Math.min(64, opts.resU ?? 28));
  const resV = Math.max(10, Math.min(64, opts.resV ?? 36));
  const grid: THREE.Vector3[][] = [];
  for (let iv = 0; iv <= resV; iv++) {
    const tv = iv / resV;
    const row: THREE.Vector3[] = [];
    for (let iu = 0; iu <= resU; iu++) {
      const tu = iu / resU;
      const pt = new THREE.Vector3();
      surface.getPoint(tu, tv, pt);
      row.push(pt);
    }
    grid.push(row);
  }

  let base = buildSurfaceGridGeometry(grid, opts);
  if (opts.mirrorX) {
    const mirrored = mirrorGeometryAcrossX(base);
    const merged = safeMergeGeometries([base, mirrored], opts.weldTolerance ?? 1e-4);
    base.dispose();
    mirrored.dispose();
    base = toCreasedNormals(merged, THREE.MathUtils.degToRad(opts.creaseAngleDeg ?? 44));
    merged.dispose();
  }
  return markSculptMethod(base, 'nurbs_loft');
}

export function createMultiLoft(sections: Vec3Tuple[][], opts: LoftOptions = {}): THREE.BufferGeometry {
  assertArray(sections, 'createMultiLoft', 'sections');
  if (sections.length < 2) return createRoundedBox(1, 0.5, 1, 0.08, 3);
  sections.forEach((sec, idx) => assertArray(sec, 'createMultiLoft', `sections[${idx}]`));
  const resU = Math.max(8, Math.min(64, opts.resU ?? 24));
  const resV = Math.max(6, Math.min(64, opts.resV ?? sections.length * 4));
  const loopResampled = sections.map((sec) => resamplePoints3D(sec, resU, Boolean(opts.closedLoop)));

  const grid: THREE.Vector3[][] = Array.from({ length: resV + 1 }, () =>
    Array.from({ length: resU }, () => new THREE.Vector3())
  );
  for (let u = 0; u < resU; u++) {
    const columnPts = loopResampled.map((sec) => sec[u]);
    const spineCurve = new THREE.CatmullRomCurve3(columnPts, false, 'catmullrom', 0.45);
    for (let iv = 0; iv <= resV; iv++) {
      grid[iv][u] = spineCurve.getPoint(iv / resV);
    }
  }

  let base = buildSurfaceGridGeometry(grid, opts);
  if (opts.mirrorX) {
    const mirrored = mirrorGeometryAcrossX(base);
    const merged = safeMergeGeometries([base, mirrored], opts.weldTolerance ?? 1e-4);
    base.dispose();
    mirrored.dispose();
    base = toCreasedNormals(merged, THREE.MathUtils.degToRad(opts.creaseAngleDeg ?? 44));
    merged.dispose();
  }
  return markSculptMethod(base, 'loft');
}

export function createCoonsPatch(
  topPts: Vec3Tuple[],
  bottomPts: Vec3Tuple[],
  leftPts: Vec3Tuple[],
  rightPts: Vec3Tuple[],
  opts: { resU?: number; resV?: number; thickness?: number; mirrorX?: boolean; creaseAngleDeg?: number } = {}
): THREE.BufferGeometry {
  assertArray(topPts, 'createCoonsPatch', 'topPts');
  assertArray(bottomPts, 'createCoonsPatch', 'bottomPts');
  assertArray(leftPts, 'createCoonsPatch', 'leftPts');
  assertArray(rightPts, 'createCoonsPatch', 'rightPts');
  const resU = Math.max(8, Math.min(48, opts.resU ?? 24));
  const resV = Math.max(8, Math.min(48, opts.resV ?? 24));

  const cTop = resamplePoints3D(topPts, resU + 1, false);
  const cBot = resamplePoints3D(bottomPts, resU + 1, false);
  const cLeft = resamplePoints3D(leftPts, resV + 1, false);
  const cRight = resamplePoints3D(rightPts, resV + 1, false);

  const c00 = cBot[0];
  const c10 = cBot[resU];
  const c01 = cTop[0];
  const c11 = cTop[resU];

  const grid: THREE.Vector3[][] = [];
  for (let iv = 0; iv <= resV; iv++) {
    const v = iv / resV;
    const row: THREE.Vector3[] = [];
    for (let iu = 0; iu <= resU; iu++) {
      const u = iu / resU;
      const lu = new THREE.Vector3().lerpVectors(cLeft[iv], cRight[iv], u);
      const lv = new THREE.Vector3().lerpVectors(cBot[iu], cTop[iu], v);
      const b0 = new THREE.Vector3().lerpVectors(c00, c10, u);
      const b1 = new THREE.Vector3().lerpVectors(c01, c11, u);
      const bil = new THREE.Vector3().lerpVectors(b0, b1, v);
      row.push(lu.add(lv).sub(bil));
    }
    grid.push(row);
  }

  const leftTouchesCenter =
    Boolean(opts.mirrorX) &&
    Math.abs(cLeft[0].x) < 1e-3 &&
    Math.abs(cLeft[resV].x) < 1e-3;

  if (leftTouchesCenter) {
    // Expand grid seamlessly across X=0 BEFORE solidifying so zero internal wall exists on the symmetry plane
    const symGrid = grid.map((row) => {
      const leftHalf = row
        .slice(1)
        .reverse()
        .map((p) => new THREE.Vector3(-p.x, p.y, p.z));
      return [...leftHalf, ...row];
    });
    const coonsSym = buildSurfaceGridGeometry(symGrid, {
      capEnds: false,
      closedLoop: false,
      thickness: opts.thickness ?? 0,
      creaseAngleDeg: opts.creaseAngleDeg ?? 46
    });
    return markSculptMethod(coonsSym, 'coons_patch');
  }

  let geo = buildSurfaceGridGeometry(grid, {
    capEnds: false,
    closedLoop: false,
    thickness: opts.thickness ?? 0,
    creaseAngleDeg: opts.creaseAngleDeg ?? 46
  });

  if (opts.mirrorX) {
    const mirrored = mirrorGeometryAcrossX(geo);
    const merged = safeMergeGeometries([geo, mirrored], 1e-4);
    geo.dispose();
    mirrored.dispose();
    geo = toCreasedNormals(merged, THREE.MathUtils.degToRad(opts.creaseAngleDeg ?? 46));
    merged.dispose();
  }
  return markSculptMethod(geo, 'coons_patch');
}

function buildCurveShape(
  pts: [number, number][],
  mode: 'polygon' | 'spline' | 'fillet',
  cornerRadius = 0.06
): THREE.Shape | THREE.Path {
  const shape = new THREE.Shape();
  if (pts.length < 3) return shape;

  if (mode === 'spline') {
    const vecs = pts.map(([x, y]) => new THREE.Vector2(x, y));
    shape.moveTo(vecs[0].x, vecs[0].y);
    shape.splineThru([...vecs.slice(1), vecs[0]]);
    return shape;
  }

  if (mode === 'fillet' && cornerRadius > 1e-4) {
    const n = pts.length;
    for (let i = 0; i < n; i++) {
      const pPrev = new THREE.Vector2(...pts[(i - 1 + n) % n]);
      const pCurr = new THREE.Vector2(...pts[i]);
      const pNext = new THREE.Vector2(...pts[(i + 1) % n]);
      const d1 = pCurr.distanceTo(pPrev);
      const d2 = pCurr.distanceTo(pNext);
      const r = Math.min(cornerRadius, d1 * 0.42, d2 * 0.42);
      const v1 = new THREE.Vector2().subVectors(pPrev, pCurr).normalize().multiplyScalar(r);
      const v2 = new THREE.Vector2().subVectors(pNext, pCurr).normalize().multiplyScalar(r);
      const enter = pCurr.clone().add(v1);
      const exit = pCurr.clone().add(v2);
      if (i === 0) shape.moveTo(enter.x, enter.y);
      else shape.lineTo(enter.x, enter.y);
      shape.quadraticCurveTo(pCurr.x, pCurr.y, exit.x, exit.y);
    }
    shape.closePath();
    return shape;
  }

  pts.forEach(([x, y], idx) => {
    if (idx === 0) shape.moveTo(x, y);
    else shape.lineTo(x, y);
  });
  shape.closePath();
  return shape;
}

export interface ExtrudeSplineOptions {
  depth?: number;
  curveMode?: 'polygon' | 'spline' | 'fillet';
  cornerRadius?: number;
  bevel?: boolean;
  bevelSize?: number;
  bevelThickness?: number;
  bevelSegments?: number;
  curveSegments?: number;
  steps?: number;
  centerZ?: boolean;
  holes?: Array<Array<[number, number]>>;
}

export function createExtrudeSpline(points2d: [number, number][], opts: ExtrudeSplineOptions = {}): THREE.BufferGeometry {
  assertArray(points2d, 'createExtrudeSpline', 'points2d');
  if (points2d.length < 3) return createRoundedBox(0.5, 0.5, 0.5, 0.05, 3);
  const mode = opts.curveMode ?? 'fillet';
  const shape = buildCurveShape(points2d, mode, opts.cornerRadius ?? 0.06) as THREE.Shape;
  if (opts.holes) {
    for (const h of opts.holes) {
      if (h.length >= 3) {
        const holePath = buildCurveShape(h, mode, opts.cornerRadius ?? 0.04);
        shape.holes.push(holePath);
      }
    }
  }
  const depth = opts.depth ?? 0.4;
  const bevelEnabled = opts.bevel ?? true;
  const geo = new THREE.ExtrudeGeometry(shape, {
    depth,
    steps: opts.steps ?? 1,
    curveSegments: opts.curveSegments ?? 12,
    bevelEnabled,
    bevelThickness: opts.bevelThickness ?? Math.min(0.04, depth * 0.2),
    bevelSize: opts.bevelSize ?? Math.min(0.04, depth * 0.2),
    bevelSegments: opts.bevelSegments ?? 3
  });
  if (opts.centerZ !== false) {
    geo.translate(0, 0, -depth * 0.5);
  }
  const creased = toCreasedNormals(geo, THREE.MathUtils.degToRad(42));
  geo.dispose();
  creased.computeBoundingBox();
  creased.computeBoundingSphere();
  return markSculptMethod(creased, 'spline_extrude');
}

export interface SweepOptions {
  segments?: number;
  closedPath?: boolean;
  capEnds?: boolean;
  scaleFn?: (t: number) => number | [number, number];
  creaseAngleDeg?: number;
}

export function createSweepGeometry(
  section2d: [number, number][],
  path3d: Vec3Tuple[],
  opts: SweepOptions = {}
): THREE.BufferGeometry {
  assertArray(section2d, 'createSweepGeometry', 'section2d');
  assertArray(path3d, 'createSweepGeometry', 'path3d');
  if (section2d.length < 3 || path3d.length < 2) {
    return createRoundedBox(0.2, 0.2, 0.8, 0.04, 3);
  }
  const curve = new THREE.CatmullRomCurve3(
    path3d.map(([x, y, z]) => new THREE.Vector3(x, y, z)),
    Boolean(opts.closedPath),
    'catmullrom',
    0.45
  );
  const segs = Math.max(12, Math.min(96, opts.segments ?? path3d.length * 8));
  const frames = curve.computeFrenetFrames(segs, Boolean(opts.closedPath));

  const grid: THREE.Vector3[][] = [];
  for (let i = 0; i <= segs; i++) {
    const t = i / segs;
    const center = curve.getPointAt(t);
    const n = frames.normals[i];
    const b = frames.binormals[i];
    const sRaw = opts.scaleFn ? opts.scaleFn(t) : 1;
    const sx = Array.isArray(sRaw) ? sRaw[0] : sRaw;
    const sy = Array.isArray(sRaw) ? sRaw[1] : sRaw;

    const ring = section2d.map(([px, py]) =>
      center.clone().addScaledVector(n, px * sx).addScaledVector(b, py * sy)
    );
    grid.push(ring);
  }

  return markSculptMethod(
    buildSurfaceGridGeometry(grid, {
      closedLoop: true,
      capEnds: opts.capEnds ?? !opts.closedPath,
      creaseAngleDeg: opts.creaseAngleDeg ?? 44
    }),
    'sweep'
  );
}

export function createSubdGeometry(
  vertices: Vec3Tuple[],
  faces: number[][],
  iterations = 2
): THREE.BufferGeometry {
  assertArray(vertices, 'createSubdGeometry', 'vertices');
  assertArray(faces, 'createSubdGeometry', 'faces');
  const fMesh: FeralMesh = {
    positions: vertices.map((v) => [v[0], v[1], v[2]]),
    faces: faces.map((f) => [...f]),
    faceUVs: faces.map((f) => f.map(() => 0)),
    uvs: [[0, 0]],
    faceMaterials: faces.map(() => 'lambert1'),
    smoothAngle: 45
  };
  const lvls = Math.max(1, Math.min(3, Math.round(iterations)));
  const smoothed = smoothMesh(fMesh, lvls);
  const repaired = repairMesh(smoothed, {});
  const geo = toBufferGeometry(repaired.mesh);
  ensureUvAttribute(geo);
  geo.computeVertexNormals();
  geo.computeBoundingBox();
  geo.computeBoundingSphere();
  return markSculptMethod(geo, 'subd');
}

export function createTaperedLathe(
  points2d: [number, number][],
  opts: { segments?: number; squash?: Vec3Tuple; splineSamples?: number } = {}
): THREE.BufferGeometry {
  assertArray(points2d, 'createTaperedLathe', 'points2d');
  if (points2d.length < 2) return markSculptMethod(new THREE.CylinderGeometry(0.4, 0.4, 1, 24), 'raw_primitive');
  const sampled =
    points2d.length >= 3
      ? new THREE.SplineCurve(points2d.map(([x, y]) => new THREE.Vector2(Math.max(0, x), y))).getPoints(
          opts.splineSamples ?? points2d.length * 4
        )
      : points2d.map(([x, y]) => new THREE.Vector2(Math.max(0, x), y));

  const safePts = sampled.map((p) => new THREE.Vector2(Math.max(0, p.x), p.y));
  const geo = new THREE.LatheGeometry(safePts, opts.segments ?? 36);
  if (opts.squash) {
    geo.scale(opts.squash[0], opts.squash[1], opts.squash[2]);
  }
  geo.computeVertexNormals();
  geo.computeBoundingBox();
  geo.computeBoundingSphere();
  return markSculptMethod(geo, 'lathe');
}

export function mirrorGeometryAcrossX(geo: THREE.BufferGeometry): THREE.BufferGeometry {
  const cloned = geo.clone();
  const pos = cloned.getAttribute('position');
  if (pos) {
    for (let i = 0; i < pos.count; i++) {
      pos.setX(i, -pos.getX(i));
    }
    pos.needsUpdate = true;
  }
  return flipGeometryWinding(cloned);
}

export function mirrorObjectX(source: THREE.Object3D): THREE.Object3D {
  const clone = source.clone();
  clone.name = `${source.name || 'part'}_mirrorX`;
  clone.position.x = -clone.position.x;
  clone.rotation.y = -clone.rotation.y;
  clone.rotation.z = -clone.rotation.z;

  clone.traverse((obj) => {
    const m = obj as THREE.Mesh;
    if (m.isMesh && m.geometry) {
      if (obj !== clone) {
        obj.position.x = -obj.position.x;
        obj.rotation.y = -obj.rotation.y;
        obj.rotation.z = -obj.rotation.z;
      }
      const mirroredGeo = mirrorGeometryAcrossX(m.geometry);
      m.geometry = mirroredGeo;
    }
  });
  clone.updateMatrixWorld(true);
  return clone;
}

export function unwrapObject3D(
  target: THREE.Object3D | { group?: THREE.Object3D } | null | undefined
): THREE.Object3D | null {
  if (!target) return null;
  if ((target as THREE.Object3D).isObject3D) return target as THREE.Object3D;
  const wrapped = (target as { group?: THREE.Object3D }).group;
  return wrapped && wrapped.isObject3D ? wrapped : null;
}

export function seatObjectOnGround(
  objOrWrapper: THREE.Object3D | { group?: THREE.Object3D },
  groundY = 0
) {
  const obj = unwrapObject3D(objOrWrapper);
  if (!obj) return;
  obj.updateMatrixWorld(true);
  const box = new THREE.Box3().setFromObject(obj);
  if (!box.isEmpty()) {
    obj.position.y += groundY - box.min.y;
    obj.updateMatrixWorld(true);
  }
}

export function radialArrayObject(
  source: THREE.Object3D,
  count: number,
  radius = 0,
  axis: 'x' | 'y' | 'z' = 'y',
  faceOutward = true
): THREE.Group {
  const group = new THREE.Group();
  group.name = `${source.name || 'array'}_radial`;
  const n = Math.max(1, Math.min(128, Math.round(count)));
  for (let i = 0; i < n; i++) {
    const angle = (i / n) * Math.PI * 2;
    const item = i === 0 ? source : source.clone();
    if (axis === 'y') {
      item.position.set(Math.sin(angle) * radius, 0, Math.cos(angle) * radius);
      if (faceOutward) item.rotation.y = angle;
    } else if (axis === 'z') {
      item.position.set(Math.cos(angle) * radius, Math.sin(angle) * radius, 0);
      if (faceOutward) item.rotation.z = angle;
    } else {
      item.position.set(0, Math.cos(angle) * radius, Math.sin(angle) * radius);
      if (faceOutward) item.rotation.x = angle;
    }
    group.add(item);
  }
  return group;
}

export function linearArrayObject(source: THREE.Object3D, count: number, step: Vec3Tuple): THREE.Group {
  const group = new THREE.Group();
  group.name = `${source.name || 'array'}_linear`;
  const n = Math.max(1, Math.min(128, Math.round(count)));
  for (let i = 0; i < n; i++) {
    const item = i === 0 ? source : source.clone();
    item.position.set(step[0] * i, step[1] * i, step[2] * i);
    group.add(item);
  }
  return group;
}

/**
 * Computes fast vertex ambient occlusion / cavity darkening along concave creases
 * and underside geometry so shut-lines, louvers, wheel wells & folds gain depth.
 */
export function bakeCavityAO(geo: THREE.BufferGeometry, intensity = 0.42): THREE.BufferGeometry {
  const pos = geo.getAttribute('position');
  if (!pos || pos.count < 3) return geo;
  if (!geo.getAttribute('normal')) geo.computeVertexNormals();
  const norm = geo.getAttribute('normal');
  geo.computeBoundingBox();
  const bb = geo.boundingBox ?? new THREE.Box3();
  const hSpan = Math.max(1e-3, bb.max.y - bb.min.y);

  const colors = new Float32Array(pos.count * 3);
  const existing = geo.getAttribute('color');
  for (let i = 0; i < pos.count; i++) {
    const ny = norm ? norm.getY(i) : 0;
    const hFrac = Math.min(1, Math.max(0, (pos.getY(i) - bb.min.y) / hSpan));
    const groundOcclusion = ny < 0 ? Math.min(1, 0.72 + ny * 0.25) : 1.0;
    const heightOcclusion = 0.8 + hFrac * 0.2;
    const ao = 1.0 - intensity * (1.0 - groundOcclusion * heightOcclusion);
    if (existing) {
      colors[i * 3] = existing.getX(i) * ao;
      colors[i * 3 + 1] = existing.getY(i) * ao;
      colors[i * 3 + 2] = existing.getZ(i) * ao;
    } else {
      colors[i * 3] = ao;
      colors[i * 3 + 1] = ao;
      colors[i * 3 + 2] = ao;
    }
  }
  geo.setAttribute('color', new THREE.BufferAttribute(colors, 3));
  return geo;
}
