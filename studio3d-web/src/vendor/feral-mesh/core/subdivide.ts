import type { Mesh } from "./mesh.js";
import { pairKey } from "./mesh.js";
import { topology } from "./topology.js";
import type { V2, V3 } from "./vec.js";

/**
 * Catmull-Clark refinement compiled into sparse stencils over the cage
 * vertices, so a smooth preview can be re-evaluated cheaply while dragging.
 * Borders follow the cubic B-spline curve rule; creased edges (mesh.creases)
 * use the sharp rule while their crease value lasts (semi-sharp decrement).
 * UVs are interpolated linearly per face (face-varying, seams preserved).
 */
export interface Subdivision {
  faces: number[][];
  faceUVs: number[][];
  uvs: V2[];
  faceMaterials: string[];
  /** Cage face each refined face came from. */
  sourceFace: Int32Array;
  /** Stencil per refined vertex: [cageVertex, weight] pairs, flattened. */
  stencilStart: Int32Array;
  stencilIndex: Int32Array;
  stencilWeight: Float32Array;
  vertexCount: number;
  /** Refined edges that lie on cage edges: [refinedA, refinedB] per cage edge (for cage-aware display). */
  evaluate(positions: V3[], out?: V3[]): V3[];
}

type Weights = Map<number, number>;

function addTo(target: Weights, source: Weights, factor: number) {
  for (const [k, w] of source) target.set(k, (target.get(k) ?? 0) + w * factor);
}

export const MAX_SUBDIVISION_FACES = 400_000;

export function compileSubdivision(mesh: Mesh, levels: number): Subdivision {
  let faces = mesh.faces;
  let faceUVs = mesh.faceUVs;
  let uvs = mesh.uvs;
  let faceMaterials = mesh.faceMaterials;
  let sourceFace = Int32Array.from(faces.map((_, i) => i));
  let stencils: Weights[] = mesh.positions.map((_, i) => new Map([[i, 1]]));
  let creases = new Map<string, number>(Object.entries(mesh.creases ?? {}));
  for (let level = 0; level < levels; level++) {
    const estimate = faces.reduce((s, f) => s + f.length, 0);
    if (estimate > MAX_SUBDIVISION_FACES) break;
    const topo = topology({ faces });
    const vertexCount = stencils.length;
    const facePoint: Weights[] = faces.map((face) => {
      const w: Weights = new Map();
      for (const v of face) addTo(w, stencils[v], 1 / face.length);
      return w;
    });
    const next: Weights[] = [];
    // Vertex points
    for (let v = 0; v < vertexCount; v++) {
      const edges = topo.vertexEdges[v] ?? [];
      const adjacentFaces = topo.vertexFaces[v] ?? [];
      const w: Weights = new Map();
      if (!adjacentFaces.length) { addTo(w, stencils[v], 1); next.push(w); continue; }
      const sharp = edges.filter((e) => topo.edgeFaces[e].length === 1 || (creases.get(pairKey(topo.edgeA[e], topo.edgeB[e])) ?? 0) > 0);
      // Corners: 3+ sharp edges, or a border vertex of a single face (Maya's
      // default "sharp edges and corners" boundary, so plane corners stay put).
      if (sharp.length >= 3 || (adjacentFaces.length === 1 && sharp.length === 2)) {
        addTo(w, stencils[v], 1);
      } else if (sharp.length === 2) {
        addTo(w, stencils[v], 0.75);
        for (const e of sharp) addTo(w, stencils[topo.edgeA[e] === v ? topo.edgeB[e] : topo.edgeA[e]], 0.125);
      } else {
        const n = edges.length;
        // (Q + 2R + (n-3)S)/n with Q = average face point, R = average edge midpoint.
        addTo(w, stencils[v], (n - 3) / n);
        for (const f of adjacentFaces) addTo(w, facePoint[f], 1 / (n * adjacentFaces.length));
        for (const e of edges) { addTo(w, stencils[topo.edgeA[e]], 1 / (n * n)); addTo(w, stencils[topo.edgeB[e]], 1 / (n * n)); }
      }
      next.push(w);
    }
    // Edge points
    const edgePoint = new Int32Array(topo.edgeCount);
    for (let e = 0; e < topo.edgeCount; e++) {
      const w: Weights = new Map();
      const a = topo.edgeA[e], b = topo.edgeB[e];
      const isSharp = topo.edgeFaces[e].length !== 2 || (creases.get(pairKey(a, b)) ?? 0) > 0;
      if (isSharp) { addTo(w, stencils[a], 0.5); addTo(w, stencils[b], 0.5); }
      else {
        addTo(w, stencils[a], 0.25); addTo(w, stencils[b], 0.25);
        for (const f of topo.edgeFaces[e]) addTo(w, facePoint[f], 0.25);
      }
      edgePoint[e] = next.length;
      next.push(w);
    }
    const faceStart = next.length;
    for (const w of facePoint) next.push(w);
    // Refined faces, UVs and creases
    const newFaces: number[][] = [], newFaceUVs: number[][] = [], newUVs: V2[] = [], newMaterials: string[] = [];
    const newSource: number[] = [];
    const nextCreases = new Map<string, number>();
    for (const [key, value] of creases) {
      const [a, b] = key.split("_").map(Number);
      const e = topo.edgeIndex(a, b);
      if (e < 0 || value - 1 <= 0) continue;
      nextCreases.set(pairKey(a, edgePoint[e]), value - 1);
      nextCreases.set(pairKey(b, edgePoint[e]), value - 1);
    }
    // UV connectivity is preserved: corners sharing a UV keep sharing it, and
    // edge midpoints are shared when both faces use the same UV pair.
    const ownMap = new Map<number, number>(), midMap = new Map<string, number>();
    for (let f = 0; f < faces.length; f++) {
      const face = faces[f], loop = faceUVs[f], n = face.length;
      const cornerUV = loop.map((t) => uvs[t]);
      let cu = 0, cv = 0;
      for (const t of cornerUV) { cu += t[0] / n; cv += t[1] / n; }
      const centerUV = newUVs.push([cu, cv]) - 1;
      const midUV = loop.map((t, i) => {
        const s = loop[(i + 1) % n], key = t < s ? `${t}_${s}` : `${s}_${t}`;
        let id = midMap.get(key);
        if (id === undefined) { const a = uvs[t], b = uvs[s]; id = newUVs.push([(a[0] + b[0]) / 2, (a[1] + b[1]) / 2]) - 1; midMap.set(key, id); }
        return id;
      });
      const ownUV = loop.map((t) => {
        let id = ownMap.get(t);
        if (id === undefined) { id = newUVs.push([uvs[t][0], uvs[t][1]]) - 1; ownMap.set(t, id); }
        return id;
      });
      for (let i = 0; i < n; i++) {
        const prev = (i + n - 1) % n;
        const ePrev = topo.faceEdges[f][prev], eNext = topo.faceEdges[f][i];
        newFaces.push([face[i], edgePoint[eNext], faceStart + f, edgePoint[ePrev]]);
        newFaceUVs.push([ownUV[i], midUV[i], centerUV, midUV[prev]]);
        newMaterials.push(faceMaterials[f]);
        newSource.push(sourceFace[f]);
      }
    }
    faces = newFaces; faceUVs = newFaceUVs; uvs = newUVs; faceMaterials = newMaterials;
    sourceFace = Int32Array.from(newSource);
    stencils = next;
    creases = nextCreases;
  }
  // Flatten stencils (drop negligible weights).
  const start = new Int32Array(stencils.length + 1);
  let total = 0;
  for (let i = 0; i < stencils.length; i++) { start[i] = total; total += stencils[i].size; }
  start[stencils.length] = total;
  const index = new Int32Array(total), weight = new Float32Array(total);
  let k = 0;
  for (const s of stencils) for (const [v, w] of s) { index[k] = v; weight[k] = w; k++; }
  const vertexCount = stencils.length;
  return {
    faces, faceUVs, uvs, faceMaterials, sourceFace,
    stencilStart: start, stencilIndex: index, stencilWeight: weight, vertexCount,
    evaluate(positions: V3[], out: V3[] = new Array(vertexCount)) {
      for (let i = 0; i < vertexCount; i++) {
        let x = 0, y = 0, z = 0;
        for (let j = start[i]; j < start[i + 1]; j++) {
          const p = positions[index[j]], w = weight[j];
          if (!p) continue;
          x += p[0] * w; y += p[1] * w; z += p[2] * w;
        }
        out[i] = [x, y, z];
      }
      return out;
    },
  };
}

/** Bake a smoothed mesh (Mesh > Smooth). */
export function smoothMesh(mesh: Mesh, levels: number): Mesh {
  const sub = compileSubdivision(mesh, levels);
  return {
    positions: sub.evaluate(mesh.positions),
    faces: sub.faces,
    faceUVs: sub.faceUVs,
    uvs: sub.uvs,
    faceMaterials: sub.faceMaterials,
    smoothAngle: 180,
  };
}
