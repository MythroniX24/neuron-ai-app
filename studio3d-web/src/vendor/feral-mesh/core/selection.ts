import type { Mesh } from "./mesh.js";
import { otherVertex, topology, type Topology } from "./topology.js";

export type ComponentMode = "vertex" | "edge" | "face" | "uv";
export type SelectionMode = "object" | ComponentMode;

const unique = (values: Iterable<number>) => [...new Set(values)].sort((a, b) => a - b);

/** Vertices touched by a component selection. */
export function componentVertices(mesh: Mesh, mode: SelectionMode, ids: number[]): number[] {
  if (mode === "vertex") return unique(ids);
  if (mode === "face") return unique(ids.flatMap((f) => mesh.faces[f] ?? []));
  if (mode === "edge") {
    const topo = topology(mesh);
    return unique(ids.flatMap((e) => (e < topo.edgeCount ? [topo.edgeA[e], topo.edgeB[e]] : [])));
  }
  if (mode === "uv") {
    const set = new Set(ids), out = new Set<number>();
    mesh.faceUVs.forEach((loop, f) => loop.forEach((t, i) => { if (set.has(t)) out.add(mesh.faces[f][i]); }));
    return unique(out);
  }
  return [];
}

/** Maya "Convert Selection" rules (vertex->edges/faces use touching components). */
export function convertComponents(mesh: Mesh, from: ComponentMode, to: ComponentMode, ids: number[]): number[] {
  if (from === to) return unique(ids);
  const topo = topology(mesh);
  if (to === "vertex") return componentVertices(mesh, from, ids);
  if (to === "uv") {
    const vertices = new Set(componentVertices(mesh, from, ids));
    const faces = from === "face" ? new Set(ids) : null;
    const out = new Set<number>();
    mesh.faceUVs.forEach((loop, f) => loop.forEach((t, i) => {
      if (faces ? faces.has(f) : vertices.has(mesh.faces[f][i])) out.add(t);
    }));
    return unique(out);
  }
  if (to === "edge") {
    if (from === "face") return unique(ids.flatMap((f) => topo.faceEdges[f] ?? []));
    const vertices = componentVertices(mesh, from, ids);
    return unique(vertices.flatMap((v) => topo.vertexEdges[v] ?? []));
  }
  // to face
  if (from === "edge") return unique(ids.flatMap((e) => topo.edgeFaces[e] ?? []));
  const vertices = componentVertices(mesh, from, ids);
  return unique(vertices.flatMap((v) => topo.vertexFaces[v] ?? []));
}

/** Vertex-to-vertex conversion that keeps only fully enclosed components. */
export function containedComponents(mesh: Mesh, to: "edge" | "face", vertexIds: number[]): number[] {
  const set = new Set(vertexIds), topo = topology(mesh);
  if (to === "edge") {
    const out: number[] = [];
    for (let e = 0; e < topo.edgeCount; e++) if (set.has(topo.edgeA[e]) && set.has(topo.edgeB[e])) out.push(e);
    return out;
  }
  return mesh.faces.map((face, f) => (face.every((v) => set.has(v)) ? f : -1)).filter((f) => f >= 0);
}

// ---------------------------------------------------------------------------
// Loops, rings and paths

/** Edge that continues an edge loop through vertex v, or -1 at a pole. */
function continueLoop(topo: Topology, edge: number, v: number): number {
  const incident = topo.vertexEdges[v] ?? [];
  const facesOfEdge = new Set(topo.edgeFaces[edge]);
  const border = topo.edgeFaces[edge].length === 1;
  if (border) {
    // Follow the border; only through simple border vertices (3 edges or 2).
    const others = incident.filter((e) => e !== edge && topo.edgeFaces[e].length === 1);
    if (others.length !== 1) return -1;
    if (incident.length > 3) return -1;
    return others[0];
  }
  if (incident.length === 3) {
    // Rim of an n-gon hub (cylinder / cone cap): keep walking along the hub's
    // border, like Maya and Blender. Quads-only valence-3 corners still stop.
    const others = topo.edgeFaces[edge].filter((f) => topo.faceEdges[f].length !== 4);
    const big = others.filter((f) => topo.faceEdges[f].length > 4);
    const hub = others.length === 1 ? others[0] : big.length === 1 ? big[0] : -1;
    if (hub < 0) return -1;
    const next = incident.filter((e) => e !== edge && topo.edgeFaces[e].includes(hub));
    return next.length === 1 ? next[0] : -1;
  }
  if (incident.length !== 4) return -1;
  const candidates = incident.filter((e) => e !== edge && !topo.edgeFaces[e].some((f) => facesOfEdge.has(f)));
  return candidates.length === 1 ? candidates[0] : -1;
}

export interface OrderedLoop { edges: number[]; vertices: number[]; closed: boolean }

/** Edge loop through `edge`, ordered from one end to the other. */
export function edgeLoopOrdered(mesh: Mesh, edge: number): OrderedLoop {
  const topo = topology(mesh);
  if (edge < 0 || edge >= topo.edgeCount) return { edges: [], vertices: [], closed: false };
  const walk = (start: number, from: number) => {
    const edges: number[] = [], vertices: number[] = [];
    let e = start, v = from;
    const seen = new Set([start]);
    for (let guard = 0; guard < topo.edgeCount; guard++) {
      const next = continueLoop(topo, e, v);
      if (next < 0) break;
      if (next === start) return { edges, vertices, closed: true };
      if (seen.has(next)) break;
      seen.add(next);
      v = otherVertex(topo, next, v);
      edges.push(next); vertices.push(v);
      e = next;
    }
    return { edges, vertices, closed: false };
  };
  const a = topo.edgeA[edge], b = topo.edgeB[edge];
  const forward = walk(edge, b);
  if (forward.closed) return { edges: [edge, ...forward.edges], vertices: [a, b, ...forward.vertices.slice(0, -1)], closed: true };
  const backward = walk(edge, a);
  return {
    edges: [...backward.edges.reverse(), edge, ...forward.edges],
    vertices: [...backward.vertices.reverse(), a, b, ...forward.vertices],
    closed: false,
  };
}

export const edgeLoop = (mesh: Mesh, edge: number) => edgeLoopOrdered(mesh, edge).edges;

/** Opposite side of a quad across `edge`, or -1. */
function oppositeInQuad(topo: Topology, face: number, edge: number): number {
  const sides = topo.faceEdges[face];
  if (!sides || sides.length !== 4) return -1;
  const i = sides.indexOf(edge);
  return i < 0 ? -1 : sides[(i + 2) % 4];
}

export interface OrderedRing { edges: number[]; faces: number[]; closed: boolean }

export function edgeRingOrdered(mesh: Mesh, edge: number): OrderedRing {
  const topo = topology(mesh);
  if (edge < 0 || edge >= topo.edgeCount) return { edges: [], faces: [], closed: false };
  const walk = (startFace: number) => {
    const edges: number[] = [], faces: number[] = [];
    const seen = new Set<number>();
    let e = edge, f = startFace;
    for (let guard = 0; guard < topo.edgeCount; guard++) {
      const next = oppositeInQuad(topo, f, e);
      if (next < 0) break;
      faces.push(f);
      if (next === edge) return { edges, faces, closed: true };
      if (seen.has(next)) break;
      seen.add(next);
      edges.push(next);
      const across = topo.edgeFaces[next].filter((x) => x !== f);
      if (across.length !== 1) break;
      e = next; f = across[0];
    }
    return { edges, faces, closed: false };
  };
  const adjacent = topo.edgeFaces[edge];
  if (!adjacent.length) return { edges: [edge], faces: [], closed: false };
  const forward = walk(adjacent[0]);
  if (forward.closed || adjacent.length < 2) return { edges: [edge, ...forward.edges], faces: forward.faces, closed: forward.closed };
  const backward = walk(adjacent[1]);
  return { edges: [...backward.edges.reverse(), edge, ...forward.edges], faces: [...backward.faces.reverse(), ...forward.faces], closed: false };
}

export const edgeRing = (mesh: Mesh, edge: number) => edgeRingOrdered(mesh, edge).edges;

/** Faces of the quad strip crossing `edge` (Maya face loop in that direction). */
export function faceLoopAcross(mesh: Mesh, edge: number): { faces: number[]; closed: boolean } {
  const ring = edgeRingOrdered(mesh, edge);
  return { faces: ring.faces, closed: ring.closed };
}

/** Face loop through two adjacent faces. */
export function faceLoop(mesh: Mesh, faceA: number, faceB: number): number[] {
  const topo = topology(mesh);
  const shared = (topo.faceEdges[faceA] ?? []).find((e) => topo.edgeFaces[e].includes(faceB));
  if (shared === undefined) return [];
  return faceLoopAcross(mesh, shared).faces;
}

function between<T>(list: T[], a: T, b: T, closed: boolean): T[] | null {
  const i = list.indexOf(a), j = list.indexOf(b);
  if (i < 0 || j < 0) return null;
  const lo = Math.min(i, j), hi = Math.max(i, j);
  const direct = list.slice(lo, hi + 1);
  if (!closed) return direct;
  const wrap = [...list.slice(hi), ...list.slice(0, lo + 1)];
  return wrap.length < direct.length ? wrap : direct;
}

/** Maya Shift+double-click between two edges: partial loop, ring, or full loop/ring when adjacent. */
export function edgesBetween(mesh: Mesh, from: number, to: number): number[] {
  const topo = topology(mesh);
  const loop = edgeLoopOrdered(mesh, from);
  if (loop.edges.includes(to)) {
    const sharesVertex = [topo.edgeA[to], topo.edgeB[to]].some((v) => v === topo.edgeA[from] || v === topo.edgeB[from]);
    return sharesVertex ? loop.edges : between(loop.edges, from, to, loop.closed) ?? [];
  }
  const ring = edgeRingOrdered(mesh, from);
  if (ring.edges.includes(to)) {
    const sharesFace = topo.edgeFaces[to].some((f) => topo.edgeFaces[from].includes(f));
    return sharesFace ? ring.edges : between(ring.edges, from, to, ring.closed) ?? [];
  }
  return shortestEdgePath(mesh, from, to);
}

/** Maya Shift+double-click between two faces. Adjacent faces give the whole loop. */
export function facesBetween(mesh: Mesh, from: number, to: number): number[] {
  const topo = topology(mesh);
  const shared = (topo.faceEdges[from] ?? []).find((e) => topo.edgeFaces[e].includes(to));
  if (shared !== undefined) return faceLoopAcross(mesh, shared).faces;
  // Search the two face loops through `from` for `to`.
  for (const e of topo.faceEdges[from] ?? []) {
    const loop = faceLoopAcross(mesh, e);
    const path = between(loop.faces, from, to, loop.closed);
    if (path) return path;
  }
  return [from, to];
}

/** Vertex loop or partial loop between two vertices. */
export function verticesBetween(mesh: Mesh, from: number, to: number): number[] {
  const topo = topology(mesh);
  const direct = topo.edgeIndex(from, to);
  if (direct >= 0) return edgeLoopOrdered(mesh, direct).vertices;
  for (const e of topo.vertexEdges[from] ?? []) {
    const loop = edgeLoopOrdered(mesh, e);
    const path = between(loop.vertices, from, to, loop.closed);
    if (path) return path;
  }
  return shortestVertexPath(mesh, from, to);
}

/**
 * Dijkstra over edges using geometric length (binary heap), from any of the
 * sources to the nearest target. Returns the vertex path, or [] if unreachable.
 */
function dijkstra(mesh: Mesh, sources: number[], targets: Set<number>): number[] {
  const topo = topology(mesh);
  const n = mesh.positions.length;
  const distance = new Float64Array(n).fill(Infinity), previous = new Int32Array(n).fill(-1);
  const heap: Array<[number, number]> = [];
  const push = (d: number, v: number) => {
    heap.push([d, v]);
    for (let i = heap.length - 1; i > 0;) { const p = (i - 1) >> 1; if (heap[p][0] <= heap[i][0]) break; [heap[p], heap[i]] = [heap[i], heap[p]]; i = p; }
  };
  const pop = () => {
    const top = heap[0], last = heap.pop()!;
    if (heap.length) {
      heap[0] = last;
      for (let i = 0; ;) {
        const l = 2 * i + 1, r = l + 1;
        let m = i;
        if (l < heap.length && heap[l][0] < heap[m][0]) m = l;
        if (r < heap.length && heap[r][0] < heap[m][0]) m = r;
        if (m === i) break;
        [heap[m], heap[i]] = [heap[i], heap[m]]; i = m;
      }
    }
    return top;
  };
  for (const s of sources) if (s >= 0 && s < n) { distance[s] = 0; push(0, s); }
  while (heap.length) {
    const [d, v] = pop();
    if (d > distance[v]) continue;
    if (targets.has(v)) {
      const path = [v];
      for (let x = v; previous[x] >= 0;) { x = previous[x]; path.push(x); }
      return path.reverse();
    }
    const p = mesh.positions[v];
    for (const e of topo.vertexEdges[v] ?? []) {
      const o = otherVertex(topo, e, v), q = mesh.positions[o];
      const nd = d + Math.hypot(p[0] - q[0], p[1] - q[1], p[2] - q[2]);
      if (nd < distance[o]) { distance[o] = nd; previous[o] = v; push(nd, o); }
    }
  }
  return [];
}

export function shortestVertexPath(mesh: Mesh, from: number, to: number): number[] {
  if (from === to) return [from];
  const path = dijkstra(mesh, [from], new Set([to]));
  return path.length ? path : [from, to];
}

/** Edge path between two edges, starting and ending at whichever endpoints are closest. */
export function shortestEdgePath(mesh: Mesh, from: number, to: number): number[] {
  const topo = topology(mesh);
  const path = dijkstra(mesh, [topo.edgeA[from], topo.edgeB[from]], new Set([topo.edgeA[to], topo.edgeB[to]]));
  const edges = new Set([from]);
  for (let i = 0; i + 1 < path.length; i++) { const e = topo.edgeIndex(path[i], path[i + 1]); if (e >= 0) edges.add(e); }
  edges.add(to);
  return [...edges];
}

// ---------------------------------------------------------------------------
// Grow, shrink, border, shell

export function growComponents(mesh: Mesh, mode: ComponentMode, ids: number[]): number[] {
  const topo = topology(mesh);
  if (mode === "vertex") {
    const out = new Set(ids);
    for (const v of ids) for (const f of topo.vertexFaces[v] ?? []) for (const w of mesh.faces[f]) out.add(w);
    return unique(out);
  }
  if (mode === "edge") {
    const out = new Set(ids);
    for (const e of ids) for (const v of [topo.edgeA[e], topo.edgeB[e]]) for (const x of topo.vertexEdges[v] ?? []) out.add(x);
    return unique(out);
  }
  if (mode === "face") {
    const out = new Set(ids);
    for (const f of ids) for (const v of mesh.faces[f] ?? []) for (const g of topo.vertexFaces[v] ?? []) out.add(g);
    return unique(out);
  }
  // UVs grow through the faces that use them (stays inside the UV shell).
  const set = new Set(ids), out = new Set(ids);
  for (const loop of mesh.faceUVs) if (loop.some((t) => set.has(t))) for (const t of loop) out.add(t);
  return unique(out);
}

export function shrinkComponents(mesh: Mesh, mode: ComponentMode, ids: number[]): number[] {
  const topo = topology(mesh);
  const set = new Set(ids);
  if (mode === "face") {
    return ids.filter((f) => mesh.faces[f].every((v) => (topo.vertexFaces[v] ?? []).every((g) => set.has(g))));
  }
  if (mode === "vertex") {
    return ids.filter((v) => (topo.vertexFaces[v] ?? []).every((f) => mesh.faces[f].every((w) => set.has(w))) && !(topo.vertexEdges[v] ?? []).some((e) => topo.edgeFaces[e].length === 1));
  }
  if (mode === "edge") {
    return ids.filter((e) => [topo.edgeA[e], topo.edgeB[e]].every((v) => (topo.vertexEdges[v] ?? []).every((x) => set.has(x))));
  }
  // UVs: keep those whose every face is fully selected.
  const partial = new Set<number>();
  for (const loop of mesh.faceUVs) if (loop.some((t) => !set.has(t))) for (const t of loop) partial.add(t);
  return ids.filter((t) => !partial.has(t));
}

/** Perimeter edges of a face set (or all mesh border edges when faces is null). */
export function borderEdges(mesh: Mesh, faces: number[] | null): number[] {
  const topo = topology(mesh);
  if (!faces) {
    const out: number[] = [];
    for (let e = 0; e < topo.edgeCount; e++) if (topo.edgeFaces[e].length === 1) out.push(e);
    return out;
  }
  const set = new Set(faces);
  const out = new Set<number>();
  for (const f of faces) for (const e of topo.faceEdges[f]) {
    const inside = topo.edgeFaces[e].filter((g) => set.has(g)).length;
    if (inside === 1) out.add(e);
  }
  return unique(out);
}

/** All faces connected (through shared vertices) to the given faces. */
export function shellFaces(mesh: Mesh, seeds: number[]): number[] {
  const topo = topology(mesh);
  const seen = new Set<number>(), stack = [...seeds];
  while (stack.length) {
    const f = stack.pop()!;
    if (seen.has(f) || f >= mesh.faces.length) continue;
    seen.add(f);
    for (const v of mesh.faces[f]) for (const g of topo.vertexFaces[v] ?? []) if (!seen.has(g)) stack.push(g);
  }
  return unique(seen);
}

export function shells(mesh: Mesh): number[][] {
  const assigned = new Int32Array(mesh.faces.length).fill(-1);
  const out: number[][] = [];
  for (let f = 0; f < mesh.faces.length; f++) {
    if (assigned[f] >= 0) continue;
    const shell = shellFaces(mesh, [f]);
    for (const g of shell) assigned[g] = out.length;
    out.push(shell);
  }
  return out;
}

export function allComponents(mesh: Mesh, mode: ComponentMode): number[] {
  const count = mode === "vertex" ? mesh.positions.length : mode === "edge" ? topology(mesh).edgeCount : mode === "face" ? mesh.faces.length : mesh.uvs.length;
  return Array.from({ length: count }, (_, i) => i);
}

export function invertComponents(mesh: Mesh, mode: ComponentMode, ids: number[]): number[] {
  const set = new Set(ids);
  return allComponents(mesh, mode).filter((i) => !set.has(i));
}

export function componentLimit(mesh: Mesh, mode: ComponentMode): number {
  return mode === "vertex" ? mesh.positions.length : mode === "edge" ? topology(mesh).edgeCount : mode === "face" ? mesh.faces.length : mesh.uvs.length;
}

/** Drop out-of-range indices (after topology changes). */
export function sanitizeComponents(mesh: Mesh, mode: ComponentMode, ids: number[]): number[] {
  const limit = componentLimit(mesh, mode);
  return unique(ids.filter((i) => Number.isInteger(i) && i >= 0 && i < limit));
}

/** UV shell (connected UV indices through faces) containing the given uvs. */
export function uvShell(mesh: Mesh, uvIds: number[]): number[] {
  const uvFaces = new Map<number, number[]>();
  mesh.faceUVs.forEach((loop, f) => loop.forEach((t) => { const list = uvFaces.get(t) ?? []; list.push(f); uvFaces.set(t, list); }));
  const seen = new Set<number>(), stack = [...uvIds];
  while (stack.length) {
    const t = stack.pop()!;
    if (seen.has(t)) continue;
    seen.add(t);
    for (const f of uvFaces.get(t) ?? []) for (const u of mesh.faceUVs[f]) if (!seen.has(u)) stack.push(u);
  }
  return unique(seen);
}
