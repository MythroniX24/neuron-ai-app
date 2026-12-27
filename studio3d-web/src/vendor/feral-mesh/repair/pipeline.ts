import { compactMesh, meshBounds, type Mesh } from "../core/mesh.js";
import { dedupeFaces } from "../core/ops/cleanup.js";
import { cleanupMesh, conformNormals, mergeByDistance, quadrangulateFaces } from "../core/ops/edit.js";
import { len } from "../core/vec.js";
import type { FlapKind } from "./flap.js";
import { inspectMesh, type MeshReport } from "./inspect.js";
import { findJunk, type FindJunkOptions } from "./junk.js";
import { mendLoops, smallHoles } from "./mend.js";
import { trimFaces } from "./trim.js";

/**
 * One call that turns a raw generated or scanned mesh into something you can edit, print or ship:
 *
 *   1. weld      merge vertices closer than `weldDistance`;
 *   2. clean     drop laminas (coincident opposite faces), degenerate and duplicate faces, unused vertices;
 *   3. junk      remove stray triangles, faces hanging off crowded edges and fins (`findJunk`), closing the cuts;
 *                bigger loose pieces and crumbs are opt-in through `junk: { looseShare, kinds }`;
 *   4. holes     mend holes of up to `maxHoleEdges` edges with fitted patches (quads where they fit);
 *   5. normals   make each piece's winding consistent, outward on closed pieces;
 *   6. quads     optionally pair triangles into quads (`quadrangulate`), for editing.
 *
 * Every step can be switched off. The input is never modified.
 */

export interface RepairOptions {
  /** Weld distance in mesh units; default a millionth of the bounding-box diagonal. `false` skips welding. */
  weldDistance?: number | false;
  /** Remove junk pieces (`true` = `findJunk` defaults, or its options). Default true. Never removes every face. */
  junk?: boolean | FindJunkOptions;
  /** Mend holes with up to this many edges; `false` (or anything below 3) skips. Default 16. */
  maxHoleEdges?: number | false;
  /** Make winding consistent and outward. Default true. */
  normals?: boolean;
  /** Pair triangles into quads where neighbours bend less than this many degrees; `false` (default) skips. */
  quadrangulate?: number | false;
}

export interface RepairReport {
  before: MeshReport;
  after: MeshReport;
  /** Vertices the weld merged into others (the input's unused vertices are not counted). */
  welded: number;
  /** Faces dropped before the junk step: collapsed by the weld, degenerate, duplicate and lamina faces. */
  cleanedFaces: number;
  /** Junk pieces removed, by kind, and their faces. */
  junk: { pieces: number; faces: number; byKind: Partial<Record<FlapKind, number>> };
  /** Holes mended, the faces their patches added, and holes left open by the mend (cracks with no area). */
  holes: { mended: number; skipped: number; faces: number };
  /** Faces whose winding was reversed. */
  flippedFaces: number;
  /** Faces before and after pairing triangles into quads (equal when skipped). */
  quadrangulated: { before: number; after: number };
}

export interface RepairResult {
  mesh: Mesh;
  report: RepairReport;
}

export function repairMesh(input: Mesh, options: RepairOptions = {}): RepairResult {
  const before = inspectMesh(input);
  let mesh = input;

  let welded = 0;
  if (options.weldDistance !== false && mesh.positions.length) {
    const distance = options.weldDistance ?? 1e-6 * len(meshBounds(mesh.positions).size);
    if (distance > 0) {
      // mergeByDistance also drops unused vertices; count only the ones faces used.
      const used = before.vertices - before.unusedVertices;
      mesh = mergeByDistance(mesh, mesh.positions.map((_, v) => v), distance).mesh;
      welded = used - mesh.positions.length;
    }
  }

  mesh = cleanupMesh(dedupeFaces(mesh)).mesh;
  const cleanedFaces = input.faces.length - mesh.faces.length;

  const junk: RepairReport["junk"] = { pieces: 0, faces: 0, byKind: {} };
  if (options.junk !== false && mesh.faces.length) {
    const flaps = findJunk(mesh, typeof options.junk === "object" ? options.junk : {});
    const faces = [...new Set(flaps.flatMap((flap) => flap.faces))];
    if (faces.length && faces.length < mesh.faces.length) {
      mesh = trimFaces(mesh, faces, { mode: "auto" }).mesh;
      junk.pieces = flaps.length;
      junk.faces = faces.length;
      for (const flap of flaps) junk.byKind[flap.kind] = (junk.byKind[flap.kind] ?? 0) + 1;
    }
  }

  const holes: RepairReport["holes"] = { mended: 0, skipped: 0, faces: 0 };
  const maxHoleEdges = options.maxHoleEdges ?? 16;
  if (maxHoleEdges !== false && maxHoleEdges >= 3 && mesh.faces.length) {
    const loops = smallHoles(mesh, maxHoleEdges);
    if (loops.length) {
      const out = mendLoops(mesh, loops.map((loop) => loop.vertices));
      mesh = out.mesh;
      holes.mended = out.report.mended;
      holes.skipped = out.report.skipped;
      holes.faces = out.report.faces;
    }
  }

  let flippedFaces = 0;
  if (options.normals !== false && mesh.faces.length) {
    const out = conformNormals(mesh);
    mesh = out.mesh;
    flippedFaces = out.ids?.length ?? 0;
  }

  const quadrangulated = { before: mesh.faces.length, after: mesh.faces.length };
  if (options.quadrangulate !== false && options.quadrangulate !== undefined && mesh.faces.length) {
    mesh = quadrangulateFaces(mesh, null, options.quadrangulate).mesh;
    quadrangulated.after = mesh.faces.length;
  }

  mesh = compactMesh(mesh).mesh;
  return { mesh, report: { before, after: inspectMesh(mesh), welded, cleanedFaces, junk, holes, flippedFaces, quadrangulated } };
}
