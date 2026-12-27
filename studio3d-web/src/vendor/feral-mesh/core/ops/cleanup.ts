import { polygonNormal, type Mesh } from "../mesh.js";
import { topology } from "../topology.js";
import type { V3 } from "../vec.js";
import { dissolveEdges, quadrangulateFaces } from "./edit.js";

/*
 * Cleanup passes for triangle soup (CSG results, scanned or generated meshes): close T-junctions, drop duplicate
 * and opposite-facing faces, merge coplanar neighbours back into polygons.
 */

/**
 * CSG output contains T-junctions: a vertex of one triangle lies on the edge
 * of its neighbor. Splice such vertices into the open edges so the result is
 * watertight again.
 */
export function fixTJunctions(mesh: Mesh, eps = 1e-6): Mesh {
  let current = mesh;
  for (let pass = 0; pass < 6; pass++) {
    const topo = topology(current);
    const cell = 0.05;
    const grid = new Map<string, number[]>();
    const key = (x: number, y: number, z: number) => `${Math.floor(x / cell)},${Math.floor(y / cell)},${Math.floor(z / cell)}`;
    current.positions.forEach((p, i) => { const k = key(p[0], p[1], p[2]); const list = grid.get(k) ?? []; list.push(i); grid.set(k, list); });
    const faces = current.faces.map((f) => f.slice()), faceUVs = current.faceUVs.map((f) => f.slice()), uvs = current.uvs.slice();
    let changed = false;
    for (let e = 0; e < topo.edgeCount; e++) {
      if (topo.edgeFaces[e].length !== 1) continue;
      const f = topo.edgeFaces[e][0];
      const a = topo.edgeA[e], b = topo.edgeB[e];
      const pa = current.positions[a], pb = current.positions[b];
      const d: V3 = [pb[0] - pa[0], pb[1] - pa[1], pb[2] - pa[2]];
      const len2 = d[0] * d[0] + d[1] * d[1] + d[2] * d[2];
      if (len2 < eps * eps) continue;
      // Candidate cells along the segment.
      const found: Array<{ v: number; t: number }> = [];
      const steps = Math.ceil(Math.sqrt(len2) / cell) + 1;
      const seen = new Set<number>();
      for (let k = 0; k <= steps; k++) {
        const t = k / steps;
        const x = pa[0] + d[0] * t, y = pa[1] + d[1] * t, z = pa[2] + d[2] * t;
        for (let dx = -1; dx <= 1; dx++) for (let dy = -1; dy <= 1; dy++) for (let dz = -1; dz <= 1; dz++) {
          for (const v of grid.get(key(x + dx * cell, y + dy * cell, z + dz * cell)) ?? []) {
            if (v === a || v === b || seen.has(v)) continue;
            seen.add(v);
            const q = current.positions[v];
            const s = ((q[0] - pa[0]) * d[0] + (q[1] - pa[1]) * d[1] + (q[2] - pa[2]) * d[2]) / len2;
            if (s <= 1e-6 || s >= 1 - 1e-6) continue;
            const px = pa[0] + d[0] * s - q[0], py = pa[1] + d[1] * s - q[1], pz = pa[2] + d[2] * s - q[2];
            if (px * px + py * py + pz * pz < 1e-10 * Math.max(1, len2)) found.push({ v, t: s });
          }
        }
      }
      if (!found.length) continue;
      const loop = faces[f], loopUV = faceUVs[f];
      const i = loop.findIndex((v, k) => (v === a && loop[(k + 1) % loop.length] === b) || (v === b && loop[(k + 1) % loop.length] === a));
      if (i < 0) continue;
      const forward = loop[i] === a;
      const sorted = found.sort((x, y) => (forward ? x.t - y.t : y.t - x.t));
      const ua = uvs[loopUV[i]], ub = uvs[loopUV[(i + 1) % loop.length]];
      const newUVs = sorted.map(({ t }) => { const tt = forward ? t : 1 - t; return uvs.push([ua[0] + (ub[0] - ua[0]) * tt, ua[1] + (ub[1] - ua[1]) * tt]) - 1; });
      faces[f] = [...loop.slice(0, i + 1), ...sorted.map((x) => x.v), ...loop.slice(i + 1)];
      faceUVs[f] = [...loopUV.slice(0, i + 1), ...newUVs, ...loopUV.slice(i + 1)];
      changed = true;
    }
    if (!changed) break;
    current = { ...current, faces, faceUVs, uvs };
  }
  // Spliced triangles stay polygons (collinear corners); merging cleans them up.
  return current;
}

/** Drop duplicate triangles; coincident opposite-facing pairs (laminas) cancel out. */
export function dedupeFaces(mesh: Mesh): Mesh {
  const seen = new Map<string, number>();
  const keep = new Array(mesh.faces.length).fill(true);
  mesh.faces.forEach((face, f) => {
    const key = [...face].sort((a, b) => a - b).join(",");
    const other = seen.get(key);
    if (other === undefined) { seen.set(key, f); return; }
    const a = mesh.faces[other];
    const i = a.indexOf(face[0]);
    const same = a[(i + 1) % a.length] === face[1];
    keep[f] = false;
    if (!same) keep[other] = false;
  });
  if (keep.every(Boolean)) return mesh;
  return { ...mesh, faces: mesh.faces.filter((_, f) => keep[f]), faceUVs: mesh.faceUVs.filter((_, f) => keep[f]), faceMaterials: mesh.faceMaterials.filter((_, f) => keep[f]) };
}

/** Merge adjacent coplanar faces of the same material back into polygons. */
export function mergeCoplanar(mesh: Mesh, tolerance = 1e-5): Mesh {
  const topo = topology(mesh);
  const normals = mesh.faces.map((f) => polygonNormal(f.map((v) => mesh.positions[v])));
  const edges: number[] = [];
  for (let e = 0; e < topo.edgeCount; e++) {
    const fs = topo.edgeFaces[e];
    if (fs.length !== 2 || mesh.faceMaterials[fs[0]] !== mesh.faceMaterials[fs[1]]) continue;
    const a = normals[fs[0]], b = normals[fs[1]];
    if (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] > 1 - tolerance) edges.push(e);
  }
  let merged = edges.length ? dissolveEdges(mesh, edges).mesh : mesh;
  // Regions that could not become one polygon (holes) are tidied into quads.
  if (merged.faces.some((f) => f.length === 3)) merged = quadrangulateFaces(merged, merged.faces.map((_, i) => i).filter((i) => merged.faces[i].length === 3), 1).mesh;
  return removeCollinear(merged);
}

/** Remove vertices that only sit on a straight edge (two edges, collinear). */
function removeCollinear(mesh: Mesh): Mesh {
  const topo = topology(mesh);
  const drop = new Set<number>();
  for (let v = 0; v < mesh.positions.length; v++) {
    const edges = topo.vertexEdges[v] ?? [];
    if (edges.length !== 2) continue;
    const [e1, e2] = edges;
    const a = topo.edgeA[e1] === v ? topo.edgeB[e1] : topo.edgeA[e1], b = topo.edgeA[e2] === v ? topo.edgeB[e2] : topo.edgeA[e2];
    const p = mesh.positions[v], pa = mesh.positions[a], pb = mesh.positions[b];
    const d1: V3 = [pa[0] - p[0], pa[1] - p[1], pa[2] - p[2]], d2: V3 = [pb[0] - p[0], pb[1] - p[1], pb[2] - p[2]];
    const l1 = Math.hypot(...d1), l2 = Math.hypot(...d2);
    if (l1 < 1e-12 || l2 < 1e-12) continue;
    if ((d1[0] * d2[0] + d1[1] * d2[1] + d1[2] * d2[2]) / (l1 * l2) < -1 + 1e-7) drop.add(v);
  }
  if (!drop.size) return mesh;
  const faces: number[][] = [], faceUVs: number[][] = [], faceMaterials: string[] = [];
  mesh.faces.forEach((face, f) => {
    const keep = face.map((v, i) => [v, mesh.faceUVs[f][i]] as const).filter(([v]) => !drop.has(v));
    if (keep.length < 3) return;
    faces.push(keep.map(([v]) => v)); faceUVs.push(keep.map(([, t]) => t)); faceMaterials.push(mesh.faceMaterials[f]);
  });
  return { ...mesh, faces, faceUVs, faceMaterials };
}
