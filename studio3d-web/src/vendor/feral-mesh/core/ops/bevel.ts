import { compactMesh, polygonAreaVector, polygonNormal, type Mesh } from "../mesh.js";
import { topology, type Topology } from "../topology.js";
import { add, average, clamp, cross, dist, dot, len, lerp, normalize, scale, sub, type V2, type V3 } from "../vec.js";

/**
 * Maya polyBevel3-style edge bevel.
 *
 * Every endpoint of a beveled edge is processed through its ordered face fan:
 * corners touching beveled edges move into their faces (offset-meet points
 * where two beveled edges share a face, otherwise a point sliding along the
 * neighbouring unbeveled edge, which the face across that edge also receives),
 * each beveled edge gets a profile at both ends and a strip between them, and
 * the hole left at the vertex is closed by merging it into the single face
 * beyond a terminal edge, a cap polygon, or a quad grid patch (3+ edges).
 */
export interface BevelOptions {
  /** Width as a fraction of half the shortest edge touching each beveled edge. */
  fraction: number;
  /** Absolute width in object units (offsetAsFraction false). */
  offset: number;
  offsetAsFraction: boolean;
  segments: number;
  /** Profile bulge: 1 round, 0 flat chamfer, negative concave. */
  depth: number;
  /** Off: segment vertices stay on the original faces (support loops). */
  chamfer: boolean;
}

export const BEVEL_DEFAULTS: BevelOptions = { fraction: 0.5, offset: 0.1, offsetAsFraction: true, segments: 1, depth: 1, chamfer: true };

export interface BevelResult { mesh: Mesh; faces: number[]; clamped: boolean }

interface Corner { f: number; i: number; prev: number; next: number; inE: number; outE: number }
interface Fan { corners: Corner[]; closed: boolean }

/** Corners around v in winding order (each corner's outE is the next one's inE); null if non-manifold. */
function buildFan(mesh: Mesh, topo: Topology, v: number): Fan | null {
  const faces = topo.vertexFaces[v] ?? [];
  if (!faces.length) return null;
  const byIn = new Map<number, Corner>();
  let start: Corner | null = null, starts = 0;
  for (const f of faces) {
    const face = mesh.faces[f], i = face.indexOf(v), n = face.length;
    if (i < 0 || face.lastIndexOf(v) !== i) return null;
    const c: Corner = { f, i, prev: face[(i + n - 1) % n], next: face[(i + 1) % n], inE: topo.faceEdges[f][(i + n - 1) % n], outE: topo.faceEdges[f][i] };
    if (byIn.has(c.inE) || topo.edgeFaces[c.inE].length > 2 || topo.edgeFaces[c.outE].length > 2) return null;
    byIn.set(c.inE, c);
    if (topo.edgeFaces[c.inE].length === 1) { start = c; starts++; }
  }
  if (starts > 1) return null;
  const first = start ?? byIn.values().next().value!;
  const corners: Corner[] = [];
  let c: Corner | undefined = first;
  while (c && corners.length < faces.length) {
    corners.push(c);
    c = byIn.get(c.outE);
    if (c === first) break;
  }
  const closed = starts === 0;
  if (corners.length !== faces.length) return null;
  if (closed ? c !== first || corners.length < 3 : topo.edgeFaces[corners[corners.length - 1].outE].length !== 1) return null;
  return { corners, closed };
}

/** Profile point at s in 0..1 between face offsets L and R around control point K. */
function profilePoint(L: V3, K: V3, R: V3, s: number, depth: number, chamfer: boolean): V3 {
  if (!chamfer) {
    // Follow the original corner (L -> K -> R) at even arc length.
    const a = dist(L, K), b = dist(K, R), d = s * (a + b);
    if (a + b < 1e-12) return lerp(L, R, s);
    return d <= a ? lerp(L, K, a > 1e-12 ? d / a : 0) : lerp(K, R, b > 1e-12 ? (d - a) / b : 1);
  }
  const lin = lerp(L, R, s);
  const kl = sub(L, K), kr = sub(R, K), ll = len(kl), lr = len(kr);
  if (Math.abs(depth) < 1e-9 || ll < 1e-12 || lr < 1e-12) return lin;
  // Rational quadratic (circular arc for equal legs); t is re-parameterised for even angular steps.
  const alpha = (Math.PI - Math.acos(clamp(dot(kl, kr) / (ll * lr), -1, 1))) / 2;
  if (alpha < 1e-4) return lin;
  const t = 0.5 * (Math.tan(alpha * (2 * s - 1) / 2) / Math.tan(alpha / 2) + 1);
  const u = 1 - t, b0 = u * u, b1 = 2 * Math.cos(alpha) * u * t, b2 = t * t, d = b0 + b1 + b2;
  const conic: V3 = [(b0 * L[0] + b1 * K[0] + b2 * R[0]) / d, (b0 * L[1] + b1 * K[1] + b2 * R[1]) / d, (b0 * L[2] + b1 * K[2] + b2 * R[2]) / d];
  return add(lin, scale(sub(conic, lin), depth));
}

/** Least-squares sphere through points (null when degenerate or planar). */
function fitSphere(points: V3[]): { center: V3; radius: number } | null {
  const c0 = average(points);
  const size = Math.max(...points.map((p) => dist(p, c0)));
  if (!(size > 1e-12)) return null;
  const normal = polygonNormal(points);
  if (Math.max(...points.map((p) => Math.abs(dot(sub(p, c0), normal)))) < 1e-3 * size) return null;
  const A = [0, 1, 2, 3].map(() => [0, 0, 0, 0, 0]);
  for (const p of points) {
    const q = scale(sub(p, c0), 1 / size), row = [2 * q[0], 2 * q[1], 2 * q[2], 1], rhs = dot(q, q);
    for (let r = 0; r < 4; r++) { for (let k = 0; k < 4; k++) A[r][k] += row[r] * row[k]; A[r][4] += row[r] * rhs; }
  }
  for (let col = 0; col < 4; col++) {
    let pivot = col;
    for (let r = col + 1; r < 4; r++) if (Math.abs(A[r][col]) > Math.abs(A[pivot][col])) pivot = r;
    if (Math.abs(A[pivot][col]) < 1e-10) return null;
    [A[col], A[pivot]] = [A[pivot], A[col]];
    for (let r = 0; r < 4; r++) {
      if (r === col) continue;
      const k = A[r][col] / A[col][col];
      for (let x = col; x < 5; x++) A[r][x] -= k * A[col][x];
    }
  }
  const o: V3 = [A[0][4] / A[0][0], A[1][4] / A[1][1], A[2][4] / A[2][2]];
  const r2 = A[3][4] / A[3][3] + dot(o, o);
  if (!(r2 > 0)) return null;
  const center = add(c0, scale(o, size)), radius = Math.sqrt(r2) * size;
  if (radius > 50 * size || points.some((p) => Math.abs(dist(p, center) - radius) > 0.1 * radius)) return null;
  return { center, radius };
}

/** Discrete Coons patch value at (s, t) from its four boundary samples and corners. */
function coons(c0: number[], c1: number[], d0: number[], d1: number[], x00: number[], x10: number[], x01: number[], x11: number[], s: number, t: number): number[] {
  return c0.map((_, k) => (1 - t) * c0[k] + t * c1[k] + (1 - s) * d0[k] + s * d1[k]
    - ((1 - s) * (1 - t) * x00[k] + s * (1 - t) * x10[k] + (1 - s) * t * x01[k] + s * t * x11[k]));
}

const lerpN = (a: number[], b: number[], t: number) => a.map((x, k) => x + (b[k] - x) * t);

const KIND_MEET = 0, KIND_SLIDE_IN = 1, KIND_SLIDE_OUT = 2, KIND_MIDDLE = 3;

interface VertexBevel {
  v: number;
  fan: Fan;
  /** Beveled edge count at v. */
  k: number;
  kinds: number[];
  /** Per corner: [edge, vector] terms; the corner moves by sum(width(edge) * vector). */
  terms: Array<Array<[number, V3]>>;
  /** Per corner: new boundary vertex (-1 for middle corners). */
  ids: number[];
  /** Terminal end whose profile passes through v (no cap). */
  through?: boolean;
}

export function bevelEdges(mesh: Mesh, edgeIds: number[], options: Partial<BevelOptions> = {}): BevelResult | null {
  const o = { ...BEVEL_DEFAULTS, ...options };
  const segments = Math.max(1, Math.min(32, Math.round(Number.isFinite(o.segments) ? o.segments : 1)));
  const depth = Number.isFinite(o.depth) ? o.depth : 1;
  const topo = topology(mesh);
  const P = mesh.positions;
  const fans = new Map<number, Fan | null>();
  const fanOf = (v: number) => { if (!fans.has(v)) fans.set(v, buildFan(mesh, topo, v)); return fans.get(v)!; };
  const edgeLength = (e: number) => dist(P[topo.edgeA[e]], P[topo.edgeB[e]]);
  const isBorder = (e: number) => topo.edgeFaces[e].length === 1;

  // ------------------------------------------------------------ edges and widths
  const bevel = new Set<number>();
  const base = new Map<number, number>();
  for (const e of edgeIds) {
    if (!(e >= 0 && e < topo.edgeCount) || bevel.has(e) || !fanOf(topo.edgeA[e]) || !fanOf(topo.edgeB[e])) continue;
    let width = o.offset;
    if (o.offsetAsFraction) {
      let shortest = edgeLength(e);
      for (const v of [topo.edgeA[e], topo.edgeB[e]]) for (const x of topo.vertexEdges[v]) shortest = Math.min(shortest, edgeLength(x));
      width = clamp(o.fraction, 0, 1) * 0.5 * shortest;
    }
    if (!(width > 1e-9)) continue;
    bevel.add(e); base.set(e, width);
  }
  if (!bevel.size) return null;
  let widest = 0;
  for (const w of base.values()) widest = Math.max(widest, w);
  const tinyArea = 1e-14 * widest * widest;

  const normals = new Map<number, V3>();
  const normalOf = (f: number) => { let n = normals.get(f); if (!n) { n = polygonNormal(mesh.faces[f].map((x) => P[x])); normals.set(f, n); } return n; };

  // ------------------------------------------------- corner offsets per vertex
  const vertices: VertexBevel[] = [];
  const cornerTerms = new Map<number, Array<Array<[number, V3]> | undefined>>();
  const slides = new Map<number, Array<{ v: number; terms: Array<[number, V3]> }>>();
  const touched = new Set<number>();
  for (const e of bevel) { touched.add(topo.edgeA[e]); touched.add(topo.edgeB[e]); }
  for (const v of touched) {
    const fan = fanOf(v)!;
    let corners = fan.corners;
    if (fan.closed) { const r = corners.findIndex((c) => bevel.has(c.inE)); corners = [...corners.slice(r), ...corners.slice(0, r)]; }
    const rec: VertexBevel = { v, fan: { corners, closed: fan.closed }, k: 0, kinds: [], terms: [], ids: [] };
    for (const c of corners) {
      const inB = bevel.has(c.inE), outB = bevel.has(c.outE);
      if (outB) rec.k++;
      const uIn = normalize(sub(P[c.prev], P[v])), uOut = normalize(sub(P[c.next], P[v]));
      const n = normalOf(c.f), sine = dot(cross(uOut, uIn), n);
      let terms: Array<[number, V3]> = [];
      let kind = KIND_MIDDLE;
      if (inB && outB) {
        kind = KIND_MEET;
        if (sine > 0.05) terms = [[c.outE, scale(uIn, 1 / sine)], [c.inE, scale(uOut, 1 / sine)]];
        else { const left = normalize(cross(n, uOut)); terms = [[c.outE, scale(left, 0.5)], [c.inE, scale(left, 0.5)]]; }
      } else if (outB) { kind = KIND_SLIDE_IN; terms = [[c.outE, scale(uIn, 1 / Math.max(sine, 0.25))]]; }
      else if (inB) { kind = KIND_SLIDE_OUT; terms = [[c.inE, scale(uOut, 1 / Math.max(sine, 0.25))]]; }
      rec.kinds.push(kind); rec.terms.push(terms);
      if (kind !== KIND_MIDDLE) {
        let list = cornerTerms.get(c.f);
        if (!list) { list = new Array(mesh.faces[c.f].length); cornerTerms.set(c.f, list); }
        list[c.i] = terms;
      }
      if (kind === KIND_SLIDE_IN || kind === KIND_SLIDE_OUT) {
        const g = kind === KIND_SLIDE_IN ? c.inE : c.outE;
        const list = slides.get(g) ?? [];
        list.push({ v, terms }); slides.set(g, list);
      }
    }
    if (!fan.closed && bevel.has(corners[0].inE)) rec.k++;
    vertices.push(rec);
  }

  // ------------------------------------- clamp widths so faces never invert
  const constraints: Array<{ terms: Map<number, number>; limit: number }> = [];
  const addTerms = (into: Map<number, number>, terms: Array<[number, V3]>, dir: V3 | null, sign: number) => {
    for (const [e, vec] of terms) into.set(e, (into.get(e) ?? 0) + sign * (dir ? dot(vec, dir) : len(vec)));
  };
  for (const [f, list] of cornerTerms) {
    const face = mesh.faces[f], n = face.length;
    for (let i = 0; i < n; i++) {
      const j = (i + 1) % n, ti = list[i], tj = list[j];
      if (!ti && !tj) continue;
      const d = sub(P[face[j]], P[face[i]]), length = len(d);
      if (length < 1e-12) continue;
      const terms = new Map<number, number>(), dir = scale(d, 1 / length);
      if (ti) addTerms(terms, ti, dir, 1);
      if (tj) addTerms(terms, tj, dir, -1);
      constraints.push({ terms, limit: 0.9 * length });
    }
  }
  for (const [g, list] of slides) {
    const length = edgeLength(g);
    for (const a of list) {
      const single = new Map<number, number>();
      addTerms(single, a.terms, null, 1);
      constraints.push({ terms: single, limit: 0.9 * length });
      for (const b of list) {
        if (b.v <= a.v) continue;
        const pair = new Map<number, number>();
        addTerms(pair, a.terms, null, 1); addTerms(pair, b.terms, null, 1);
        constraints.push({ terms: pair, limit: 0.9 * length });
      }
    }
  }
  const lambda = new Map<number, number>([...bevel].map((e) => [e, 1]));
  const total = (c: { terms: Map<number, number> }) => { let t = 0; for (const [e, k] of c.terms) t += k * base.get(e)! * lambda.get(e)!; return t; };
  for (let pass = 0; pass < 6; pass++) {
    let ok = true;
    for (const c of constraints) {
      const t = total(c);
      if (t <= c.limit * (1 + 1e-9)) continue;
      ok = false;
      const ratio = c.limit / t;
      for (const [e, k] of c.terms) if (k > 0) lambda.set(e, lambda.get(e)! * ratio);
    }
    if (ok) break;
  }
  let worst = 1;
  for (const c of constraints) { const t = total(c); if (t > c.limit) worst = Math.min(worst, c.limit / t); }
  if (worst < 1) for (const e of bevel) lambda.set(e, lambda.get(e)! * worst);
  // The constraints above only see original faces, so every build is verified: if a new or reshaped
  // face flips (extreme offsets), retry with plain caps, then one uniform scale (very uneven per-edge
  // clamps can skew a vertex ring), then progressively smaller widths.
  const uniform = () => {
    let low = 1;
    for (const x of lambda.values()) low = Math.min(low, x);
    const out = new Map<number, number>([...bevel].map((e) => [e, low]));
    let ratio = 1;
    for (const c of constraints) { let t = 0; for (const [e, k] of c.terms) t += k * base.get(e)! * low; if (t > c.limit) ratio = Math.min(ratio, c.limit / t); }
    for (const e of bevel) out.set(e, low * ratio);
    return out;
  };
  let factor = 1, patches = true, active = lambda;
  const width = (e: number) => base.get(e)! * active.get(e)! * factor;
  for (let attempt = 0; ; attempt++) {
    const built = build();
    const clamped = factor < 1 || [...active.values()].some((x) => x < 1 - 1e-6);
    if (built.ok || attempt >= 8) return { mesh: compactMesh(built.mesh).mesh, faces: built.ids, clamped };
    if (patches) patches = false;
    else if (active === lambda) { active = uniform(); patches = true; }
    else factor *= 0.7;
  }

  function build(): { mesh: Mesh; ids: number[]; ok: boolean } {
    // ----------------------------------------------------- new boundary vertices
    const positions = P.slice();
    const vertex = (p: V3) => { positions.push(p); return positions.length - 1; };
    for (const rec of vertices) {
      const { v, fan } = rec, p = P[v];
      const slideAt = new Map<number, { sum: number; count: number; dir: V3; id: number }>();
      rec.ids = fan.corners.map((c, j) => {
        const kind = rec.kinds[j];
        if (kind === KIND_MIDDLE) return -1;
        let offset: V3 = [0, 0, 0];
        for (const [e, vec] of rec.terms[j]) offset = add(offset, scale(vec, width(e)));
        if (kind === KIND_MEET) return vertex(add(p, offset));
        const g = kind === KIND_SLIDE_IN ? c.inE : c.outE;
        const s = slideAt.get(g) ?? { sum: 0, count: 0, dir: normalize(sub(P[kind === KIND_SLIDE_IN ? c.prev : c.next], p)), id: -1 };
        s.sum += len(offset); s.count++;
        slideAt.set(g, s);
        return -2 - g;
      });
      // Corners sliding along the same edge (straight chains) share one averaged point.
      for (const s of slideAt.values()) s.id = vertex(add(p, scale(s.dir, s.sum / s.count)));
      rec.ids = rec.ids.map((id) => (id <= -2 ? slideAt.get(-2 - id)!.id : id));
    }

    // ---------------------------------------------------------------- profiles
    // Profile of edge e at v runs from the corner before e (outE = e) to the one after it.
    const profileAtA: Array<number[] | undefined> = [], profileAtB: Array<number[] | undefined> = [];
    const profileOf = (e: number, v: number) => (topo.edgeA[e] === v ? profileAtA[e] : profileAtB[e])!;
    const setProfile = (e: number, v: number, ids: number[]) => { if (topo.edgeA[e] === v) profileAtA[e] = ids; else profileAtB[e] = ids; };
    const segCount = (e: number) => (isBorder(e) ? 1 : segments);
    const samePair = (a: number, b: number, c: number, d: number) => (a === c && b === d) || (a === d && b === c);
    for (const rec of vertices) {
      const { v, fan, k } = rec, corners = fan.corners, m = corners.length;
      const list: Array<[number, number, number]> = [];
      if (!fan.closed && bevel.has(corners[0].inE)) list.push([corners[0].inE, -1, 0]);
      corners.forEach((c, j) => { if (bevel.has(c.outE)) list.push([c.outE, j, fan.closed ? (j + 1) % m : j + 1 < m ? j + 1 : -1]); });
      const endpoint = (j: number) => (j >= 0 ? rec.ids[j] : v);
      const middles = rec.kinds.filter((x) => x === KIND_MIDDLE).length;
      // A terminal edge with 2+ faces beyond v fades out along the surface: its end profile runs
      // rail -> v -> rail over the neighbouring edges (a cap there would be flat or inverted).
      rec.through = k === 1 && list.length === 1 && !isBorder(list[0][0]) && middles >= (fan.closed ? 2 : 1);
      if (rec.through) {
        const [e, b, a] = list[0], p0 = endpoint(b), p1 = endpoint(a), n = segCount(e), ids = [p0];
        for (let q = 1; q < n; q++) {
          const s = q / n;
          if (n % 2 === 1 && q === (n + 1) / 2) ids.push(v);
          ids.push(Math.abs(s - 0.5) < 1e-9 ? v : vertex(s < 0.5 ? lerp(positions[p0], P[v], 2 * s) : lerp(P[v], positions[p1], 2 * s - 1)));
        }
        if (n === 1) ids.push(v);
        ids.push(p1);
        setProfile(e, v, ids);
        continue;
      }
      const shared: number[][] = [];
      for (const [e, b, a] of list) {
        const p0 = endpoint(b), p1 = endpoint(a), n = segCount(e);
        let ids = shared.find((x) => x.length === n + 1 && samePair(x[0], x[n], p0, p1));
        if (!ids) {
          const lo = Math.min(p0, p1), hi = Math.max(p0, p1), L = positions[lo], R = positions[hi];
          // Terminal ends and mitred pairs (two edges sharing both endpoints) bend around v itself;
          // corner patches use the point of the edge line between the two offsets.
          let K = P[v];
          if (k > 1 && list.filter(([, b2, a2]) => samePair(endpoint(b2), endpoint(a2), p0, p1)).length < 2) {
            const d = normalize(sub(P[topo.edgeA[e] === v ? topo.edgeB[e] : topo.edgeA[e]], P[v]));
            K = add(P[v], scale(d, dot(sub(lerp(L, R, 0.5), P[v]), d)));
          }
          ids = [lo];
          for (let q = 1; q < n; q++) ids.push(vertex(profilePoint(L, K, R, q / n, depth, o.chamfer)));
          ids.push(hi);
          shared.push(ids);
        }
        setProfile(e, v, ids[0] === p0 ? ids : [...ids].reverse());
      }
    }

    // ------------------------------------------- corner replacements and caps
    const replace = new Map<number, Array<number[] | undefined>>();
    const setReplacement = (c: Corner, ids: number[]) => {
      let list = replace.get(c.f);
      if (!list) { list = new Array(mesh.faces[c.f].length); replace.set(c.f, list); }
      list[c.i] = ids;
    };
    const caps: Array<{ ids: number[]; material: string; v: number; grid: number }> = [];
    for (const rec of vertices) {
      const { v, fan, k, kinds, ids } = rec, corners = fan.corners, m = corners.length;
      const at = (j: number) => (fan.closed ? (j + m) % m : j);
      const has = (j: number) => fan.closed || (j >= 0 && j < m);
      // Hole boundary in fan order; the cap traverses it backwards.
      const ring: number[] = [];
      const push = (x: number) => { if (ring[ring.length - 1] !== x) ring.push(x); };
      const interior = (e: number) => { const list = profileOf(e, v); for (let q = 1; q < list.length - 1; q++) push(list[q]); };
      if (rec.through) {
        // Faces beside the fading profile take its points on their shared edges.
        const e = fan.closed || !bevel.has(corners[0].inE) ? corners.find((c) => bevel.has(c.outE))!.outE : corners[0].inE;
        const prof = profileOf(e, v), mid = prof.indexOf(v);
        corners.forEach((c, j) => {
          if (kinds[j] !== KIND_MIDDLE) { setReplacement(c, [ids[j]]); return; }
          const left = has(j - 1) && kinds[at(j - 1)] === KIND_SLIDE_OUT, right = has(j + 1) && kinds[at(j + 1)] === KIND_SLIDE_IN;
          setReplacement(c, [...(left ? prof.slice(mid + 1).reverse() : []), v, ...(right ? prof.slice(0, mid).reverse() : [])]);
        });
        continue;
      }
      let merge = -1, middles = 0;
      if (!fan.closed && bevel.has(corners[0].inE)) { push(v); interior(corners[0].inE); }
      corners.forEach((c, j) => {
        if (kinds[j] !== KIND_MIDDLE) { push(ids[j]); setReplacement(c, [ids[j]]); }
        else {
          middles++;
          const left = has(j - 1) && kinds[at(j - 1)] === KIND_SLIDE_OUT ? ids[at(j - 1)] : -1;
          const right = has(j + 1) && kinds[at(j + 1)] === KIND_SLIDE_IN ? ids[at(j + 1)] : -1;
          // A single face between two beveled edges loses v (the bevel cuts its corner).
          const drop = left >= 0 && right >= 0;
          if (drop) merge = j; else push(v);
          setReplacement(c, [...(left >= 0 ? [left] : []), ...(drop ? [] : [v]), ...(right >= 0 ? [right] : [])]);
        }
        if (bevel.has(c.outE)) { interior(c.outE); if (!fan.closed && j === m - 1) push(v); }
      });
      if (fan.closed && ring.length > 1 && ring[0] === ring[ring.length - 1]) ring.pop();
      if (fan.closed && k === 1 && merge >= 0 && middles === 1) {
        // Terminal edge: the end face takes the whole profile (Maya), staying planar since it bends around v.
        const rev = [ring[0], ...ring.slice(1).reverse()], start = rev.indexOf(ids[at(merge - 1)]);
        setReplacement(corners[merge], [...rev.slice(start), ...rev.slice(0, start)]);
        continue;
      }
      let loop: number[] | null = null;
      if (fan.closed) loop = ring;
      else if (!(k === 1 && ring[0] !== v && ring[ring.length - 1] !== v)) {
        // Open fans close through v unless a single edge just ends on the border (the border follows the profile).
        loop = ring.slice();
        if (loop.length > 1 && loop[0] === v && loop[loop.length - 1] === v) loop.pop();
        else if (loop[0] !== v && loop[loop.length - 1] !== v) loop.push(v);
      }
      if (!loop) continue;
      const grid = fan.closed && k >= 3 && segments >= 2 && !kinds.includes(KIND_MIDDLE);
      // Several sectors keeping v (e.g. a chain through a pole) leave one hole per pair of edges: split at v.
      const pieces: number[][] = [];
      const first = loop.indexOf(v);
      if (first < 0 || loop.indexOf(v, first + 1) < 0) pieces.push(loop);
      else {
        const rotated = [...loop.slice(first), ...loop.slice(0, first)];
        for (const x of rotated) { if (x === v) pieces.push([]); pieces[pieces.length - 1].push(x); }
      }
      for (const piece of pieces) {
        if (piece.length < 3 || new Set(piece).size !== piece.length) continue;
        caps.push({ ids: [piece[0], ...piece.slice(1).reverse()], material: mesh.faceMaterials[corners[0].f], v, grid: grid ? k : 0 });
      }
    }

    // --------------------------------------------------------------------- UVs
    const uvs = mesh.uvs.slice();
    // UV ids per vertex: corners of one vertex with equal UVs share an id (no needless seams).
    const vertexUVs = new Map<number, number[]>();
    const uvAt = (x: number, t: V2) => {
      let list = vertexUVs.get(x);
      if (!list) { list = []; vertexUVs.set(x, list); }
      for (const id of list) { const q = uvs[id]; if (Math.abs(q[0] - t[0]) < 1e-7 && Math.abs(q[1] - t[1]) < 1e-7) return id; }
      list.push(uvs.length); uvs.push(t);
      return uvs.length - 1;
    };
    const noteUV = (x: number, id: number) => { const list = vertexUVs.get(x); if (!list) vertexUVs.set(x, [id]); else if (!list.includes(id)) list.push(id); };
    const tex = (x: number): V2 => { const list = vertexUVs.get(x); return list ? uvs[list[0]] : [0, 0]; };
    /** UV of point p expressed in the affine frame of face f's corner i. */
    const cornerUV = (f: number, i: number, p: V3): V2 => {
      const face = mesh.faces[f], n = face.length, fu = mesh.faceUVs[f];
      const origin = P[face[i]], a = sub(P[face[(i + n - 1) % n]], origin), b = sub(P[face[(i + 1) % n]], origin), d = sub(p, origin);
      const aa = dot(a, a), ab = dot(a, b), bb = dot(b, b), da = dot(d, a), db = dot(d, b), det = aa * bb - ab * ab;
      let x = 0, y = 0;
      if (Math.abs(det) > 1e-12 * aa * bb) { x = (da * bb - db * ab) / det; y = (db * aa - da * ab) / det; }
      else if (bb > 0) y = db / bb;
      const t0 = mesh.uvs[fu[i]], tp = mesh.uvs[fu[(i + n - 1) % n]], tn = mesh.uvs[fu[(i + 1) % n]];
      return [t0[0] + x * (tp[0] - t0[0]) + y * (tn[0] - t0[0]), t0[1] + x * (tp[1] - t0[1]) + y * (tn[1] - t0[1])];
    };

    // ------------------------------------------------------------ assemble
    const faces: number[][] = [], faceUVs: number[][] = [], materials: string[] = [];
    // Orientation each reshaped or new face must keep (null: unchecked).
    const expected: Array<V3 | null> = [];
    mesh.faces.forEach((face, f) => {
      const list = replace.get(f);
      if (!list) { faces.push(face); faceUVs.push(mesh.faceUVs[f]); materials.push(mesh.faceMaterials[f]); expected.push(null); return; }
      const loop: number[] = [], uv: number[] = [];
      face.forEach((x, i) => {
        const t = mesh.faceUVs[f][i];
        for (const y of list[i] ?? [x]) {
          loop.push(y);
          if (y === x) { uv.push(t); noteUV(y, t); }
          else uv.push(uvAt(y, cornerUV(f, i, positions[y])));
        }
      });
      faces.push(loop); faceUVs.push(uv); materials.push(mesh.faceMaterials[f]); expected.push(normalOf(f));
    });
    const created: number[] = [];
    const addFace = (ids: number[], uv: number[], material: string, normal: V3 | null) => {
      created.push(faces.length); faces.push(ids); faceUVs.push(uv); materials.push(material);
      expected.push(normal && len(normal) > 1e-3 ? normal : null);
    };
    const fanNormal = (v: number) => (topo.vertexFaces[v] ?? []).reduce<V3>((s, f) => add(s, normalOf(f)), [0, 0, 0]);

    for (const e of bevel) {
      const a = topo.edgeA[e], b = topo.edgeB[e], n = segCount(e);
      let f1 = -1, f2 = -1;
      for (const f of topo.edgeFaces[e]) { const face = mesh.faces[f], i = face.indexOf(a); if (face[(i + 1) % face.length] === b) f1 = f; else f2 = f; }
      // A fading end with an odd segment count carries v as an extra vertex inside its middle strip face.
      const split = (list: number[], x: number) => {
        if (list.length === n + 1) return { ids: list, extra: -1 };
        const i = list.indexOf(x);
        return { ids: [...list.slice(0, i), ...list.slice(i + 1)], extra: i - 1 };
      };
      const sa = split(profileOf(e, a), a), sb = split([...profileOf(e, b)].reverse(), b);
      const A = sa.ids, B = sb.ids;
      // Strip UVs run from each face's shrunken rail to the original edge; across a UV seam each half keeps its island.
      const endUV = (x: number, list: number[]) => {
        const i1 = f1 >= 0 ? mesh.faces[f1].indexOf(x) : -1, i2 = f2 >= 0 ? mesh.faces[f2].indexOf(x) : -1;
        const rail1 = f1 >= 0 ? cornerUV(f1, i1, positions[list[0]]) : null, edge1 = f1 >= 0 ? mesh.uvs[mesh.faceUVs[f1][i1]] : null;
        const rail2 = f2 >= 0 ? cornerUV(f2, i2, positions[list[n]]) : null, edge2 = f2 >= 0 ? mesh.uvs[mesh.faceUVs[f2][i2]] : null;
        const same = !!edge1 && !!edge2 && Math.abs(edge1[0] - edge2[0]) + Math.abs(edge1[1] - edge2[1]) < 1e-9;
        const at = (j: number, island: number): V2 => {
          const s = j / n;
          if (!rail2) return lerpN(rail1!, edge1!, s) as V2;
          if (!rail1) return lerpN(edge2!, rail2, s) as V2;
          return (island === 1 || (island === 0 && s <= 0.5) ? lerpN(rail1, edge1!, 2 * s) : lerpN(edge2!, rail2, 2 * s - 1)) as V2;
        };
        return { at, same };
      };
      const ua = endUV(a, A), ub = endUV(b, B);
      const seam = f1 >= 0 && f2 >= 0 && !(ua.same && ub.same);
      const material = mesh.faceMaterials[f1 >= 0 ? f1 : f2];
      const normal = add(f1 >= 0 ? normalOf(f1) : [0, 0, 0], f2 >= 0 ? normalOf(f2) : [0, 0, 0]);
      for (let j = 0; j < n; j++) {
        const island = seam ? ((j + 0.5) / n <= 0.5 ? 1 : 2) : 0;
        const loop = [B[j], A[j]], uv = [uvAt(B[j], ub.at(j, island)), uvAt(A[j], ua.at(j, island))];
        if (sa.extra === j) { loop.push(a); uv.push(uvAt(a, ua.at(n / 2, island))); }
        loop.push(A[j + 1], B[j + 1]); uv.push(uvAt(A[j + 1], ua.at(j + 1, island)), uvAt(B[j + 1], ub.at(j + 1, island)));
        if (sb.extra === j) { loop.push(b); uv.push(uvAt(b, ub.at(n / 2, island))); }
        addFace(loop, uv, material, normal);
      }
    }

    for (const cap of caps) {
      if (!cap.grid || !patches) { addFace(cap.ids, cap.ids.map((x) => uvAt(x, tex(x))), cap.material, fanNormal(cap.v)); continue; }
      buildPatch(cap.ids, cap.grid, cap.v, cap.material);
    }

    /** Maya-like corner grid: k quadrants of quads around a center vertex (even) or center polygon (odd). */
    function buildPatch(R: number[], k: number, v: number, material: string) {
      const n = segments, L = R.length, m = Math.floor(n / 2), odd = n % 2 === 1;
      const side = (i: number, j: number) => R[((((i % k) + k) % k) * n + j) % L];
      const ring = R.map((x) => positions[x]);
      const centerUV = lerpN([0, 0], R.map(tex).reduce((s, t) => [s[0] + t[0], s[1] + t[1]], [0, 0]), 1 / L) as V2;
      const size = Math.max(...ring.map((p) => dist(p, P[v])));
      // Round: snap the grid onto a sphere fitted to the ring. Chamfer off: push it back onto the
      // original (convex) corner along the mean normal, so the silhouette is kept.
      const sphere = o.chamfer && Math.abs(depth) > 1e-6 ? fitSphere(ring) : null;
      const planes = (topo.vertexFaces[v] ?? []).map((f) => normalOf(f));
      const meanNormal = normalize(planes.reduce<V3>((s, n) => add(s, n), [0, 0, 0]), [0, 0, 0]);
      const convex = !o.chamfer && len(meanNormal) > 0 && planes.every((n) => dot(n, meanNormal) > 0.1)
        && ring.every((p) => planes.every((n) => dot(n, sub(p, P[v])) < 1e-9 * size + 1e-12));
      const project = (p: V3): V3 => {
        if (convex) {
          let t = Infinity;
          for (const n of planes) t = Math.min(t, dot(n, sub(P[v], p)) / dot(n, meanNormal));
          return Number.isFinite(t) && t > 0 && t < size ? add(p, scale(meanNormal, t)) : p;
        }
        if (!sphere) return p;
        const q = add(sphere.center, scale(normalize(sub(p, sphere.center)), sphere.radius));
        return dist(q, p) < size ? q : p;
      };
      // Seed the centre from v (the ring surrounds it): flattened onto the ring's plane, then projected.
      const mean = average(ring), ringNormal = polygonNormal(ring);
      const center: V3 = project(convex ? P[v] : sub(P[v], scale(ringNormal, dot(sub(P[v], mean), ringNormal))));
      const make = (p: number[], t: number[]) => { const id = vertex(project(p as V3)); uvAt(id, t as V2); return id; };
      const Q: number[][][] = [];
      const spokes: number[][] = [];
      const C = odd ? -1 : make(center, centerUV);
      if (!odd) for (let i = 0; i < k; i++) {
        const s0 = side(i, m), row = [s0];
        for (let b = 1; b < m; b++) row.push(make(lerpN(positions[s0], center, b / m), lerpN(tex(s0), centerUV, b / m)));
        row.push(C);
        spokes.push(row);
      }
      for (let i = 0; i < k; i++) {
        const b0 = side(i, 0), x10 = side(i, m), x01 = side(i - 1, n - m);
        const corner = odd ? lerpN(center, positions[b0], 1 / n) : center;
        const cornerUV = odd ? lerpN(centerUV, tex(b0), 1 / n) : centerUV;
        const grid: number[][] = [];
        for (let a = 0; a <= m; a++) {
          const row: number[] = [];
          for (let b = 0; b <= m; b++) {
            if (b === 0) { row.push(side(i, a)); continue; }
            if (a === 0) { row.push(side(i - 1, n - b)); continue; }
            if (!odd && a === m) { row.push(spokes[i][b]); continue; }
            if (!odd && b === m) { row.push(spokes[(i + k - 1) % k][a]); continue; }
            const s = a / m, t = b / m;
            const p = coons(positions[side(i, a)], lerpN(positions[x01], corner, s), positions[side(i - 1, n - b)], lerpN(positions[x10], corner, t), positions[b0], positions[x10], positions[x01], corner, s, t);
            const uv = coons(tex(side(i, a)), lerpN(tex(x01), cornerUV, s), tex(side(i - 1, n - b)), lerpN(tex(x10), cornerUV, t), tex(b0), tex(x10), tex(x01), cornerUV, s, t);
            row.push(make(p, uv));
          }
          grid.push(row);
        }
        Q.push(grid);
      }
      const normal = fanNormal(v), quad = (ids: number[]) => addFace(ids, ids.map((x) => uvAt(x, tex(x))), material, normal);
      for (let i = 0; i < k; i++) for (let a = 0; a < m; a++) for (let b = 0; b < m; b++) quad([Q[i][a][b], Q[i][a + 1][b], Q[i][a + 1][b + 1], Q[i][a][b + 1]]);
      if (odd) {
        for (let i = 0; i < k; i++) { const j = (i + 1) % k; for (let b = 0; b < m; b++) quad([Q[i][m][b], Q[j][b][m], Q[j][b + 1][m], Q[i][m][b + 1]]); }
        quad(Q.map((g) => g[m][m]));
      }
    }

    // Defensive: drop any loop that is not a simple polygon (keeps indices of created faces in sync).
    const valid = faces.map((f) => f.length >= 3 && new Set(f).size === f.length);
    const ok = !valid.includes(false) && faces.every((f, i) => {
      const n = expected[i];
      if (!n) return true;
      const area = polygonAreaVector(f.map((x) => positions[x]));
      return len(area) > tinyArea && dot(area, n) > 0;
    });
    let result: Mesh = { ...mesh, positions, faces, faceUVs, uvs, faceMaterials: materials };
    let ids = created;
    if (valid.includes(false)) {
      const map = new Int32Array(faces.length).fill(-1);
      let next = 0;
      valid.forEach((keep, f) => { if (keep) map[f] = next++; });
      result = { ...result, faces: faces.filter((_, f) => valid[f]), faceUVs: faceUVs.filter((_, f) => valid[f]), faceMaterials: materials.filter((_, f) => valid[f]) };
      ids = created.map((f) => map[f]).filter((f) => f >= 0);
    }
    return { mesh: result, ids, ok };
  }
}
