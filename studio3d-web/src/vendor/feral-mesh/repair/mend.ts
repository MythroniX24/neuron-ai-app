import type { Mesh } from "../core/mesh.js";
import { Work } from "../core/ops/common.js";
import { topology } from "../core/topology.js";
import type { V2 } from "../core/vec.js";
import { patchFaces, planMend, type FillOptions, type Patch } from "./fill.js";
import { holeLoops, isSliver, type HoleLoop } from "./holes.js";

/** What a mend did, for the message line and for scripts. */
export interface MendReport {
  mended: number;
  /** Loops left open: too small (fewer than 3 edges) or a crack with no area. */
  skipped: number;
  faces: number;
  quads: number;
  triangles: number;
  /** New vertices. */
  points: number;
}

export interface MendOutput { mesh: Mesh; ids: number[]; report: MendReport }

/** Mend the given loops (cap order, as holeLoops gives them) with flow-aware patches, as one new mesh. */
export function mendLoops(mesh: Mesh, loops: number[][], options: FillOptions = {}): MendOutput {
  const patches: Patch[] = [];
  let skipped = 0;
  for (const loop of loops) {
    if (loop.length < 3) { skipped++; continue; }
    patches.push(planMend(mesh, loop, options));
  }
  return applyPatches(mesh, patches, skipped);
}

/** Put planned patches into the mesh: new points, faces with the neighbours' material, and UVs carried in. */
export function applyPatches(mesh: Mesh, patches: Patch[], skipped = 0): MendOutput {
  const work = new Work(mesh);
  const topo = topology(mesh);
  const ids: number[] = [];
  const report: MendReport = { mended: 0, skipped, faces: 0, quads: 0, triangles: 0, points: 0 };
  for (const patch of patches) {
    const n = patch.loop.length;
    const first = work.positions.length;
    for (const p of patch.points) work.vertex(p);
    const faces = patchFaces(patch, first);
    // The UV and the face across the rim for each loop vertex: from the mesh face on the loop edge leaving it.
    const rimUV: number[] = [], rimFace: number[] = [];
    for (let i = 0; i < n; i++) {
      const v = patch.loop[i], next = patch.loop[(i + 1) % n];
      const e = topo.edgeIndex(v, next);
      const f = topo.edgeFaces[e]?.[0] ?? topo.vertexFaces[v]?.[0] ?? -1;
      rimFace.push(f);
      const corner = f >= 0 ? mesh.faces[f].indexOf(v) : -1;
      rimUV.push(corner >= 0 ? mesh.faceUVs[f][corner] : work.uv([0, 0]));
    }
    const uvOf = interpolateUVs(work, patch, rimUV);
    const materials = patchMaterials(mesh, patch, rimFace);
    faces.forEach((face, k) => {
      const local = patch.faces[k];
      const uvs = local.map((id) => (id < n ? rimUV[id] : uvOf[id - n]));
      ids.push(work.face(face, uvs, materials[k]));
    });
    report.mended++;
    report.faces += faces.length;
    report.quads += patch.quads;
    report.triangles += patch.triangles;
    report.points += patch.points.length;
  }
  return { mesh: work.toMesh(false).mesh, ids, report };
}

/** UVs for the new points: harmonic in the patch with the rim's UVs fixed (each new point gets its own UV). */
function interpolateUVs(work: Work, patch: Patch, rimUV: number[]): number[] {
  const n = patch.loop.length, m = patch.points.length;
  if (!m) return [];
  const values: V2[] = [];
  for (let i = 0; i < n; i++) values.push(work.uvs[rimUV[i]] ?? [0, 0]);
  let mean: V2 = [0, 0];
  for (const t of values) { mean = [mean[0] + t[0] / n, mean[1] + t[1] / n]; }
  for (let k = 0; k < m; k++) values.push(mean);
  const nbrs: Array<Set<number>> = Array.from({ length: n + m }, () => new Set());
  for (const f of patch.faces) for (let i = 0; i < f.length; i++) { nbrs[f[i]].add(f[(i + 1) % f.length]); nbrs[f[(i + 1) % f.length]].add(f[i]); }
  for (let it = 0; it < 60; it++) {
    for (let k = n; k < n + m; k++) {
      const list = [...nbrs[k]];
      if (!list.length) continue;
      let u = 0, v = 0;
      for (const x of list) { u += values[x][0]; v += values[x][1]; }
      values[k] = [u / list.length, v / list.length];
    }
  }
  return values.slice(n).map((t) => work.uv(t));
}

/** Each patch face takes the material of the nearest mesh face across the rim (a breadth-first walk in the patch). */
function patchMaterials(mesh: Mesh, patch: Patch, rimFace: number[]): string[] {
  const n = patch.loop.length;
  const out = patch.faces.map(() => "");
  const byEdge = new Map<string, number[]>();
  const key = (a: number, c: number) => (a < c ? `${a}_${c}` : `${c}_${a}`);
  patch.faces.forEach((f, k) => { for (let i = 0; i < f.length; i++) { const e = key(f[i], f[(i + 1) % f.length]); (byEdge.get(e) ?? byEdge.set(e, []).get(e)!).push(k); } });
  const queue: number[] = [];
  patch.faces.forEach((f, k) => {
    for (let i = 0; i < f.length; i++) {
      const a = f[i], c = f[(i + 1) % f.length];
      if (a < n && c < n && (c - a + n) % n === 1 && !out[k]) {
        const g = rimFace[a];
        if (g >= 0) { out[k] = mesh.faceMaterials[g]; queue.push(k); }
      }
    }
  });
  while (queue.length) {
    const k = queue.shift()!;
    const f = patch.faces[k];
    for (let i = 0; i < f.length; i++) for (const g of byEdge.get(key(f[i], f[(i + 1) % f.length])) ?? []) if (!out[g]) { out[g] = out[k]; queue.push(g); }
  }
  const fallback = mesh.faceMaterials[rimFace.find((f) => f >= 0) ?? 0] ?? "lambert1";
  return out.map((m) => m || fallback);
}

/** Shells (edge-connected face sets) of a mesh: shell index per face and face count per shell. */
export function shellsOf(mesh: Mesh): { shell: Int32Array; sizes: number[] } {
  const topo = topology(mesh);
  const shell = new Int32Array(mesh.faces.length).fill(-1);
  const sizes: number[] = [];
  for (let start = 0; start < mesh.faces.length; start++) {
    if (shell[start] >= 0) continue;
    const id = sizes.length;
    let count = 0;
    const stack = [start];
    shell[start] = id;
    while (stack.length) {
      const f = stack.pop()!;
      count++;
      for (const e of topo.faceEdges[f]) for (const g of topo.edgeFaces[e]) if (shell[g] < 0) { shell[g] = id; stack.push(g); }
    }
    sizes.push(count);
  }
  return { shell, sizes };
}

/**
 * The holes "Mend all small holes" closes: loops with 3..maxEdges edges that have an area (not a crack), on a shell
 * that is more than a scrap. A loop that is the whole border of a small open sheet (a stray face or flap) is junk to
 * remove, not a hole: closing it would make a flat, empty pillow.
 */
export function smallHoles(mesh: Mesh, maxEdges: number): HoleLoop[] {
  const loops = holeLoops(mesh);
  if (!loops.length) return [];
  const topo = topology(mesh);
  const { shell, sizes } = shellsOf(mesh);
  const loopsPerShell = new Map<number, number>();
  const shellOfLoop = loops.map((loop) => {
    const f = topo.edgeFaces[loop.edges[0]]?.[0];
    const s = f === undefined ? -1 : shell[f];
    loopsPerShell.set(s, (loopsPerShell.get(s) ?? 0) + 1);
    return s;
  });
  return loops.filter((loop, i) => {
    const n = loop.vertices.length;
    if (n < 3 || n > maxEdges || isSliver(loop)) return false;
    const s = shellOfLoop[i];
    const faces = s >= 0 ? sizes[s] : 0;
    if (faces <= 2 * n && loopsPerShell.get(s) === 1) return false;
    return true;
  });
}
