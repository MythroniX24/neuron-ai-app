import * as THREE from "three";
import type { Mesh } from "../mesh.js";
import { polygonAreaVector } from "../mesh.js";
import { topology } from "../topology.js";
import { add, cross, dot, len, normalize, rotateAxis, scale, sub, type V2, type V3 } from "../vec.js";
import { applyMatrix, cleanFaces, edgeGroups, faceRegions, frameMatrix, interpolatedTransform, regionFrame, Work } from "./common.js";

export interface ExtrudeParams {
  thickness: number;
  offset: number;
  divisions: number;
  keepFacesTogether: boolean;
  translate: V3;
  rotate: V3;
  scale: V3;
  pivot: V3;
  /** End scale of the extruded ring (Maya taper), interpolated over the divisions. */
  taper: number;
  /** Degrees the extruded ring turns around the extrude direction, spread over the divisions. */
  twist: number;
  /** Wedge: rotate around a hinge axis instead of the local transform. */
  hinge?: { origin: V3; axis: V3; angle: number };
}

export const EXTRUDE_DEFAULTS: ExtrudeParams = { thickness: 0, offset: 0, divisions: 1, keepFacesTogether: true, translate: [0, 0, 0], rotate: [0, 0, 0], scale: [1, 1, 1], pivot: [0, 0, 0], taper: 1, twist: 0 };

export interface ExtrudeResult { mesh: Mesh; faces: number[]; edges?: number[]; vertices?: number[]; frames: Array<{ center: V3; normal: V3; tangent: V3 }> }

/** Taper and twist at fraction t: scale and turn the ring about the frame's Z (the extrude direction). */
function taperTwist(frame: THREE.Matrix4, taper: number, twist: number, t: number): THREE.Matrix4 {
  const k = 1 + ((Number.isFinite(taper) ? taper : 1) - 1) * t;
  const local = new THREE.Matrix4().makeRotationZ((Number.isFinite(twist) ? twist : 0) * Math.PI / 180 * t)
    .multiply(new THREE.Matrix4().makeScale(k, k, 1));
  return frame.clone().multiply(local).multiply(frame.clone().invert());
}

/** Per-vertex normals averaged over the given faces. */
function vertexNormalsOver(mesh: Mesh, faces: number[]): Map<number, V3> {
  const sums = new Map<number, V3>();
  for (const f of faces) {
    const n = normalize(polygonAreaVector(mesh.faces[f].map((v) => mesh.positions[v])), [0, 0, 0]);
    for (const v of mesh.faces[f]) sums.set(v, add(sums.get(v) ?? [0, 0, 0], n));
  }
  const out = new Map<number, V3>();
  for (const [v, s] of sums) {
    // Scale so a uniform thickness keeps walls parallel at corners (like Maya).
    const n = normalize(s, [0, 1, 0]);
    let minDot = 1;
    for (const f of faces) {
      if (!mesh.faces[f].includes(v)) continue;
      const fn = normalize(polygonAreaVector(mesh.faces[f].map((w) => mesh.positions[w])), n);
      minDot = Math.min(minDot, dot(fn, n));
    }
    out.set(v, scale(n, 1 / Math.max(0.35, minDot)));
  }
  return out;
}

/**
 * Inset direction per boundary vertex: in the region plane, pointing inward,
 * scaled so the boundary moves `offset` perpendicular to each boundary edge.
 */
function insetDirections(mesh: Mesh, region: number[], boundary: Array<[number, number]>): Map<number, V3> {
  const out = new Map<number, V3>();
  const incoming = new Map<number, V3>(), outgoing = new Map<number, V3>();
  const normals = vertexNormalsOver(mesh, region);
  for (const [a, b] of boundary) {
    const d = normalize(sub(mesh.positions[b], mesh.positions[a]), [1, 0, 0]);
    outgoing.set(a, d);
    incoming.set(b, d);
  }
  for (const [v, dOut] of outgoing) {
    const dIn = incoming.get(v) ?? dOut;
    const n = normalize(normals.get(v) ?? [0, 1, 0]);
    // Inward perpendiculars (faces are CCW around n, so inward = n x d).
    const pIn = normalize(cross(n, dIn)), pOut = normalize(cross(n, dOut));
    const bisector = normalize(add(pIn, pOut), pOut);
    const cosHalf = Math.max(0.2, dot(bisector, pOut));
    out.set(v, scale(bisector, 1 / cosHalf));
  }
  return out;
}

export function extrudeFaces(mesh: Mesh, faceIds: number[], params: Partial<ExtrudeParams> = {}): ExtrudeResult {
  const p = { ...EXTRUDE_DEFAULTS, ...params };
  const divisions = Math.max(1, Math.min(200, Math.round(p.divisions)));
  const faces = [...new Set(faceIds)].filter((f) => f >= 0 && f < mesh.faces.length);
  if (!faces.length) throw new Error("Select faces to extrude.");
  const topo = topology(mesh);
  const regions = p.keepFacesTogether ? faceRegions(mesh, faces) : faces.map((f) => [f]);
  const work = new Work(mesh);
  const frames: ExtrudeResult["frames"] = [];
  for (const region of regions) {
    const inRegion = new Set(region);
    // Boundary sides oriented like the region faces (a -> b).
    const boundary: Array<[number, number, number, number]> = []; // a, b, face, side index
    for (const f of region) {
      const face = mesh.faces[f];
      topo.faceEdges[f].forEach((e, i) => {
        const others = topo.edgeFaces[e].filter((g) => g !== f);
        const internal = p.keepFacesTogether && others.length === 1 && inRegion.has(others[0]);
        if (!internal) boundary.push([face[i], face[(i + 1) % face.length], f, i]);
      });
    }
    const frameInfo = regionFrame(mesh, region);
    frames.push(frameInfo);
    // Maya: the local frame rides on the extruded face, so pivot / rotate / scale
    // act about the thickness-offset center at every division.
    const transforms = Array.from({ length: divisions + 1 }, (_, k) => {
      const t = k / divisions;
      const frame = frameMatrix(add(frameInfo.center, scale(frameInfo.normal, p.thickness * t)), frameInfo.normal, frameInfo.tangent);
      return interpolatedTransform(frame, p.translate, p.rotate, p.scale, p.pivot, t).multiply(taperTwist(frame, p.taper, p.twist, t));
    });
    const normals = vertexNormalsOver(mesh, region);
    const inset = insetDirections(mesh, region, boundary.map(([a, b]) => [a, b]));
    const boundaryVertices = new Set(boundary.flatMap(([a, b]) => [a, b]));
    const regionVertices = new Set(region.flatMap((f) => mesh.faces[f]));
    const positionAt = (v: number, k: number): V3 => {
      const t = k / divisions;
      let q = mesh.positions[v];
      q = add(q, scale(normals.get(v) ?? frameInfo.normal, p.thickness * t));
      const dir = inset.get(v);
      if (dir && p.offset) q = add(q, scale(dir, p.offset * t));
      if (p.hinge) return add(p.hinge.origin, rotateAxis(sub(q, p.hinge.origin), normalize(p.hinge.axis), p.hinge.angle * Math.PI / 180 * t));
      return applyMatrix(transforms[k], q);
    };
    // Rings of new vertices for boundary vertices (ring 0 = original).
    const rings: Array<Map<number, number>> = [new Map([...boundaryVertices].map((v) => [v, v]))];
    for (let k = 1; k <= divisions; k++) {
      const ring = new Map<number, number>();
      for (const v of boundaryVertices) {
        const q = positionAt(v, k);
        // Wedge hinge vertices stay welded instead of creating zero-width walls.
        ring.set(v, p.hinge && len(sub(q, mesh.positions[v])) < 1e-9 ? v : work.vertex(q));
      }
      rings.push(ring);
    }
    // Interior vertices of the region move in place.
    for (const v of regionVertices) if (!boundaryVertices.has(v)) work.positions[v] = positionAt(v, divisions);
    // Cap: region faces now use the top ring.
    const top = rings[divisions];
    for (const f of region) work.faces[f] = work.faces[f].map((v) => top.get(v) ?? v);
    // Side walls with unfolded UVs hanging off each boundary edge.
    for (const [a, b, f, i] of boundary) {
      const faceUV = mesh.faceUVs[f];
      const ua = mesh.uvs[faceUV[i]], ub = mesh.uvs[faceUV[(i + 1) % faceUV.length]];
      const d: V2 = [ub[0] - ua[0], ub[1] - ua[1]];
      const edgeLength = Math.max(1e-9, len(sub(mesh.positions[b], mesh.positions[a])));
      const uvPerUnit = Math.hypot(d[0], d[1]) / edgeLength;
      const perp: V2 = [d[1], -d[0]];
      const perpLength = Math.hypot(perp[0], perp[1]) || 1;
      let travelled = 0;
      let previousA = work.uv(ua), previousB = work.uv(ub);
      for (let k = 1; k <= divisions; k++) {
        const pa = work.positions[rings[k - 1].get(a)!], pa2 = work.positions[rings[k].get(a)!];
        travelled += len(sub(pa2, pa)) * uvPerUnit;
        const off: V2 = [perp[0] / perpLength * travelled, perp[1] / perpLength * travelled];
        const nextA = work.uv([ua[0] + off[0], ua[1] + off[1]]), nextB = work.uv([ub[0] + off[0], ub[1] + off[1]]);
        work.face([rings[k - 1].get(a)!, rings[k - 1].get(b)!, rings[k].get(b)!, rings[k].get(a)!], [previousA, previousB, nextB, nextA], mesh.faceMaterials[f]);
        previousA = nextA; previousB = nextB;
      }
    }
  }
  if (p.hinge) {
    // Hinge walls collapse; drop the degenerate faces they leave.
    const { mesh: cleaned } = new Work(work.toMesh(false).mesh).toMesh(false);
    return { mesh: cleanFaces(cleaned), faces, frames };
  }
  const { mesh: result } = work.toMesh(false);
  return { mesh: result, faces, frames };
}

/**
 * Edge extrusion: duplicates the selected edges and joins them with new
 * faces. Border edges extend the surface outward in its own plane.
 */
export function extrudeEdges(mesh: Mesh, edgeIds: number[], params: Partial<ExtrudeParams> = {}): ExtrudeResult {
  const p = { ...EXTRUDE_DEFAULTS, ...params };
  const divisions = Math.max(1, Math.min(200, Math.round(p.divisions)));
  const topo = topology(mesh);
  const edges = [...new Set(edgeIds)].filter((e) => e >= 0 && e < topo.edgeCount);
  if (!edges.length) throw new Error("Select edges to extrude.");
  const work = new Work(mesh);
  const groups = p.keepFacesTogether ? edgeGroups(mesh, edges) : edges.map((e) => [e]);
  const newEdges: Array<[number, number]> = [];
  const frames: ExtrudeResult["frames"] = [];
  for (const group of groups) {
    // Oriented sides: follow the (first) adjacent face so new faces wind consistently.
    const sides: Array<{ a: number; b: number; f: number; i: number }> = [];
    for (const e of group) {
      const f = topo.edgeFaces[e][0];
      if (f === undefined) continue;
      const face = mesh.faces[f], i = topo.faceEdges[f].indexOf(e);
      sides.push({ a: face[i], b: face[(i + 1) % face.length], f, i });
    }
    const vertices = new Set(sides.flatMap((s) => [s.a, s.b]));
    // Outward in-plane direction per vertex (away from the adjacent faces).
    const outward = new Map<number, V3>();
    const normalSum = new Map<number, V3>();
    for (const s of sides) {
      const n = normalize(polygonAreaVector(mesh.faces[s.f].map((v) => mesh.positions[v])), [0, 1, 0]);
      const d = normalize(sub(mesh.positions[s.b], mesh.positions[s.a]));
      const out = normalize(cross(d, n));
      for (const v of [s.a, s.b]) { outward.set(v, add(outward.get(v) ?? [0, 0, 0], out)); normalSum.set(v, add(normalSum.get(v) ?? [0, 0, 0], n)); }
    }
    let center: V3 = [0, 0, 0], avgOut: V3 = [0, 0, 0], avgNormal: V3 = [0, 0, 0];
    for (const v of vertices) { center = add(center, mesh.positions[v]); avgOut = add(avgOut, outward.get(v)!); avgNormal = add(avgNormal, normalSum.get(v)!); }
    center = scale(center, 1 / vertices.size);
    const zAxis = normalize(avgOut, [0, 1, 0]);
    const first = sides[0];
    let xAxis = first ? normalize(sub(mesh.positions[first.b], mesh.positions[first.a])) : [1, 0, 0] as V3;
    xAxis = normalize(sub(xAxis, scale(zAxis, dot(xAxis, zAxis))), [1, 0, 0]);
    frames.push({ center, normal: zAxis, tangent: xAxis });
    // Frame origin follows the thickness (see extrudeFaces).
    const transforms = Array.from({ length: divisions + 1 }, (_, k) => {
      const t = k / divisions;
      const frame = frameMatrix(add(center, scale(zAxis, p.thickness * t)), zAxis, xAxis);
      return interpolatedTransform(frame, p.translate, p.rotate, p.scale, p.pivot, t).multiply(taperTwist(frame, p.taper, p.twist, t));
    });
    const positionAt = (v: number, k: number): V3 => {
      const q = add(mesh.positions[v], scale(normalize(outward.get(v)!), p.thickness * k / divisions));
      return applyMatrix(transforms[k], q);
    };
    const rings: Array<Map<number, number>> = [new Map([...vertices].map((v) => [v, v]))];
    for (let k = 1; k <= divisions; k++) {
      const ring = new Map<number, number>();
      for (const v of vertices) ring.set(v, work.vertex(positionAt(v, k)));
      rings.push(ring);
    }
    for (const s of sides) {
      const faceUV = mesh.faceUVs[s.f];
      const ua = mesh.uvs[faceUV[s.i]], ub = mesh.uvs[faceUV[(s.i + 1) % faceUV.length]];
      const d: V2 = [ub[0] - ua[0], ub[1] - ua[1]];
      const perp: V2 = [-d[1], d[0]];
      let previousA = work.uv(ua), previousB = work.uv(ub);
      for (let k = 1; k <= divisions; k++) {
        const nextA = work.uv([ua[0] + perp[0] * k / divisions * 0.5, ua[1] + perp[1] * k / divisions * 0.5]);
        const nextB = work.uv([ub[0] + perp[0] * k / divisions * 0.5, ub[1] + perp[1] * k / divisions * 0.5]);
        // Neighbor face has a -> b, so the new face runs b -> a.
        work.face([rings[k - 1].get(s.b)!, rings[k - 1].get(s.a)!, rings[k].get(s.a)!, rings[k].get(s.b)!], [previousB, previousA, nextA, nextB], mesh.faceMaterials[s.f]);
        previousA = nextA; previousB = nextB;
      }
      newEdges.push([rings[divisions].get(s.a)!, rings[divisions].get(s.b)!]);
    }
  }
  const { mesh: result } = work.toMesh(false);
  const resultTopo = topology(result);
  return { mesh: result, faces: [], edges: newEdges.map(([a, b]) => resultTopo.edgeIndex(a, b)).filter((e) => e >= 0), frames };
}

/** Vertex extrusion (Maya polyExtrudeVertex): a spike with width and length. */
export function extrudeVertices(mesh: Mesh, vertexIds: number[], params: { width?: number; length?: number } = {}): ExtrudeResult {
  const width = Math.max(0.0001, params.width ?? 0.1), length = params.length ?? 0.1;
  const topo = topology(mesh);
  const work = new Work(mesh);
  const tips: number[] = [];
  for (const v of new Set(vertexIds)) {
    const faces = topo.vertexFaces[v] ?? [];
    if (!faces.length) continue;
    let normal: V3 = [0, 0, 0];
    for (const f of faces) normal = add(normal, polygonAreaVector(mesh.faces[f].map((w) => mesh.positions[w])));
    normal = normalize(normal);
    const tip = work.vertex(add(mesh.positions[v], scale(normal, length)));
    tips.push(tip);
    // Split each incident edge at `width`, then fan the faces to a tip. Split
    // against the working neighbor: an adjacent selected vertex may already
    // have replaced the original one with its own split point.
    const splitT = (o: number) => Math.min(0.45, width / Math.max(len(sub(work.positions[o], work.positions[v])), 1e-9));
    for (const f of faces) {
      const face = work.faces[f], uvLoop = work.faceUVs[f];
      const i = face.indexOf(v);
      if (i < 0) continue;
      const n = face.length;
      const prev = face[(i + n - 1) % n], next = face[(i + 1) % n];
      const tPrev = splitT(prev), tNext = splitT(next);
      const pPrev = work.edgePoint(v, prev, tPrev), pNext = work.edgePoint(v, next, tNext);
      const uvV = uvLoop[i];
      const uvPrev = work.lerpUV(uvV, uvLoop[(i + n - 1) % n], tPrev), uvNext = work.lerpUV(uvV, uvLoop[(i + 1) % n], tNext);
      work.faces[f] = [...face.slice(0, i), pPrev, pNext, ...face.slice(i + 1)];
      work.faceUVs[f] = [...uvLoop.slice(0, i), uvPrev, uvNext, ...uvLoop.slice(i + 1)];
      work.face([pNext, pPrev, tip], [uvNext, uvPrev, uvV], mesh.faceMaterials[f]);
    }
  }
  const { mesh: result, vertexMap } = work.toMesh(true);
  return { mesh: result, faces: [], vertices: tips.map((t) => vertexMap![t]).filter((t) => t >= 0), frames: [] };
}
