import type { Mesh } from "../mesh.js";
import { meshBounds, pairKey, remapCreases } from "../mesh.js";
import { topology } from "../topology.js";
import { add, scale, type V2, type V3 } from "../vec.js";
import { Work } from "./common.js";
import { insertPointOnEdge } from "./cut.js";
import type { OpOutput } from "./edit.js";

export interface MirrorParams { axis: "x" | "y" | "z"; direction: "positive" | "negative"; position: "object" | "bbox"; offset: number; merge: boolean; threshold: number; cut: boolean }
export const MIRROR_DEFAULTS: MirrorParams = { axis: "x", direction: "positive", position: "object", offset: 0, merge: true, threshold: 0.001, cut: false };

/** Mesh > Mirror in object space. Vertices on the plane are shared. */
export function mirrorMesh(mesh: Mesh, params: Partial<MirrorParams> = {}): Mesh {
  const p = { ...MIRROR_DEFAULTS, ...params };
  const k = p.axis === "x" ? 0 : p.axis === "y" ? 1 : 2;
  const bounds = meshBounds(mesh.positions);
  // Plane coordinate: object origin, or the bbox side the mirror grows toward.
  const plane = p.offset + (p.position === "bbox" ? (p.direction === "positive" ? bounds.max[k] : bounds.min[k]) : 0);
  let source = mesh;
  if (p.cut) {
    // Remove faces on the side being replaced (centers beyond the plane).
    const keep = mesh.faces.map((face) => {
      const c = face.reduce((s, v) => s + mesh.positions[v][k], 0) / face.length;
      return p.direction === "positive" ? c <= plane + 1e-9 : c >= plane - 1e-9;
    });
    const work = new Work(mesh);
    work.removeFaces(new Set(keep.map((x, i) => (x ? -1 : i)).filter((i) => i >= 0)));
    source = work.toMesh(true).mesh;
  }
  const work = new Work(source);
  // Like Maya, only border vertices merge: welding interior vertices of a
  // closed shell that touches the plane would stack faces non-manifold.
  const topo = topology(source);
  const onBorder = new Uint8Array(source.positions.length);
  for (let e = 0; e < topo.edgeCount; e++) if (topo.edgeFaces[e].length === 1) { onBorder[topo.edgeA[e]] = 1; onBorder[topo.edgeB[e]] = 1; }
  const map = new Int32Array(source.positions.length);
  source.positions.forEach((q, i) => {
    if (p.merge && onBorder[i] && Math.abs(q[k] - plane) <= p.threshold) { map[i] = i; return; }
    const r: V3 = [q[0], q[1], q[2]];
    r[k] = 2 * plane - q[k];
    map[i] = work.vertex(r);
  });
  const uvMap = new Int32Array(source.uvs.length);
  source.uvs.forEach((t, i) => { uvMap[i] = work.uv([t[0], t[1]] as V2); });
  source.faces.forEach((face, f) => {
    if (face.every((v) => map[v] === v)) return; // lies on the plane: the mirror would coincide
    const loop = face.map((v) => map[v]).reverse();
    const uvs = source.faceUVs[f].map((t) => uvMap[t]).reverse();
    if (new Set(loop).size === loop.length) work.face(loop, uvs, source.faceMaterials[f]);
  });
  // Creases and soft/hard edges follow the mirrored edges.
  for (const [target, sourceMap] of [[work.creases, source.creases], [work.edgeSmooth, source.edgeSmooth]] as const) {
    if (target) for (const [key, value] of Object.entries(sourceMap ?? {})) {
      const [a, b] = key.split("_").map(Number);
      if (map[a] !== undefined && map[b] !== undefined && map[a] !== map[b]) target[pairKey(map[a], map[b])] = value;
    }
  }
  // Snap shared plane vertices exactly onto the plane.
  if (p.merge) source.positions.forEach((q, i) => { if (map[i] === i) { const r: V3 = [q[0], q[1], q[2]]; r[k] = plane; work.positions[i] = r; } });
  return work.toMesh(false).mesh;
}

/** Edit Mesh > Add Divisions (linear): split faces into quads around their center. */
export function addDivisions(mesh: Mesh, faces: number[] | null, levels = 1): OpOutput {
  let current = mesh;
  let selected = faces ? [...faces] : null;
  for (let level = 0; level < Math.max(1, Math.min(4, levels)); level++) {
    const topo = topology(current);
    const targets = selected ?? current.faces.map((_, i) => i);
    const work = new Work(current);
    const mids = new Map<number, number>();
    const edgeSet = new Set(targets.flatMap((f) => topo.faceEdges[f]));
    for (const e of edgeSet) mids.set(e, insertPointOnEdge(work, topo.edgeA[e], topo.edgeB[e], 0.5, topo.edgeFaces[e]));
    const created: number[] = [];
    for (const f of targets) {
      const corners = current.faces[f], cornerUV = current.faceUVs[f];
      const n = corners.length;
      let c: V3 = [0, 0, 0];
      for (const v of corners) c = add(c, current.positions[v]);
      const center = work.vertex(scale(c, 1 / n));
      let tu = 0, tv = 0;
      for (const t of cornerUV) { tu += current.uvs[t][0] / n; tv += current.uvs[t][1] / n; }
      const centerUV = work.uv([tu, tv]);
      // UVs of the midpoints as stored in this face's spliced loop.
      const loop = work.faces[f], loopUV = work.faceUVs[f];
      const uvOf = (v: number) => loopUV[loop.indexOf(v)];
      for (let i = 0; i < n; i++) {
        const mNext = mids.get(topo.faceEdges[f][i])!, mPrev = mids.get(topo.faceEdges[f][(i + n - 1) % n])!;
        const quad = [corners[i], mNext, center, mPrev];
        const uvs = [cornerUV[i], uvOf(mNext), centerUV, uvOf(mPrev)];
        if (i === 0) { work.faces[f] = quad; work.faceUVs[f] = uvs; created.push(f); }
        else created.push(work.face(quad, uvs, current.faceMaterials[f]));
      }
    }
    current = work.toMesh(false).mesh;
    selected = faces ? created : null;
  }
  return { mesh: current, ids: selected ?? undefined };
}

/** Copy faces (with their own vertices) into a standalone mesh. */
export function extractFaces(mesh: Mesh, faces: number[]): Mesh {
  const vmap = new Map<number, number>(), tmap = new Map<number, number>();
  const out: Mesh = { positions: [], faces: [], faceUVs: [], uvs: [], faceMaterials: [], smoothAngle: mesh.smoothAngle };
  for (const f of faces) {
    out.faces.push(mesh.faces[f].map((v) => { let id = vmap.get(v); if (id === undefined) { id = out.positions.push(mesh.positions[v]) - 1; vmap.set(v, id); } return id; }));
    out.faceUVs.push(mesh.faceUVs[f].map((t) => { let id = tmap.get(t); if (id === undefined) { id = out.uvs.push(mesh.uvs[t]) - 1; tmap.set(t, id); } return id; }));
    out.faceMaterials.push(mesh.faceMaterials[f]);
  }
  return out;
}

/** Append mesh b (already in a's space) to mesh a. */
export function appendMesh(a: Mesh, b: Mesh): { mesh: Mesh; faceOffset: number; vertexOffset: number } {
  const vo = a.positions.length, to = a.uvs.length, fo = a.faces.length;
  const offset = b.creases ? remapCreases(b.creases, Int32Array.from(b.positions, (_, i) => i + vo)) : undefined;
  const creases = a.creases || offset ? { ...(a.creases ?? {}), ...(offset ?? {}) } : undefined;
  const smoothOffset = b.edgeSmooth ? remapCreases(b.edgeSmooth, Int32Array.from(b.positions, (_, i) => i + vo)) : undefined;
  // Keep each side's look: b's angle-based edges become explicit when the angles differ.
  const edgeSmooth = a.edgeSmooth || smoothOffset ? { ...(a.edgeSmooth ?? {}), ...(smoothOffset ?? {}) } : undefined;
  return {
    mesh: {
      positions: [...a.positions, ...b.positions],
      faces: [...a.faces, ...b.faces.map((f) => f.map((v) => v + vo))],
      faceUVs: [...a.faceUVs, ...b.faceUVs.map((f) => f.map((t) => t + to))],
      uvs: [...a.uvs, ...b.uvs],
      faceMaterials: [...a.faceMaterials, ...b.faceMaterials],
      smoothAngle: a.smoothAngle,
      ...(creases ? { creases } : {}),
      ...(edgeSmooth ? { edgeSmooth } : {}),
    },
    faceOffset: fo,
    vertexOffset: vo,
  };
}
