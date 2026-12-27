import { compactMesh, polygonNormal, type Mesh } from "../core/mesh.js";
import { cleanFaces } from "../core/ops/common.js";
import { otherVertex, topology } from "../core/topology.js";
import { add, dist, dot, normalize, scale, sub, type V3 } from "../core/vec.js";
import { closestOnTriangle } from "../core/closest.js";
import { planMend, type Patch } from "./fill.js";
import { holeLoops, isSliver, type HoleLoop } from "./holes.js";
import { applyPatches } from "./mend.js";

/**
 * Trim (Paint to Delete): remove painted faces and leave a clean, whole surface behind.
 *
 * 1. The painted faces go.
 * 2. Leftovers go too: spikes (faces left sticking into the cut, open on all sides but one, two of them opened by the
 *    cut) and the scraps the cut set loose (pieces joined to the rest only through a vertex, or nothing, much smaller
 *    than the biggest piece left of the part they came from) — the "bag of vertices" otherwise picked off one by one.
 * 3. The cut's new edges are cleaned: very short ones collapse (no slivers), and the rim is smoothed and evened along
 *    the surface, so it runs as a clean line rather than the stair steps of the faces the brush took.
 * 4. Each opening the cut made is then closed or kept by what it is: an opening made only of new edges is a hole the
 *    paint punched into the surface, and it is mended with the flow-aware fill (fill.ts); an opening that reaches an edge
 *    the mesh already had is a trimmed rim, and it stays open as a clean border. `mode` overrides the choice: "close"
 *    mends every opening the cut touched, "rim" keeps them all open.
 * 5. The vertices around the cut (and the patch's own) relax along the surface, so the cut eases into the mesh.
 */

export type TrimMode = "auto" | "close" | "rim";

export interface TrimOptions {
  mode?: TrimMode;
  /** A scrap the cut sets loose is dropped when it has fewer faces than this share of the part it came from (0.15). */
  scrapShare?: number;
}

export interface TrimReport {
  removed: number;
  /** Leftover faces dropped with the painted ones (spikes and loose scraps). */
  dropped: number;
  /** Openings closed with a patch, and openings kept as a cleaned rim. */
  mended: number;
  rims: number;
  /** Faces the patches added, and how many of them are quads. */
  faces: number;
  quads: number;
  triangles: number;
}

export interface TrimOutput { mesh: Mesh; ids: number[]; report: TrimReport }

interface Soup { tris: V3[][] }

/** Faces in a small mutable form: vertex loops, their attributes, and the face of the input mesh each one was. */
interface Faces { faces: number[][]; uvs: number[][]; materials: string[]; from: number[] }

const allFaces = (mesh: Mesh): Faces => ({ faces: mesh.faces, uvs: mesh.faceUVs, materials: mesh.faceMaterials, from: mesh.faces.map((_, f) => f) });

function subset(set: Faces, keep: (i: number) => boolean): Faces {
  const out: Faces = { faces: [], uvs: [], materials: [], from: [] };
  set.faces.forEach((face, i) => { if (keep(i)) { out.faces.push(face); out.uvs.push(set.uvs[i]); out.materials.push(set.materials[i]); out.from.push(set.from[i]); } });
  return out;
}

const asMesh = (base: Mesh, positions: V3[], set: Faces): Mesh => ({ ...base, positions, faces: set.faces, faceUVs: set.uvs, faceMaterials: set.materials });

export function trimFaces(mesh: Mesh, paint: number[], options: TrimOptions = {}): TrimOutput {
  const mode = options.mode ?? "auto";
  const painted = new Set(paint.filter((f) => f >= 0 && f < mesh.faces.length));
  if (!painted.size) throw new Error("Paint over the faces to trim first.");
  if (painted.size === mesh.faces.length) throw new Error("That would trim the whole object away.");
  const topo0 = topology(mesh);
  const oldBorder = new Set<string>();
  for (let e = 0; e < topo0.edgeCount; e++) if (topo0.edgeFaces[e].length === 1) oldBorder.add(key(topo0.edgeA[e], topo0.edgeB[e]));
  // Vertices the cut reaches: the painted faces' corners.
  const cut = new Set<number>();
  for (const f of painted) for (const v of mesh.faces[f]) cut.add(v);
  const positions = mesh.positions.slice();
  let set = subset(allFaces(mesh), (f) => !painted.has(f));
  const report: TrimReport = { removed: painted.size, dropped: 0, mended: 0, rims: 0, faces: 0, quads: 0, triangles: 0 };

  // 2. Leftovers: spikes, then scraps.
  for (let pass = 0; pass < 3; pass++) {
    const m = asMesh(mesh, positions, set);
    const topo = topology(m);
    const spikes = new Set<number>();
    m.faces.forEach((face, f) => {
      if (!face.some((v) => cut.has(v))) return;
      // Open on all sides but one, and at least two of them opened by this cut (the end of a strip the mesh already
      // had is no spike).
      const open = topo.faceEdges[f].filter((e) => topo.edgeFaces[e].length === 1);
      const opened = open.filter((e) => !oldBorder.has(key(topo.edgeA[e], topo.edgeB[e]))).length;
      if (open.length >= face.length - 1 && opened >= 2) spikes.add(f);
    });
    if (!spikes.size) break;
    for (const f of spikes) for (const v of m.faces[f]) cut.add(v);
    report.dropped += spikes.size;
    set = subset(set, (f) => !spikes.has(f));
  }
  {
    // Scraps: each part of the mesh the cut went through falls into pieces; the biggest piece of it stays, and the
    // pieces much smaller than that one go. A part the paint never reached, or one cut into two big halves, keeps all.
    const m = asMesh(mesh, positions, set);
    const parts = manifoldParts(m);
    const origin = manifoldParts(mesh);
    const sizes = new Map<number, number>(), biggest = new Map<number, number>(), originOf = new Map<number, number>();
    parts.forEach((p, f) => { sizes.set(p, (sizes.get(p) ?? 0) + 1); originOf.set(p, origin[set.from[f]]); });
    for (const [p, size] of sizes) { const o = originOf.get(p)!; biggest.set(o, Math.max(biggest.get(o) ?? 0, size)); }
    const touched = new Set<number>();
    m.faces.forEach((face, f) => { if (face.some((v) => cut.has(v))) touched.add(parts[f]); });
    const share = options.scrapShare ?? 0.15;
    const drop = new Set<number>();
    for (const p of touched) if ((sizes.get(p) ?? 0) < share * (biggest.get(originOf.get(p)!) ?? 0)) drop.add(p);
    if (drop.size) {
      const before = set.faces.length;
      m.faces.forEach((face, f) => { if (drop.has(parts[f])) for (const v of face) cut.add(v); });
      set = subset(set, (f) => !drop.has(parts[f]));
      report.dropped += before - set.faces.length;
    }
  }
  if (!set.faces.length) throw new Error("That would trim the whole object away.");
  // The surface the cut's vertices stay on: the faces kept, as they were.
  const reference = soupOf(mesh.positions, set.faces, cut, mesh);
  const oldRimVertices = new Set<number>();
  for (const k of oldBorder) for (const v of k.split("_")) oldRimVertices.add(Number(v));

  // 3. Clean the cut's edges: collapse the shortest, then smooth the rim along the surface.
  let current = cleanFaces(asMesh(mesh, positions, set));
  current = collapseShortRimEdges(current, cut, oldBorder, oldRimVertices);
  const newEdge = (a: number, b: number) => !oldBorder.has(key(a, b));
  const cutLoops = holeLoops(current).filter((loop) => loop.vertices.some((v) => cut.has(v)) && loop.vertices.length >= 3);
  smoothRims(current, cutLoops, newEdge, reference);

  // 4. Close or keep each opening.
  const patches: Patch[] = [];
  const keepOpen: HoleLoop[] = [];
  for (const loop of holeLoops(current)) {
    if (!loop.vertices.some((v) => cut.has(v)) || loop.vertices.length < 3) continue;
    const edges = loop.vertices.map((v, i) => [v, loop.vertices[(i + 1) % loop.vertices.length]] as const);
    const interior = edges.every(([a, b]) => newEdge(a, b));
    const close = mode === "close" || (mode === "auto" && interior);
    if (close && !isSliver(loop)) patches.push(planMend(current, loop.vertices));
    else keepOpen.push(loop);
  }
  const mended = applyPatches(current, patches);
  report.mended = mended.report.mended;
  report.rims = keepOpen.length;
  report.faces = mended.report.faces;
  report.quads = mended.report.quads;
  report.triangles = mended.report.triangles;
  current = mended.mesh;

  // 5. Relax around the cut: the ring of the kept surface next to it, on the surface; the patches' points with it.
  const firstNew = mesh.positions.length; // patch points (and nothing else) are numbered from here
  relaxAround(current, cut, firstNew, reference, mended.ids);

  // Face ids survive compaction (it only renumbers vertices): the patch faces are the last ones.
  return { mesh: compactMesh(current).mesh, ids: mended.ids, report };
}

const key = (a: number, b: number) => (a < b ? `${a}_${b}` : `${b}_${a}`);

/** Face parts joined by manifold edges (an edge with exactly two faces): a vertex or a crowded edge does not join. */
export function manifoldParts(mesh: Mesh): Int32Array {
  const topo = topology(mesh);
  const part = new Int32Array(mesh.faces.length).fill(-1);
  let id = 0;
  for (let s = 0; s < mesh.faces.length; s++) {
    if (part[s] >= 0) continue;
    const stack = [s];
    part[s] = id;
    while (stack.length) {
      const f = stack.pop()!;
      for (const e of topo.faceEdges[f]) {
        const list = topo.edgeFaces[e];
        if (list.length !== 2) continue;
        for (const g of list) if (part[g] < 0) { part[g] = id; stack.push(g); }
      }
    }
    id++;
  }
  return part;
}

/** Triangles of the kept faces near the cut, for putting moved vertices back on the surface. */
function soupOf(positions: V3[], faces: number[][], cut: Set<number>, mesh: Mesh): Soup {
  const topo = topology(mesh);
  // Two rings around the cut's vertices.
  const near = new Set<number>(cut);
  for (let ring = 0; ring < 2; ring++) for (const v of [...near]) for (const e of topo.vertexEdges[v] ?? []) near.add(otherVertex(topo, e, v));
  const tris: V3[][] = [];
  for (const face of faces) {
    if (!face.some((v) => near.has(v))) continue;
    for (let i = 1; i + 1 < face.length; i++) tris.push([positions[face[0]], positions[face[i]], positions[face[i + 1]]]);
  }
  return { tris };
}

function onSurface(p: V3, soup: Soup, around?: V3, reach = Infinity): V3 {
  let best = p, bestD = Infinity;
  for (const [a, b, c] of soup.tris) {
    if (around && reach < Infinity) {
      // Skip triangles far from the point (cheap bounding test).
      const m: V3 = [(a[0] + b[0] + c[0]) / 3, (a[1] + b[1] + c[1]) / 3, (a[2] + b[2] + c[2]) / 3];
      if (dist(m, around) > reach) continue;
    }
    const hit = closestOnTriangle(p, a, b, c).point;
    const d = (hit[0] - p[0]) ** 2 + (hit[1] - p[1]) ** 2 + (hit[2] - p[2]) ** 2;
    if (d < bestD) { bestD = d; best = hit; }
  }
  return best;
}

/**
 * Collapse rim edges of the cut much shorter than the rim's typical edge (slivers the brush left), where it is safe: the
 * two ends share no neighbour but the corner of the one face on that edge (the link condition), so no fold or crowded
 * edge appears. The kept end is the one with an old edge, else the first; it moves to the middle.
 */
function collapseShortRimEdges(mesh: Mesh, cut: Set<number>, oldBorder: Set<string>, oldRim: Set<number>): Mesh {
  let current = mesh;
  for (let pass = 0; pass < 3; pass++) {
    const topo = topology(current);
    const rim: number[] = [];
    for (let e = 0; e < topo.edgeCount; e++) {
      if (topo.edgeFaces[e].length !== 1) continue;
      const a = topo.edgeA[e], b = topo.edgeB[e];
      if (!cut.has(a) && !cut.has(b)) continue;
      if (oldBorder.has(key(a, b))) continue;
      rim.push(e);
    }
    if (!rim.length) return current;
    const lengths = rim.map((e) => dist(current.positions[topo.edgeA[e]], current.positions[topo.edgeB[e]])).sort((x, y) => x - y);
    const typical = lengths[Math.floor(lengths.length / 2)];
    const merge = new Map<number, number>();
    const used = new Set<number>();
    for (const e of rim) {
      const a = topo.edgeA[e], b = topo.edgeB[e];
      if (used.has(a) || used.has(b) || oldRim.has(a) || oldRim.has(b)) continue;
      if (dist(current.positions[a], current.positions[b]) >= 0.3 * typical) continue;
      const face = current.faces[topo.edgeFaces[e][0]];
      const opposite = new Set(face.filter((v) => v !== a && v !== b));
      const na = new Set((topo.vertexEdges[a] ?? []).map((x) => otherVertex(topo, x, a)));
      const common = (topo.vertexEdges[b] ?? []).map((x) => otherVertex(topo, x, b)).filter((v) => na.has(v));
      if (face.length !== 3 || common.length !== 1 || !opposite.has(common[0])) continue;
      // Both ends on the rim only once (no vertex where two openings meet).
      const rimEdges = (v: number) => (topo.vertexEdges[v] ?? []).filter((x) => topo.edgeFaces[x].length === 1).length;
      if (rimEdges(a) !== 2 || rimEdges(b) !== 2) continue;
      merge.set(b, a);
      used.add(a); used.add(b);
      for (const v of na) used.add(v);
    }
    if (!merge.size) return current;
    const positions = current.positions.slice();
    for (const [b, a] of merge) positions[a] = scale(add(positions[a], positions[b]), 0.5);
    const faces = current.faces.map((face) => face.map((v) => merge.get(v) ?? v));
    current = cleanFaces({ ...current, positions, faces });
    for (const a of merge.values()) cut.add(a);
  }
  return current;
}

/**
 * Smooth and even the cut's rim along the surface: each rim vertex on a new edge moves toward the middle of its two
 * rim neighbours, then back onto the surface it was cut from. Vertices where the rim meets an edge the mesh already
 * had stay put, so a trimmed outer edge runs on into the old one.
 */
function smoothRims(mesh: Mesh, loops: HoleLoop[], isNew: (a: number, b: number) => boolean, soup: Soup) {
  const positions = mesh.positions as V3[];
  for (const loop of loops) {
    const v = loop.vertices, n = v.length;
    const movable = v.map((x, i) => isNew(v[(i + n - 1) % n], x) && isNew(x, v[(i + 1) % n]));
    if (!movable.some(Boolean)) continue;
    const avgEdge = loop.perimeter / n;
    for (let pass = 0; pass < 6; pass++) {
      const next = v.map((x) => positions[x]);
      for (let i = 0; i < n; i++) {
        if (!movable[i]) continue;
        const p = positions[v[i]], a = positions[v[(i + n - 1) % n]], c = positions[v[(i + 1) % n]];
        const mid = scale(add(a, c), 0.5);
        const moved = add(p, scale(sub(mid, p), 0.5));
        next[i] = onSurface(moved, soup, p, 4 * avgEdge);
      }
      for (let i = 0; i < n; i++) positions[v[i]] = next[i];
    }
  }
}

/**
 * Relax the kept vertices next to the cut (one ring in from its rim, not on any other border) toward their neighbours'
 * middle, tangentially and back onto the surface, together with the patch's new points (which stay on their patch's
 * own surface by staying tangent). Three gentle passes: the cut eases in without moving the shape.
 */
function relaxAround(mesh: Mesh, cut: Set<number>, firstNew: number, soup: Soup, patchFaces: number[]) {
  const topo = topology(mesh);
  const positions = mesh.positions as V3[];
  const border = new Set<number>();
  for (let e = 0; e < topo.edgeCount; e++) if (topo.edgeFaces[e].length === 1) { border.add(topo.edgeA[e]); border.add(topo.edgeB[e]); }
  const patchVerts = new Set<number>();
  for (const f of patchFaces) for (const v of mesh.faces[f] ?? []) patchVerts.add(v);
  // The ring: vertices of the old rim (now on a patch, or still the rim) and their neighbours.
  const ring = new Set<number>();
  for (const v of cut) {
    if (v >= positions.length) continue;
    if (!border.has(v)) ring.add(v);
    for (const e of topo.vertexEdges[v] ?? []) { const w = otherVertex(topo, e, v); if (!border.has(w)) ring.add(w); }
  }
  for (const v of patchVerts) if (v >= firstNew) ring.add(v);
  if (!ring.size) return;
  const normalAt = (v: number): V3 => {
    let n: V3 = [0, 0, 0];
    for (const f of topo.vertexFaces[v] ?? []) n = add(n, polygonNormal(mesh.faces[f].map((x) => positions[x])));
    return normalize(n, [0, 0, 0]);
  };
  for (let pass = 0; pass < 3; pass++) {
    const moves: Array<[number, V3]> = [];
    for (const v of ring) {
      const nbrs = (topo.vertexEdges[v] ?? []).map((e) => otherVertex(topo, e, v));
      if (nbrs.length < 3) continue;
      let c: V3 = [0, 0, 0];
      for (const w of nbrs) c = add(c, positions[w]);
      c = scale(c, 1 / nbrs.length);
      const n = normalAt(v);
      let d = sub(c, positions[v]);
      d = sub(d, scale(n, dot(d, n)));
      const moved = add(positions[v], scale(d, 0.5));
      const reach = 3 * Math.max(...nbrs.map((w) => dist(positions[w], positions[v])));
      moves.push([v, v >= firstNew ? moved : onSurface(moved, soup, positions[v], reach)]);
    }
    for (const [v, p] of moves) if (p.every(Number.isFinite)) positions[v] = p;
  }
}
