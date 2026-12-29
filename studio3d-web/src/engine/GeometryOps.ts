import * as THREE from 'three';
import Module, { type Manifold, type ManifoldToplevel, type Mesh as ManifoldMesh } from 'manifold-3d';
import {
  extrudeFaces,
  bevelEdges,
  smoothMesh,
  repairMesh,
  conformNormals,
  mendLoops,
  holeLoops,
  topology,
  type Mesh as FeralMesh
} from '../vendor/feral-mesh/index';
import {
  fromBufferGeometry,
  fromObject3D,
  toBufferGeometry
} from '../vendor/feral-mesh/three/index';
import type { NodeOpSpec, MaterialSpec } from '../types/studio';
import { buildPBRMaterial } from './HdriAndPostFX';
import {
  createExtrudeSpline,
  createMultiLoft,
  createNurbsLoft,
  createRoundedBox,
  createSubdGeometry,
  createTaperedLathe,
  markSculptMethod
} from './ModelingDSL';

let manifoldPromise: Promise<ManifoldToplevel> | null = null;

export async function getManifold(): Promise<ManifoldToplevel> {
  if (!manifoldPromise) {
    manifoldPromise = Module({
      locateFile: () => './wasm/manifold.wasm'
    }).then((wasm) => {
      wasm.setup();
      return wasm;
    });
  }
  return manifoldPromise;
}

export function threeGeometryToManifoldMesh(wasm: ManifoldToplevel, geo: THREE.BufferGeometry): InstanceType<typeof wasm.Mesh> {
  const nonIndexed = geo.index ? geo.toNonIndexed() : geo;
  const posAttr = nonIndexed.getAttribute('position');
  const vertCount = posAttr.count;
  const vertProperties = new Float32Array(vertCount * 3);
  for (let i = 0; i < vertCount; i++) {
    vertProperties[i * 3] = posAttr.getX(i);
    vertProperties[i * 3 + 1] = posAttr.getY(i);
    vertProperties[i * 3 + 2] = posAttr.getZ(i);
  }
  const triVerts = new Uint32Array(vertCount);
  for (let i = 0; i < vertCount; i++) triVerts[i] = i;

  const mesh = new wasm.Mesh({
    numProp: 3,
    vertProperties,
    triVerts
  });
  mesh.merge();
  return mesh;
}

export function manifoldToThreeGeometry(manifold: Manifold): THREE.BufferGeometry {
  const mesh: ManifoldMesh = manifold.getMesh();
  const geo = new THREE.BufferGeometry();
  const numProp = mesh.numProp || 3;
  const vertCount = Math.floor(mesh.vertProperties.length / numProp);
  const positions = new Float32Array(vertCount * 3);
  for (let i = 0; i < vertCount; i++) {
    positions[i * 3] = mesh.vertProperties[i * numProp];
    positions[i * 3 + 1] = mesh.vertProperties[i * numProp + 1];
    positions[i * 3 + 2] = mesh.vertProperties[i * numProp + 2];
  }
  geo.setAttribute('position', new THREE.BufferAttribute(positions, 3));
  geo.setIndex(new THREE.BufferAttribute(new Uint32Array(mesh.triVerts), 1));
  geo.computeVertexNormals();
  geo.computeBoundingBox();
  geo.computeBoundingSphere();
  return markSculptMethod(geo, 'csg');
}

export function buildPrimitiveGeometry(spec: NodeOpSpec): THREE.BufferGeometry {
  const d = spec.dimensions ?? {};
  const kind = spec.primitive ?? 'box';
  const seg = spec.segments ?? 32;

  switch (kind) {
    case 'box': {
      const w = d.width ?? d.w ?? 1;
      const h = d.height ?? d.h ?? 1;
      const depth = d.depth ?? d.d ?? 1;
      if (d.radius || spec.bevel) {
        return createRoundedBox(w, h, depth, d.radius ?? Math.min(w, h, depth) * 0.05, d.segments ?? 3);
      }
      const bSeg = Math.min(8, Math.max(1, Math.floor(d.segments ?? 1)));
      return markSculptMethod(new THREE.BoxGeometry(w, h, depth, bSeg, bSeg, bSeg), 'raw_primitive');
    }
    case 'sphere':
      return markSculptMethod(new THREE.SphereGeometry(d.radius ?? d.r ?? 0.6, seg, Math.max(16, Math.floor(seg * 0.75))), 'curved_primitive');
    case 'cylinder':
      return markSculptMethod(
        new THREE.CylinderGeometry(
          d.radiusTop ?? d.radius ?? 0.5,
          d.radiusBottom ?? d.radius ?? 0.5,
          d.height ?? 1.5,
          seg,
          Math.max(1, Math.floor(d.heightSegments ?? 1))
        ),
        'curved_primitive'
      );
    case 'cone':
      return markSculptMethod(new THREE.ConeGeometry(d.radius ?? 0.6, d.height ?? 1.5, seg, 1), 'curved_primitive');
    case 'torus':
      return markSculptMethod(new THREE.TorusGeometry(d.radius ?? 0.7, d.tube ?? 0.22, Math.max(16, Math.floor(seg * 0.6)), seg), 'curved_primitive');
    case 'torus_knot':
      return markSculptMethod(new THREE.TorusKnotGeometry(d.radius ?? 0.6, d.tube ?? 0.18, seg * 2, 16, d.p ?? 2, d.q ?? 3), 'curved_primitive');
    case 'capsule':
      return markSculptMethod(new THREE.CapsuleGeometry(d.radius ?? 0.35, d.length ?? d.height ?? 1.0, 12, seg), 'curved_primitive');
    case 'plane': {
      const g = new THREE.PlaneGeometry(d.width ?? 4, d.height ?? d.depth ?? 4, Math.max(1, d.segments ?? 1), Math.max(1, d.segments ?? 1));
      g.rotateX(-Math.PI / 2);
      return markSculptMethod(g, 'raw_primitive');
    }
    case 'icosahedron':
      return markSculptMethod(new THREE.IcosahedronGeometry(d.radius ?? 0.6, Math.min(4, Math.floor(d.detail ?? 1))), 'curved_primitive');
    case 'dodecahedron':
      return markSculptMethod(new THREE.DodecahedronGeometry(d.radius ?? 0.6, Math.min(3, Math.floor(d.detail ?? 0))), 'curved_primitive');
    case 'octahedron':
      return markSculptMethod(new THREE.OctahedronGeometry(d.radius ?? 0.6, Math.min(3, Math.floor(d.detail ?? 0))), 'curved_primitive');
    case 'ring': {
      const g = new THREE.RingGeometry(d.innerRadius ?? 0.3, d.outerRadius ?? 0.7, seg);
      g.rotateX(-Math.PI / 2);
      return markSculptMethod(g, 'raw_primitive');
    }
    default:
      return markSculptMethod(new THREE.BoxGeometry(1, 1, 1), 'raw_primitive');
  }
}

export function buildCustomShapeGeometry(spec: NodeOpSpec): THREE.BufferGeometry {
  const seg = spec.segments ?? 32;
  const d = spec.dimensions ?? {};
  if (spec.action === 'create_rounded_box') {
    return createRoundedBox(
      d.width ?? d.w ?? 1,
      d.height ?? d.h ?? 1,
      d.depth ?? d.d ?? 1,
      d.radius ?? spec.cornerRadius ?? 0.06,
      spec.segments ?? 4
    );
  }
  if (spec.action === 'create_nurbs_loft' && spec.sections && spec.sections.length >= 2) {
    return createNurbsLoft(spec.sections, {
      mirrorX: spec.mirrorX,
      thickness: spec.thickness,
      capEnds: spec.capEnds ?? true,
      closedLoop: spec.closedLoop ?? false,
      resU: spec.segments ?? 28,
      resV: spec.segments ?? 34
    });
  }
  if (spec.action === 'create_loft' && spec.sections && spec.sections.length >= 2) {
    return createMultiLoft(spec.sections, {
      mirrorX: spec.mirrorX,
      thickness: spec.thickness,
      capEnds: spec.capEnds ?? true,
      closedLoop: spec.closedLoop ?? false,
      resU: spec.segments ?? 24
    });
  }
  if (spec.action === 'create_subd' && spec.subdVertices && spec.subdFaces) {
    return createSubdGeometry(spec.subdVertices, spec.subdFaces, spec.iterations ?? 2);
  }
  if (spec.action === 'create_lathe' && spec.points2d && spec.points2d.length >= 2) {
    if (spec.curveMode === 'spline') {
      return createTaperedLathe(spec.points2d, { segments: seg });
    }
    const pts = spec.points2d.map(([x, y]) => new THREE.Vector2(Math.max(0, x), y));
    return markSculptMethod(new THREE.LatheGeometry(pts, seg), 'lathe');
  }
  if (spec.action === 'create_extrude' && spec.points2d && spec.points2d.length >= 3) {
    return createExtrudeSpline(spec.points2d, {
      depth: spec.extrudeDepth ?? 0.4,
      curveMode: spec.curveMode ?? 'fillet',
      cornerRadius: spec.cornerRadius ?? 0.04,
      bevel: spec.bevel ?? true,
      bevelSize: 0.035,
      bevelThickness: 0.035,
      bevelSegments: 4
    });
  }
  if (spec.action === 'create_tube' && spec.path3d && spec.path3d.length >= 2) {
    const curve = new THREE.CatmullRomCurve3(spec.path3d.map(([x, y, z]) => new THREE.Vector3(x, y, z)));
    const r = spec.dimensions?.radius ?? spec.dimensions?.tube ?? 0.08;
    return markSculptMethod(
      new THREE.TubeGeometry(curve, Math.max(24, spec.path3d.length * 10), r, Math.min(24, Math.max(8, seg / 2)), false),
      'sweep'
    );
  }
  return buildPrimitiveGeometry(spec);
}

export async function runManifoldCsg(
  nodeA: THREE.Object3D,
  nodeB: THREE.Object3D,
  op: 'union' | 'difference' | 'intersection'
): Promise<THREE.BufferGeometry> {
  const wasm = await getManifold();
  const { Manifold } = wasm;

  const bakeObjectToManifold = (root: THREE.Object3D): Manifold => {
    root.updateMatrixWorld(true);
    const solids: Manifold[] = [];
    root.traverse((obj) => {
      const m = obj as THREE.Mesh;
      if (!m.isMesh || !m.geometry) return;
      const cloned = m.geometry.clone();
      cloned.applyMatrix4(m.matrixWorld);
      const mMesh = threeGeometryToManifoldMesh(wasm, cloned);
      cloned.dispose();
      solids.push(new Manifold(mMesh));
    });
    if (solids.length === 0) throw new Error(`CSG target '${root.name}' has no mesh geometry`);
    if (solids.length === 1) return solids[0];
    let acc = solids[0];
    for (let i = 1; i < solids.length; i++) {
      const next = acc.add(solids[i]);
      acc.delete();
      solids[i].delete();
      acc = next;
    }
    return acc;
  };

  const mA = bakeObjectToManifold(nodeA);
  const mB = bakeObjectToManifold(nodeB);
  let res: Manifold;
  try {
    if (op === 'union') res = mA.add(mB);
    else if (op === 'difference') res = mA.subtract(mB);
    else res = mA.intersect(mB);
    const geo = manifoldToThreeGeometry(res);
    res.delete();
    return geo;
  } finally {
    mA.delete();
    mB.delete();
  }
}

export function applyFeralMeshOp(
  meshObj: THREE.Mesh,
  opSpec: NonNullable<NodeOpSpec['feral']>
): { changed: boolean; summary: string } {
  const fMesh: FeralMesh = fromBufferGeometry(meshObj.geometry, { weldPrecision: 1e-4 });
  const faceCount = fMesh.faces.length;
  if (faceCount === 0) return { changed: false, summary: 'Empty mesh' };

  const selectFaces = (): number[] => {
    if (opSpec.selection === 'top' || opSpec.selection === 'bottom') {
      const sign = opSpec.selection === 'top' ? 1 : -1;
      const picked: number[] = [];
      for (let i = 0; i < faceCount; i++) {
        const f = fMesh.faces[i];
        if (f.length < 3) continue;
        const a = fMesh.positions[f[0]];
        const b = fMesh.positions[f[1]];
        const c = fMesh.positions[f[2]];
        const ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
        const vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
        const ny = uz * vx - ux * vz;
        if (ny * sign > 0) picked.push(i);
      }
      return picked.length > 0 ? picked : Array.from({ length: faceCount }, (_, i) => i);
    }
    return Array.from({ length: faceCount }, (_, i) => i);
  };

  let outMesh = fMesh;
  let summary = '';

  switch (opSpec.op) {
    case 'extrude_faces': {
      const target = selectFaces();
      const res = extrudeFaces(outMesh, target, {
        thickness: opSpec.amount ?? 0.2,
        offset: 0,
        keepFacesTogether: true
      });
      outMesh = res.mesh;
      summary = `Extruded ${target.length} faces by ${opSpec.amount ?? 0.2}`;
      break;
    }
    case 'inset_faces': {
      const target = selectFaces();
      const res = extrudeFaces(outMesh, target, {
        thickness: 0,
        offset: -(opSpec.amount ?? 0.08),
        keepFacesTogether: false
      });
      outMesh = res.mesh;
      summary = `Inset ${target.length} faces by ${opSpec.amount ?? 0.08}`;
      break;
    }
    case 'bevel_edges': {
      const topo = topology(outMesh);
      const edgeIds = Array.from({ length: topo.edgeCount }, (_, i) => i);
      const res = bevelEdges(outMesh, edgeIds, {
        fraction: Math.min(0.9, Math.max(0.05, opSpec.amount ?? 0.25)),
        offset: opSpec.amount ?? 0.06,
        offsetAsFraction: false,
        segments: Math.max(1, Math.min(4, opSpec.iterations ?? 2)),
        chamfer: false
      });
      if (res) {
        outMesh = res.mesh;
        summary = `Beveled ${edgeIds.length} edges`;
      } else {
        summary = 'Bevel skipped (degenerate topology)';
      }
      break;
    }
    case 'subdivide': {
      const lvls = Math.max(1, Math.min(3, opSpec.iterations ?? 1));
      outMesh = smoothMesh(outMesh, lvls);
      summary = `Subdivided ${lvls} level(s) -> ${outMesh.faces.length} faces`;
      break;
    }
    case 'repair': {
      const rep = repairMesh(outMesh, {});
      outMesh = rep.mesh;
      summary = `Repaired mesh (welded=${rep.report.welded}, holes=${rep.report.holes}, flipped=${rep.report.flippedFaces})`;
      break;
    }
    case 'recalculate_normals': {
      const conf = conformNormals(outMesh);
      outMesh = conf.mesh;
      summary = 'Recalculated consistent outward winding normals';
      break;
    }
    case 'fill_holes': {
      const holes = holeLoops(outMesh).map((h) => h.vertices);
      if (holes.length > 0) {
        const mend = mendLoops(outMesh, holes);
        outMesh = mend.mesh;
        summary = `Filled ${mend.report.mended} boundary hole(s)`;
      } else {
        summary = 'No boundary holes found';
      }
      break;
    }
  }

  const newGeo = toBufferGeometry(outMesh);
  meshObj.geometry.dispose();
  meshObj.geometry = newGeo;
  return { changed: true, summary };
}

export function repairObjectTree(root: THREE.Object3D): { repairedMeshes: number; notes: string[] } {
  let repairedMeshes = 0;
  const notes: string[] = [];
  root.traverse((obj) => {
    const mesh = obj as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    try {
      const fm = fromObject3D(mesh);
      const res = repairMesh(fm, {});
      const fixedGeo = toBufferGeometry(res.mesh);
      mesh.geometry.dispose();
      mesh.geometry = fixedGeo;
      repairedMeshes++;
      if (res.report.welded || res.report.holes || res.report.flippedFaces) {
        notes.push(`${mesh.name || 'mesh'}: welded=${res.report.welded}, holes=${res.report.holes}, flipped=${res.report.flippedFaces}`);
      }
    } catch {
      mesh.geometry.computeVertexNormals();
    }
  });
  return { repairedMeshes, notes };
}

export function applyMaterialSpec(obj: THREE.Object3D, matSpec: MaterialSpec) {
  const mat = buildPBRMaterial(matSpec);
  obj.traverse((child) => {
    const mesh = child as THREE.Mesh;
    if (!mesh.isMesh) return;
    if (Array.isArray(mesh.material)) {
      mesh.material.forEach((m) => m.dispose());
    } else {
      mesh.material?.dispose();
    }
    mesh.material = mat.clone();
  });
  mat.dispose();
}
