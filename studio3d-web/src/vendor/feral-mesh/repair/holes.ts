import { polygonAreaVector, type Mesh } from "../core/mesh.js";
import { topology } from "../core/topology.js";
import { dist, len, type V3 } from "../core/vec.js";

/**
 * Open loops (holes and rims) of a mesh, as simple vertex cycles. A border that runs through one vertex twice (two
 * holes touching at a corner, common on Tripo meshes) is split there into simple loops, so every loop can be filled
 * on its own.
 *
 * `vertices` run in the cap's order: a face with exactly these corners would close the hole and face outward like its
 * neighbours. `edges` are the loop's border edges (edge i joins vertices[i] and vertices[i + 1]).
 */
export interface HoleLoop {
  vertices: number[];
  edges: number[];
  /** Length of the loop (sum of its edges). */
  perimeter: number;
  /** Area of the cap polygon (half the Newell area vector's length): near 0 for a crack or a sliver. */
  area: number;
}

const cache = new WeakMap<object, { positions: V3[]; loops: HoleLoop[]; byEdge: Map<number, number> }>();

/** The open loops of a mesh, cached by its faces and positions. */
export function holeLoops(mesh: Mesh): HoleLoop[] {
  return loopIndex(mesh).loops;
}

/** The loop a border edge belongs to, or null (an interior edge, or a border too broken to walk). */
export function loopOfEdge(mesh: Mesh, edge: number): HoleLoop | null {
  const index = loopIndex(mesh);
  const i = index.byEdge.get(edge);
  return i === undefined ? null : index.loops[i];
}

function loopIndex(mesh: Mesh) {
  let entry = cache.get(mesh.faces);
  if (entry && entry.positions === mesh.positions) return entry;
  const loops = findLoops(mesh);
  const byEdge = new Map<number, number>();
  loops.forEach((loop, i) => loop.edges.forEach((e) => byEdge.set(e, i)));
  entry = { positions: mesh.positions, loops, byEdge };
  cache.set(mesh.faces, entry);
  return entry;
}

function findLoops(mesh: Mesh): HoleLoop[] {
  const topo = topology(mesh);
  // Border half-edges in their face's direction; the cap runs the other way.
  const out = new Map<number, number[]>();
  let count = 0;
  for (let e = 0; e < topo.edgeCount; e++) {
    if (topo.edgeFaces[e].length !== 1) continue;
    const f = topo.edgeFaces[e][0], face = mesh.faces[f];
    const i = topo.faceEdges[f].indexOf(e);
    const from = face[i], to = face[(i + 1) % face.length];
    // Cap direction: to -> from.
    const list = out.get(to);
    if (list) list.push(from); else out.set(to, [from]);
    count++;
  }
  const used = new Set<string>();
  const cycles: number[][] = [];
  for (const [start, targets] of out) {
    for (const first of targets) {
      if (used.has(`${start}>${first}`)) continue;
      used.add(`${start}>${first}`);
      const walk = [start];
      let current = first, guard = 0;
      while (current !== start && guard++ <= count) {
        walk.push(current);
        const options = (out.get(current) ?? []).filter((t) => !used.has(`${current}>${t}`));
        if (!options.length) { current = -1; break; }
        // At a vertex two loops pass through, take the turn that keeps to the same face fan: prefer a target sharing
        // a face with the previous vertex (the loop hugs its own hole), else the first.
        const previous = walk[walk.length - 2];
        const next = options.length > 1 ? pickTurn(mesh, previous, current, options) : options[0];
        used.add(`${current}>${next}`);
        current = next;
      }
      if (current !== start) continue; // an open chain: the border is broken (non-manifold), not a hole to fill
      for (const cycle of simpleCycles(walk)) if (cycle.length >= 1) cycles.push(cycle);
    }
  }
  return cycles.map((vertices) => {
    const edges = vertices.map((v, i) => topo.edgeIndex(v, vertices[(i + 1) % vertices.length]));
    const points = vertices.map((v) => mesh.positions[v]);
    let perimeter = 0;
    for (let i = 0; i < points.length; i++) perimeter += dist(points[i], points[(i + 1) % points.length]);
    return { vertices, edges, perimeter, area: len(polygonAreaVector(points)) };
  });
}

function pickTurn(mesh: Mesh, previous: number, current: number, options: number[]): number {
  const topo = topology(mesh);
  const facesOfPrevious = new Set(topo.vertexFaces[previous] ?? []);
  // The face fan at `current` between the incoming border edge and an outgoing one: walk around current from the
  // face on the incoming edge; the first outgoing border edge met belongs to the same hole.
  const incoming = topo.edgeIndex(previous, current);
  let face: number | undefined = topo.edgeFaces[incoming]?.[0];
  const seen = new Set<number>();
  while (face !== undefined && !seen.has(face)) {
    seen.add(face);
    const loop = mesh.faces[face];
    for (const t of options) if (topo.edgeFaces[topo.edgeIndex(current, t)]?.[0] === face) return t;
    // Step to the next face around `current` across the edge of this face at current that is not the one we came in by.
    const i = loop.indexOf(current);
    const a = loop[(i + loop.length - 1) % loop.length], b = loop[(i + 1) % loop.length];
    let next: number | undefined;
    for (const other of [a, b]) {
      const e = topo.edgeIndex(current, other);
      const g = topo.edgeFaces[e]?.find((x) => x !== face && !seen.has(x));
      if (g !== undefined) { next = g; break; }
    }
    face = next;
  }
  for (const t of options) for (const f of topo.vertexFaces[t] ?? []) if (facesOfPrevious.has(f)) return t;
  return options[0];
}

/** Split a closed walk that passes some vertex more than once into simple cycles. */
export function simpleCycles(walk: number[]): number[][] {
  const out: number[][] = [];
  const stack: number[] = [];
  const at = new Map<number, number>();
  for (const v of walk) {
    const seen = at.get(v);
    if (seen !== undefined) {
      const cycle = stack.splice(seen);
      for (const x of cycle) at.delete(x);
      out.push(cycle);
    }
    at.set(v, stack.length);
    stack.push(v);
  }
  if (stack.length) out.push(stack);
  return out;
}

/** A loop's shape at a glance: is it a real opening, or a crack whose sides touch (a sliver with no area)? */
export function isSliver(loop: HoleLoop): boolean {
  return loop.vertices.length >= 3 && loop.area < 1e-3 * loop.perimeter * loop.perimeter;
}
