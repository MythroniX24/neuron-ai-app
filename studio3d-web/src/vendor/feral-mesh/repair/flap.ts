import { faceArea, polygonNormal, type Mesh } from "../core/mesh.js";
import { dot } from "../core/vec.js";
import { topology } from "../core/topology.js";
import { shellsOf } from "./mend.js";
import { manifoldParts } from "./trim.js";

/**
 * Junk the mouse is over, in one piece (the "bag of vertices" a Tripo mesh leaves on a side, a stray sheet, a fin).
 * Tried in order, the first that fits wins:
 *   loose     a separate piece much smaller than the main one (under half its faces); pieces that only touch where
 *             their corners sit on the same spot (faces left unwelded, a cone of loose triangles) count as one piece;
 *   hanging   faces joined to the rest only through a vertex or a crowded edge (an edge with three or more faces);
 *   fin       a branch joined to the body by single edges, one after another (a strip or flap on one edge);
 *   crumbs    a small knot of tiny faces (each well under the piece's usual face size) packed together, with few edges
 *             leading out of it.
 * Every kind must be small beside the shell it is on (under a quarter of it), so the body itself is never offered.
 *
 * Asked for on purpose (`crumpled: true`, the L key), one more kind, for junk that is part of the surface itself (the bag
 * on the bear helmet's lower sides, folded into the helmet's own skin):
 *   crumpled  a patch whose faces fold against each other far more than the piece's surface does: the face under the
 *             mouse among the piece's most folded fifth, grown through faces folded at least halfway to it (and in
 *             the most folded third), small gaps closed, and folded well above the piece's middle. Thresholds are the piece's own (quantiles), so they fit a smooth
 *             helmet and a shaggy fur alike. Not offered on hover: on a shaggy piece many tufts qualify.
 */

export type FlapKind = "loose" | "hanging" | "fin" | "crumbs" | "crumpled";
export interface Flap { faces: number[]; kind: FlapKind }

interface FlapIndex {
  shell: Int32Array;
  shellSizes: number[];
  largest: number;
  /** Per shell: the welded piece it belongs to (shells whose corners share spots), and each piece's face count. */
  piece: Int32Array;
  pieceSizes: number[];
  part: Int32Array;
  partSizes: Map<number, number>;
  area: Float64Array;
  medianArea: Map<number, number>;
  /** Per face: the branch (fin) it belongs to, as a face list shared by the branch, or null on the body. */
  branch: Array<number[] | null>;
  /** Faces per welded piece and per manifold part, built on first need. */
  buckets?: { piece: Map<number, number[]>; part: Map<number, number[]> };
}

const cache = new WeakMap<object, { positions: unknown; index: FlapIndex }>();

function indexOf(mesh: Mesh): FlapIndex {
  const hit = cache.get(mesh.faces);
  if (hit && hit.positions === mesh.positions) return hit.index;
  const { shell, sizes } = shellsOf(mesh);
  const part = manifoldParts(mesh);
  const partSizes = new Map<number, number>();
  part.forEach((p) => partSizes.set(p, (partSizes.get(p) ?? 0) + 1));
  const area = Float64Array.from(mesh.faces.map((_, f) => faceArea(mesh, f)));
  const byShell = new Map<number, number[]>();
  area.forEach((a, f) => { const list = byShell.get(shell[f]); if (list) list.push(a); else byShell.set(shell[f], [a]); });
  const medianArea = new Map<number, number>();
  for (const [s, list] of byShell) { list.sort((x, y) => x - y); medianArea.set(s, list[Math.floor(list.length / 2)]); }
  const { piece, pieceSizes } = weldedPieces(mesh, shell, sizes);
  const index: FlapIndex = { shell, shellSizes: sizes, largest: pieceSizes.reduce((a, b) => Math.max(a, b), 0), piece, pieceSizes, part, partSizes, area, medianArea, branch: branches(mesh, part, partSizes) };
  cache.set(mesh.faces, { positions: mesh.positions, index });
  return index;
}

/**
 * Fins: in the graph of faces joined by manifold edges, the bridges (edges whose removal splits a part) cut off
 * branches. Each part's biggest 2-edge-connected block is its body; everything hanging off it through bridges is a
 * branch, and a face's flap is the whole branch it hangs in (from the bridge nearest the body outward).
 */
function branches(mesh: Mesh, part: Int32Array, partSizes: Map<number, number>): Array<number[] | null> {
  const topo = topology(mesh);
  const F = mesh.faces.length;
  const nbrs: number[][] = Array.from({ length: F }, () => []);
  for (let e = 0; e < topo.edgeCount; e++) {
    const list = topo.edgeFaces[e];
    if (list.length === 2 && list[0] !== list[1]) { nbrs[list[0]].push(list[1]); nbrs[list[1]].push(list[0]); }
  }
  // Bridges by an iterative Tarjan (low-link), with parallel edges between two faces counted.
  const disc = new Int32Array(F).fill(-1), low = new Int32Array(F);
  const bridge = new Set<string>();
  let time = 0;
  for (let s = 0; s < F; s++) {
    if (disc[s] >= 0) continue;
    const stack: Array<{ f: number; parent: number; i: number; skippedParent: boolean }> = [{ f: s, parent: -1, i: 0, skippedParent: false }];
    disc[s] = low[s] = time++;
    while (stack.length) {
      const top = stack[stack.length - 1];
      if (top.i < nbrs[top.f].length) {
        const g = nbrs[top.f][top.i++];
        if (g === top.parent && !top.skippedParent) { top.skippedParent = true; continue; }
        if (disc[g] < 0) { disc[g] = low[g] = time++; stack.push({ f: g, parent: top.f, i: 0, skippedParent: false }); }
        else low[top.f] = Math.min(low[top.f], disc[g]);
      } else {
        stack.pop();
        if (top.parent >= 0) {
          low[top.parent] = Math.min(low[top.parent], low[top.f]);
          if (low[top.f] > disc[top.parent]) bridge.add(top.parent < top.f ? `${top.parent}_${top.f}` : `${top.f}_${top.parent}`);
        }
      }
    }
  }
  const out: Array<number[] | null> = new Array(F).fill(null);
  if (!bridge.size) return out;
  // Blocks: faces joined without crossing a bridge.
  const block = new Int32Array(F).fill(-1);
  const blockSize: number[] = [];
  for (let s = 0; s < F; s++) {
    if (block[s] >= 0) continue;
    const id = blockSize.length;
    let count = 0;
    const st = [s];
    block[s] = id;
    while (st.length) {
      const f = st.pop()!;
      count++;
      for (const g of nbrs[f]) if (block[g] < 0 && !bridge.has(f < g ? `${f}_${g}` : `${g}_${f}`)) { block[g] = id; st.push(g); }
    }
    blockSize.push(count);
  }
  // The body of each part: its biggest block. Walk out from it; each bridge leaving the body starts a branch.
  const bodyOf = new Map<number, number>();
  for (let f = 0; f < F; f++) {
    const p = part[f], b = bodyOf.get(p);
    if (b === undefined || blockSize[block[f]] > blockSize[b]) bodyOf.set(p, block[f]);
  }
  const blockFaces = new Map<number, number[]>();
  for (let f = 0; f < F; f++) { const list = blockFaces.get(block[f]); if (list) list.push(f); else blockFaces.set(block[f], [f]); }
  for (const [p, body] of bodyOf) {
    if ((partSizes.get(p) ?? 0) === blockSize[body]) continue;
    for (const f of blockFaces.get(body) ?? []) for (const g of nbrs[f]) {
      if (block[g] === body || out[g]) continue;
      // Everything reachable from g without coming back into the body is one branch.
      const faces: number[] = [];
      const seen = new Set<number>([g]);
      const st = [g];
      while (st.length) {
        const x = st.pop()!;
        faces.push(x);
        for (const y of nbrs[x]) if (!seen.has(y) && block[y] !== body) { seen.add(y); st.push(y); }
      }
      for (const x of faces) out[x] = faces;
    }
  }
  return out;
}

/** Shells joined where their corners sit on the same spot (within a millionth of the mesh's size): unwelded pieces. */
function weldedPieces(mesh: Mesh, shell: Int32Array, sizes: number[]): { piece: Int32Array; pieceSizes: number[] } {
  const parent = sizes.map((_, i) => i);
  const find = (x: number): number => { while (parent[x] !== x) { parent[x] = parent[parent[x]]; x = parent[x]; } return x; };
  let lo = Infinity, hi = -Infinity;
  for (const p of mesh.positions) for (const x of p) { if (x < lo) lo = x; if (x > hi) hi = x; }
  const step = Math.max(1e-9, (hi - lo) * 1e-6);
  const shellOfVertex = new Int32Array(mesh.positions.length).fill(-1);
  mesh.faces.forEach((face, f) => { for (const v of face) shellOfVertex[v] = shell[f]; });
  const spots = new Map<string, number>();
  mesh.positions.forEach((p, v) => {
    const s = shellOfVertex[v];
    if (s < 0) return;
    const key = `${Math.round(p[0] / step)},${Math.round(p[1] / step)},${Math.round(p[2] / step)}`;
    const other = spots.get(key);
    if (other === undefined) spots.set(key, s);
    else if (find(other) !== find(s)) parent[find(s)] = find(other);
  });
  const ids = new Map<number, number>();
  const piece = new Int32Array(sizes.length);
  const pieceSizes: number[] = [];
  sizes.forEach((size, s) => {
    const r = find(s);
    let id = ids.get(r);
    if (id === undefined) { id = pieceSizes.length; ids.set(r, id); pieceSizes.push(0); }
    piece[s] = id;
    pieceSizes[id] += size;
  });
  return { piece, pieceSizes };
}

export interface FlapOptions {
  /** Kinds to look for, tried in the order loose, hanging, fin, crumbs, crumpled. Default all but "crumpled". */
  kinds?: readonly FlapKind[];
  /** Also look for crumpled patches of the surface itself (off by default: it fires on fine detail such as fur). */
  crumpled?: boolean;
  /**
   * Whether a separate piece of `faces` faces is loose junk, beside the largest piece's `largest` faces. Default: under
   * half of it. The largest piece itself is never loose.
   */
  isLoose?: (faces: number, largest: number) => boolean;
}

const DEFAULT_FLAP_KINDS: readonly FlapKind[] = ["loose", "hanging", "fin", "crumbs"];
const underHalf = (faces: number, largest: number) => faces < 0.5 * largest;

/** The junk flap at a face, or null when the face is part of the body (or its flap is of a kind not asked for). */
export function flapAt(mesh: Mesh, face: number, options: FlapOptions = {}): Flap | null {
  if (!(face >= 0 && face < mesh.faces.length)) return null;
  const kinds = new Set(options.kinds ?? DEFAULT_FLAP_KINDS);
  if (options.crumpled) kinds.add("crumpled");
  const index = indexOf(mesh);
  const s = index.shell[face], shellSize = index.shellSizes[s];
  const welded = index.piece[s], pieceSize = index.pieceSizes[welded];
  if (kinds.has("loose") && pieceSize < index.largest && (options.isLoose ?? underHalf)(pieceSize, index.largest)) {
    return { faces: groupFaces(index, "piece", welded), kind: "loose" };
  }
  // A minor separate piece that is not junk (an eye, a plate) is kept whole, never taken apart: beside such a small
  // piece, "small" would cover real parts of it.
  if (underHalf(pieceSize, index.largest)) return null;
  const small = (count: number) => count >= 1 && count < 0.25 * shellSize;
  const p = index.part[face], partSize = index.partSizes.get(p) ?? 0;
  if (kinds.has("hanging") && partSize < shellSize && small(partSize)) return { faces: groupFaces(index, "part", p), kind: "hanging" };
  const branch = index.branch[face];
  if (kinds.has("fin") && branch && small(branch.length)) return { faces: branch.slice(), kind: "fin" };
  if (kinds.has("crumbs")) {
    const crumbs = crumbsAt(mesh, index, face);
    if (crumbs && small(crumbs.length)) return { faces: crumbs, kind: "crumbs" };
  }
  if (kinds.has("crumpled")) {
    const patch = crumpledAt(mesh, index, face);
    if (patch && small(patch.length)) return { faces: patch, kind: "crumpled" };
  }
  return null;
}

/** The faces of a welded piece or a manifold part, bucketed once per mesh so a scan over all faces stays linear. */
function groupFaces(index: FlapIndex, by: "piece" | "part", id: number): number[] {
  if (!index.buckets) {
    const pieces = new Map<number, number[]>(), parts = new Map<number, number[]>();
    for (let f = 0; f < index.shell.length; f++) {
      const piece = index.piece[index.shell[f]], part = index.part[f];
      const a = pieces.get(piece); if (a) a.push(f); else pieces.set(piece, [f]);
      const b = parts.get(part); if (b) b.push(f); else parts.set(part, [f]);
    }
    index.buckets = { piece: pieces, part: parts };
  }
  return (index.buckets[by].get(id) ?? []).slice();
}

// ------------------------------------------------------------------------------------------------ crumpled patches
interface Crumple { score: Float32Array; byShell: Map<number, { mid: number; grow: number; seed: number }> }
const crumples = new WeakMap<object, { positions: unknown; crumple: Crumple }>();

/**
 * How folded the surface is at each face: 1 - cos between the face and its edge neighbours, averaged, then smoothed
 * twice over the faces around each corner (a lone sharp edge is a crease, a knot of them is crumpled).
 */
function crumpleOf(mesh: Mesh, index: FlapIndex): Crumple {
  const hit = crumples.get(mesh.faces);
  if (hit && hit.positions === mesh.positions) return hit.crumple;
  const topo = topology(mesh);
  const F = mesh.faces.length;
  const normals = mesh.faces.map((f) => polygonNormal(f.map((v) => mesh.positions[v])));
  let score = new Float32Array(F);
  for (let f = 0; f < F; f++) {
    let sum = 0, count = 0;
    for (const e of topo.faceEdges[f]) for (const g of topo.edgeFaces[e]) if (g !== f) { sum += 1 - dot(normals[f], normals[g]); count++; }
    score[f] = count ? sum / count : 0;
  }
  for (let pass = 0; pass < 2; pass++) {
    const next = new Float32Array(F);
    for (let f = 0; f < F; f++) {
      let sum = 0, count = 0;
      const seen = new Set<number>();
      for (const v of mesh.faces[f]) for (const g of topo.vertexFaces[v] ?? []) if (!seen.has(g)) { seen.add(g); sum += score[g]; count++; }
      next[f] = count ? sum / count : score[f];
    }
    score = next;
  }
  const lists = new Map<number, number[]>();
  for (let f = 0; f < F; f++) { const s = index.shell[f]; const list = lists.get(s); if (list) list.push(score[f]); else lists.set(s, [score[f]]); }
  const byShell = new Map<number, { mid: number; grow: number; seed: number }>();
  for (const [s, list] of lists) {
    list.sort((a, b) => a - b);
    const at = (q: number) => list[Math.min(list.length - 1, Math.floor(q * (list.length - 1)))];
    byShell.set(s, { mid: at(0.5), grow: at(0.7), seed: at(0.8) });
  }
  const crumple = { score, byShell };
  crumples.set(mesh.faces, { positions: mesh.positions, crumple });
  return crumple;
}

/** The crumpled patch around a face, or null. */
function crumpledAt(mesh: Mesh, index: FlapIndex, face: number): number[] | null {
  const { score, byShell } = crumpleOf(mesh, index);
  const t = byShell.get(index.shell[face]);
  if (!t || score[face] < Math.max(t.seed, t.mid + 0.12)) return null;
  // Grow through faces folded at least halfway from the piece's middle to the seed (and among its most folded third):
  // on a smooth piece with one crumpled spot the quantiles alone would let the growth run over the smooth rest.
  const grow = Math.max(t.grow, t.mid + 0.5 * (score[face] - t.mid));
  const topo = topology(mesh);
  const limit = 0.25 * index.shellSizes[index.shell[face]];
  const out = [face];
  const inside = new Set<number>([face]);
  for (let i = 0; i < out.length && out.length < limit; i++) {
    for (const e of topo.faceEdges[out[i]]) for (const g of topo.edgeFaces[e]) if (!inside.has(g) && score[g] > grow) { inside.add(g); out.push(g); }
  }
  // Close small gaps: a face with two or more sides on the patch joins it.
  for (let pass = 0; pass < 2; pass++) {
    const add: number[] = [];
    for (const f of out) for (const e of topo.faceEdges[f]) for (const g of topo.edgeFaces[e]) {
      if (inside.has(g)) continue;
      let sides = 0;
      for (const e2 of topo.faceEdges[g]) if (topo.edgeFaces[e2].some((x) => x !== g && inside.has(x))) sides++;
      if (sides >= 2) add.push(g);
    }
    for (const g of add) if (!inside.has(g)) { inside.add(g); out.push(g); }
  }
  if (out.length < 12 || out.length >= limit) return null;
  let mean = 0;
  for (const f of out) mean += score[f];
  mean /= out.length;
  return mean >= t.mid + 0.12 ? out : null;
}

/** A packed cluster of tiny faces around `face` (itself tiny), grown through tiny neighbours. */
function crumbsAt(mesh: Mesh, index: FlapIndex, face: number): number[] | null {
  const median = index.medianArea.get(index.shell[face]) ?? 0;
  const tiny = (f: number) => index.area[f] < 0.2 * median;
  if (!(median > 0) || !tiny(face)) return null;
  const topo = topology(mesh);
  const out = [face];
  const seen = new Set<number>([face]);
  for (let i = 0; i < out.length; i++) {
    const f = out[i];
    for (const e of topo.faceEdges[f]) for (const g of topo.edgeFaces[e]) if (!seen.has(g) && tiny(g)) { seen.add(g); out.push(g); }
    // Past the cap the answer is no: stop growing, or a wide band of small faces costs its size for each of its faces.
    if (out.length > CRUMBS_MAX) return null;
  }
  if (out.length < 4) return null;
  // Packed, not spread: few edges lead out of the cluster for its size (a crumpled knot, not a band of fine detail).
  let outside = 0;
  for (const f of out) for (const e of topo.faceEdges[f]) if (topo.edgeFaces[e].some((g) => !seen.has(g))) outside++;
  return outside <= out.length / 2 ? out : null;
}

/** The most faces a crumb cluster may have: more is a detailed area (a mouth, a fringe of fur), not a knot of junk. */
const CRUMBS_MAX = 80;
