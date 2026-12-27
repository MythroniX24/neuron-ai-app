import { triangulatePolygon, type Mesh } from "./mesh.js";
import { topology } from "./topology.js";
import type { V3 } from "./vec.js";

/**
 * Everything about drawing a face list that depends on topology only.
 * Position changes reuse the plan and just refill buffers.
 */
export interface RenderPlan {
  faces: number[][];
  faceUVs: number[][];
  faceMaterials: string[];
  /** Positions the triangulation was chosen for. */
  positions: unknown;
  triangleCount: number;
  /** Per triangle corner: vertex index, face index, face corner slot. */
  cornerVertex: Int32Array;
  cornerUV: Int32Array;
  triangleFace: Int32Array;
  /** Triangles sorted by material, with draw groups. */
  groups: Array<{ material: string; start: number; count: number }>;
  edgeA: Int32Array;
  edgeB: Int32Array;
}

const planCache = new WeakMap<number[][], RenderPlan>();

/**
 * Triangulation depends on positions (quad diagonals, concave n-gons). After a
 * committed edit, re-triangulate and drop the cached plan if any face changed.
 */
export function planStale(mesh: Pick<Mesh, "faces" | "faceUVs" | "faceMaterials" | "positions">): boolean {
  const plan = planCache.get(mesh.faces);
  if (!plan || plan.positions === mesh.positions) return false;
  const fresh = buildPlan(mesh);
  const same = fresh.cornerVertex.length === plan.cornerVertex.length && fresh.cornerVertex.every((v, i) => v === plan.cornerVertex[i]);
  if (same) { plan.positions = mesh.positions; return false; }
  planCache.set(mesh.faces, fresh);
  return true;
}

export function renderPlan(mesh: Pick<Mesh, "faces" | "faceUVs" | "faceMaterials" | "positions">): RenderPlan {
  const plan = planCache.get(mesh.faces);
  if (plan && plan.faceUVs === mesh.faceUVs && plan.faceMaterials === mesh.faceMaterials) return plan;
  const fresh = buildPlan(mesh);
  planCache.set(mesh.faces, fresh);
  return fresh;
}

function buildPlan(mesh: Pick<Mesh, "faces" | "faceUVs" | "faceMaterials" | "positions">): RenderPlan {
  const byMaterial = new Map<string, number[][]>();
  for (let f = 0; f < mesh.faces.length; f++) {
    const face = mesh.faces[f];
    const tris = triangulatePolygon(face.map((v) => mesh.positions[v] ?? [0, 0, 0]));
    const material = mesh.faceMaterials[f] ?? "lambert1";
    let list = byMaterial.get(material);
    if (!list) { list = []; byMaterial.set(material, list); }
    for (const t of tris) list.push([f, t[0], t[1], t[2]]);
  }
  let triangleCount = 0;
  for (const list of byMaterial.values()) triangleCount += list.length;
  const cornerVertex = new Int32Array(triangleCount * 3), cornerUV = new Int32Array(triangleCount * 3), triangleFace = new Int32Array(triangleCount);
  const groups: RenderPlan["groups"] = [];
  let t = 0;
  for (const [material, list] of byMaterial) {
    groups.push({ material, start: t * 3, count: list.length * 3 });
    for (const [f, a, b, c] of list) {
      const face = mesh.faces[f], uv = mesh.faceUVs[f];
      triangleFace[t] = f;
      cornerVertex[t * 3] = face[a]; cornerVertex[t * 3 + 1] = face[b]; cornerVertex[t * 3 + 2] = face[c];
      cornerUV[t * 3] = uv?.[a] ?? 0; cornerUV[t * 3 + 1] = uv?.[b] ?? 0; cornerUV[t * 3 + 2] = uv?.[c] ?? 0;
      t++;
    }
  }
  const topo = topology(mesh);
  return { faces: mesh.faces, faceUVs: mesh.faceUVs, faceMaterials: mesh.faceMaterials, positions: mesh.positions, triangleCount, cornerVertex, cornerUV, triangleFace, groups, edgeA: topo.edgeA, edgeB: topo.edgeB };
}

/** Area-weighted face normals (unnormalized) for every face. */
export function faceNormalVectors(faces: number[][], positions: V3[]): Float32Array {
  return faceNormalsFlat(faces, flattenPositions(positions));
}

export function flattenPositions(positions: V3[]): Float64Array {
  const flat = new Float64Array(positions.length * 3);
  for (let i = 0; i < positions.length; i++) {
    const p = positions[i];
    if (!p) continue;
    flat[i * 3] = p[0]; flat[i * 3 + 1] = p[1]; flat[i * 3 + 2] = p[2];
  }
  return flat;
}

function faceNormalsFlat(faces: number[][], p: Float64Array): Float32Array {
  const out = new Float32Array(faces.length * 3);
  for (let f = 0; f < faces.length; f++) {
    const face = faces[f], n = face.length;
    let x = 0, y = 0, z = 0;
    for (let i = 0; i < n; i++) {
      const a = face[i] * 3, b = face[i + 1 === n ? 0 : i + 1] * 3;
      const ay = p[a + 1], az = p[a + 2], ax = p[a], by = p[b + 1], bz = p[b + 2], bx = p[b];
      x += (ay - by) * (az + bz);
      y += (az - bz) * (ax + bx);
      z += (ax - bx) * (ay + by);
    }
    out[f * 3] = x; out[f * 3 + 1] = y; out[f * 3 + 2] = z;
  }
  return out;
}

/**
 * Fill position/normal/uv buffers. Normals are smoothed across faces whose
 * dihedral angle is below smoothAngle (Maya soft/hard edge display).
 * Pass `uv = null` to skip UVs when only positions changed.
 */
export function fillSurface(plan: RenderPlan, mesh: Pick<Mesh, "faces" | "positions" | "uvs" | "smoothAngle" | "edgeSmooth">, position: Float32Array, normal: Float32Array, uv: Float32Array | null, vertexFaces: number[][]) {
  const flat = flattenPositions(mesh.positions);
  const vertexCount = mesh.positions.length;
  const fn = faceNormalsFlat(mesh.faces, flat);
  const faceCount = mesh.faces.length;
  const unit = new Float32Array(faceCount * 3);
  for (let f = 0; f < faceCount; f++) {
    const x = fn[f * 3], y = fn[f * 3 + 1], z = fn[f * 3 + 2], l = Math.hypot(x, y, z) || 1;
    unit[f * 3] = x / l; unit[f * 3 + 1] = y / l; unit[f * 3 + 2] = z / l;
  }
  const overrides = mesh.edgeSmooth && Object.keys(mesh.edgeSmooth).length ? mesh.edgeSmooth : null;
  const allSmooth = !overrides && mesh.smoothAngle >= 179.9, allHard = !overrides && mesh.smoothAngle <= 0.01;
  const cosLimit = Math.cos(mesh.smoothAngle * Math.PI / 180) - 1e-6;
  const n = plan.triangleCount * 3;
  const cornerVertex = plan.cornerVertex, triangleFace = plan.triangleFace;
  let vertexNormal: Float32Array | null = null;
  if (allSmooth) {
    vertexNormal = new Float32Array(vertexCount * 3);
    for (let v = 0; v < vertexCount; v++) {
      const list = vertexFaces[v];
      if (!list) continue;
      let x = 0, y = 0, z = 0;
      for (let k = 0; k < list.length; k++) { const f = list[k] * 3; x += fn[f]; y += fn[f + 1]; z += fn[f + 2]; }
      const l = Math.hypot(x, y, z) || 1;
      vertexNormal[v * 3] = x / l; vertexNormal[v * 3 + 1] = y / l; vertexNormal[v * 3 + 2] = z / l;
    }
  }
  const groups = !allSmooth && !allHard ? smoothingGroups(mesh, fn, unit, cosLimit, overrides) : null;
  for (let c = 0; c < n; c++) {
    const v = cornerVertex[c], v3 = v * 3, c3 = c * 3;
    position[c3] = flat[v3]; position[c3 + 1] = flat[v3 + 1]; position[c3 + 2] = flat[v3 + 2];
    const f3 = triangleFace[(c / 3) | 0] * 3;
    if (allHard) {
      normal[c3] = unit[f3]; normal[c3 + 1] = unit[f3 + 1]; normal[c3 + 2] = unit[f3 + 2];
    } else if (vertexNormal) {
      normal[c3] = vertexNormal[v3]; normal[c3 + 1] = vertexNormal[v3 + 1]; normal[c3 + 2] = vertexNormal[v3 + 2];
    } else {
      const g = groups!.normalOf(v, f3 / 3);
      normal[c3] = g[0]; normal[c3 + 1] = g[1]; normal[c3 + 2] = g[2];
    }
  }
  if (uv) {
    const cornerUV = plan.cornerUV, uvs = mesh.uvs;
    for (let c = 0; c < n; c++) {
      const t = uvs[cornerUV[c]];
      uv[c * 2] = t ? t[0] : 0; uv[c * 2 + 1] = t ? t[1] : 0;
    }
  }
}

const overrideCache = new WeakMap<object, { faces: number[][]; values: Int8Array }>();

/** Per-edge override (-1 none, 0 hard, 1 soft) cached per face list + map. */
function edgeOverrides(mesh: Pick<Mesh, "faces">, map: Record<string, number>): Int8Array {
  const cached = overrideCache.get(map);
  if (cached && cached.faces === mesh.faces) return cached.values;
  const topo = topology(mesh);
  const values = new Int8Array(topo.edgeCount).fill(-1);
  for (const [key, value] of Object.entries(map)) {
    const cut = key.indexOf("_");
    const e = topo.edgeIndex(Number(key.slice(0, cut)), Number(key.slice(cut + 1)));
    if (e >= 0) values[e] = value ? 1 : 0;
  }
  overrideCache.set(map, { faces: mesh.faces, values });
  return values;
}

/**
 * Maya-style smoothing: around each vertex, faces joined through soft edges
 * share one averaged normal. An edge is soft if overridden soft, or (without
 * an override) if its faces meet at less than the smoothing angle.
 */
function smoothingGroups(mesh: Pick<Mesh, "faces" | "positions">, fn: Float32Array, unit: Float32Array, cosLimit: number, overrides: Record<string, number> | null) {
  const topo = topology(mesh);
  const override = overrides ? edgeOverrides(mesh, overrides) : null;
  const soft = new Uint8Array(topo.edgeCount);
  for (let e = 0; e < topo.edgeCount; e++) {
    const fs = topo.edgeFaces[e];
    if (fs.length !== 2) continue;
    const o = override ? override[e] : -1;
    if (o >= 0) { soft[e] = o; continue; }
    const a = fs[0] * 3, b = fs[1] * 3;
    soft[e] = unit[a] * unit[b] + unit[a + 1] * unit[b + 1] + unit[a + 2] * unit[b + 2] >= cosLimit ? 1 : 0;
  }
  // Group normals per (vertex, face), computed lazily per vertex.
  const cache = new Map<number, Map<number, [number, number, number]>>();
  return {
    normalOf(v: number, f: number): [number, number, number] {
      let byFace = cache.get(v);
      if (!byFace) {
        byFace = new Map();
        const faces = topo.vertexFaces[v] ?? [];
        const parent = new Map<number, number>(faces.map((x) => [x, x]));
        const find = (x: number): number => { let r = x; while (parent.get(r) !== r) r = parent.get(r)!; return r; };
        for (const e of topo.vertexEdges[v] ?? []) {
          const fs = topo.edgeFaces[e];
          if (fs.length === 2 && soft[e]) parent.set(find(fs[0]), find(fs[1]));
        }
        const sums = new Map<number, [number, number, number]>();
        for (const x of faces) {
          const r = find(x), sum = sums.get(r) ?? [0, 0, 0];
          sum[0] += fn[x * 3]; sum[1] += fn[x * 3 + 1]; sum[2] += fn[x * 3 + 2];
          sums.set(r, sum);
        }
        for (const sum of sums.values()) { const l = Math.hypot(sum[0], sum[1], sum[2]) || 1; sum[0] /= l; sum[1] /= l; sum[2] /= l; }
        for (const x of faces) byFace.set(x, sums.get(find(x))!);
        cache.set(v, byFace);
      }
      return byFace.get(f) ?? [unit[f * 3], unit[f * 3 + 1], unit[f * 3 + 2]];
    },
  };
}
