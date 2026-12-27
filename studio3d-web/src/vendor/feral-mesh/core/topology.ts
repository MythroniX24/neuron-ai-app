import type { Mesh } from "./mesh.js";

/**
 * Derived adjacency for a face list. Edge numbering is deterministic (order of
 * first appearance while walking faces), so an unchanged `faces` array always
 * yields identical edge indices; component selections survive moves.
 */
export interface Topology {
  edgeCount: number;
  /** Endpoints with edgeA[e] < edgeB[e]. */
  edgeA: Int32Array;
  edgeB: Int32Array;
  /** Faces using each edge (1 = border, 2 = manifold interior). */
  edgeFaces: number[][];
  /** Edge index of face side i (corner i -> corner i+1). */
  faceEdges: number[][];
  vertexEdges: number[][];
  vertexFaces: number[][];
  vertexCount: number;
  edgeIndex(a: number, b: number): number;
}

const cache = new WeakMap<number[][], Topology>();
const NONE: number[] = [];

export function topology(mesh: Pick<Mesh, "faces">): Topology {
  let topo = cache.get(mesh.faces);
  if (!topo) { topo = buildTopology(mesh.faces); cache.set(mesh.faces, topo); }
  return topo;
}

function buildTopology(faces: number[][]): Topology {
  let vertexCount = 0;
  for (const face of faces) for (const v of face) if (v + 1 > vertexCount) vertexCount = v + 1;
  // Edge key lo * stride + hi is unique while hi < stride, and exact up to ~94 million vertices.
  const stride = Math.max(vertexCount, 1);
  const lookup = new Map<number, number>();
  const a: number[] = [], b: number[] = [];
  const edgeFaces: number[][] = [];
  const faceEdges: number[][] = new Array(faces.length);
  const vertexEdges: number[][] = Array.from({ length: vertexCount }, () => []);
  const vertexFaces: number[][] = Array.from({ length: vertexCount }, () => []);
  for (let f = 0; f < faces.length; f++) {
    const face = faces[f];
    const sides: number[] = new Array(face.length);
    for (let i = 0; i < face.length; i++) {
      const p = face[i], q = face[(i + 1) % face.length];
      const lo = p < q ? p : q, hi = p < q ? q : p;
      const key = lo * stride + hi;
      let e = lookup.get(key);
      if (e === undefined) {
        e = a.length; lookup.set(key, e); a.push(lo); b.push(hi); edgeFaces.push([]);
        vertexEdges[lo].push(e); vertexEdges[hi].push(e);
      }
      edgeFaces[e].push(f);
      sides[i] = e;
      vertexFaces[p].push(f);
    }
    faceEdges[f] = sides;
  }
  return {
    edgeCount: a.length,
    edgeA: Int32Array.from(a),
    edgeB: Int32Array.from(b),
    edgeFaces,
    faceEdges,
    vertexEdges,
    vertexFaces,
    vertexCount,
    edgeIndex(p: number, q: number) {
      const lo = p < q ? p : q, hi = p < q ? q : p;
      if (lo < 0 || hi >= stride) return -1;
      return lookup.get(lo * stride + hi) ?? -1;
    },
  };
}

export const vertexEdgesOf = (topo: Topology, v: number) => topo.vertexEdges[v] ?? NONE;
export const vertexFacesOf = (topo: Topology, v: number) => topo.vertexFaces[v] ?? NONE;

export function otherVertex(topo: Topology, edge: number, v: number): number {
  return topo.edgeA[edge] === v ? topo.edgeB[edge] : topo.edgeA[edge];
}

export function isBorderEdge(topo: Topology, edge: number) {
  return topo.edgeFaces[edge].length === 1;
}

/** Position of the directed side (from -> to) in face f, or -1. */
export function sideIndex(face: number[], from: number, to: number): number {
  for (let i = 0; i < face.length; i++) if (face[i] === from && face[(i + 1) % face.length] === to) return i;
  return -1;
}

/** Ordered border loops (vertex index cycles) of the mesh, following face winding. */
export function borderLoops(mesh: Mesh, edges?: Set<number>): number[][] {
  const topo = topology(mesh);
  // Border edge e lies on one face; walk in that face's direction so the loop
  // has the opposite winding of a cap that would close the hole.
  const next = new Map<number, number[]>();
  for (let e = 0; e < topo.edgeCount; e++) {
    if (topo.edgeFaces[e].length !== 1 || (edges && !edges.has(e))) continue;
    const f = topo.edgeFaces[e][0], face = mesh.faces[f];
    const i = topo.faceEdges[f].indexOf(e);
    const from = face[i], to = face[(i + 1) % face.length];
    const list = next.get(from) ?? [];
    list.push(to);
    next.set(from, list);
  }
  const loops: number[][] = [];
  const usedPair = new Set<string>();
  for (const [start, targets] of next) {
    for (const first of targets) {
      if (usedPair.has(`${start}>${first}`)) continue;
      const loop = [start];
      usedPair.add(`${start}>${first}`);
      let current = first, guard = 0;
      while (current !== start && guard++ < 1e6) {
        loop.push(current);
        const options = (next.get(current) ?? []).filter((t) => !usedPair.has(`${current}>${t}`));
        if (!options.length) break;
        usedPair.add(`${current}>${options[0]}`);
        current = options[0];
      }
      loops.push(loop);
    }
  }
  return loops;
}
