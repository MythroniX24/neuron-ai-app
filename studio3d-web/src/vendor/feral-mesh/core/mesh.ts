import { ShapeUtils, Vector2 } from "three";
import { add, cross, dot, len, normalize, sub, type V2, type V3 } from "./vec.js";

/**
 * Polygon mesh in the Maya sense: positions are shared by faces, and every
 * face corner references an entry in a separate UV pool. Two corners of the
 * same vertex that point at different UV indices form a UV seam.
 *
 * Operations never mutate their input: they return a new mesh (arrays replaced, inner tuples shared).
 * Topology is cached by the identity of `faces`, so position-only edits (moves)
 * keep their adjacency and edge numbering for free.
 */
export interface Mesh {
  positions: V3[];
  /** Vertex loops; counter-clockwise seen from the front (outside). */
  faces: number[][];
  /** Per face corner, an index into `uvs` (parallel to `faces`). */
  faceUVs: number[][];
  uvs: V2[];
  /** Material id per face. */
  faceMaterials: string[];
  /** Edges whose faces meet at more than this angle (degrees) render hard. */
  smoothAngle: number;
  /** Optional per-edge subdivision crease (vertex pair key -> 0..10). */
  creases?: Record<string, number>;
  /** Per-edge normal override (vertex pair key -> 1 soft, 0 hard); absent edges use smoothAngle. */
  edgeSmooth?: Record<string, number>;
}

export const DEFAULT_MATERIAL = "lambert1";

export function emptyMesh(): Mesh {
  return { positions: [], faces: [], faceUVs: [], uvs: [], faceMaterials: [], smoothAngle: 30 };
}

/** Shallow structural copy: arrays are new, inner tuples/loops are shared. */
export function cloneMesh(mesh: Mesh): Mesh {
  return {
    positions: mesh.positions.slice(),
    faces: mesh.faces.slice(),
    faceUVs: mesh.faceUVs.slice(),
    uvs: mesh.uvs.slice(),
    faceMaterials: mesh.faceMaterials.slice(),
    smoothAngle: mesh.smoothAngle,
    ...(mesh.creases ? { creases: { ...mesh.creases } } : {}),
    ...(mesh.edgeSmooth ? { edgeSmooth: { ...mesh.edgeSmooth } } : {}),
  };
}

export function withPositions(mesh: Mesh, positions: V3[]): Mesh {
  return { ...mesh, positions };
}

export function faceNormal(mesh: Mesh, faceIndex: number): V3 {
  return polygonNormal(mesh.faces[faceIndex].map((v) => mesh.positions[v]));
}

/** Newell's method: robust for concave and slightly non-planar polygons. */
export function polygonNormal(points: V3[]): V3 {
  let x = 0, y = 0, z = 0;
  for (let i = 0; i < points.length; i++) {
    const a = points[i], b = points[(i + 1) % points.length];
    x += (a[1] - b[1]) * (a[2] + b[2]);
    y += (a[2] - b[2]) * (a[0] + b[0]);
    z += (a[0] - b[0]) * (a[1] + b[1]);
  }
  return normalize([x, y, z], [0, 0, 0]);
}

/** Area vector (normal * area) of a polygon. */
export function polygonAreaVector(points: V3[]): V3 {
  let x = 0, y = 0, z = 0;
  for (let i = 0; i < points.length; i++) {
    const a = points[i], b = points[(i + 1) % points.length];
    x += (a[1] - b[1]) * (a[2] + b[2]);
    y += (a[2] - b[2]) * (a[0] + b[0]);
    z += (a[0] - b[0]) * (a[1] + b[1]);
  }
  return [x / 2, y / 2, z / 2];
}

export function faceCenter(mesh: Mesh, faceIndex: number): V3 {
  const face = mesh.faces[faceIndex];
  let x = 0, y = 0, z = 0;
  for (const v of face) { const p = mesh.positions[v]; x += p[0]; y += p[1]; z += p[2]; }
  return [x / face.length, y / face.length, z / face.length];
}

export function faceArea(mesh: Mesh, faceIndex: number): number {
  return len(polygonAreaVector(mesh.faces[faceIndex].map((v) => mesh.positions[v])));
}

export function meshBounds(positions: V3[]): { min: V3; max: V3; center: V3; size: V3 } {
  if (!positions.length) return { min: [0, 0, 0], max: [0, 0, 0], center: [0, 0, 0], size: [0, 0, 0] };
  const min: V3 = [Infinity, Infinity, Infinity], max: V3 = [-Infinity, -Infinity, -Infinity];
  for (const p of positions) for (let i = 0; i < 3; i++) { if (p[i] < min[i]) min[i] = p[i]; if (p[i] > max[i]) max[i] = p[i]; }
  return { min, max, center: [(min[0] + max[0]) / 2, (min[1] + max[1]) / 2, (min[2] + max[2]) / 2], size: sub(max, min) };
}

/**
 * Below this length of its Newell area vector (twice its area) a face counts as degenerate: a millionth of the mesh's
 * size squared, so the test means the same for a model in metres, millimetres or kilometres.
 */
export function degenerateAreaLimit(positions: V3[]): number {
  const size = meshBounds(positions).size;
  return 1e-12 * Math.max(size[0] * size[0] + size[1] * size[1] + size[2] * size[2], Number.MIN_VALUE);
}

/**
 * Triangulate one polygon into corner-index triples (indices into the face loop).
 * Quads choose the diagonal that keeps both halves facing forward; larger
 * polygons use ear clipping in the polygon's best-fit plane.
 */
export function triangulatePolygon(points: V3[]): Array<[number, number, number]> {
  const n = points.length;
  if (n < 3) return [];
  if (n === 3) return [[0, 1, 2]];
  const normal = polygonNormal(points);
  if (n === 4) {
    const facing = (a: number, b: number, c: number) => dot(cross(sub(points[b], points[a]), sub(points[c], points[a])), normal);
    const d02 = Math.min(facing(0, 1, 2), facing(0, 2, 3));
    const d13 = Math.min(facing(1, 2, 3), facing(1, 3, 0));
    return d02 >= d13 ? [[0, 1, 2], [0, 2, 3]] : [[1, 2, 3], [1, 3, 0]];
  }
  // Project onto the plane and ear-clip.
  const ax = Math.abs(normal[0]), ay = Math.abs(normal[1]), az = Math.abs(normal[2]);
  let u: V3, v: V3;
  if (az >= ax && az >= ay) { u = [1, 0, 0]; v = cross(normal, u); }
  else if (ax >= ay) { u = [0, 1, 0]; v = cross(normal, u); }
  else { u = [0, 0, 1]; v = cross(normal, u); }
  u = normalize(cross(v, normal));
  v = normalize(cross(normal, u));
  const contour = points.map((p) => new Vector2(dot(p, u), dot(p, v)));
  let tris: number[][];
  try { tris = ShapeUtils.triangulateShape(contour, []); } catch { tris = []; }
  if (tris.length !== n - 2) {
    tris = [];
    for (let i = 1; i < n - 1; i++) tris.push([0, i, i + 1]);
  }
  return tris.map((t) => {
    // Keep the winding consistent with the polygon normal.
    const [a, b, c] = t;
    const d = dot(cross(sub(points[b], points[a]), sub(points[c], points[a])), normal);
    return (d >= 0 ? [a, b, c] : [a, c, b]) as [number, number, number];
  });
}

/** Remove vertices and UVs no face references, remapping indices. */
export function compactMesh(mesh: Mesh): { mesh: Mesh; vertexMap: Int32Array } {
  const used = new Int32Array(mesh.positions.length).fill(-1);
  const positions: V3[] = [];
  for (const face of mesh.faces) for (const v of face) if (used[v] < 0) { used[v] = positions.length; positions.push(mesh.positions[v]); }
  const uvUsed = new Int32Array(mesh.uvs.length).fill(-1);
  const uvs: V2[] = [];
  for (const loop of mesh.faceUVs) for (const t of loop) if (uvUsed[t] < 0) { uvUsed[t] = uvs.length; uvs.push(mesh.uvs[t]); }
  const creases = mesh.creases ? remapCreases(mesh.creases, used) : undefined;
  const edgeSmooth = mesh.edgeSmooth ? remapCreases(mesh.edgeSmooth, used) : undefined;
  // Old index-keyed maps must not survive the spread below.
  const { creases: _c, edgeSmooth: _s, ...rest } = mesh;
  return {
    mesh: {
      ...rest,
      positions,
      faces: mesh.faces.map((face) => face.map((v) => used[v])),
      faceUVs: mesh.faceUVs.map((loop) => loop.map((t) => uvUsed[t])),
      uvs,
      ...(creases ? { creases } : {}),
      ...(edgeSmooth ? { edgeSmooth } : {}),
    },
    vertexMap: used,
  };
}

export const pairKey = (a: number, b: number) => a < b ? `${a}_${b}` : `${b}_${a}`;

export function remapCreases(creases: Record<string, number>, map: ArrayLike<number>): Record<string, number> | undefined {
  const out: Record<string, number> = {};
  let any = false;
  for (const [key, value] of Object.entries(creases)) {
    const [a, b] = key.split("_").map(Number);
    const na = map[a], nb = map[b];
    if (na === undefined || nb === undefined || na < 0 || nb < 0) continue;
    out[pairKey(na, nb)] = value; any = true;
  }
  return any ? out : undefined;
}

/** Sanity checks used by tests and import: indices in range, loops valid. */
export function validateMesh(mesh: Mesh): string[] {
  const problems: string[] = [];
  if (mesh.faces.length !== mesh.faceUVs.length || mesh.faces.length !== mesh.faceMaterials.length) problems.push("Face attribute arrays differ in length.");
  mesh.faces.forEach((face, f) => {
    if (face.length < 3) problems.push(`Face ${f} has ${face.length} vertices.`);
    if (new Set(face).size !== face.length) problems.push(`Face ${f} repeats a vertex.`);
    for (const v of face) if (!(v >= 0 && v < mesh.positions.length)) problems.push(`Face ${f} references missing vertex ${v}.`);
    const uv = mesh.faceUVs[f];
    if (!uv || uv.length !== face.length) problems.push(`Face ${f} has mismatched UV corners.`);
    else for (const t of uv) if (!(t >= 0 && t < mesh.uvs.length)) problems.push(`Face ${f} references missing UV ${t}.`);
  });
  for (const p of mesh.positions) if (!p.every(Number.isFinite)) { problems.push("Non-finite vertex position."); break; }
  return problems;
}

/** Mesh builder used by primitives and operations. */
export class MeshBuilder {
  positions: V3[] = [];
  faces: number[][] = [];
  faceUVs: number[][] = [];
  uvs: V2[] = [];
  faceMaterials: string[] = [];
  smoothAngle = 30;

  constructor(base?: Mesh) {
    if (base) {
      this.positions = base.positions.slice();
      this.faces = base.faces.slice();
      this.faceUVs = base.faceUVs.slice();
      this.uvs = base.uvs.slice();
      this.faceMaterials = base.faceMaterials.slice();
      this.smoothAngle = base.smoothAngle;
    }
  }
  vertex(p: V3): number { this.positions.push(p); return this.positions.length - 1; }
  uv(t: V2): number { this.uvs.push(t); return this.uvs.length - 1; }
  face(vertices: number[], uvIndices?: number[], material = DEFAULT_MATERIAL): number {
    this.faces.push(vertices);
    this.faceUVs.push(uvIndices ?? vertices.map(() => this.uv([0, 0])));
    this.faceMaterials.push(material);
    return this.faces.length - 1;
  }
  build(): Mesh {
    return { positions: this.positions, faces: this.faces, faceUVs: this.faceUVs, uvs: this.uvs, faceMaterials: this.faceMaterials, smoothAngle: this.smoothAngle };
  }
}

export function translatePositions(positions: V3[], indices: Iterable<number>, delta: V3): V3[] {
  const out = positions.slice();
  for (const i of indices) out[i] = add(out[i], delta);
  return out;
}

export function uvBounds(uvs: V2[]): { min: V2; max: V2 } {
  const min: V2 = [Infinity, Infinity], max: V2 = [-Infinity, -Infinity];
  for (const t of uvs) { min[0] = Math.min(min[0], t[0]); min[1] = Math.min(min[1], t[1]); max[0] = Math.max(max[0], t[0]); max[1] = Math.max(max[1], t[1]); }
  return { min, max };
}
