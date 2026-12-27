import * as THREE from "three";
import { cellHash } from "../core/hash.js";
import { compactMesh, DEFAULT_MATERIAL, type Mesh } from "../core/mesh.js";
import { fillSurface, renderPlan } from "../core/shading.js";
import { topology } from "../core/topology.js";
import type { V2, V3 } from "../core/vec.js";

/**
 * Bridge between feral-mesh polygon meshes and three.js: `import { fromObject3D, toBufferGeometry } from "feral-mesh/three"`.
 * Meshes coming in are welded (coincident corners become one vertex), so a triangle soup becomes a connected surface
 * that topology, repair and editing can work on. Meshes going out are triangle geometry ready to render.
 */

export interface FromGeometryOptions {
  /** Matrix applied to the positions (a mirroring matrix also flips the winding back). */
  matrix?: THREE.Matrix4;
  /** Material name per geometry group (`materials[group.materialIndex]`); the first is used without groups. */
  materials?: readonly string[];
  /** Material for faces no group names. Default "lambert1". */
  fallbackMaterial?: string;
  /**
   * Grid the positions are rounded to (after `matrix`) to find coincident corners; corners on the same grid point weld.
   * Default 1e-5. `repairMesh` then welds by true distance.
   */
  weldPrecision?: number;
  /** Smoothing angle of the resulting mesh, in degrees. Default 60. */
  smoothAngle?: number;
}

export interface FromObjectOptions {
  /** Uniform scale applied on top of each mesh's world matrix (100 turns glTF metres into centimetres). Default 1. */
  unit?: number;
  /** Name for a three.js material; default its `name`, else `material_<n>` in the order first seen. */
  materialName?: (material: THREE.Material, index: number) => string;
  /** Grid the positions are rounded to (after scaling) to find coincident corners, as in `fromBufferGeometry`. */
  weldPrecision?: number;
  /** Smoothing angle of the resulting mesh, in degrees. Default 60. */
  smoothAngle?: number;
}

/** UVs closer than this per axis are the same UV of a vertex. */
const UV_PRECISION = 1e5;

/** Collects triangles from one or more geometries into a single welded polygon mesh. Triangles stay triangles. */
class WeldingAccumulator {
  private readonly positions: V3[] = [];
  private readonly uvs: V2[] = [];
  private readonly faces: number[][] = [];
  private readonly faceUVs: number[][] = [];
  private readonly faceMaterials: string[] = [];
  private readonly scale: number;
  /** Weld lookup: grid cell hash -> newest vertex there, chained through `chain`; each vertex keeps its cell. */
  private readonly heads = new Map<number, number>();
  private readonly chain: number[] = [];
  private readonly cells: number[] = [];
  /** Per vertex, its UV indices so far, with their rounded coordinates for matching. */
  private readonly vertexUVs: Array<Array<[index: number, u: number, v: number]>> = [];
  private zeroUV = -1;

  constructor(weldPrecision: number) {
    this.scale = 1 / Math.max(weldPrecision, 1e-12);
  }

  /** The vertex at x, y, z after rounding to the weld precision, created on first sight. */
  private vertex(x: number, y: number, z: number): number {
    const i = Math.round(x * this.scale), j = Math.round(y * this.scale), k = Math.round(z * this.scale);
    const h = cellHash(i, j, k);
    for (let v = this.heads.get(h) ?? -1; v >= 0; v = this.chain[v]) {
      if (this.cells[v * 3] === i && this.cells[v * 3 + 1] === j && this.cells[v * 3 + 2] === k) return v;
    }
    const v = this.positions.push([x, y, z]) - 1;
    this.cells.push(i, j, k);
    this.chain.push(this.heads.get(h) ?? -1);
    this.heads.set(h, v);
    this.vertexUVs.push([]);
    return v;
  }

  /** The UV index of vertex `v` at (u, w), shared by its corners with the same UV (seams keep one per side). */
  private uv(v: number, u: number, w: number): number {
    const ru = Math.round(u * UV_PRECISION), rw = Math.round(w * UV_PRECISION);
    const known = this.vertexUVs[v];
    for (const [index, ku, kw] of known) if (ku === ru && kw === rw) return index;
    const index = this.uvs.push([u, w]) - 1;
    known.push([index, ru, rw]);
    return index;
  }

  /**
   * `materials[group.materialIndex]` names each group's triangles. With `useGroups` off (a three.js mesh with one
   * material, which draws every group with it) or a geometry without groups, all triangles take `materials[0]`.
   */
  add(geometry: THREE.BufferGeometry, materials: readonly string[] | undefined, matrix: THREE.Matrix4 | undefined, fallback: string, useGroups = true): void {
    const position = geometry.getAttribute("position") as THREE.BufferAttribute | undefined;
    if (!position) return;
    const uv = geometry.getAttribute("uv") as THREE.BufferAttribute | undefined;
    const index = geometry.index;
    const count = index ? index.count : position.count;
    const triangles = Math.floor(count / 3);
    const groups = useGroups ? geometry.groups : [];
    // With groups, anything they miss is the fallback.
    const triangleMaterial = new Array<string>(triangles).fill(groups.length ? fallback : materials?.[0] ?? fallback);
    for (const group of groups) {
      const name = materials?.[group.materialIndex ?? 0];
      if (name === undefined) continue;
      const last = Math.min(Math.floor((group.start + group.count) / 3), triangles);
      for (let t = Math.ceil(group.start / 3); t < last; t++) triangleMaterial[t] = name;
    }
    const p = new THREE.Vector3();
    const corner = (i: number): readonly [number, number] => {
      const vi = index ? index.getX(i) : i;
      p.set(position.getX(vi), position.getY(vi), position.getZ(vi));
      if (matrix) p.applyMatrix4(matrix);
      const v = this.vertex(p.x, p.y, p.z);
      return [v, uv ? this.uv(v, uv.getX(vi), uv.getY(vi)) : this.noUV()];
    };
    const flip = matrix ? matrix.determinant() < 0 : false;
    for (let t = 0; t < triangles; t++) {
      const corners = [corner(t * 3), corner(t * 3 + 1), corner(t * 3 + 2)];
      if (flip) corners.reverse();
      const loop = corners.map((c) => c[0]);
      if (new Set(loop).size < 3) continue; // collapsed by the weld
      this.faces.push(loop);
      this.faceUVs.push(corners.map((c) => c[1]));
      this.faceMaterials.push(triangleMaterial[t]);
    }
  }

  /** One shared UV at [0, 0] for corners of geometries without a uv attribute. */
  private noUV(): number {
    if (this.zeroUV < 0) this.zeroUV = this.uvs.push([0, 0]) - 1;
    return this.zeroUV;
  }

  /** The mesh, without the vertices and UVs of triangles the weld collapsed. */
  build(smoothAngle: number): Mesh {
    const mesh = { positions: this.positions, faces: this.faces, faceUVs: this.faceUVs, uvs: this.uvs, faceMaterials: this.faceMaterials, smoothAngle };
    return compactMesh(mesh).mesh;
  }
}

/** A welded polygon mesh from a three.js geometry (indexed or not). */
export function fromBufferGeometry(geometry: THREE.BufferGeometry, options: FromGeometryOptions = {}): Mesh {
  const accumulator = new WeldingAccumulator(options.weldPrecision ?? 1e-5);
  accumulator.add(geometry, options.materials, options.matrix, options.fallbackMaterial ?? DEFAULT_MATERIAL);
  return accumulator.build(options.smoothAngle ?? 60);
}

/**
 * Every mesh under `root` (a loaded glTF scene, for example) as one welded polygon mesh in `root`'s world space.
 * Each face keeps the name of its three.js material.
 */
export function fromObject3D(root: THREE.Object3D, options: FromObjectOptions = {}): Mesh {
  const unit = options.unit ?? 1;
  const scale = new THREE.Matrix4().makeScale(unit, unit, unit);
  const names = new Map<THREE.Material, string>();
  const nameOf = (material: THREE.Material | undefined): string => {
    if (!material) return DEFAULT_MATERIAL;
    let name = names.get(material);
    if (name === undefined) {
      name = options.materialName?.(material, names.size) ?? (material.name || `material_${names.size}`);
      names.set(material, name);
    }
    return name;
  };
  const accumulator = new WeldingAccumulator(options.weldPrecision ?? 1e-5);
  root.updateMatrixWorld(true);
  root.traverse((node) => {
    const mesh = node as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    const multi = Array.isArray(mesh.material);
    const materials = (multi ? (mesh.material as THREE.Material[]) : [mesh.material as THREE.Material]).map(nameOf);
    accumulator.add(mesh.geometry, materials, scale.clone().multiply(mesh.matrixWorld), DEFAULT_MATERIAL, multi);
  });
  return accumulator.build(options.smoothAngle ?? 60);
}

/**
 * Non-indexed triangle geometry with position, normal and uv attributes. Normals are smooth across edges flatter than
 * the mesh's smoothAngle and split at harder ones. Faces are grouped by material; `geometry.userData.materials[i]` is
 * the material name of group `i`, so `new THREE.Mesh(geometry, names.map(lookup))` renders it.
 */
export function toBufferGeometry(mesh: Mesh): THREE.BufferGeometry {
  const plan = renderPlan(mesh);
  const n = plan.triangleCount * 3;
  const position = new Float32Array(n * 3), normal = new Float32Array(n * 3), uv = new Float32Array(n * 2);
  fillSurface(plan, mesh, position, normal, uv, topology(mesh).vertexFaces);
  const geometry = new THREE.BufferGeometry();
  geometry.setAttribute("position", new THREE.BufferAttribute(position, 3));
  geometry.setAttribute("normal", new THREE.BufferAttribute(normal, 3));
  geometry.setAttribute("uv", new THREE.BufferAttribute(uv, 2));
  plan.groups.forEach((group, i) => geometry.addGroup(group.start, group.count, i));
  geometry.userData.materials = plan.groups.map((g) => g.material);
  geometry.computeBoundingBox();
  geometry.computeBoundingSphere();
  return geometry;
}
