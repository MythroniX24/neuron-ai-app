import { DEFAULT_MATERIAL, type Mesh } from "../core/mesh.js";
import { fillSurface, renderPlan } from "../core/shading.js";
import { topology } from "../core/topology.js";
import type { V2, V3 } from "../core/vec.js";

/**
 * Wavefront OBJ, the format most mesh generators and DCC tools can write. Polygons (not just triangles) and UVs
 * survive a round trip; each face's material is its `usemtl` name.
 */

export interface ObjObject {
  name: string;
  mesh: Mesh;
}

export interface WriteObjOptions {
  /** Comment lines at the top of the file (without the leading "#"). */
  header?: string[];
  /** A `mtllib` line naming the material file, when there is one. */
  mtllib?: string;
  /** Write per-corner normals (soft/hard edges from each mesh's smoothAngle). Default true. */
  normals?: boolean;
}

/** Normal per face corner, smoothed across edges below the mesh's smoothAngle (soft/hard edges). */
function cornerNormals(mesh: Mesh): V3[][] {
  const plan = renderPlan(mesh);
  const count = plan.triangleCount * 3;
  const position = new Float32Array(count * 3), normal = new Float32Array(count * 3);
  fillSurface(plan, mesh, position, normal, null, topology(mesh).vertexFaces);
  const out = mesh.faces.map((face) => face.map((): V3 => [0, 0, 1]));
  for (let c = 0; c < count; c++) {
    const f = plan.triangleFace[(c / 3) | 0], v = plan.cornerVertex[c];
    const i = mesh.faces[f].indexOf(v);
    if (i >= 0) out[f][i] = [normal[c * 3], normal[c * 3 + 1], normal[c * 3 + 2]];
  }
  return out;
}

/** OBJ text for one mesh or several named objects. */
export function writeObj(input: Mesh | ObjObject[], options: WriteObjOptions = {}): string {
  const objects = Array.isArray(input) ? input : [{ name: "mesh", mesh: input }];
  const withNormals = options.normals ?? true;
  const lines = (options.header ?? []).map((line) => `# ${line}`);
  if (options.mtllib) lines.push(`mtllib ${options.mtllib}`);
  let vOffset = 1, tOffset = 1, nOffset = 1;
  // Nine significant digits: exact enough for a model in metres, millimetres or kilometres.
  const n = (x: number) => (Math.abs(x) < 1e-30 ? "0" : Number(x.toPrecision(9)).toString());
  for (const { name, mesh } of objects) {
    lines.push(`o ${name.replace(/\s+/g, "_") || "mesh"}`);
    for (const p of mesh.positions) lines.push(`v ${n(p[0])} ${n(p[1])} ${n(p[2])}`);
    for (const t of mesh.uvs) lines.push(`vt ${n(t[0])} ${n(t[1])}`);
    // Per-corner normals as a renderer would shade them, deduplicated.
    const normalIndex = new Map<string, number>();
    const cornerIds: number[][] = [];
    if (withNormals) {
      const corner = cornerNormals(mesh);
      mesh.faces.forEach((face, f) => cornerIds.push(face.map((_, i) => {
        const key = corner[f][i].map(n).join(" ");
        let id = normalIndex.get(key);
        if (id === undefined) { id = normalIndex.size; normalIndex.set(key, id); lines.push(`vn ${key}`); }
        return id;
      })));
    }
    lines.push(mesh.smoothAngle >= 90 ? "s 1" : "s off");
    let currentMaterial = "";
    mesh.faces.forEach((face, f) => {
      const material = mesh.faceMaterials[f] ?? DEFAULT_MATERIAL;
      if (material !== currentMaterial) { lines.push(`usemtl ${material}`); currentMaterial = material; }
      const corners = face.map((v, i) => {
        const vt = mesh.faceUVs[f][i] + tOffset;
        return withNormals ? `${v + vOffset}/${vt}/${cornerIds[f][i] + nOffset}` : `${v + vOffset}/${vt}`;
      });
      lines.push(`f ${corners.join(" ")}`);
    });
    vOffset += mesh.positions.length; tOffset += mesh.uvs.length; nOffset += normalIndex.size;
  }
  return lines.join("\n") + "\n";
}

/**
 * Parse OBJ text into one mesh per object or group, keeping polygons, UVs and `usemtl` names. Faces that repeat a
 * vertex or name one that does not exist are skipped; corners without a `vt` get their own UV at [0, 0].
 */
export function parseObj(text: string): ObjObject[] {
  const positions: V3[] = [], uvs: V2[] = [];
  const out: ObjObject[] = [];
  type Group = { name: string; faces: number[][]; faceUVs: number[][]; faceMaterials: string[] };
  let current = null as Group | null;
  let material = DEFAULT_MATERIAL;
  let missingUV = -1;
  const flush = (group: Group | null) => {
    if (!group || !group.faces.length) return;
    // Re-index into compact per-object vertex and UV pools.
    const vmap = new Map<number, number>(), tmap = new Map<number, number>();
    const mesh: Mesh = { positions: [], faces: [], faceUVs: [], uvs: [], faceMaterials: group.faceMaterials, smoothAngle: 30 };
    group.faces.forEach((face, f) => {
      mesh.faces.push(face.map((v) => {
        let id = vmap.get(v);
        if (id === undefined) { id = mesh.positions.push(positions[v]) - 1; vmap.set(v, id); }
        return id;
      }));
      mesh.faceUVs.push(group.faceUVs[f].map((t) => {
        let id = tmap.get(t);
        if (id === undefined) { id = mesh.uvs.push(t >= 0 ? uvs[t] ?? [0, 0] : [0, 0]) - 1; tmap.set(t, id); }
        return id;
      }));
    });
    out.push({ name: group.name, mesh });
  };
  const begin = (name: string): Group => {
    flush(current);
    current = { name, faces: [], faceUVs: [], faceMaterials: [] };
    return current;
  };
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith("#")) continue;
    const parts = line.split(/\s+/);
    const tag = parts[0];
    if (tag === "v") positions.push([Number(parts[1]), Number(parts[2]), Number(parts[3])]);
    else if (tag === "vt") uvs.push([Number(parts[1]), Number(parts[2] ?? 0)]);
    else if (tag === "o" || tag === "g") {
      const name = parts.slice(1).join("_");
      const group: Group | null = current;
      if (!group || group.faces.length) begin(name || "mesh");
      else if (name) group.name = name;
    } else if (tag === "usemtl") material = parts.slice(1).join(" ") || DEFAULT_MATERIAL;
    else if (tag === "f") {
      const group: Group = current ?? begin("mesh");
      const loop: number[] = [], loopUV: number[] = [];
      for (const token of parts.slice(1)) {
        const [vs, ts] = token.split("/");
        let v = Number(vs);
        v = v < 0 ? positions.length + v : v - 1;
        let t = ts ? Number(ts) : NaN;
        t = Number.isFinite(t) ? (t < 0 ? uvs.length + t : t - 1) : missingUV--;
        loop.push(v); loopUV.push(t);
      }
      const valid = loop.every((v) => Number.isInteger(v) && v >= 0 && v < positions.length);
      if (valid && loop.length >= 3 && new Set(loop).size === loop.length) {
        group.faces.push(loop); group.faceUVs.push(loopUV); group.faceMaterials.push(material);
      }
    }
  }
  flush(current);
  return out;
}
