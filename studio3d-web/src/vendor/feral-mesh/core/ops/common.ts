import * as THREE from "three";
import { compactMesh, pairKey, polygonAreaVector, type Mesh } from "../mesh.js";
import { topology } from "../topology.js";
import { add, cross, dot, len, lerp2, normalize, scale, sub, type V2, type V3 } from "../vec.js";

/** Mutable working copy used inside operations. */
export class Work {
  positions: V3[];
  faces: number[][];
  faceUVs: number[][];
  uvs: V2[];
  faceMaterials: string[];
  smoothAngle: number;
  creases?: Record<string, number>;
  edgeSmooth?: Record<string, number>;
  private uvLerpCache = new Map<string, number>();
  private edgePointCache = new Map<string, number>();

  constructor(mesh: Mesh) {
    this.positions = mesh.positions.slice();
    this.faces = mesh.faces.map((f) => f.slice());
    this.faceUVs = mesh.faceUVs.map((f) => f.slice());
    this.uvs = mesh.uvs.slice();
    this.faceMaterials = mesh.faceMaterials.slice();
    this.smoothAngle = mesh.smoothAngle;
    this.creases = mesh.creases ? { ...mesh.creases } : undefined;
    this.edgeSmooth = mesh.edgeSmooth ? { ...mesh.edgeSmooth } : undefined;
  }

  vertex(p: V3) { this.positions.push(p); return this.positions.length - 1; }
  uv(t: V2) { this.uvs.push(t); return this.uvs.length - 1; }
  face(vertices: number[], uvs: number[], material: string) {
    this.faces.push(vertices); this.faceUVs.push(uvs); this.faceMaterials.push(material);
    return this.faces.length - 1;
  }

  /** Shared interpolated UV between two UV indices (keeps seams intact). */
  lerpUV(a: number, b: number, t: number): number {
    if (t <= 1e-9) return a;
    if (t >= 1 - 1e-9) return b;
    const key = a < b ? `${a}_${b}_${t.toFixed(6)}` : `${b}_${a}_${(1 - t).toFixed(6)}`;
    let id = this.uvLerpCache.get(key);
    if (id === undefined) { id = this.uv(lerp2(this.uvs[a], this.uvs[b], t)); this.uvLerpCache.set(key, id); }
    return id;
  }

  /** Shared new vertex on edge a-b at parameter t from a. */
  edgePoint(a: number, b: number, t: number): number {
    if (t <= 1e-9) return a;
    if (t >= 1 - 1e-9) return b;
    const key = a < b ? `${a}_${b}_${t.toFixed(6)}` : `${b}_${a}_${(1 - t).toFixed(6)}`;
    let id = this.edgePointCache.get(key);
    if (id === undefined) {
      const p = this.positions[a], q = this.positions[b];
      id = this.vertex([p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t, p[2] + (q[2] - p[2]) * t]);
      this.edgePointCache.set(key, id);
    }
    return id;
  }

  /** Creased edges split by edgePoint pass their crease to every piece (Maya keeps creases on split edges). */
  private splitCreases() {
    for (const map of [this.creases, this.edgeSmooth]) if (map) this.splitEdgeMap(map);
  }

  /** Split edges inherit per-edge values (creases, soft/hard) on every piece. */
  private splitEdgeMap(creases: Record<string, number>) {
    if (!this.edgePointCache.size) return;
    const chains = new Map<string, Array<[number, number]>>();
    for (const [key, id] of this.edgePointCache) {
      const cut = key.lastIndexOf("_"), pair = key.slice(0, cut);
      if (creases[pair] === undefined) continue;
      const list = chains.get(pair) ?? [];
      list.push([Number(key.slice(cut + 1)), id]);
      chains.set(pair, list);
    }
    for (const [pair, points] of chains) {
      const [a, b] = pair.split("_").map(Number);
      const chain = [a, ...points.sort((x, y) => x[0] - y[0]).map(([, id]) => id), b];
      for (let i = 0; i + 1 < chain.length; i++) creases[pairKey(chain[i], chain[i + 1])] = creases[pair];
    }
  }

  removeFaces(remove: Set<number>): Int32Array {
    const map = new Int32Array(this.faces.length).fill(-1);
    const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
    this.faces.forEach((f, i) => {
      if (remove.has(i)) return;
      map[i] = faces.length;
      faces.push(f); faceUVs.push(this.faceUVs[i]); faceMaterials.push(this.faceMaterials[i]);
    });
    this.faces = faces; this.faceUVs = faceUVs; this.faceMaterials = faceMaterials;
    return map;
  }

  /** Optionally clean degenerate faces and drop unused vertices; `faceMap` maps work face ids to result ids (-1 = dropped). */
  toMesh(compact = true): { mesh: Mesh; vertexMap: Int32Array | null; faceMap: Int32Array | null } {
    this.splitCreases();
    const mesh: Mesh = { positions: this.positions, faces: this.faces, faceUVs: this.faceUVs, uvs: this.uvs, faceMaterials: this.faceMaterials, smoothAngle: this.smoothAngle, ...(this.creases ? { creases: this.creases } : {}), ...(this.edgeSmooth ? { edgeSmooth: this.edgeSmooth } : {}) };
    if (!compact) return { mesh, vertexMap: null, faceMap: null };
    const faceMap = new Int32Array(mesh.faces.length);
    const result = compactMesh(cleanFaces(mesh, faceMap));
    return { mesh: result.mesh, vertexMap: result.vertexMap, faceMap };
  }
}

/** Remove consecutive duplicate vertices and degenerate (<3) faces; fills `faceMap` (old -> new, -1 dropped) when given. */
export function cleanFaces(mesh: Mesh, faceMap?: Int32Array): Mesh {
  let changed = false;
  const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
  mesh.faces.forEach((face, f) => {
    const loop: number[] = [], uv: number[] = [];
    for (let i = 0; i < face.length; i++) {
      if (face[i] === face[(i + 1) % face.length]) { changed = true; continue; }
      loop.push(face[i]); uv.push(mesh.faceUVs[f][i]);
    }
    if (loop.length < 3 || new Set(loop).size !== loop.length) { changed = true; if (faceMap) faceMap[f] = -1; return; }
    if (faceMap) faceMap[f] = faces.length;
    faces.push(loop); faceUVs.push(uv); faceMaterials.push(mesh.faceMaterials[f]);
  });
  return changed ? { ...mesh, faces, faceUVs, faceMaterials } : mesh;
}

/** Group faces into edge-connected regions. */
export function faceRegions(mesh: Mesh, faces: number[]): number[][] {
  const topo = topology(mesh);
  const set = new Set(faces), seen = new Set<number>();
  const regions: number[][] = [];
  for (const start of faces) {
    if (seen.has(start)) continue;
    const region: number[] = [];
    const stack = [start];
    seen.add(start);
    while (stack.length) {
      const f = stack.pop()!;
      region.push(f);
      for (const e of topo.faceEdges[f]) for (const g of topo.edgeFaces[e]) if (set.has(g) && !seen.has(g)) { seen.add(g); stack.push(g); }
    }
    regions.push(region);
  }
  return regions;
}

/** Group edges into vertex-connected chains. */
export function edgeGroups(mesh: Mesh, edges: number[]): number[][] {
  const topo = topology(mesh);
  const set = new Set(edges), seen = new Set<number>();
  const groups: number[][] = [];
  for (const start of edges) {
    if (seen.has(start)) continue;
    const group: number[] = [];
    const stack = [start];
    seen.add(start);
    while (stack.length) {
      const e = stack.pop()!;
      group.push(e);
      for (const v of [topo.edgeA[e], topo.edgeB[e]]) for (const x of topo.vertexEdges[v]) if (set.has(x) && !seen.has(x)) { seen.add(x); stack.push(x); }
    }
    groups.push(group);
  }
  return groups;
}

/** Ordered vertex chain for a connected set of edges (open or closed). */
export function chainVertices(mesh: Mesh, edges: number[]): { vertices: number[]; closed: boolean } {
  const topo = topology(mesh);
  const adjacency = new Map<number, number[]>();
  for (const e of edges) for (const [a, b] of [[topo.edgeA[e], topo.edgeB[e]], [topo.edgeB[e], topo.edgeA[e]]]) {
    const list = adjacency.get(a) ?? []; list.push(b); adjacency.set(a, list);
  }
  let start = edges.length ? topo.edgeA[edges[0]] : -1;
  for (const [v, list] of adjacency) if (list.length === 1) { start = v; break; }
  if (start < 0) return { vertices: [], closed: false };
  const vertices = [start];
  const used = new Set<string>();
  let current = start, previous = -1;
  for (let guard = 0; guard <= edges.length; guard++) {
    const next = (adjacency.get(current) ?? []).find((n) => n !== previous && !used.has(current < n ? `${current}_${n}` : `${n}_${current}`));
    if (next === undefined) break;
    used.add(current < next ? `${current}_${next}` : `${next}_${current}`);
    if (next === start) return { vertices, closed: true };
    vertices.push(next);
    previous = current; current = next;
  }
  return { vertices, closed: false };
}

/** Area-weighted normal and centroid of a face set. */
export function regionFrame(mesh: Mesh, faces: number[]): { center: V3; normal: V3; tangent: V3 } {
  let area = 0;
  let normal: V3 = [0, 0, 0];
  let center: V3 = [0, 0, 0];
  for (const f of faces) {
    const pts = mesh.faces[f].map((v) => mesh.positions[v]);
    const av = polygonAreaVector(pts);
    const a = len(av);
    normal = add(normal, av);
    const c = pts.reduce<V3>((s, p) => add(s, scale(p, 1 / pts.length)), [0, 0, 0]);
    center = add(center, scale(c, Math.max(a, 1e-12)));
    area += Math.max(a, 1e-12);
  }
  center = scale(center, 1 / area);
  normal = normalize(normal, [0, 1, 0]);
  // Tangent: longest edge of the first face, projected into the plane.
  let tangent: V3 = [1, 0, 0], best = -1;
  const face = mesh.faces[faces[0]];
  for (let i = 0; i < face.length; i++) {
    const d = sub(mesh.positions[face[(i + 1) % face.length]], mesh.positions[face[i]]);
    const l = len(d);
    if (l > best) { best = l; tangent = d; }
  }
  tangent = sub(tangent, scale(normal, dot(tangent, normal)));
  tangent = normalize(tangent, Math.abs(normal[1]) < 0.9 ? normalize(cross([0, 1, 0], normal)) : [1, 0, 0]);
  return { center, normal, tangent };
}

/** Local frame matrix whose Z axis is `normal` and X axis is `tangent`. */
export function frameMatrix(center: V3, normal: V3, tangent: V3): THREE.Matrix4 {
  const z = new THREE.Vector3(...normal).normalize();
  const x = new THREE.Vector3(...tangent).normalize();
  const y = new THREE.Vector3().crossVectors(z, x).normalize();
  x.crossVectors(y, z).normalize();
  const m = new THREE.Matrix4().makeBasis(x, y, z);
  m.setPosition(center[0], center[1], center[2]);
  return m;
}

/**
 * Interpolated local transform (Maya extrude manip semantics): translate,
 * rotate (degrees, xyz) and scale about a pivot in the local frame, evaluated
 * at fraction t so divisions follow arcs when rotating around an offset pivot.
 */
export function interpolatedTransform(frame: THREE.Matrix4, translate: V3, rotate: V3, scaleV: V3, pivot: V3, t: number): THREE.Matrix4 {
  // Interpolate the angles (not a quaternion slerp): 270 degrees must not take
  // the short way round and 720 degrees of twist must still twist.
  const r = Math.PI / 180 * t;
  const qt = new THREE.Quaternion().setFromEuler(new THREE.Euler(rotate[0] * r, rotate[1] * r, rotate[2] * r, "ZYX"));
  const s = new THREE.Vector3(1 + (scaleV[0] - 1) * t, 1 + (scaleV[1] - 1) * t, 1 + (scaleV[2] - 1) * t);
  const local = new THREE.Matrix4().makeTranslation(translate[0] * t, translate[1] * t, translate[2] * t)
    .multiply(new THREE.Matrix4().makeTranslation(pivot[0], pivot[1], pivot[2]))
    .multiply(new THREE.Matrix4().compose(new THREE.Vector3(), qt, s))
    .multiply(new THREE.Matrix4().makeTranslation(-pivot[0], -pivot[1], -pivot[2]));
  return frame.clone().multiply(local).multiply(frame.clone().invert());
}

export function applyMatrix(m: THREE.Matrix4, p: V3): V3 {
  const e = m.elements;
  return [e[0] * p[0] + e[4] * p[1] + e[8] * p[2] + e[12], e[1] * p[0] + e[5] * p[1] + e[9] * p[2] + e[13], e[2] * p[0] + e[6] * p[1] + e[10] * p[2] + e[14]];
}

export function isIdentityTransform(translate: V3, rotate: V3, scaleV: V3) {
  return translate.every((x) => Math.abs(x) < 1e-12) && rotate.every((x) => Math.abs(x) < 1e-12) && scaleV.every((x) => Math.abs(x - 1) < 1e-12);
}
