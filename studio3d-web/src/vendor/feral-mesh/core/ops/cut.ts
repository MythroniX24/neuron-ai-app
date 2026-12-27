import type { Mesh } from "../mesh.js";
import { polygonNormal } from "../mesh.js";
import { edgeRingOrdered } from "../selection.js";
import { otherVertex, topology } from "../topology.js";
import { add, dist, dot, len, lerp, normalize, scale, sub, type V3 } from "../vec.js";
import { chainVertices, edgeGroups, Work } from "./common.js";
import { splitLoop, type OpOutput } from "./edit.js";

export interface LoopOptions {
  /** Fractions (0..1) along each ring edge, measured from the side containing `fromVertex`. */
  fractions?: number[];
  /** Equal distance from the side vertex (world units in object space). */
  distance?: number;
  /** Vertex of the starting edge that fractions are measured from. */
  fromVertex?: number;
}

/**
 * Insert edge loops across the quad ring through `edge` (Maya Insert Edge
 * Loop). Ends of an open ring at n-gons get the new vertex added to their loop.
 */
export function insertEdgeLoop(mesh: Mesh, edge: number, options: LoopOptions = {}): OpOutput & { edges: number[] } {
  const topo = topology(mesh);
  if (edge < 0 || edge >= topo.edgeCount) throw new Error("Pick an edge to insert the loop.");
  const ring = edgeRingOrdered(mesh, edge);
  if (!ring.faces.length) throw new Error("Insert Edge Loop needs quads next to the edge.");
  // Walk the ring assigning each ring edge its "A side" vertex consistently.
  const sideA = new Map<number, number>();
  const startA = options.fromVertex !== undefined && (options.fromVertex === topo.edgeA[edge] || options.fromVertex === topo.edgeB[edge]) ? options.fromVertex : topo.edgeA[edge];
  sideA.set(edge, startA);
  // Propagate in both directions through ring faces.
  const ringFaceSet = new Set(ring.faces.filter((f) => mesh.faces[f].length === 4));
  const queue = [edge];
  for (let head = 0; head < queue.length; head++) {
    const e = queue[head];
    const a = sideA.get(e)!, b = topo.edgeA[e] === a ? topo.edgeB[e] : topo.edgeA[e];
    for (const f of topo.edgeFaces[e]) {
      const face = mesh.faces[f];
      if (!ringFaceSet.has(f)) continue;
      const sides = topo.faceEdges[f];
      const i = sides.indexOf(e);
      const opposite = sides[(i + 2) % 4];
      if (sideA.has(opposite)) continue;
      // The opposite edge's A vertex is the corner adjacent to `a` (not b).
      const ia = face.indexOf(a);
      const neighbors = [face[(ia + 1) % 4], face[(ia + 3) % 4]];
      const across = neighbors.find((n) => n !== b)!;
      sideA.set(opposite, across);
      queue.push(opposite);
    }
  }
  const ringEdges = [...sideA.keys()];
  const fractionsFor = (e: number): number[] => {
    if (options.distance !== undefined) {
      const l = len(sub(mesh.positions[topo.edgeA[e]], mesh.positions[topo.edgeB[e]]));
      return [Math.max(0.001, Math.min(0.999, options.distance / Math.max(l, 1e-12)))];
    }
    // Duplicate fractions would yield zero-width faces.
    return (options.fractions?.length ? options.fractions : [0.5]).map((t) => Math.max(0.001, Math.min(0.999, t))).sort((x, y) => x - y)
      .filter((t, i, list) => i === 0 || t - list[i - 1] > 1e-6);
  };
  const work = new Work(mesh);
  // New points per ring edge ordered from A to B.
  const points = new Map<number, number[]>();
  for (const e of ringEdges) {
    const a = sideA.get(e)!, b = topo.edgeA[e] === a ? topo.edgeB[e] : topo.edgeA[e];
    points.set(e, fractionsFor(e).map((t) => work.edgePoint(a, b, t)));
  }
  const newEdgePairs: Array<[number, number]> = [];
  // Split ring quads.
  for (const f of ringFaceSet) {
    const face = mesh.faces[f], uv = mesh.faceUVs[f];
    const sides = topo.faceEdges[f];
    const k = sides.findIndex((e) => sideA.has(e) && sideA.has(sides[(sides.indexOf(e) + 2) % 4]));
    if (k < 0) continue;
    // Rotate so the face reads [p, q, r, s] with ring edges p-q and r-s.
    const p = face[k], q = face[(k + 1) % 4], r = face[(k + 2) % 4], s = face[(k + 3) % 4];
    const tp = uv[k], tq = uv[(k + 1) % 4], tr = uv[(k + 2) % 4], ts = uv[(k + 3) % 4];
    const e1 = sides[k], e2 = sides[(k + 2) % 4];
    const fromP = sideA.get(e1) === p;
    // Points along p->q and along s->r (same rail direction).
    let pq = points.get(e1)!; if (!fromP) pq = [...pq].reverse();
    const fromS = sideA.get(e2) === s;
    let sr = points.get(e2)!; if (!fromS) sr = [...sr].reverse();
    const fracPQ = (fromP ? fractionsFor(e1) : fractionsFor(e1).map((t) => 1 - t).reverse());
    const fracSR = (fromS ? fractionsFor(e2) : fractionsFor(e2).map((t) => 1 - t).reverse());
    const uvPQ = fracPQ.map((t) => work.lerpUV(tp, tq, t));
    const uvSR = fracSR.map((t) => work.lerpUV(ts, tr, t));
    const railP = [p, ...pq, q], railS = [s, ...sr, r];
    const uvRailP = [tp, ...uvPQ, tq], uvRailS = [ts, ...uvSR, tr];
    const material = mesh.faceMaterials[f];
    for (let i = 0; i + 1 < railP.length; i++) {
      const loop = [railP[i], railP[i + 1], railS[i + 1], railS[i]];
      const loopUV = [uvRailP[i], uvRailP[i + 1], uvRailS[i + 1], uvRailS[i]];
      if (i === 0) { work.faces[f] = loop; work.faceUVs[f] = loopUV; }
      else work.face(loop, loopUV, material);
    }
    for (let i = 0; i < pq.length; i++) newEdgePairs.push([pq[i], sr[i]]);
  }
  // Non-ring faces that touch a ring edge (n-gons at open ends) get the points spliced in.
  for (const e of ringEdges) {
    for (const f of topo.edgeFaces[e]) {
      if (ringFaceSet.has(f)) continue;
      const face = work.faces[f], uv = work.faceUVs[f];
      const a = sideA.get(e)!, b = topo.edgeA[e] === a ? topo.edgeB[e] : topo.edgeA[e];
      for (let i = 0; i < face.length; i++) {
        const x = face[i], y = face[(i + 1) % face.length];
        if (!((x === a && y === b) || (x === b && y === a))) continue;
        const pts = x === a ? points.get(e)! : [...points.get(e)!].reverse();
        const fr = x === a ? fractionsFor(e) : fractionsFor(e).map((t) => 1 - t).reverse();
        const ts = fr.map((t) => work.lerpUV(uv[i], uv[(i + 1) % face.length], t));
        work.faces[f] = [...face.slice(0, i + 1), ...pts, ...face.slice(i + 1)];
        work.faceUVs[f] = [...uv.slice(0, i + 1), ...ts, ...uv.slice(i + 1)];
        break;
      }
    }
  }
  const result = work.toMesh(false).mesh;
  const rt = topology(result);
  return { mesh: result, edges: newEdgePairs.map(([a, b]) => rt.edgeIndex(a, b)).filter((x) => x >= 0) };
}

// ------------------------------------------------------------------ split
// Points already inserted on each original edge, per working copy, so a second
// point on the same edge goes into the sub-segment that brackets it.
const edgeSplits = new WeakMap<Work, Map<string, Array<{ t: number; id: number }>>>();

/**
 * Insert a vertex on edge a-b at t into every face that uses that edge. Pass
 * `faces` (the edge's faces before any split) to avoid scanning every face.
 */
export function insertPointOnEdge(work: Work, a: number, b: number, t: number, faces?: Iterable<number>): number {
  const id = work.edgePoint(a, b, t);
  if (id === a || id === b) return id;
  let splits = edgeSplits.get(work);
  if (!splits) { splits = new Map(); edgeSplits.set(work, splits); }
  const lo = Math.min(a, b), hi = Math.max(a, b), u = a === lo ? t : 1 - t, key = `${lo}_${hi}`;
  const list = splits.get(key) ?? [];
  if (list.some((s) => s.id === id)) return id;
  let x = lo, y = hi, ux = 0, uy = 1;
  for (const s of list) {
    if (s.t < u && s.t > ux) { ux = s.t; x = s.id; }
    if (s.t > u && s.t < uy) { uy = s.t; y = s.id; }
  }
  list.push({ t: u, id });
  splits.set(key, list);
  const local = (u - ux) / (uy - ux);
  for (const f of faces ?? work.faces.keys()) {
    const face = work.faces[f];
    for (let i = 0; i < face.length; i++) {
      const p = face[i], q = face[(i + 1) % face.length];
      if (!((p === x && q === y) || (p === y && q === x))) continue;
      const uv = work.faceUVs[f];
      const newUV = work.lerpUV(uv[i], uv[(i + 1) % face.length], p === x ? local : 1 - local);
      work.faces[f] = [...face.slice(0, i + 1), id, ...face.slice(i + 1)];
      work.faceUVs[f] = [...uv.slice(0, i + 1), newUV, ...uv.slice(i + 1)];
      break;
    }
  }
  return id;
}

/** Split a face between two of its vertices; returns the new face index or -1. */
export function splitFaceBetween(work: Work, f: number, va: number, vb: number): number {
  const face = work.faces[f];
  const i = face.indexOf(va), j = face.indexOf(vb);
  if (i < 0 || j < 0) return -1;
  const parts = splitLoop(face, work.faceUVs[f], i, j);
  if (!parts) return -1;
  work.faces[f] = parts[0].loop; work.faceUVs[f] = parts[0].uvs;
  return work.face(parts[1].loop, parts[1].uvs, work.faceMaterials[f]);
}

function faceWith(work: Work, a: number, b: number, exclude = -1): number {
  for (let f = 0; f < work.faces.length; f++) {
    if (f === exclude) continue;
    const face = work.faces[f];
    if (face.includes(a) && face.includes(b)) {
      const i = face.indexOf(a), j = face.indexOf(b), n = face.length;
      if ((i + 1) % n !== j && (j + 1) % n !== i) return f;
    }
  }
  return -1;
}

/** Maya Connect Components for edges: join midpoints of selected edges across faces. */
export function connectEdges(mesh: Mesh, edges: number[], slide = 0.5): OpOutput & { edges: number[] } {
  const topo = topology(mesh);
  const selected = new Set(edges.filter((e) => e >= 0 && e < topo.edgeCount));
  const work = new Work(mesh);
  const mid = new Map<number, number>();
  for (const e of selected) mid.set(e, insertPointOnEdge(work, topo.edgeA[e], topo.edgeB[e], slide, topo.edgeFaces[e]));
  const created: Array<[number, number]> = [];
  for (let f = 0; f < mesh.faces.length; f++) {
    const sides = topo.faceEdges[f].filter((e) => selected.has(e));
    if (sides.length < 2) continue;
    const pts = sides.map((e) => mid.get(e)!);
    // Faces are only split while visiting them, so face f still holds its own points.
    const face = pts.every((p) => work.faces[f].includes(p)) ? f : work.faces.findIndex((loop) => pts.every((p) => loop.includes(p)));
    if (face < 0) continue;
    if (pts.length === 2) {
      if (splitFaceBetween(work, face, pts[0], pts[1]) >= 0) created.push([pts[0], pts[1]]);
    } else {
      // 3+ edges: connect each midpoint to a new center vertex.
      const loop = work.faces[face], uv = work.faceUVs[face];
      let c: V3 = [0, 0, 0];
      for (const p of pts) c = add(c, work.positions[p]);
      const center = work.vertex(scale(c, 1 / pts.length));
      let tc: [number, number] = [0, 0];
      for (const t of uv) tc = [tc[0] + work.uvs[t][0] / uv.length, tc[1] + work.uvs[t][1] / uv.length];
      const centerUV = work.uv(tc);
      const order = pts.map((p) => loop.indexOf(p)).sort((a, b) => a - b);
      const material = work.faceMaterials[face];
      for (let k = 0; k < order.length; k++) {
        const from = order[k], to = order[(k + 1) % order.length];
        const vs: number[] = [], ts: number[] = [];
        for (let i = from; ; i = (i + 1) % loop.length) { vs.push(loop[i]); ts.push(uv[i]); if (i === to) break; }
        vs.push(center); ts.push(centerUV);
        if (k === 0) { work.faces[face] = vs; work.faceUVs[face] = ts; } else work.face(vs, ts, material);
      }
      for (const p of pts) created.push([p, center]);
    }
  }
  const result = work.toMesh(false).mesh;
  const rt = topology(result);
  return { mesh: result, edges: created.map(([a, b]) => rt.edgeIndex(a, b)).filter((x) => x >= 0) };
}

/** Connect selected vertices that share a face. */
export function connectVertices(mesh: Mesh, vertices: number[]): OpOutput & { edges: number[] } {
  const topo = topology(mesh);
  const work = new Work(mesh);
  const set = [...new Set(vertices)].filter((v) => v >= 0 && v < mesh.positions.length);
  const created: Array<[number, number]> = [];
  for (let i = 0; i < set.length; i++) for (let j = i + 1; j < set.length; j++) {
    // Only pairs that share a face can connect (splits keep that property).
    if (!(topo.vertexFaces[set[i]] ?? []).some((f) => mesh.faces[f].includes(set[j]))) continue;
    const f = faceWith(work, set[i], set[j]);
    if (f >= 0 && splitFaceBetween(work, f, set[i], set[j]) >= 0) created.push([set[i], set[j]]);
  }
  const result = work.toMesh(false).mesh;
  const rt = topology(result);
  return { mesh: result, edges: created.map(([a, b]) => rt.edgeIndex(a, b)).filter((x) => x >= 0) };
}

export type CutPoint = { kind: "vertex"; vertex: number } | { kind: "edge"; a: number; b: number; t: number } | { kind: "face"; face: number; position: V3 };

/**
 * Multi-Cut: connect consecutive cut points through the faces they share.
 * Free face points create vertices inside faces (splitting into a fan-free chain).
 */
export function multiCut(mesh: Mesh, points: CutPoint[]): OpOutput & { edges: number[] } {
  if (points.length < 2) throw new Error("Place at least two cut points.");
  const topo = topology(mesh);
  const work = new Work(mesh);
  const ids: number[] = [];
  const interiorOf: Array<V3 | null> = [];
  for (const p of points) {
    if (p.kind === "vertex") { ids.push(p.vertex); interiorOf.push(null); }
    else if (p.kind === "edge") {
      const e = topo.edgeIndex(p.a, p.b);
      ids.push(insertPointOnEdge(work, p.a, p.b, p.t, e >= 0 ? topo.edgeFaces[e] : undefined)); interiorOf.push(null);
    }
    else { ids.push(work.vertex(p.position)); interiorOf.push(p.position); }
  }
  const created: Array<[number, number]> = [];
  // Free points inside a face: connect into the face with "dangling" chains by
  // splitting from the previous boundary vertex through the interior point(s).
  let i = 0;
  while (i + 1 < ids.length) {
    const a = ids[i];
    if (interiorOf[i + 1] !== null) {
      // Collect a run of interior points until the next boundary point.
      let j = i + 1;
      while (j < ids.length && interiorOf[j] !== null) j++;
      if (j >= ids.length) break; // chain must end on a boundary point
      const b = ids[j];
      const f = faceWith(work, a, b);
      if (f >= 0) {
        const interior = ids.slice(i + 1, j);
        const face = work.faces[f], uv = work.faceUVs[f];
        const ia = face.indexOf(a), ib = face.indexOf(b);
        const parts = splitLoop(face, uv, ia, ib);
        if (parts) {
          // One shared UV per interior point (no seam along the cut), interpolated from the corners.
          const uvAB = interior.map((_, k) => work.uv(interiorUV(work, face, uv, interiorOf[i + 1 + k]!)));
          const chainAB = interior, chainBA = [...interior].reverse(), uvBA = [...uvAB].reverse();
          // part0 runs a..b, part1 runs b..a; insert interior chain.
          work.faces[f] = [...parts[0].loop, ...chainBA];
          work.faceUVs[f] = [...parts[0].uvs, ...uvBA];
          work.face([...parts[1].loop, ...chainAB], [...parts[1].uvs, ...uvAB], work.faceMaterials[f]);
          const chain = [a, ...interior, b];
          for (let k = 0; k + 1 < chain.length; k++) created.push([chain[k], chain[k + 1]]);
        }
      }
      i = j;
      continue;
    }
    const b = ids[i + 1];
    const f = faceWith(work, a, b);
    if (f >= 0 && splitFaceBetween(work, f, a, b) >= 0) created.push([a, b]);
    i++;
  }
  // Compact: interior points that found no face would be left floating.
  const { mesh: result, vertexMap } = work.toMesh(true);
  const rt = topology(result);
  return { mesh: result, edges: created.map(([a, b]) => rt.edgeIndex(vertexMap![a], vertexMap![b])).filter((x) => x >= 0) };
}

/** Inverse-distance blend of a face's corner UVs at a point inside it. */
function interiorUV(work: Work, face: number[], uv: number[], p: V3): [number, number] {
  let sum = 0, u = 0, v = 0;
  for (let k = 0; k < face.length; k++) {
    const d = dist(work.positions[face[k]], p), t = work.uvs[uv[k]];
    if (d < 1e-12) return [t[0], t[1]];
    const w = 1 / (d * d);
    sum += w; u += t[0] * w; v += t[1] * w;
  }
  return [u / sum, v / sum];
}

// ------------------------------------------------------------------ bridge
export interface BridgeParams { divisions: number; twist: number; taper: number; reverse: boolean }

/** Bridge two border edge chains (equal edge counts) with quads. */
export function bridgeEdges(mesh: Mesh, edges: number[], params: Partial<BridgeParams> = {}): OpOutput & { faces: number[] } {
  const p = { divisions: 0, twist: 0, taper: 1, reverse: false, ...params };
  const topo = topology(mesh);
  const border = edges.filter((e) => topo.edgeFaces[e]?.length === 1);
  const groups = edgeGroups(mesh, border);
  if (groups.length !== 2) throw new Error("Bridge needs two separate border edge selections (or two face selections).");
  const chains = groups.map((g) => orientedChain(mesh, g));
  const [A, B] = chains;
  if (A.edges !== B.edges) throw new Error(`Bridge needs the same number of edges on both sides (${A.edges} vs ${B.edges}).`);
  if (A.closed !== B.closed) throw new Error("Bridge needs two closed loops or two open chains.");
  const L1 = A.vertices;
  // Second side runs against its own face direction (see bridge orientation rule).
  let L2 = [...B.vertices].reverse();
  const n = L1.length;
  if (A.closed) {
    // Choose rotation minimizing total distance, then apply twist.
    let best = 0, bestCost = Infinity;
    for (let s = 0; s < n; s++) {
      let cost = 0;
      for (let i = 0; i < n; i++) cost += dist(mesh.positions[L1[i]], mesh.positions[L2[(i + s) % n]]);
      if (cost < bestCost) { bestCost = cost; best = s; }
    }
    const shift = (best + Math.round(p.twist) + n * 100) % n;
    L2 = L2.map((_, i) => L2[(i + shift) % n]);
  } else {
    // Open chains: the reversal rule already aligns them; verify and fix if crossed.
    const straight = dist(mesh.positions[L1[0]], mesh.positions[L2[0]]) + dist(mesh.positions[L1[n - 1]], mesh.positions[L2[n - 1]]);
    const crossed = dist(mesh.positions[L1[0]], mesh.positions[L2[n - 1]]) + dist(mesh.positions[L1[n - 1]], mesh.positions[L2[0]]);
    if (crossed < straight * 0.7) throw new Error("Bridge edges face the same way; flip normals on one side first.");
  }
  const work = new Work(mesh);
  const divisions = Math.max(0, Math.round(p.divisions));
  const rings: number[][] = [L1];
  const c1 = centroid(mesh, L1), c2 = centroid(mesh, L2);
  for (let k = 1; k <= divisions; k++) {
    const t = k / (divisions + 1);
    const c = lerp(c1, c2, t);
    const taper = 1 + (p.taper - 1) * Math.sin(Math.PI * t);
    rings.push(L1.map((v, i) => {
      const q = lerp(mesh.positions[v], mesh.positions[L2[i]], t);
      return work.vertex(add(c, scale(sub(q, c), taper)));
    }));
  }
  rings.push(L2);
  const faces: number[] = [];
  const material = mesh.faceMaterials[topo.edgeFaces[border[0]][0]] ?? "lambert1";
  const segs = A.closed ? n : n - 1;
  for (let k = 0; k + 1 < rings.length; k++) {
    for (let i = 0; i < segs; i++) {
      const i1 = (i + 1) % n;
      const loop = [rings[k][i1], rings[k][i], rings[k + 1][i], rings[k + 1][i1]];
      const uvs = [work.uv([(i + 1) / segs, k / (rings.length - 1)]), work.uv([i / segs, k / (rings.length - 1)]), work.uv([i / segs, (k + 1) / (rings.length - 1)]), work.uv([(i + 1) / segs, (k + 1) / (rings.length - 1)])];
      faces.push(work.face(p.reverse ? [...loop].reverse() : loop, p.reverse ? [...uvs].reverse() : uvs, material));
    }
  }
  return { mesh: work.toMesh(false).mesh, faces };
}

function centroid(mesh: Mesh, vertices: number[]): V3 {
  let c: V3 = [0, 0, 0];
  for (const v of vertices) c = add(c, mesh.positions[v]);
  return scale(c, 1 / Math.max(1, vertices.length));
}

/** Border chain ordered along its face's winding. */
function orientedChain(mesh: Mesh, edges: number[]): { vertices: number[]; closed: boolean; edges: number } {
  const topo = topology(mesh);
  const chain = chainVertices(mesh, edges);
  const v = chain.vertices;
  if (v.length >= 2) {
    // Check direction of the first edge in its face.
    const e = topo.edgeIndex(v[0], v[1]);
    const f = topo.edgeFaces[e][0];
    const face = mesh.faces[f];
    const i = face.indexOf(v[0]);
    if (face[(i + 1) % face.length] !== v[1]) v.reverse();
    if (chain.closed && v.length) { /* closed loops can start anywhere */ }
  }
  return { vertices: v, closed: chain.closed, edges: edges.length };
}

/** Bridge two face regions: delete them and bridge the resulting borders. */
export function bridgeFaces(mesh: Mesh, faces: number[], params: Partial<BridgeParams> = {}): OpOutput & { faces: number[] } {
  const topo = topology(mesh);
  const set = new Set(faces);
  // Region borders become new borders after deleting the faces.
  const borderPairs: Array<[number, number]> = [];
  for (const f of faces) for (const e of topo.faceEdges[f]) {
    const inside = topo.edgeFaces[e].filter((g) => set.has(g)).length;
    if (inside === 1 && topo.edgeFaces[e].length === 2) borderPairs.push([topo.edgeA[e], topo.edgeB[e]]);
  }
  const work = new Work(mesh);
  work.removeFaces(set);
  const removed = work.toMesh(false).mesh;
  const rt = topology(removed);
  const edges = borderPairs.map(([a, b]) => rt.edgeIndex(a, b)).filter((e) => e >= 0);
  const result = bridgeEdges(removed, edges, params);
  const out = new Work(result.mesh).toMesh(true);
  // Compaction only renumbers vertices; face ids hold unless cleanup dropped faces.
  return { mesh: out.mesh, faces: out.mesh.faces.length === result.mesh.faces.length ? result.faces : [] };
}

/** Insert loops on both sides of the selected edges (Offset Edge Loop). */
export function offsetEdgeLoops(mesh: Mesh, edges: number[], distance: number): OpOutput {
  const topo = topology(mesh);
  const selected = new Set(edges.filter((e) => e >= 0 && e < topo.edgeCount));
  const loopVertices = new Set([...selected].flatMap((e) => [topo.edgeA[e], topo.edgeB[e]]));
  // Plan on the original mesh: one insertion per distinct ring of rung edges
  // (edges leaving the selection beside a selected edge), measured from the
  // selection side. Insertions append vertices only, so the (loop vertex,
  // other end) pairs still name the rung edges after earlier insertions.
  const covered = new Set<number>();
  const starts: Array<[number, number]> = [];
  for (const v of loopVertices) for (const e of topo.vertexEdges[v] ?? []) {
    if (selected.has(e) || covered.has(e)) continue;
    const o = otherVertex(topo, e, v);
    if (loopVertices.has(o)) continue;
    const beside = topo.vertexEdges[v].some((s) => selected.has(s) && topo.edgeFaces[s].some((f) => topo.edgeFaces[e].includes(f)));
    if (!beside) continue;
    const ring = edgeRingOrdered(mesh, e);
    if (!ring.faces.length) continue;
    for (const x of ring.edges) covered.add(x);
    starts.push([v, o]);
  }
  let current = mesh;
  for (const [v, o] of starts) {
    const e = topology(current).edgeIndex(v, o);
    if (e < 0) continue;
    try { current = insertEdgeLoop(current, e, { distance, fromVertex: v }).mesh; } catch { /* rung without quads */ }
  }
  return { mesh: current };
}

/** Rotate a face region around one of its border edges (Maya Wedge). */
export function wedgeAxis(mesh: Mesh, faces: number[], edge: number): { origin: V3; axis: V3 } {
  const topo = topology(mesh);
  const a = mesh.positions[topo.edgeA[edge]], b = mesh.positions[topo.edgeB[edge]];
  let axis = normalize(sub(b, a));
  // Orient the axis so positive angles swing the faces "up" along their normal.
  const normal = polygonNormal(faces.flatMap((f) => mesh.faces[f]).map((v) => mesh.positions[v]));
  const center = centroid(mesh, faces.flatMap((f) => mesh.faces[f]));
  const toCenter = sub(center, a);
  const side = dot(normal, [axis[1] * toCenter[2] - axis[2] * toCenter[1], axis[2] * toCenter[0] - axis[0] * toCenter[2], axis[0] * toCenter[1] - axis[1] * toCenter[0]]);
  if (side < 0) axis = scale(axis, -1);
  return { origin: a, axis };
}
