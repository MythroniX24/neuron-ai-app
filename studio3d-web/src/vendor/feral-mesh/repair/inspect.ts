import { degenerateAreaLimit, meshBounds, polygonAreaVector, type Mesh } from "../core/mesh.js";
import { topology } from "../core/topology.js";
import { len, type V3 } from "../core/vec.js";
import { holeLoops } from "./holes.js";
import { shellsOf } from "./mend.js";

/** What is wrong with a mesh, in counts: the input to a repair decision and the proof after one. */
export interface MeshReport {
  vertices: number;
  faces: number;
  triangles: number;
  quads: number;
  /** Faces with five or more corners. */
  ngons: number;
  /** Pieces joined by shared edges. */
  shells: number;
  /** Open boundary loops (holes and open rims), and their sizes in edges, smallest first. */
  holes: number;
  holeSizes: number[];
  /** Edges with only one face. */
  borderEdges: number;
  /** Edges shared by three or more faces. */
  nonManifoldEdges: number;
  /** Faces with fewer than three distinct corners or (almost) no area, judged as `cleanupMesh` judges them. */
  degenerateFaces: number;
  /** Faces using exactly the same corners as an earlier face, in either winding. */
  duplicateFaces: number;
  /** Positions no face uses. */
  unusedVertices: number;
  /** No border and no non-manifold edges. */
  closed: boolean;
  bounds: { min: V3; max: V3; size: V3 };
}

export function inspectMesh(mesh: Mesh): MeshReport {
  const topo = topology(mesh);
  let triangles = 0, quads = 0, ngons = 0, degenerateFaces = 0, duplicateFaces = 0;
  const bounds = meshBounds(mesh.positions);
  const minArea = degenerateAreaLimit(mesh.positions); // the same test cleanupMesh uses
  const seen = new Set<string>();
  const used = new Uint8Array(mesh.positions.length);
  for (const face of mesh.faces) {
    if (face.length === 3) triangles++;
    else if (face.length === 4) quads++;
    else if (face.length > 4) ngons++;
    for (const v of face) used[v] = 1;
    const distinct = new Set(face).size;
    const area = distinct >= 3 ? len(polygonAreaVector(face.map((v) => mesh.positions[v]))) : 0;
    if (distinct < 3 || area < minArea) degenerateFaces++;
    const key = [...face].sort((a, b) => a - b).join(",");
    if (seen.has(key)) duplicateFaces++;
    else seen.add(key);
  }
  let borderEdges = 0, nonManifoldEdges = 0;
  for (const faces of topo.edgeFaces) {
    if (faces.length === 1) borderEdges++;
    else if (faces.length > 2) nonManifoldEdges++;
  }
  const loops = holeLoops(mesh);
  return {
    vertices: mesh.positions.length,
    faces: mesh.faces.length,
    triangles,
    quads,
    ngons,
    shells: mesh.faces.length ? shellsOf(mesh).sizes.length : 0,
    holes: loops.length,
    holeSizes: loops.map((l) => l.edges.length).sort((a, b) => a - b),
    borderEdges,
    nonManifoldEdges,
    degenerateFaces,
    duplicateFaces,
    unusedVertices: used.reduce((n, u) => n + (u ? 0 : 1), 0),
    closed: borderEdges === 0 && nonManifoldEdges === 0 && mesh.faces.length > 0,
    bounds: { min: bounds.min, max: bounds.max, size: bounds.size },
  };
}
