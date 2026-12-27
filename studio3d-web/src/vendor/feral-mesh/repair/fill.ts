import { polygonNormal, triangulatePolygon, type Mesh } from "../core/mesh.js";
import { otherVertex, topology } from "../core/topology.js";
import { add, cross, dist, dot, normalize, perpendicular, scale, sub, type V2, type V3 } from "../core/vec.js";
import { closestOnTriangle } from "../core/closest.js";

/**
 * Flow-aware hole filling (Mend Hole). A loop is closed by a patch that continues the mesh around it:
 *
 * 1. Topology. Like Blender's Grid Fill, the loop is cut into four sides at four corners and filled with a grid of
 *    quads whose lines run on from the edges that meet the loop. An even loop gets sides (A, B, A, B): all quads. An odd
 *    loop gets sides (A + 1, B, A + 1, B + 1): the grid plus a strip down one side with a single triangle in its middle
 *    (a quad fill of an odd loop always needs one odd face). Every corner placement is scored: corners where the loop
 *    turns about 90 degrees, straight sides, opposite sides of a like length, cells near square, and (around quads)
 *    the valence each loop vertex ends with (4 is a clean continuation of the loops). The best few are built and
 *    checked for folds; a hole too bent or notched for any grid is split across its narrowest neck and each part
 *    filled the same way; only a loop nothing fits is triangulated flat (and its triangles paired into quads).
 * 2. Shape. The new vertices are placed by minimising the umbrella bi-Laplacian over the patch and its first ring
 *    (Liepa's fairing): the patch continues the curvature of the surface around the hole rather than spanning it flat.
 * 3. Spacing. A few passes move every new vertex toward the middle of its neighbours along the surface (tangentially,
 *    then back onto the faired patch), so the spacing evens out toward the neighbours'.
 *
 * Local numbering in a patch: 0..n-1 are the loop's vertices (cap order), n.. the new points.
 */

export interface Patch {
  /** Mesh vertex ids of the loop, in cap order: local ids 0..n-1. */
  loop: number[];
  /** New vertices (local ids n, n + 1, ...). */
  points: V3[];
  /** Faces in local ids, wound like the faces around the hole. */
  faces: number[][];
  kind: "triangle" | "quad" | "grid" | "split" | "flat";
  quads: number;
  triangles: number;
  /**
   * How well it sits: the lower of the patch's sharpest inner bend and the median turn against the faces across the
   * loop, as a cosine (1: smooth and continuing the surface; below 0: a fold, or facing the wrong way).
   */
  smoothness: number;
}

export interface FillOptions {
  /** Tangential relaxation passes after fairing (default 8). */
  relax?: number;
  /** Fit the new vertices to the surface around (default true); off: the plain transfinite (Coons) patch. */
  fair?: boolean;
  /** Keep the first plan even when it bends sharply (no second tries): for tests and inspection. */
  firstOnly?: boolean;
}

// ------------------------------------------------------------------------------------------------ the builder
class Builder {
  pos: V3[];
  faces: number[][] = [];
  /** Per local id: the mesh vertex's valence (edges now), or -1 for new points. */
  valence: number[];
  /** Loop vertex pairs (local ids, "a_b" with a < b) the mesh already joins by an edge that is not a loop edge. */
  joined = new Set<string>();
  constructor(readonly mesh: Mesh, readonly loop: number[]) {
    const topo = topology(mesh);
    this.pos = loop.map((v) => mesh.positions[v]);
    this.valence = loop.map((v) => topo.vertexEdges[v]?.length ?? 0);
    const local = new Map(loop.map((v, i) => [v, i]));
    const n = loop.length;
    loop.forEach((v, i) => {
      for (const e of topo.vertexEdges[v] ?? []) {
        const j = local.get(otherVertex(topo, e, v));
        if (j === undefined || j <= i || (j - i) % n === 1 || (i - j + n) % n === 1) continue;
        this.joined.add(`${i}_${j}`);
      }
    });
  }
  /** Would one of the faces from `from` on repeat a mesh edge (an edge with faces on both sides already)? */
  repeatsEdge(from = 0): boolean {
    if (!this.joined.size) return false;
    const n = this.loop.length;
    for (let k = from; k < this.faces.length; k++) {
      const f = this.faces[k];
      for (let i = 0; i < f.length; i++) {
        const a = f[i], c = f[(i + 1) % f.length];
        if (a < n && c < n && this.joined.has(a < c ? `${a}_${c}` : `${c}_${a}`)) return true;
      }
    }
    return false;
  }
  add(p: V3): number { this.pos.push(p); this.valence.push(-1); return this.pos.length - 1; }
  mark() { return { pos: this.pos.length, faces: this.faces.length }; }
  rollback(m: { pos: number; faces: number }) { this.pos.length = m.pos; this.valence.length = m.pos; this.faces.length = m.faces; }
}

interface Frame { center: V3; normal: V3; u: V3; w: V3 }

/**
 * The direction a cap over the loop faces: the rim faces' normals plus, for each loop edge, the direction from it into
 * the hole along its rim face. Around a flat or curved hole the second part cancels out and the first is the surface's
 * normal; around a gap on a thin edge (a slit along a plank's rim, where the faces above and below point opposite ways)
 * the normals cancel and the into-the-hole directions point out of the edge, the way the cap must face. The plain
 * polygon normal (Newell) only when the rim gives no direction.
 */
function capNormal(mesh: Mesh, loop: number[]): V3 {
  const topo = topology(mesh);
  const n = loop.length;
  let sum: V3 = [0, 0, 0];
  for (let i = 0; i < n; i++) {
    const a = mesh.positions[loop[i]], c = mesh.positions[loop[(i + 1) % n]];
    const f = topo.edgeFaces[topo.edgeIndex(loop[i], loop[(i + 1) % n])]?.[0];
    if (f === undefined) continue;
    const nf = polygonNormal(mesh.faces[f].map((v) => mesh.positions[v]));
    const edge = sub(c, a), l = Math.hypot(edge[0], edge[1], edge[2]);
    const into = normalize(cross(nf, edge), [0, 0, 0]);
    sum = add(sum, scale(add(nf, into), l));
  }
  const newell = polygonNormal(loop.map((v) => mesh.positions[v]));
  return Math.hypot(sum[0], sum[1], sum[2]) > 1e-12 ? normalize(sum) : newell;
}

function frameOf(points: V3[], normalHint?: V3): Frame {
  const normal = normalHint ?? polygonNormal(points);
  const center = scale(points.reduce<V3>((s, p) => add(s, p), [0, 0, 0]), 1 / Math.max(1, points.length));
  const u = perpendicular(normal);
  const w = cross(normal, u);
  return { center, normal, u, w };
}

const project = (f: Frame, p: V3): V2 => { const d = sub(p, f.center); return [dot(d, f.u), dot(d, f.w)]; };
const cross2 = (a: V2, b: V2) => a[0] * b[1] - a[1] * b[0];

function segmentsCross(a: V2, b: V2, c: V2, d: V2): boolean {
  const o = (p: V2, q: V2, r: V2) => cross2([q[0] - p[0], q[1] - p[1]], [r[0] - p[0], r[1] - p[1]]);
  const d1 = o(c, d, a), d2 = o(c, d, b), d3 = o(a, b, c), d4 = o(a, b, d);
  return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
}

function simplePolygon(q: V2[]): boolean {
  const n = q.length;
  if (n > 400) return false;
  for (let i = 0; i < n; i++) for (let j = i + 2; j < n; j++) {
    if (i === 0 && j === n - 1) continue;
    if (segmentsCross(q[i], q[(i + 1) % n], q[j], q[(j + 1) % n])) return false;
  }
  return true;
}

function signedArea2(q: V2[]): number {
  let a = 0;
  for (let i = 0; i < q.length; i++) a += cross2(q[i], q[(i + 1) % q.length]);
  return a / 2;
}

// ------------------------------------------------------------------------------------------------ loop info
interface LoopInfo {
  ids: number[];
  q: V2[];
  turn: number[];
  /** Turn over a few edges each way: the loop's shape, without the stair steps of a hole cut from a grid. */
  shapeTurn: number[];
  edge: number[];
  perimeter: number;
  simple: boolean;
  quadShare: number;
}

function loopInfo(b: Builder, frame: Frame, ids: number[], quadShare: number): LoopInfo {
  const n = ids.length;
  const q = ids.map((id) => project(frame, b.pos[id]));
  const turn = ids.map((_, i) => {
    const p = q[(i + n - 1) % n], c = q[i], nx = q[(i + 1) % n];
    const e1: V2 = [c[0] - p[0], c[1] - p[1]], e2: V2 = [nx[0] - c[0], nx[1] - c[1]];
    return Math.atan2(cross2(e1, e2), e1[0] * e2[0] + e1[1] * e2[1]);
  });
  const reach = Math.max(1, Math.min(4, Math.round(n / 12)));
  const shapeTurn = ids.map((_, i) => {
    const p = q[(i + n - reach) % n], c = q[i], nx = q[(i + reach) % n];
    const e1: V2 = [c[0] - p[0], c[1] - p[1]], e2: V2 = [nx[0] - c[0], nx[1] - c[1]];
    return Math.atan2(cross2(e1, e2), e1[0] * e2[0] + e1[1] * e2[1]);
  });
  const edge = ids.map((id, i) => dist(b.pos[id], b.pos[ids[(i + 1) % n]]));
  const simple = simplePolygon(q) && signedArea2(q) > 0;
  return { ids, q, turn, shapeTurn, edge, perimeter: edge.reduce((s, x) => s + x, 0), simple, quadShare };
}

// ------------------------------------------------------------------------------------------------ grid candidates
interface Candidate { A: number; B: number; s: 0 | 1; o: number; cost: number }

const HALF_PI = Math.PI / 2;

/** Every corner placement for this loop, cheapest first. */
function gridCandidates(b: Builder, info: LoopInfo): Candidate[] {
  const n = info.ids.length;
  const s = (n % 2) as 0 | 1;
  const half = (n - 3 * s) / 2;
  const out: Candidate[] = [];
  // Prefix sums of edge lengths for side lengths.
  const prefix = [0];
  for (let i = 0; i < 2 * n; i++) prefix.push(prefix[i] + info.edge[i % n]);
  const sideLength = (from: number, count: number) => prefix[from + count] - prefix[from];
  const wValence = 0.35 * info.quadShare;
  // The point halfway along a side (from loop index `from`, `count` edges), for the distance across the grid.
  const middle = (from: number, count: number): V3 => {
    const half = count / 2, i = Math.floor(half), f = half - i;
    const a = b.pos[info.ids[(from + i) % n]], c = b.pos[info.ids[(from + i + 1) % n]];
    return f === 0 ? a : [a[0] + (c[0] - a[0]) * f, a[1] + (c[1] - a[1]) * f, a[2] + (c[2] - a[2]) * f];
  };
  for (let A = s ? 0 : 1; A <= half - 1; A++) {
    const B = half - A;
    if (B < 1) continue;
    for (let o = 0; o < n; o++) {
      const c1 = o + A + s, c2 = c1 + B, c3 = c2 + A + s;
      let geo = 0, valence = 0;
      for (let k = 0; k < n; k++) {
        const i = (o + k) % n, t = info.shapeTurn[i];
        const isCorner = k === 0 || k === A + s || k === A + s + B || k === 2 * (A + s) + B;
        geo += isCorner ? (t - HALF_PI) ** 2 : t * t;
        const val = b.valence[info.ids[i]];
        if (val >= 0 && wValence > 0) valence += (val + (isCorner ? 0 : 1) - 4) ** 2;
      }
      const L0 = sideLength(o, A + s), L1 = sideLength(c1, B), L2 = sideLength(c2, A + s), L3 = sideLength(c3, B + s);
      // Opposite sides alike, cells near square, and the grid as wide across as its sides are long.
      const aspect = ((L0 - L2) / (L0 + L2 + 1e-12)) ** 2 + ((L1 - L3) / (L1 + L3 + 1e-12)) ** 2;
      const cellW = (L0 + L2) / (2 * (A + s)), cellH = (L1 + L3) / (2 * B + s);
      const cell = Math.log(Math.max(1e-12, cellW) / Math.max(1e-12, cellH)) ** 2;
      const acrossI = dist(middle(c3, B + s), middle(c1, B)), acrossJ = dist(middle(o, A + s), middle(c2, A + s));
      const span = Math.log(Math.max(1e-12, acrossI) / Math.max(1e-12, (L0 + L2) / 2)) ** 2 + Math.log(Math.max(1e-12, acrossJ) / Math.max(1e-12, (L1 + L3) / 2)) ** 2;
      out.push({ A, B, s, o, cost: geo + wValence * valence + 4 * aspect + cell + 2 * span });
    }
  }
  return out.sort((x, y) => x.cost - y.cost);
}

/** Polyline point at parameter t in [0, 1] by vertex index (uniform over the segments). */
function along(points: V3[], t: number): V3 {
  const m = points.length - 1;
  if (m <= 0) return points[0];
  const x = Math.min(m, Math.max(0, t * m));
  const i = Math.min(m - 1, Math.floor(x)), f = x - i;
  const a = points[i], c = points[i + 1];
  return [a[0] + (c[0] - a[0]) * f, a[1] + (c[1] - a[1]) * f, a[2] + (c[2] - a[2]) * f];
}

/** Build a candidate's faces and new points (Coons positions). Returns the new point ids. */
function buildGrid(b: Builder, info: LoopInfo, c: Candidate): number[] {
  const { A, B, s, o } = c;
  const n = info.ids.length;
  const id = (k: number) => info.ids[((o + k) % n + n) % n];
  const created: number[] = [];
  // Grid G(i, j): i = 0..A, j = 0..B.
  const G: number[][] = Array.from({ length: A + 1 }, () => new Array<number>(B + 1).fill(-1));
  for (let i = 0; i <= A; i++) G[i][0] = id(s + i);
  for (let j = 0; j <= B; j++) G[A][j] = id(s + A + j);
  for (let i = 0; i <= A; i++) G[i][B] = id(s + A + B + (A - i));
  // Corners and side polylines for the Coons patch.
  const BL = id(0), BR = id(A + s), TR = id(A + s + B), TL = id(2 * (A + s) + B);
  const bottom = Array.from({ length: A + s + 1 }, (_, k) => b.pos[id(k)]);
  const right = Array.from({ length: B + 1 }, (_, k) => b.pos[id(A + s + k)]);
  const top = Array.from({ length: A + s + 1 }, (_, k) => b.pos[id(2 * (A + s) + B - k)]); // TL .. TR
  const leftIds = Array.from({ length: B + s + 1 }, (_, k) => id(n - k)); // BL (k=0) .. TL (k=B+s)
  const left = leftIds.map((x) => b.pos[x]);
  if (!s) for (let j = 0; j <= B; j++) G[0][j] = leftIds[j];
  const P00 = b.pos[BL], P10 = b.pos[BR], P01 = b.pos[TL], P11 = b.pos[TR];
  for (let i = 0; i <= A; i++) for (let j = 0; j <= B; j++) {
    if (G[i][j] >= 0) continue;
    const u = (i + s) / (A + s), v = j / B;
    const bo = along(bottom, u), to = along(top, u), le = along(left, v), ri = along(right, v);
    const p: V3 = [0, 1, 2].map((k) => (1 - v) * bo[k] + v * to[k] + (1 - u) * le[k] + u * ri[k]
      - ((1 - u) * (1 - v) * P00[k] + u * (1 - v) * P10[k] + (1 - u) * v * P01[k] + u * v * P11[k])) as V3;
    G[i][j] = b.add(p);
    created.push(G[i][j]);
  }
  for (let i = 0; i < A; i++) for (let j = 0; j < B; j++) b.faces.push([G[i][j], G[i + 1][j], G[i + 1][j + 1], G[i][j + 1]]);
  if (s) {
    // The strip between the left side (B + 1 segments) and grid column 0 (B segments): B quads and one triangle.
    const L = leftIds, C = G[0];
    const at = Math.floor((B + 1) / 2);
    let k = 0, j = 0;
    for (let step = 0; step <= B; step++) {
      if (step === at || j === B) { b.faces.push([L[k], C[j], L[k + 1]]); k++; }
      else { b.faces.push([L[k], C[j], C[j + 1], L[k + 1]]); k++; j++; }
    }
  }
  return created;
}

/**
 * Even out the new points of one sub-patch in the projection plane (Laplacian, boundary fixed) and test the faces:
 * none may turn over. Returns a penalty (Infinity: folded) for bent or concave quads.
 */
function planarCheck(b: Builder, frame: Frame, faceFrom: number, created: number[]): number {
  const q = new Map<number, V2>();
  const faces = b.faces.slice(faceFrom);
  for (const f of faces) for (const id of f) if (!q.has(id)) q.set(id, project(frame, b.pos[id]));
  const free = new Set(created);
  const nbrs = new Map<number, Set<number>>();
  for (const f of faces) for (let i = 0; i < f.length; i++) {
    const a = f[i], c = f[(i + 1) % f.length];
    if (free.has(a)) (nbrs.get(a) ?? nbrs.set(a, new Set()).get(a)!).add(c);
    if (free.has(c)) (nbrs.get(c) ?? nbrs.set(c, new Set()).get(c)!).add(a);
  }
  for (let it = 0; it < 40 && free.size; it++) {
    for (const id of free) {
      const list = [...(nbrs.get(id) ?? [])];
      if (!list.length) continue;
      let x = 0, y = 0;
      for (const m of list) { const p = q.get(m)!; x += p[0]; y += p[1]; }
      q.set(id, [x / list.length, y / list.length]);
    }
  }
  let scaleRef = 0;
  for (const f of faces) for (let i = 0; i < f.length; i++) { const a = q.get(f[i])!, c = q.get(f[(i + 1) % f.length])!; scaleRef += Math.hypot(a[0] - c[0], a[1] - c[1]); }
  scaleRef = scaleRef / Math.max(1, faces.reduce((s, f) => s + f.length, 0));
  const tiny = 1e-6 * scaleRef * scaleRef;
  let penalty = 0;
  for (const f of faces) {
    const pts = f.map((id) => q.get(id)!);
    if (signedArea2(pts) <= tiny) return Infinity;
    if (f.length === 4) {
      // A concave (dart) quad: one corner turns the other way.
      for (let i = 0; i < 4; i++) {
        const p = pts[(i + 3) % 4], c = pts[i], nx = pts[(i + 1) % 4];
        if (cross2([c[0] - p[0], c[1] - p[1]], [nx[0] - c[0], nx[1] - c[1]]) <= 0) { penalty += 2; break; }
      }
    }
  }
  return penalty;
}

// ------------------------------------------------------------------------------------------------ planning
function planLoop(b: Builder, frame: Frame, ids: number[], quadShare: number, depth: number, skip = 0): Patch["kind"] {
  const n = ids.length;
  if (n === 3) { b.faces.push(ids.slice()); return "triangle"; }
  const info = loopInfo(b, frame, ids, quadShare);
  if (n === 4) {
    // A dart-shaped four-loop is two triangles, split along the diagonal that keeps both facing out.
    if (info.simple && info.turn.some((t) => t < -1e-6)) { earFill(b, frame, ids); return "flat"; }
    b.faces.push(ids.slice());
    return "quad";
  }
  const candidates = gridCandidates(b, info);
  let best: { c: Candidate; score: number } | null = null;
  // Placements that would repeat an edge the mesh already has are passed over without counting as a try.
  let tries = info.simple ? 10 : 3;
  for (let k = 0; k < candidates.length && tries > 0; k++) {
    const c = candidates[k];
    const mark = b.mark();
    const created = buildGrid(b, info, c);
    if (b.repeatsEdge(mark.faces)) { b.rollback(mark); continue; }
    tries--;
    const penalty = info.simple ? planarCheck(b, frame, mark.faces, created) : 0;
    b.rollback(mark);
    if (!Number.isFinite(penalty)) continue;
    if (skip > 0) { skip--; continue; } // a later attempt: the placements tried before are passed over
    const score = c.cost + penalty;
    if (!best || score < best.score) best = { c, score };
    if (penalty === 0) break; // candidates come cheapest first: the first clean one wins
  }
  if (best && (best.score - best.c.cost) < 2 * Math.max(1, n / 8)) { buildGrid(b, info, best.c); return "grid"; }
  if (n >= 8 && depth < 3 && splitLoop(b, frame, info, quadShare, depth)) return "split";
  if (best) { buildGrid(b, info, best.c); return "grid"; }
  earFill(b, frame, ids);
  return "flat";
}

/** Split the loop across its narrowest neck (a chord inside the hole, with points along it) and fill both parts. */
function splitLoop(b: Builder, frame: Frame, info: LoopInfo, quadShare: number, depth: number): boolean {
  const { ids, q } = info;
  const n = ids.length;
  const avg = info.perimeter / n;
  const prefix = [0];
  for (let i = 0; i < n; i++) prefix.push(prefix[i] + info.edge[i]);
  let best: { i: number; j: number; ratio: number } | null = null;
  for (let i = 0; i < n; i++) for (let j = i + 3; j < n; j++) {
    if (n - (j - i) < 3) continue;
    const arc = Math.min(prefix[j] - prefix[i], info.perimeter - (prefix[j] - prefix[i]));
    const ai = ids[i], aj = ids[j];
    if (ai < b.loop.length && aj < b.loop.length && b.joined.has(ai < aj ? `${ai}_${aj}` : `${aj}_${ai}`)) continue;
    const d = dist(b.pos[ids[i]], b.pos[ids[j]]);
    const balance = Math.min(j - i, n - (j - i)) / n;
    const ratio = d / Math.max(1e-12, arc) + 0.3 * (0.5 - balance);
    if (best && ratio >= best.ratio) continue;
    if (info.simple) {
      const a = q[i], c = q[j];
      const mid: V2 = [(a[0] + c[0]) / 2, (a[1] + c[1]) / 2];
      if (!pointInPolygon(mid, q)) continue;
      let crosses = false;
      for (let k = 0; k < n && !crosses; k++) {
        const k2 = (k + 1) % n;
        if (k === i || k2 === i || k === j || k2 === j) continue;
        if (segmentsCross(a, c, q[k], q[k2])) crosses = true;
      }
      if (crosses) continue;
    }
    best = { i, j, ratio };
  }
  if (!best) return false;
  const { i, j } = best;
  const d = dist(b.pos[ids[i]], b.pos[ids[j]]);
  let m = Math.max(0, Math.round(d / avg) - 1);
  if (n % 2 === 0 && ((j - i) + m + 1) % 2 === 1) m = m > 0 && d / avg < m + 1 ? m - 1 : m + 1;
  const P = b.pos[ids[i]], Q = b.pos[ids[j]];
  const chord: number[] = [];
  for (let k = 1; k <= m; k++) { const t = k / (m + 1); chord.push(b.add([P[0] + (Q[0] - P[0]) * t, P[1] + (Q[1] - P[1]) * t, P[2] + (Q[2] - P[2]) * t])); }
  const first = [...ids.slice(i, j + 1), ...chord.slice().reverse()];
  const second = [...ids.slice(j), ...ids.slice(0, i + 1), ...chord];
  planLoop(b, frame, first, quadShare, depth + 1);
  planLoop(b, frame, second, quadShare, depth + 1);
  return true;
}

function pointInPolygon(p: V2, q: V2[]): boolean {
  let inside = false;
  for (let i = 0, j = q.length - 1; i < q.length; j = i++) {
    const a = q[i], c = q[j];
    if ((a[1] > p[1]) !== (c[1] > p[1]) && p[0] < ((c[0] - a[0]) * (p[1] - a[1])) / (c[1] - a[1]) + a[0]) inside = !inside;
  }
  return inside;
}

/**
 * Last resort: clip ears in the cap's plane (the best-shaped ear first, never a diagonal the mesh already has), then
 * pair the triangles into quads where they make good ones.
 */
function earFill(b: Builder, frame: Frame, ids: number[]) {
  const n0 = b.loop.length;
  const ring = ids.slice();
  const tris: number[][] = [];
  const q = new Map(ring.map((id) => [id, project(frame, b.pos[id])]));
  const joined = (a: number, c: number) => a < n0 && c < n0 && b.joined.has(a < c ? `${a}_${c}` : `${c}_${a}`);
  const inside = (p: V2, a: V2, c: V2, d: V2) => cross2([c[0] - a[0], c[1] - a[1]], [p[0] - a[0], p[1] - a[1]]) > 0
    && cross2([d[0] - c[0], d[1] - c[1]], [p[0] - c[0], p[1] - c[1]]) > 0 && cross2([a[0] - d[0], a[1] - d[1]], [p[0] - d[0], p[1] - d[1]]) > 0;
  while (ring.length > 3) {
    const m = ring.length;
    let best = -1, bestScore = -Infinity;
    for (let strict = 1; strict >= 0 && best < 0; strict--) {
      for (let i = 0; i < m; i++) {
        const a = ring[(i + m - 1) % m], c = ring[i], d = ring[(i + 1) % m];
        if (joined(a, d)) continue;
        const pa = q.get(a)!, pc = q.get(c)!, pd = q.get(d)!;
        const turn = cross2([pc[0] - pa[0], pc[1] - pa[1]], [pd[0] - pc[0], pd[1] - pc[1]]);
        if (strict && turn <= 0) continue;
        if (strict && ring.some((x) => x !== a && x !== c && x !== d && inside(q.get(x)!, pa, pc, pd))) continue;
        const score = strict ? minAngle(b.pos[a], b.pos[c], b.pos[d]) : -Math.abs(turn);
        if (score > bestScore) { bestScore = score; best = i; }
      }
    }
    if (best < 0) best = 0;
    tris.push([ring[(best + m - 1) % m], ring[best], ring[(best + 1) % m]]);
    ring.splice(best, 1);
  }
  tris.push(ring.slice());
  b.faces.push(...pairTriangles(b.pos, tris));
}

function minAngle(a: V3, c: V3, d: V3): number {
  const ang = (p: V3, x: V3, y: V3) => { const u = normalize(sub(x, p)), v = normalize(sub(y, p)); return Math.acos(Math.max(-1, Math.min(1, dot(u, v)))); };
  return Math.min(ang(a, c, d), ang(c, d, a), ang(d, a, c));
}

/** Greedy pairing of triangles that share an edge into convex, near-planar quads. */
export function pairTriangles(pos: V3[], tris: number[][]): number[][] {
  const edgeTris = new Map<string, number[]>();
  const key = (a: number, c: number) => (a < c ? `${a}_${c}` : `${c}_${a}`);
  tris.forEach((t, k) => { for (let i = 0; i < 3; i++) { const e = key(t[i], t[(i + 1) % 3]); (edgeTris.get(e) ?? edgeTris.set(e, []).get(e)!).push(k); } });
  const pairs: Array<{ a: number; c: number; quad: number[]; score: number }> = [];
  for (const [, list] of edgeTris) {
    if (list.length !== 2) continue;
    const [x, y] = list, tx = tris[x], ty = tris[y];
    // Shared edge p -> r in tx; quad = tx's corners with ty's apex inserted between them.
    for (let i = 0; i < 3; i++) {
      const p = tx[i], r = tx[(i + 1) % 3];
      if (!ty.includes(p) || !ty.includes(r)) continue;
      const apex = ty.find((v) => v !== p && v !== r)!;
      const other = tx[(i + 2) % 3];
      const quad = [p, apex, r, other];
      const score = quadScore(pos, quad);
      if (score > 0.3) pairs.push({ a: x, c: y, quad, score });
    }
  }
  pairs.sort((u, v) => v.score - u.score);
  const used = new Set<number>();
  const out: number[][] = [];
  for (const pair of pairs) {
    if (used.has(pair.a) || used.has(pair.c)) continue;
    used.add(pair.a); used.add(pair.c);
    out.push(pair.quad);
  }
  tris.forEach((t, k) => { if (!used.has(k)) out.push(t); });
  return out;
}

/** 0..1: how good a quad is (convex, planar, corners near 90 degrees); 0 for a concave or bent one. */
function quadScore(pos: V3[], quad: number[]): number {
  const p = quad.map((id) => pos[id]);
  const n = polygonNormal(p);
  let worst = 1;
  for (let i = 0; i < 4; i++) {
    const a = sub(p[(i + 3) % 4], p[i]), c = sub(p[(i + 1) % 4], p[i]);
    const turn = dot(cross(c, a), n);
    if (turn <= 0) return 0;
    const cos = Math.abs(dot(normalize(a), normalize(c)));
    worst = Math.min(worst, 1 - cos);
  }
  return worst;
}

// ------------------------------------------------------------------------------------------------ shaping
/** Neighbours of each patch vertex: patch edges, and for loop vertices also their mesh edges (the ring outside). */
function neighbourhood(mesh: Mesh, b: Builder): { nbrs: number[][]; outer: Map<number, number>; outerPos: V3[] } {
  const topo = topology(mesh);
  const local = new Map<number, number>();
  b.loop.forEach((v, i) => local.set(v, i));
  const outer = new Map<number, number>(); // mesh vertex -> key (>= pos.length)
  const outerPos: V3[] = [];
  const count = b.pos.length;
  const keyOf = (v: number) => {
    const l = local.get(v);
    if (l !== undefined) return l;
    let k = outer.get(v);
    if (k === undefined) { k = count + outerPos.length; outer.set(v, k); outerPos.push(mesh.positions[v]); }
    return k;
  };
  const sets: Array<Set<number>> = Array.from({ length: count }, () => new Set());
  for (const f of b.faces) for (let i = 0; i < f.length; i++) { const a = f[i], c = f[(i + 1) % f.length]; sets[a].add(c); sets[c].add(a); }
  b.loop.forEach((v, i) => { for (const e of topo.vertexEdges[v] ?? []) sets[i].add(keyOf(otherVertex(topo, e, v))); });
  return { nbrs: sets.map((s) => [...s]), outer, outerPos };
}

/**
 * Minimise the umbrella bi-Laplacian: for every new point k, U²(k) = 0, where U(x) is the weighted mean of x's
 * neighbours minus x and U²(k) the same of U. Loop vertices (and the ring outside them) are fixed and carry the
 * surface's curvature into the patch. The weights are scale-dependent (1 / edge length, Liepa's choice), so a patch
 * between long and short edges still bends evenly; they are taken from the shape so far and refreshed once.
 * Dense solve for small patches; Gauss-Seidel for big ones.
 */
function fairPoints(mesh: Mesh, b: Builder) {
  const n = b.loop.length, m = b.pos.length - n;
  if (m <= 0) return;
  const { nbrs, outerPos } = neighbourhood(mesh, b);
  const posOf = (k: number): V3 => (k < b.pos.length ? b.pos[k] : outerPos[k - b.pos.length]);
  for (let round = 0; round < 2; round++) {
    const weightsOf = (x: number): Array<[number, number]> => {
      const list = nbrs[x];
      const w = list.map((y) => 1 / Math.max(1e-9, dist(posOf(x), posOf(y))));
      const total = w.reduce((t, v) => t + v, 0) || 1;
      return list.map((y, i) => [y, w[i] / total]);
    };
    const Ucache = new Map<number, Map<number, number>>();
    const Uof = (x: number) => {
      let row = Ucache.get(x);
      if (!row) {
        row = new Map<number, number>();
        for (const [y, w] of weightsOf(x)) row.set(y, (row.get(y) ?? 0) + w);
        row.set(x, (row.get(x) ?? 0) - 1);
        Ucache.set(x, row);
      }
      return row;
    };
    const rows: Array<Map<number, number>> = [];
    for (let k = n; k < b.pos.length; k++) {
      const row = new Map<number, number>();
      for (const [x, w] of weightsOf(k)) for (const [key, c] of Uof(x)) row.set(key, (row.get(key) ?? 0) + c * w);
      for (const [key, c] of Uof(k)) row.set(key, (row.get(key) ?? 0) - c);
      rows.push(row);
    }
    if (!solveRows(rows, n, b, posOf)) return;
  }
}

/** Solve the fairing rows for the new points (dense when small enough, else Gauss-Seidel). False when it failed. */
function solveRows(rows: Array<Map<number, number>>, n: number, b: Builder, posOf: (k: number) => V3): boolean {
  const m = rows.length;
  if (m <= 700) {
    const M = Array.from({ length: m }, () => new Float64Array(m));
    const R = Array.from({ length: m }, () => new Float64Array(3));
    rows.forEach((row, r) => {
      for (const [key, c] of row) {
        if (key >= n && key < b.pos.length) M[r][key - n] += c;
        else { const p = posOf(key); R[r][0] -= c * p[0]; R[r][1] -= c * p[1]; R[r][2] -= c * p[2]; }
      }
    });
    const X = solveDense(M, R);
    if (X && X.every((x) => x.every(Number.isFinite))) { for (let k = 0; k < m; k++) b.pos[n + k] = [X[k][0], X[k][1], X[k][2]]; return true; }
  }
  for (let it = 0; it < 400; it++) {
    rows.forEach((row, r) => {
      const self = row.get(n + r) ?? 0;
      if (Math.abs(self) < 1e-12) return;
      const acc: V3 = [0, 0, 0];
      for (const [key, c] of row) { if (key === n + r) continue; const p = posOf(key); acc[0] += c * p[0]; acc[1] += c * p[1]; acc[2] += c * p[2]; }
      const next: V3 = [-acc[0] / self, -acc[1] / self, -acc[2] / self];
      if (next.every(Number.isFinite)) b.pos[n + r] = next;
    });
  }
  return true;
}

/** Gaussian elimination with partial pivoting; null when singular. */
function solveDense(M: Float64Array[], R: Float64Array[]): Float64Array[] | null {
  const m = M.length;
  for (let col = 0; col < m; col++) {
    let piv = col, best = Math.abs(M[col][col]);
    for (let r = col + 1; r < m; r++) { const v = Math.abs(M[r][col]); if (v > best) { best = v; piv = r; } }
    if (best < 1e-14) return null;
    if (piv !== col) { [M[piv], M[col]] = [M[col], M[piv]]; [R[piv], R[col]] = [R[col], R[piv]]; }
    const inv = 1 / M[col][col];
    for (let r = col + 1; r < m; r++) {
      const f = M[r][col] * inv;
      if (f === 0) continue;
      const Mr = M[r], Mc = M[col];
      for (let c = col; c < m; c++) Mr[c] -= f * Mc[c];
      R[r][0] -= f * R[col][0]; R[r][1] -= f * R[col][1]; R[r][2] -= f * R[col][2];
    }
  }
  const X = Array.from({ length: m }, () => new Float64Array(3));
  for (let r = m - 1; r >= 0; r--) {
    const acc = [R[r][0], R[r][1], R[r][2]];
    for (let c = r + 1; c < m; c++) { const v = M[r][c]; if (v) { acc[0] -= v * X[c][0]; acc[1] -= v * X[c][1]; acc[2] -= v * X[c][2]; } }
    X[r][0] = acc[0] / M[r][r]; X[r][1] = acc[1] / M[r][r]; X[r][2] = acc[2] / M[r][r];
  }
  return X;
}

/** Move new points toward their neighbours' middle along the surface, then back onto the faired patch. */
function relaxPoints(b: Builder, passes: number) {
  const n = b.loop.length;
  if (b.pos.length <= n || passes <= 0) return;
  // The faired patch, triangulated, is the surface the points stay on; a point looks for it among the faces around it.
  const faceTris: V3[][][] = b.faces.map((f) => triangulatePolygon(f.map((id) => b.pos[id])).map((t) => t.map((k) => b.pos[f[k]])));
  const nbrs: Array<Set<number>> = Array.from({ length: b.pos.length }, () => new Set());
  const facesOf: number[][] = Array.from({ length: b.pos.length }, () => []);
  b.faces.forEach((f, fi) => { for (let i = 0; i < f.length; i++) { nbrs[f[i]].add(f[(i + 1) % f.length]); nbrs[f[(i + 1) % f.length]].add(f[i]); facesOf[f[i]].push(fi); } });
  const near: V3[][][] = b.pos.map((_, k) => {
    if (k < n) return [];
    const faces = new Set<number>(facesOf[k]);
    for (const x of nbrs[k]) for (const fi of facesOf[x]) faces.add(fi);
    return [...faces].flatMap((fi) => faceTris[fi]);
  });
  for (let pass = 0; pass < passes; pass++) {
    const next = b.pos.slice();
    for (let k = n; k < b.pos.length; k++) {
      const list = [...nbrs[k]];
      if (!list.length) continue;
      let c: V3 = [0, 0, 0];
      for (const x of list) c = add(c, b.pos[x]);
      c = scale(c, 1 / list.length);
      let normal: V3 = [0, 0, 0];
      for (const fi of facesOf[k]) normal = add(normal, polygonNormal(b.faces[fi].map((id) => b.pos[id])));
      normal = normalize(normal, [0, 0, 0]);
      let d = sub(c, b.pos[k]);
      d = sub(d, scale(normal, dot(d, normal)));
      const moved = add(b.pos[k], scale(d, 0.5));
      next[k] = closestOnSoup(moved, near[k]) ?? moved;
    }
    b.pos = next;
  }
}

function closestOnSoup(p: V3, tris: V3[][]): V3 | null {
  let best: V3 | null = null, bestD = Infinity;
  for (const [a, c, d] of tris) {
    const hit = closestOnTriangle(p, a, c, d).point;
    const dd = (hit[0] - p[0]) ** 2 + (hit[1] - p[1]) ** 2 + (hit[2] - p[2]) ** 2;
    if (dd < bestD) { bestD = dd; best = hit; }
  }
  return best;
}

/**
 * How well a patch sits: `inside`, the lowest cosine between two of its own faces (below 0 the patch folds), and `rim`,
 * the median cosine between its faces and the mesh faces across the loop (below 0 the patch faces the wrong way). The
 * median, not the lowest: torn Tripo rims often hold a flipped or folded face or two, which say nothing of the patch.
 */
function fitOf(mesh: Mesh, b: Builder): { inside: number; rim: number } {
  const topo = topology(mesh);
  const normals = b.faces.map((f) => polygonNormal(f.map((id) => b.pos[id])));
  let inside = 1;
  const rim: number[] = [];
  const edgeFace = new Map<string, number>();
  const n = b.loop.length;
  b.faces.forEach((f, fi) => {
    for (let i = 0; i < f.length; i++) {
      const a = f[i], c = f[(i + 1) % f.length];
      const key = a < c ? `${a}_${c}` : `${c}_${a}`;
      const other = edgeFace.get(key);
      if (other !== undefined) inside = Math.min(inside, dot(normals[fi], normals[other]));
      else edgeFace.set(key, fi);
      if (a < n && c < n && ((c - a + n) % n === 1)) {
        const g = topo.edgeFaces[topo.edgeIndex(b.loop[a], b.loop[c])]?.[0];
        if (g !== undefined) rim.push(dot(normals[fi], polygonNormal(mesh.faces[g].map((v) => mesh.positions[v]))));
      }
    }
  });
  rim.sort((x, y) => x - y);
  return { inside, rim: rim.length ? rim[Math.floor(rim.length / 2)] : 1 };
}

// ------------------------------------------------------------------------------------------------ entry points
/**
 * The plane the loop is laid out in: square to the direction the cap faces (from the rim), unless the loop seen that way
 * crosses itself (a crack whose lips overhang, a Z-fold); then the loop's own best plane (Newell), which sees it open.
 */
function capFrame(mesh: Mesh, loop: number[], points: V3[]): Frame {
  const fromRim = frameOf(points, capNormal(mesh, loop));
  const q = points.map((p) => project(fromRim, p));
  if (simplePolygon(q) && signedArea2(q) > 0) return fromRim;
  const own = frameOf(points);
  const q2 = points.map((p) => project(own, p));
  return simplePolygon(q2) && signedArea2(q2) > 0 ? own : fromRim;
}

/** The rim's share of the fit may fall this far below 0 (a patch standing across the surface, not facing away). */
const RIM_ALLOWANCE = 0.6;

/** Plan the patch that mends one loop (cap order), without changing the mesh. */
export function planMend(mesh: Mesh, loop: number[], options: FillOptions = {}): Patch {
  if (loop.length < 3) throw new Error("A hole needs at least three edges.");
  const topo = topology(mesh);
  let quads = 0, faces = 0;
  const around = new Set<number>();
  for (const v of loop) for (const f of topo.vertexFaces[v] ?? []) around.add(f);
  for (const f of around) { faces++; if (mesh.faces[f].length === 4) quads++; }
  const quadShare = faces ? quads / faces : 0;
  const attempt = (how: { skip?: number; flat?: boolean; fair?: boolean }): { patch: Patch; sits: number } => {
    const b = new Builder(mesh, loop);
    const frame = capFrame(mesh, loop, b.pos);
    const ids = loop.map((_, i) => i);
    let kind: Patch["kind"];
    if (how.flat) { earFill(b, frame, ids); kind = "flat"; }
    else kind = planLoop(b, frame, ids, quadShare, 0, how.skip ?? 0);
    if (how.fair !== false && options.fair !== false) { fairPoints(mesh, b); relaxPoints(b, options.relax ?? 8); }
    const fit = fitOf(mesh, b);
    const patch: Patch = {
      loop: loop.slice(), points: b.pos.slice(loop.length), faces: b.faces, kind,
      quads: b.faces.filter((f) => f.length === 4).length, triangles: b.faces.filter((f) => f.length === 3).length,
      smoothness: Math.min(fit.inside, fit.rim),
    };
    // How well it sits, for choosing: a fold inside counts in full; against the rim the patch may stand across (a
    // riser closing a crack whose lips are offset, as on crowns_chair's seat: about -0.2), but must not face away.
    return { patch, sits: Math.min(fit.inside, fit.rim + RIM_ALLOWANCE) };
  };
  let best = attempt({});
  if (options.firstOnly || best.sits >= 0.2 || best.patch.kind === "triangle" || best.patch.kind === "quad") return best.patch;
  // The patch folds or faces away once shaped in 3D (a twisted or torn hole): try the next corner placements, the
  // plain transfinite shape and the flat fill, and keep the one that sits best (quads breaking a near tie).
  for (const how of [{ skip: 1 }, { skip: 2 }, { fair: false }, { flat: true }]) {
    const next = attempt(how);
    const better = next.sits > best.sits + 0.1 || (next.sits > best.sits - 0.1 && next.patch.quads > best.patch.quads);
    if (better) best = next;
    if (best.sits >= 0.2) break;
  }
  return best.patch;
}

/** A patch's faces as mesh vertex ids, with its new points numbered from `firstNew`. */
export function patchFaces(patch: Patch, firstNew: number): number[][] {
  const n = patch.loop.length;
  return patch.faces.map((f) => f.map((id) => (id < n ? patch.loop[id] : firstNew + id - n)));
}

/** Share of quads among a patch's faces. */
export const quadShareOf = (patch: Pick<Patch, "quads" | "faces">) => (patch.faces.length ? patch.quads / patch.faces.length : 0);

