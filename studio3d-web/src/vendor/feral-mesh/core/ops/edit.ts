import { cellHash } from "../hash.js";
import { degenerateAreaLimit, polygonAreaVector, polygonNormal, remapCreases, triangulatePolygon, type Mesh } from "../mesh.js";
import { borderLoops, topology } from "../topology.js";
import { add, cross, dot, len, normalize, scale, sub, type V2, type V3 } from "../vec.js";
import { chainVertices, cleanFaces, edgeGroups, Work } from "./common.js";

export interface OpOutput { mesh: Mesh; ids?: number[]; vertexMap?: Int32Array | null }

// ------------------------------------------------------------------ delete
export function deleteFaces(mesh: Mesh, faces: number[]): OpOutput {
  const work = new Work(mesh);
  work.removeFaces(new Set(faces));
  return { ...work.toMesh(true), ids: [] };
}

/** Merge faces across the given edges (Maya Delete Edge), cleaning winged vertices. */
export function dissolveEdges(mesh: Mesh, edges: number[], cleanVertices = true): OpOutput {
  const topo = topology(mesh);
  const selected = new Set(edges.filter((e) => topo.edgeFaces[e]?.length === 2 && topo.edgeFaces[e][0] !== topo.edgeFaces[e][1]));
  // Union faces across selected edges.
  const parent = mesh.faces.map((_, i) => i);
  const find = (x: number): number => { while (parent[x] !== x) { parent[x] = parent[parent[x]]; x = parent[x]; } return x; };
  for (const e of selected) { const [f, g] = topo.edgeFaces[e]; parent[find(f)] = find(g); }
  const groups = new Map<number, number[]>();
  mesh.faces.forEach((_, f) => { const r = find(f); const list = groups.get(r) ?? []; list.push(f); groups.set(r, list); });
  const work = new Work(mesh);
  const remove = new Set<number>();
  const endpoints = new Set<number>();
  for (const e of selected) { endpoints.add(topo.edgeA[e]); endpoints.add(topo.edgeB[e]); }
  for (const group of groups.values()) {
    if (group.length < 2) continue;
    // Directed half-edges of the group minus internal pairs.
    const halfEdges = new Map<number, Array<{ to: number; uv: number }>>();
    const internal = new Set<string>();
    for (const f of group) for (let i = 0; i < mesh.faces[f].length; i++) {
      const a = mesh.faces[f][i], b = mesh.faces[f][(i + 1) % mesh.faces[f].length];
      if (selected.has(topo.edgeIndex(a, b))) internal.add(`${a}>${b}`);
    }
    let count = 0;
    for (const f of group) for (let i = 0; i < mesh.faces[f].length; i++) {
      const a = mesh.faces[f][i], b = mesh.faces[f][(i + 1) % mesh.faces[f].length];
      if (internal.has(`${a}>${b}`) || internal.has(`${b}>${a}`)) continue;
      const list = halfEdges.get(a) ?? [];
      list.push({ to: b, uv: mesh.faceUVs[f][i] });
      halfEdges.set(a, list);
      count++;
    }
    if (![...halfEdges.values()].every((l) => l.length === 1)) continue; // non-simple boundary
    const start = halfEdges.keys().next().value as number | undefined;
    if (start === undefined) continue;
    const loop: number[] = [], uvs: number[] = [];
    let v = start;
    for (let guard = 0; guard <= count; guard++) {
      const step = halfEdges.get(v)![0];
      loop.push(v); uvs.push(step.uv);
      v = step.to;
      if (v === start) break;
    }
    if (loop.length !== count) continue; // more than one loop (hole) - cannot merge
    for (const f of group) remove.add(f);
    work.face(loop, uvs, mesh.faceMaterials[group[0]]);
  }
  work.removeFaces(remove);
  let result = work.toMesh(false).mesh;
  if (cleanVertices) result = removeWingedVertices(result, endpoints);
  const out = compactAndClean(result);
  return { mesh: out.mesh, ids: [], vertexMap: out.vertexMap };
}

function compactAndClean(mesh: Mesh) {
  const work = new Work(cleanFaces(mesh));
  return work.toMesh(true);
}

/** Remove vertices that have exactly two edges (they only bend a polygon edge). */
export function removeWingedVertices(mesh: Mesh, candidates: Iterable<number>): Mesh {
  const topo = topology(mesh);
  const drop = new Set<number>();
  for (const v of candidates) {
    const edges = topo.vertexEdges[v] ?? [];
    if (edges.length !== 2) continue;
    // Keep vertices that are corners of a border (two border edges at a sharp turn are still corners).
    const isBorder = edges.every((e) => topo.edgeFaces[e].length === 1);
    if (isBorder) {
      const [e1, e2] = edges;
      const o1 = topo.edgeA[e1] === v ? topo.edgeB[e1] : topo.edgeA[e1], o2 = topo.edgeA[e2] === v ? topo.edgeB[e2] : topo.edgeA[e2];
      const d1 = normalize(sub(mesh.positions[o1], mesh.positions[v])), d2 = normalize(sub(mesh.positions[o2], mesh.positions[v]));
      if (dot(d1, d2) > -0.98) continue;
    }
    drop.add(v);
  }
  if (!drop.size) return mesh;
  const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
  mesh.faces.forEach((face, f) => {
    const keep = face.map((v, i) => [v, mesh.faceUVs[f][i]] as const).filter(([v]) => !drop.has(v));
    if (keep.length < 3) return;
    faces.push(keep.map(([v]) => v)); faceUVs.push(keep.map(([, t]) => t)); faceMaterials.push(mesh.faceMaterials[f]);
  });
  return { ...mesh, faces, faceUVs, faceMaterials };
}

/** Maya Delete Vertex: dissolve vertices (merging surrounding faces). */
export function dissolveVertices(mesh: Mesh, vertices: number[]): OpOutput {
  const topo = topology(mesh);
  const edges = new Set<number>();
  for (const v of vertices) {
    const incident = topo.vertexEdges[v] ?? [];
    if (incident.length === 2) continue; // winged: removed below
    if (incident.some((e) => topo.edgeFaces[e].length !== 2)) continue; // border vertices with >2 edges stay
    // Dissolve all but one edge... all edges around v merge faces; v disappears.
    for (const e of incident) edges.add(e);
  }
  let result = mesh;
  let map: ArrayLike<number> | null = null;
  if (edges.size) { const r = dissolveEdges(result, [...edges], false); result = r.mesh; map = r.vertexMap ?? null; }
  // Selected vertices that survive with two edges (winged) are removed; track
  // them by index through the dissolve, never by position (coincident vertices).
  const candidates = vertices.map((v) => (map ? map[v] : v)).filter((v) => v !== undefined && v >= 0);
  const cleaned = removeWingedVerticesForce(result, candidates);
  const out = compactAndClean(cleaned);
  return { mesh: out.mesh, ids: [] };
}

function removeWingedVerticesForce(mesh: Mesh, candidates: number[]): Mesh {
  const topo = topology(mesh);
  const drop = new Set(candidates.filter((v) => (topo.vertexEdges[v]?.length ?? 0) <= 2));
  if (!drop.size) return mesh;
  const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
  mesh.faces.forEach((face, f) => {
    const keep = face.map((v, i) => [v, mesh.faceUVs[f][i]] as const).filter(([v]) => !drop.has(v));
    if (keep.length < 3) return;
    faces.push(keep.map(([v]) => v)); faceUVs.push(keep.map(([, t]) => t)); faceMaterials.push(mesh.faceMaterials[f]);
  });
  return { ...mesh, faces, faceUVs, faceMaterials };
}

// ------------------------------------------------------------------- merge
/** Merge vertex clusters (each cluster -> one vertex at its centroid or a target). */
export function mergeClusters(mesh: Mesh, clusters: number[][], targets?: Array<V3 | null>): OpOutput {
  const map = new Int32Array(mesh.positions.length).map((_, i) => i);
  const positions = mesh.positions.slice();
  clusters.forEach((cluster, k) => {
    if (cluster.length < 2) return;
    const rep = cluster.reduce((a, b) => (b < a ? b : a));
    let c: V3 = [0, 0, 0];
    for (const v of cluster) c = add(c, mesh.positions[v]);
    positions[rep] = targets?.[k] ?? scale(c, 1 / cluster.length);
    for (const v of cluster) map[v] = rep;
  });
  const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
  mesh.faces.forEach((face, f) => {
    const loop: number[] = [], uv: number[] = [];
    face.forEach((v, i) => {
      const m = map[v];
      if (loop.length && loop[loop.length - 1] === m) return;
      loop.push(m); uv.push(mesh.faceUVs[f][i]);
    });
    while (loop.length > 1 && loop[0] === loop[loop.length - 1]) { loop.pop(); uv.pop(); }
    if (loop.length < 3 || new Set(loop).size !== loop.length) return;
    faces.push(loop); faceUVs.push(uv); faceMaterials.push(mesh.faceMaterials[f]);
  });
  // Creases move onto the representatives (collapsed edges drop out).
  const creases = mesh.creases ? remapCreases(Object.fromEntries(Object.entries(mesh.creases).filter(([key]) => { const [a, b] = key.split("_").map(Number); return map[a] !== map[b]; })), map) : undefined;
  const edgeSmooth = mesh.edgeSmooth ? remapCreases(Object.fromEntries(Object.entries(mesh.edgeSmooth).filter(([key]) => { const [a, b] = key.split("_").map(Number); return map[a] !== map[b]; })), map) : undefined;
  const { creases: _old, edgeSmooth: _oldSmooth, ...rest } = mesh;
  const merged: Mesh = { ...rest, positions, faces, faceUVs, faceMaterials, ...(creases ? { creases } : {}), ...(edgeSmooth ? { edgeSmooth } : {}) };
  const out = new Work(merged).toMesh(true);
  const reps = clusters.map((c) => out.vertexMap![map[c[0]]]).filter((v) => v >= 0);
  return { mesh: out.mesh, ids: reps, vertexMap: out.vertexMap };
}

/** Maya Merge: vertices closer than threshold collapse together. Repeated or out-of-range indices are ignored. */
export function mergeByDistance(mesh: Mesh, selection: number[], threshold: number): OpOutput {
  const count = mesh.positions.length;
  // Each vertex once: a repeat would link the bucket chain back to itself.
  const vertices = [...new Set(selection)].filter((v) => Number.isInteger(v) && v >= 0 && v < count);
  const parent = Int32Array.from({ length: count }, (_, i) => i);
  const find = (x: number): number => {
    while (parent[x] !== x) { parent[x] = parent[parent[x]]; x = parent[x]; }
    return x;
  };
  // Bucket the vertices by grid cell (cell = threshold), chained through `next`; neighbours sit in the 27 cells around.
  const cell = Math.max(threshold, 1e-9);
  const heads = new Map<number, number>();
  const next = new Int32Array(count).fill(-1);
  const cellOf = (x: number) => Math.floor(x / cell);
  for (const v of vertices) {
    const p = mesh.positions[v];
    const h = cellHash(cellOf(p[0]), cellOf(p[1]), cellOf(p[2]));
    next[v] = heads.get(h) ?? -1;
    heads.set(h, v);
  }
  const limit = threshold * threshold;
  for (const v of vertices) {
    const p = mesh.positions[v];
    const cx = cellOf(p[0]), cy = cellOf(p[1]), cz = cellOf(p[2]);
    for (let dx = -1; dx <= 1; dx++) for (let dy = -1; dy <= 1; dy++) for (let dz = -1; dz <= 1; dz++) {
      for (let w = heads.get(cellHash(cx + dx, cy + dy, cz + dz)) ?? -1; w >= 0; w = next[w]) {
        if (w <= v) continue;
        const q = mesh.positions[w];
        const ex = p[0] - q[0], ey = p[1] - q[1], ez = p[2] - q[2];
        if (ex * ex + ey * ey + ez * ez <= limit) parent[find(w)] = find(v);
      }
    }
  }
  const clusters = new Map<number, number[]>();
  for (const v of vertices) { const r = find(v); const list = clusters.get(r) ?? []; list.push(v); clusters.set(r, list); }
  return mergeClusters(mesh, [...clusters.values()].filter((c) => c.length > 1));
}

/** Union vertex groups that share vertices (for collapse / merge to center). */
export function unionGroups(groups: number[][]): number[][] {
  const parent = new Map<number, number>();
  const find = (x: number): number => { let r = x; while (parent.has(r) && parent.get(r) !== r) r = parent.get(r)!; return r; };
  for (const g of groups) for (const v of g) if (!parent.has(v)) parent.set(v, v);
  for (const g of groups) for (let i = 1; i < g.length; i++) { const a = find(g[0]), b = find(g[i]); if (a !== b) parent.set(b, a); }
  const out = new Map<number, number[]>();
  for (const v of parent.keys()) { const r = find(v); const list = out.get(r) ?? []; list.push(v); out.set(r, list); }
  return [...out.values()];
}

// -------------------------------------------------------------------- flip
export function flipFaces(mesh: Mesh, faces: number[] | null): OpOutput {
  const set = faces ? new Set(faces) : null;
  return {
    mesh: {
      ...mesh,
      faces: mesh.faces.map((f, i) => (!set || set.has(i) ? [...f].reverse() : f)),
      faceUVs: mesh.faceUVs.map((f, i) => (!set || set.has(i) ? [...f].reverse() : f)),
    },
    ids: faces ?? undefined,
  };
}

/**
 * Make winding consistent per shell (faces joined through manifold edges). Closed shells then point outward; open
 * shells keep the winding the majority of their faces had. `ids` are the faces whose winding was reversed.
 */
export function conformNormals(mesh: Mesh): OpOutput {
  const topo = topology(mesh);
  const flip = new Int8Array(mesh.faces.length);
  const visited = new Uint8Array(mesh.faces.length);
  const owner = new Int32Array(mesh.faces.length).fill(-1);
  const faces = mesh.faces;
  const directed = (f: number, a: number, b: number) => {
    const face = faces[f], i = face.indexOf(a);
    const forward = face[(i + 1) % face.length] === b;
    return flip[f] ? !forward : forward;
  };
  for (let seed = 0; seed < faces.length; seed++) {
    if (visited[seed]) continue;
    const shell: number[] = [];
    const queue = [seed];
    visited[seed] = 1;
    for (let head = 0; head < queue.length; head++) {
      const f = queue[head];
      shell.push(f);
      topo.faceEdges[f].forEach((e) => {
        // Winding is only defined across a manifold edge; a crowded edge (a fin on a body) says nothing about it.
        if (topo.edgeFaces[e].length !== 2) return;
        const a = topo.edgeA[e], b = topo.edgeB[e];
        for (const g of topo.edgeFaces[e]) {
          if (g === f || visited[g]) continue;
          // Neighbors must traverse the shared edge in opposite directions.
          if (directed(f, a, b) === directed(g, a, b)) flip[g] = flip[g] ? 0 : 1;
          visited[g] = 1;
          queue.push(g);
        }
      });
    }
    // A closed shell points outward (positive signed volume). An open one has no inside, so it keeps the winding most
    // of its faces already have: the volume of an open surface says nothing about which side is its front.
    // Closed counts this shell's own faces on each edge, so a fin on a cube edge leaves the cube closed.
    for (const f of shell) owner[f] = seed;
    const closed = shell.every((f) => topo.faceEdges[f].every((e) => {
      let own = 0;
      for (const g of topo.edgeFaces[e]) if (owner[g] === seed) own++;
      return own === 2;
    }));
    let invert: boolean;
    if (closed) {
      let volume = 0;
      for (const f of shell) {
        const loop = flip[f] ? [...faces[f]].reverse() : faces[f];
        const a = mesh.positions[loop[0]];
        for (let i = 1; i + 1 < loop.length; i++) volume += dot(a, cross(mesh.positions[loop[i]], mesh.positions[loop[i + 1]]));
      }
      invert = volume < 0;
    } else {
      let flipped = 0;
      for (const f of shell) flipped += flip[f];
      invert = flipped * 2 > shell.length;
    }
    if (invert) for (const f of shell) flip[f] = flip[f] ? 0 : 1;
  }
  const toFlip: number[] = [];
  flip.forEach((x, f) => { if (x) toFlip.push(f); });
  return flipFaces(mesh, toFlip);
}

// ------------------------------------------------------------- triangulate
export function triangulateFaces(mesh: Mesh, faces: number[] | null): OpOutput {
  const work = new Work(mesh);
  const set = faces ? new Set(faces) : null;
  const remove = new Set<number>();
  const created: number[] = [];
  mesh.faces.forEach((face, f) => {
    if ((set && !set.has(f)) || face.length <= 3) { if (!set || set.has(f)) created.push(f); return; }
    const tris = triangulatePolygon(face.map((v) => mesh.positions[v]));
    for (const [a, b, c] of tris) created.push(work.face([face[a], face[b], face[c]], [mesh.faceUVs[f][a], mesh.faceUVs[f][b], mesh.faceUVs[f][c]], mesh.faceMaterials[f]));
    remove.add(f);
  });
  const map = work.removeFaces(remove);
  return { mesh: work.toMesh(false).mesh, ids: created.map((f) => map[f]).filter((f) => f >= 0) };
}

/** Pair up triangles into quads where they form reasonable quads. */
export function quadrangulateFaces(mesh: Mesh, faces: number[] | null, angleThreshold = 30): OpOutput {
  const topo = topology(mesh);
  const set = faces ? new Set(faces) : null;
  const candidates: Array<{ e: number; score: number }> = [];
  for (let e = 0; e < topo.edgeCount; e++) {
    const fs = topo.edgeFaces[e];
    if (fs.length !== 2 || fs.some((f) => mesh.faces[f].length !== 3 || (set && !set.has(f)))) continue;
    const n1 = polygonNormal(mesh.faces[fs[0]].map((v) => mesh.positions[v])), n2 = polygonNormal(mesh.faces[fs[1]].map((v) => mesh.positions[v]));
    const angle = Math.acos(Math.max(-1, Math.min(1, dot(n1, n2)))) * 180 / Math.PI;
    if (angle > angleThreshold) continue;
    const quad = mergedLoop(mesh, fs[0], fs[1], topo.edgeA[e], topo.edgeB[e]);
    if (!quad) continue;
    // Prefer quads with corner angles near 90 degrees and convexity.
    const pts = quad.loop.map((v) => mesh.positions[v]);
    const normal = polygonNormal(pts);
    let score = angle / 90, convex = true;
    for (let i = 0; i < 4; i++) {
      const p = pts[i], prev = pts[(i + 3) % 4], next = pts[(i + 1) % 4];
      const d1 = normalize(sub(prev, p)), d2 = normalize(sub(next, p));
      if (dot(cross(sub(next, p), sub(prev, p)), normal) <= 0) convex = false;
      score += Math.abs(dot(d1, d2));
    }
    if (!convex) continue;
    // Shared edge length vs diagonal: prefer removing the longest edge.
    score -= len(sub(mesh.positions[topo.edgeA[e]], mesh.positions[topo.edgeB[e]])) * 1e-6;
    candidates.push({ e, score });
  }
  candidates.sort((a, b) => a.score - b.score);
  const used = new Set<number>();
  const work = new Work(mesh);
  const remove = new Set<number>();
  for (const { e } of candidates) {
    const [f, g] = topo.edgeFaces[e];
    if (used.has(f) || used.has(g)) continue;
    const merged = mergedLoop(mesh, f, g, topo.edgeA[e], topo.edgeB[e])!;
    used.add(f); used.add(g); remove.add(f); remove.add(g);
    work.face(merged.loop, merged.uvs, mesh.faceMaterials[f]);
  }
  work.removeFaces(remove);
  return { mesh: work.toMesh(false).mesh };
}

/** Loop of two faces merged across their shared edge a-b. */
function mergedLoop(mesh: Mesh, f: number, g: number, a: number, b: number): { loop: number[]; uvs: number[] } | null {
  const rotateTo = (face: number[], uvs: number[], start: number) => { const i = face.indexOf(start); return { v: [...face.slice(i), ...face.slice(0, i)], t: [...uvs.slice(i), ...uvs.slice(0, i)] }; };
  const F = mesh.faces[f], G = mesh.faces[g];
  // In f the shared edge runs x -> y; start f at y so it ends with x.
  const i = F.indexOf(a), forward = F[(i + 1) % F.length] === b;
  const x = forward ? a : b, y = forward ? b : a;
  const fr = rotateTo(F, mesh.faceUVs[f], y); // y ... x
  const gr = rotateTo(G, mesh.faceUVs[g], x); // x ... y (g runs y -> x... starting at x gives x, ..., y)
  if (gr.v[gr.v.length - 1] !== y) return null;
  const loop = [...fr.v, ...gr.v.slice(1, -1)];
  const uvs = [...fr.t, ...gr.t.slice(1, -1)];
  return new Set(loop).size === loop.length ? { loop, uvs } : null;
}

// -------------------------------------------------------------------- poke
export function pokeFaces(mesh: Mesh, faces: number[]): OpOutput {
  const work = new Work(mesh);
  const remove = new Set<number>();
  const created: number[] = [];
  for (const f of new Set(faces)) {
    if (!mesh.faces[f]) continue;
    const face = mesh.faces[f], uv = mesh.faceUVs[f];
    let c: V3 = [0, 0, 0], tc: V2 = [0, 0];
    face.forEach((v, i) => { c = add(c, mesh.positions[v]); tc = [tc[0] + mesh.uvs[uv[i]][0], tc[1] + mesh.uvs[uv[i]][1]]; });
    const center = work.vertex(scale(c, 1 / face.length));
    const centerUV = work.uv([tc[0] / face.length, tc[1] / face.length]);
    for (let i = 0; i < face.length; i++) {
      const j = (i + 1) % face.length;
      created.push(work.face([face[i], face[j], center], [uv[i], uv[j], centerUV], mesh.faceMaterials[f]));
    }
    remove.add(f);
  }
  const map = work.removeFaces(remove);
  return { mesh: work.toMesh(false).mesh, ids: created.map((f) => map[f]) };
}

// --------------------------------------------------------------- fill hole
export function fillHoles(mesh: Mesh, edges: number[] | null): OpOutput {
  const loops = borderLoops(mesh, edges ? new Set(touchingBorderEdges(mesh, edges)) : undefined);
  if (!loops.length) throw new Error("No open border found to fill.");
  const work = new Work(mesh);
  const created: number[] = [];
  for (const loop of loops) {
    if (loop.length < 3) continue;
    const cap = [...loop].reverse();
    const pts = cap.map((v) => mesh.positions[v]);
    const n = polygonNormal(pts);
    const u = normalize(Math.abs(n[1]) < 0.9 ? cross([0, 1, 0], n) : cross([1, 0, 0], n));
    const w = cross(n, u);
    const coords = pts.map((p) => [dot(p, u), dot(p, w)] as V2);
    const minU = Math.min(...coords.map((c) => c[0])), minV = Math.min(...coords.map((c) => c[1]));
    const size = Math.max(1e-9, Math.max(...coords.map((c) => c[0])) - minU, Math.max(...coords.map((c) => c[1])) - minV);
    const material = materialNear(mesh, loop[0]);
    created.push(work.face(cap, coords.map((c) => work.uv([(c[0] - minU) / size, (c[1] - minV) / size])), material));
  }
  return { mesh: work.toMesh(false).mesh, ids: created };
}

function materialNear(mesh: Mesh, v: number): string {
  const f = topology(mesh).vertexFaces[v]?.[0];
  return f !== undefined ? mesh.faceMaterials[f] : "lambert1";
}

/** All border edges in loops that contain any of the given edges. */
function touchingBorderEdges(mesh: Mesh, edges: number[]): number[] {
  const topo = topology(mesh);
  const borders = new Set<number>();
  for (let e = 0; e < topo.edgeCount; e++) if (topo.edgeFaces[e].length === 1) borders.add(e);
  const out = new Set<number>();
  const groups = edgeGroups(mesh, [...borders]);
  const selected = new Set(edges);
  for (const g of groups) if (g.some((e) => selected.has(e))) g.forEach((e) => out.add(e));
  return [...out];
}

// ---------------------------------------------------------- chamfer vertex
export function chamferVertices(mesh: Mesh, vertices: number[], width = 0.25): OpOutput {
  const topo = topology(mesh);
  const work = new Work(mesh);
  const created: number[] = [];
  const t = Math.max(0.001, Math.min(0.999, width * 0.5));
  // Cut points remember the corner they were made for, so a neighboring
  // chamfer (whose face loop now holds that point) still measures along the
  // original edge and both faces of the edge share the same new vertex.
  const cornerOf = new Map<number, number>();
  for (const v of new Set(vertices)) {
    const faces = topo.vertexFaces[v] ?? [];
    const edges = topo.vertexEdges[v] ?? [];
    if (edges.length < 3 || edges.some((e) => topo.edgeFaces[e].length !== 2)) continue;
    const cut = (x: number) => {
      const o = cornerOf.get(x) ?? x;
      const along = len(sub(work.positions[x], work.positions[v]));
      const f = Math.min(1, t * len(sub(mesh.positions[o], mesh.positions[v])) / Math.max(along, 1e-12));
      const id = work.edgePoint(v, x, f);
      if (id !== x) cornerOf.set(id, v);
      return { id, f };
    };
    // Ordered cap: walk faces around v.
    const capOrder: Array<{ from: number; to: number; uvFrom: number; uvTo: number }> = [];
    for (const f of faces) {
      const face = work.faces[f], uv = work.faceUVs[f];
      const i = face.indexOf(v);
      if (i < 0) continue;
      const n = face.length;
      const prev = cut(face[(i + n - 1) % n]), next = cut(face[(i + 1) % n]);
      const uvPrev = work.lerpUV(uv[i], uv[(i + n - 1) % n], prev.f), uvNext = work.lerpUV(uv[i], uv[(i + 1) % n], next.f);
      work.faces[f] = [...face.slice(0, i), prev.id, next.id, ...face.slice(i + 1)];
      work.faceUVs[f] = [...uv.slice(0, i), uvPrev, uvNext, ...uv.slice(i + 1)];
      capOrder.push({ from: next.id, to: prev.id, uvFrom: uvNext, uvTo: uvPrev });
    }
    // Chain the cap edges (each face contributes edge next->prev, reversed for the cap).
    const nextOf = new Map(capOrder.map((c) => [c.from, c]));
    const loop: number[] = [], uvs: number[] = [];
    let current = capOrder[0];
    for (let guard = 0; guard < capOrder.length && current; guard++) {
      loop.push(current.from); uvs.push(current.uvFrom);
      current = nextOf.get(current.to)!;
      if (current === capOrder[0]) break;
    }
    if (loop.length === capOrder.length) created.push(work.face(loop, uvs, mesh.faceMaterials[faces[0]]));
  }
  const out = work.toMesh(true);
  return { mesh: out.mesh, ids: created.map((f) => out.faceMap![f]).filter((f) => f >= 0), vertexMap: out.vertexMap };
}

// --------------------------------------------------------------- spin edge
export function spinEdges(mesh: Mesh, edges: number[], reverse = false): OpOutput {
  let current = mesh;
  const spun: Array<[number, number]> = [];
  for (const e0 of edges) {
    if (!(e0 >= 0 && e0 < topology(mesh).edgeCount)) continue;
    const topo = topology(current);
    // Re-find the edge by its original endpoints (indices are stable here: no vertex changes).
    const a = topology(mesh).edgeA[e0], b = topology(mesh).edgeB[e0];
    const e = topo.edgeIndex(a, b);
    if (e < 0 || topo.edgeFaces[e].length !== 2) continue;
    const [f, g] = topo.edgeFaces[e];
    const merged = mergedLoop(current, f, g, a, b);
    if (!merged) continue;
    const n = merged.loop.length;
    const ia = merged.loop.indexOf(a), ib = merged.loop.indexOf(b);
    const step = reverse ? -1 : 1;
    const na = (ia + step + n) % n, nb = (ib + step + n) % n;
    const split = splitLoop(merged.loop, merged.uvs, na, nb);
    if (!split) continue;
    const work = new Work(current);
    work.faces[f] = split[0].loop; work.faceUVs[f] = split[0].uvs;
    work.faces[g] = split[1].loop; work.faceUVs[g] = split[1].uvs;
    current = work.toMesh(false).mesh;
    spun.push([merged.loop[na], merged.loop[nb]]);
  }
  // Ids of the spun edges in the result (edge numbering changes with the faces).
  const rt = topology(current);
  return { mesh: current, ids: spun.map(([a, b]) => rt.edgeIndex(a, b)).filter((e) => e >= 0) };
}

export function splitLoop(loop: number[], uvs: number[], i: number, j: number) {
  const n = loop.length;
  if (i === j || (i + 1) % n === j || (j + 1) % n === i) return null;
  const take = (from: number, to: number) => {
    const v: number[] = [], t: number[] = [];
    for (let k = from; ; k = (k + 1) % n) { v.push(loop[k]); t.push(uvs[k]); if (k === to) break; }
    return { loop: v, uvs: t };
  };
  return [take(i, j), take(j, i)] as const;
}

// ------------------------------------------------------------------ detach
/** Split vertices so every incident face gets its own copy. */
export function detachVertices(mesh: Mesh, vertices: number[]): OpOutput {
  const topo = topology(mesh);
  const work = new Work(mesh);
  const created: number[] = [];
  for (const v of vertices) {
    const faces = topo.vertexFaces[v] ?? [];
    faces.slice(1).forEach((f) => {
      const copy = work.vertex(mesh.positions[v]);
      created.push(copy);
      work.faces[f] = work.faces[f].map((x) => (x === v ? copy : x));
    });
    created.push(v);
  }
  return { mesh: work.toMesh(false).mesh, ids: created };
}

/** Split the mesh along edges (each side of a selected edge gets its own vertices). */
export function detachEdges(mesh: Mesh, edges: number[]): OpOutput {
  const topo = topology(mesh);
  const cut = new Set(edges.filter((e) => topo.edgeFaces[e].length === 2));
  const work = new Work(mesh);
  const vertices = new Set<number>();
  for (const e of cut) { vertices.add(topo.edgeA[e]); vertices.add(topo.edgeB[e]); }
  for (const v of vertices) {
    // Group faces around v into fans that are connected through uncut edges.
    const faces = topo.vertexFaces[v];
    const parent = new Map(faces.map((f) => [f, f]));
    const find = (x: number): number => { while (parent.get(x) !== x) x = parent.get(x)!; return x; };
    for (const e of topo.vertexEdges[v]) {
      if (cut.has(e) || topo.edgeFaces[e].length !== 2) continue;
      const [f, g] = topo.edgeFaces[e];
      parent.set(find(f), find(g));
    }
    const fans = new Map<number, number[]>();
    for (const f of faces) { const r = find(f); const list = fans.get(r) ?? []; list.push(f); fans.set(r, list); }
    [...fans.values()].slice(1).forEach((fan) => {
      const copy = work.vertex(mesh.positions[v]);
      for (const f of fan) work.faces[f] = work.faces[f].map((x) => (x === v ? copy : x));
    });
  }
  return { mesh: work.toMesh(false).mesh };
}

// ----------------------------------------------------------------- cleanup
export function cleanupMesh(input: Mesh): OpOutput & { report: string } {
  // Repair consecutive duplicate corners first; only faces that stay degenerate are removed.
  const mesh = cleanFaces(input);
  let removedFaces = input.faces.length - mesh.faces.length;
  const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
  const seen = new Set<string>();
  const minArea = degenerateAreaLimit(mesh.positions);
  mesh.faces.forEach((face, f) => {
    const area = len(polygonAreaVector(face.map((v) => mesh.positions[v])));
    const key = [...face].sort((a, b) => a - b).join(",");
    if (face.length < 3 || new Set(face).size !== face.length || area < minArea || seen.has(key)) { removedFaces++; return; }
    seen.add(key);
    faces.push(face); faceUVs.push(mesh.faceUVs[f]); faceMaterials.push(mesh.faceMaterials[f]);
  });
  const before = mesh.positions.length;
  const out = new Work({ ...mesh, faces, faceUVs, faceMaterials }).toMesh(true);
  const removedVertices = before - out.mesh.positions.length;
  return { mesh: out.mesh, report: `Cleanup removed ${removedFaces} faces and ${removedVertices} vertices.` };
}

// ----------------------------------------------------------- average/relax
export function averageVertices(mesh: Mesh, vertices: number[], iterations = 1, strength = 0.5): OpOutput {
  const topo = topology(mesh);
  let positions = mesh.positions.slice();
  const set = new Set(vertices);
  for (let it = 0; it < iterations; it++) {
    const next = positions.slice();
    for (const v of set) {
      const edges = topo.vertexEdges[v] ?? [];
      if (!edges.length) continue;
      const border = edges.some((e) => topo.edgeFaces[e].length === 1);
      let sum: V3 = [0, 0, 0], count = 0;
      for (const e of edges) {
        if (border && topo.edgeFaces[e].length !== 1) continue; // borders relax along the border
        const o = topo.edgeA[e] === v ? topo.edgeB[e] : topo.edgeA[e];
        sum = add(sum, positions[o]); count++;
      }
      if (!count) continue;
      const target = scale(sum, 1 / count);
      next[v] = add(positions[v], scale(sub(target, positions[v]), strength));
    }
    positions = next;
  }
  return { mesh: { ...mesh, positions }, ids: vertices };
}

// ------------------------------------------------------------ circularize
export function circularize(mesh: Mesh, edgesOrBorder: number[], radialOffset = 0, twist = 0): OpOutput {
  const groups = edgeGroups(mesh, edgesOrBorder);
  const positions = mesh.positions.slice();
  for (const group of groups) {
    const { vertices, closed } = chainVertices(mesh, group);
    if (vertices.length < 3) continue;
    const pts = vertices.map((v) => mesh.positions[v]);
    const center = scale(pts.reduce<V3>((s, p) => add(s, p), [0, 0, 0]), 1 / pts.length);
    const normal = polygonNormal(pts);
    const radius = pts.reduce((s, p) => s + len(sub(p, center)), 0) / pts.length + radialOffset;
    const u0 = normalize(sub(sub(pts[0], center), scale(normal, dot(sub(pts[0], center), normal))));
    const w0 = cross(normal, u0);
    const count = closed ? vertices.length : vertices.length - 1;
    const sweep = closed ? Math.PI * 2 : (() => {
      const a = normalize(sub(pts[pts.length - 1], center));
      return Math.atan2(dot(a, w0), dot(a, u0)) || Math.PI;
    })();
    vertices.forEach((v, i) => {
      const angle = sweep * i / count + twist * Math.PI / 180;
      positions[v] = add(center, add(scale(u0, Math.cos(angle) * radius), scale(w0, Math.sin(angle) * radius)));
    });
  }
  return { mesh: { ...mesh, positions } };
}
