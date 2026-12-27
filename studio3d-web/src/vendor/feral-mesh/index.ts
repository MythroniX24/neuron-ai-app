/**
 * feral-mesh: repair and edit polygon meshes.
 *
 * Meshes are plain data (`Mesh`): shared positions, polygon faces of any size, per-corner UVs and a material name per
 * face. Every operation takes a mesh and returns a new one; inputs are never modified. Components are addressed by
 * index: vertices by position index, faces by face index, edges by `topology(mesh)` edge index.
 *
 * three.js in and out: `feral-mesh/three`. Booleans (needs three-bvh-csg): `feral-mesh/csg`.
 */

// ---------------------------------------------------------------------------------------------- mesh data
export {
  DEFAULT_MATERIAL,
  MeshBuilder,
  cloneMesh,
  compactMesh,
  emptyMesh,
  faceArea,
  faceCenter,
  faceNormal,
  meshBounds,
  polygonAreaVector,
  polygonNormal,
  translatePositions,
  triangulatePolygon,
  validateMesh,
  withPositions,
  type Mesh,
} from "./core/mesh.js";
export * as vec from "./core/vec.js";
export type { V2, V3 } from "./core/vec.js";

// ---------------------------------------------------------------------------------------------- topology and selection
export { borderLoops, isBorderEdge, otherVertex, topology, vertexEdgesOf, vertexFacesOf, type Topology } from "./core/topology.js";
export {
  allComponents,
  borderEdges,
  componentVertices,
  containedComponents,
  convertComponents,
  edgeLoop,
  edgeLoopOrdered,
  edgeRing,
  edgeRingOrdered,
  edgesBetween,
  faceLoop,
  faceLoopAcross,
  facesBetween,
  growComponents,
  invertComponents,
  shellFaces,
  shells,
  shortestEdgePath,
  shortestVertexPath,
  shrinkComponents,
  uvShell,
  verticesBetween,
  type ComponentMode,
  type OrderedLoop,
  type OrderedRing,
} from "./core/selection.js";

// ---------------------------------------------------------------------------------------------- editing
export { EXTRUDE_DEFAULTS, extrudeEdges, extrudeFaces, extrudeVertices, type ExtrudeParams, type ExtrudeResult } from "./core/ops/extrude.js";
export { BEVEL_DEFAULTS, bevelEdges, type BevelOptions, type BevelResult } from "./core/ops/bevel.js";
export {
  bridgeEdges,
  bridgeFaces,
  connectEdges,
  connectVertices,
  insertEdgeLoop,
  multiCut,
  offsetEdgeLoops,
  type BridgeParams,
  type CutPoint,
  type LoopOptions,
} from "./core/ops/cut.js";
export {
  averageVertices,
  chamferVertices,
  circularize,
  cleanupMesh,
  conformNormals,
  deleteFaces,
  detachEdges,
  detachVertices,
  dissolveEdges,
  dissolveVertices,
  fillHoles,
  flipFaces,
  mergeByDistance,
  mergeClusters,
  pokeFaces,
  quadrangulateFaces,
  spinEdges,
  triangulateFaces,
  type OpOutput,
} from "./core/ops/edit.js";
export { MIRROR_DEFAULTS, addDivisions, appendMesh, extractFaces, mirrorMesh, type MirrorParams } from "./core/ops/objects.js";
export { dedupeFaces, fixTJunctions, mergeCoplanar } from "./core/ops/cleanup.js";
export { MAX_SUBDIVISION_FACES, smoothMesh } from "./core/subdivide.js";

// ---------------------------------------------------------------------------------------------- primitives
export {
  PRIMITIVE_DEFAULTS,
  createCone,
  createCube,
  createCylinder,
  createDisc,
  createHelix,
  createPipe,
  createPlane,
  createPlatonic,
  createPrimitive,
  createPrism,
  createPyramid,
  createSphere,
  createTorus,
  type ConeParams,
  type CubeParams,
  type CylinderParams,
  type DiscParams,
  type HelixParams,
  type PipeParams,
  type PlaneParams,
  type PlatonicParams,
  type PrimitiveKind,
  type PrismParams,
  type PyramidParams,
  type SphereParams,
  type TorusParams,
} from "./core/primitives.js";

// ---------------------------------------------------------------------------------------------- repair
export { repairMesh, type RepairOptions, type RepairReport, type RepairResult } from "./repair/pipeline.js";
export { inspectMesh, type MeshReport } from "./repair/inspect.js";
export { findJunk, type FindJunkOptions } from "./repair/junk.js";
export { flapAt, type Flap, type FlapKind, type FlapOptions } from "./repair/flap.js";
export { holeLoops, loopOfEdge, type HoleLoop } from "./repair/holes.js";
export { mendLoops, smallHoles, type MendOutput, type MendReport } from "./repair/mend.js";
export type { FillOptions } from "./repair/fill.js";
export { trimFaces, type TrimMode, type TrimOptions, type TrimOutput, type TrimReport } from "./repair/trim.js";

// ---------------------------------------------------------------------------------------------- files
export { parseObj, writeObj, type ObjObject, type WriteObjOptions } from "./io/obj.js";
