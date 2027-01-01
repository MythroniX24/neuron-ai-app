import * as THREE from 'three';
import { mergeGeometries } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import { zipSync, strToU8 } from 'fflate';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { OBJLoader } from 'three/examples/jsm/loaders/OBJLoader.js';
import { MTLLoader } from 'three/examples/jsm/loaders/MTLLoader.js';
import { buildPBRMaterial } from './HdriAndPostFX';
import { STLLoader } from 'three/examples/jsm/loaders/STLLoader.js';
import { PLYLoader } from 'three/examples/jsm/loaders/PLYLoader.js';
import { USDZLoader } from 'three/examples/jsm/loaders/USDZLoader.js';
import { FBXLoader } from 'three/examples/jsm/loaders/FBXLoader.js';
import { ColladaLoader } from 'three/examples/jsm/loaders/ColladaLoader.js';
import { ThreeMFLoader } from 'three/examples/jsm/loaders/3MFLoader.js';
import { GLTFExporter } from 'three/examples/jsm/exporters/GLTFExporter.js';
import { OBJExporter } from 'three/examples/jsm/exporters/OBJExporter.js';
import { STLExporter } from 'three/examples/jsm/exporters/STLExporter.js';
import { PLYExporter } from 'three/examples/jsm/exporters/PLYExporter.js';
import { USDZExporter } from 'three/examples/jsm/exporters/USDZExporter.js';
import { Output, Mp4OutputFormat, BufferTarget, CanvasSource, QUALITY_HIGH } from 'mediabunny';

type AssimpInstance = {
  FileList: new () => { AddFile(name: string, content: Uint8Array): void };
  ConvertFileList(fileList: unknown, format: string): {
    IsSuccess(): boolean;
    FileCount(): number;
    GetErrorCode(): string;
    GetFile(index: number): { GetName(): string; GetContent(): Uint8Array };
  };
};

let assimpLoaderPromise: Promise<AssimpInstance> | null = null;

async function getAssimp(): Promise<AssimpInstance> {
  if (!assimpLoaderPromise) {
    assimpLoaderPromise = new Promise((resolve, reject) => {
      const existing = (window as unknown as { assimpjs?: (opts?: { locateFile?: (p: string) => string }) => Promise<AssimpInstance> }).assimpjs;
      const boot = (factory: NonNullable<typeof existing>) => {
        factory({ locateFile: () => './wasm/assimpjs.wasm' }).then(resolve, reject);
      };
      if (existing) {
        boot(existing);
        return;
      }
      const script = document.createElement('script');
      script.src = './wasm/assimpjs.js';
      script.onload = () => {
        const fn = (window as unknown as { assimpjs?: (opts?: { locateFile?: (p: string) => string }) => Promise<AssimpInstance> }).assimpjs;
        if (fn) boot(fn);
        else reject(new Error('assimpjs global missing after script load'));
      };
      script.onerror = () => reject(new Error('Failed to load ./wasm/assimpjs.js'));
      document.head.appendChild(script);
    });
  }
  return assimpLoaderPromise;
}

export function base64ToUint8Array(b64: string): Uint8Array {
  const bin = atob(b64);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

export function uint8ArrayToBase64(bytes: Uint8Array): string {
  let out = '';
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    out += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(out);
}

/**
 * Imports ANY 3D model format via native Three.js Loaders + AssimpJS (40+ formats).
 */
export async function importModelBytes(
  fileName: string,
  bytes: Uint8Array,
  mtlText?: string
): Promise<{ object: THREE.Object3D; animations: THREE.AnimationClip[]; importer: string }> {
  const ext = fileName.split('.').pop()?.toLowerCase() ?? 'glb';
  const ab = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;

  if (ext === 'glb' || ext === 'gltf') {
    const res = await new GLTFLoader().parseAsync(ab, '');
    return { object: res.scene, animations: res.animations ?? [], importer: 'GLTFLoader' };
  }
  if (ext === 'obj') {
    const text = new TextDecoder().decode(bytes);
    const hints = new Map<string, { color?: string; preset?: string; roughness?: number; metalness?: number }>();
    const parseMetaLine = (line: string) => {
      if (line.startsWith('# NEURON_MAT ')) {
        const parts = line.slice('# NEURON_MAT '.length).trim().split(/\s+/);
        const name = parts[0];
        if (!name) return;
        const meta: { color?: string; preset?: string; roughness?: number; metalness?: number } = hints.get(name) ?? {};
        for (const kv of parts.slice(1)) {
          const [k, v] = kv.split('=', 2);
          if (k === 'color' && v) meta.color = v;
          else if (k === 'preset' && v) meta.preset = v;
          else if (k === 'roughness' && v) meta.roughness = Number(v);
          else if (k === 'metalness' && v) meta.metalness = Number(v);
        }
        hints.set(name, meta);
      }
    };
    for (const line of text.split(/\r?\n/)) parseMetaLine(line);

    const objLoader = new OBJLoader();
    if (mtlText && mtlText.trim().length > 0) {
      let curMtl = '';
      for (const rawLine of mtlText.split(/\r?\n/)) {
        const line = rawLine.trim();
        if (line.startsWith('newmtl ')) {
          curMtl = line.slice('newmtl '.length).trim();
          if (!hints.has(curMtl)) hints.set(curMtl, {});
        } else if (curMtl && line.startsWith('# neuron_preset ')) {
          hints.get(curMtl)!.preset = line.slice('# neuron_preset '.length).trim();
        } else if (curMtl && line.startsWith('# neuron_roughness ')) {
          hints.get(curMtl)!.roughness = Number(line.slice('# neuron_roughness '.length).trim());
        } else if (curMtl && line.startsWith('# neuron_metalness ')) {
          hints.get(curMtl)!.metalness = Number(line.slice('# neuron_metalness '.length).trim());
        } else if (curMtl && line.startsWith('# neuron_color ')) {
          hints.get(curMtl)!.color = line.slice('# neuron_color '.length).trim();
        }
      }
      const materials = new MTLLoader().parse(mtlText, '');
      materials.preload();
      objLoader.setMaterials(materials);
    }

    const parsed = objLoader.parse(text);
    parsed.traverse((o) => {
      const m = o as THREE.Mesh;
      if (!m.isMesh) return;
      const mats = Array.isArray(m.material) ? m.material : [m.material];
      const upgraded = mats.map((mat) => {
        if (!mat) return mat;
        const hint = hints.get(mat.name) ?? hints.get(m.name);
        if (hint && (hint.preset || typeof hint.metalness === 'number')) {
          const baseHex = hint.color ?? '#' + ((mat as THREE.MeshStandardMaterial).color?.getHexString?.() ?? 'cbd5e1');
          return buildPBRMaterial({
            preset: (hint.preset ?? 'default') as Parameters<typeof buildPBRMaterial>[0]['preset'],
            color: baseHex,
            roughness: typeof hint.roughness === 'number' && !Number.isNaN(hint.roughness) ? hint.roughness : undefined,
            metalness: typeof hint.metalness === 'number' && !Number.isNaN(hint.metalness) ? hint.metalness : undefined
          });
        }
        if (hint && (mat as THREE.MeshStandardMaterial).isMeshStandardMaterial) {
          const std = mat as THREE.MeshStandardMaterial;
          if (hint.color) std.color.set(hint.color);
          if (hint.preset) std.userData.preset = hint.preset;
          if (typeof hint.roughness === 'number' && !Number.isNaN(hint.roughness)) std.roughness = hint.roughness;
          if (typeof hint.metalness === 'number' && !Number.isNaN(hint.metalness)) std.metalness = hint.metalness;
          std.needsUpdate = true;
        }
        return mat;
      });
      m.material = Array.isArray(m.material) ? upgraded : upgraded[0];
    });
    return { object: parsed, animations: [], importer: mtlText ? 'OBJLoader+MTLLoader' : 'OBJLoader' };
  }
  if (ext === 'stl') {
    const geo = new STLLoader().parse(ab);
    geo.computeVertexNormals();
    return { object: new THREE.Mesh(geo, new THREE.MeshStandardMaterial({ color: '#cbd5e1' })), animations: [], importer: 'STLLoader' };
  }
  if (ext === 'ply') {
    const geo = new PLYLoader().parse(ab);
    geo.computeVertexNormals();
    return { object: new THREE.Mesh(geo, new THREE.MeshStandardMaterial({ color: '#cbd5e1' })), animations: [], importer: 'PLYLoader' };
  }
  if (ext === 'usdz') {
    const obj = new USDZLoader().parse(ab);
    return { object: obj, animations: [], importer: 'USDZLoader' };
  }
  if (ext === 'fbx') {
    try {
      const obj = new FBXLoader().parse(ab, '');
      return { object: obj, animations: (obj as unknown as { animations?: THREE.AnimationClip[] }).animations ?? [], importer: 'FBXLoader' };
    } catch {
      // Fall through to AssimpJS for binary/older FBX variants
    }
  }
  if (ext === 'dae') {
    const text = new TextDecoder().decode(bytes);
    const res = new ColladaLoader().parse(text, '');
    return { object: res.scene, animations: [], importer: 'ColladaLoader' };
  }
  if (ext === '3mf') {
    const obj = new ThreeMFLoader().parse(ab);
    return { object: obj, animations: [], importer: '3MFLoader' };
  }

  // Fallback universal converter: AssimpJS WASM -> glb2 -> GLTFLoader (handles .3ds, .blend, .lwo, .x, .b3d, .off, .cob, .md5mesh, etc.)
  const ajs = await getAssimp();
  const list = new ajs.FileList();
  list.AddFile(fileName, bytes);
  const converted = ajs.ConvertFileList(list, 'glb2');
  if (!converted.IsSuccess() || converted.FileCount() === 0) {
    throw new Error(`Assimp import failed (${converted.GetErrorCode()}) for '${fileName}'`);
  }
  const glbBytes = converted.GetFile(0).GetContent();
  const glbBuf = glbBytes.buffer.slice(glbBytes.byteOffset, glbBytes.byteOffset + glbBytes.byteLength) as ArrayBuffer;
  const gltf = await new GLTFLoader().parseAsync(glbBuf, '');
  return { object: gltf.scene, animations: gltf.animations ?? [], importer: 'AssimpJS->GLTF' };
}

const ARTICULATED_NAME_RE = /^(wheel|door|steering|spoiler|caliper|windshield_wiper|rotor|hub)/i;

function normalizeGeoForMerge(src: THREE.BufferGeometry, worldMatrix: THREE.Matrix4): THREE.BufferGeometry | null {
  const pos = src.getAttribute('position');
  if (!pos) return null;
  const g = src.index ? src.toNonIndexed() : src.clone();
  g.applyMatrix4(worldMatrix);
  if (!g.getAttribute('normal')) g.computeVertexNormals();
  if (!g.getAttribute('uv')) {
    const p = g.getAttribute('position');
    g.setAttribute('uv', new THREE.Float32BufferAttribute(new Float32Array(p.count * 2), 2));
  }
  for (const attr of Object.keys(g.attributes)) {
    if (attr !== 'position' && attr !== 'normal' && attr !== 'uv' && attr !== 'color') {
      g.deleteAttribute(attr);
    }
  }
  return g;
}

function collectExportGroup(sourceRoot: THREE.Scene, mergeStaticByMaterial = true): THREE.Group {
  const group = new THREE.Group();
  group.name = 'Neuron3DScene';
  if (Array.isArray(sourceRoot.userData?.__annotations) && sourceRoot.userData.__annotations.length > 0) {
    group.userData.__annotations = sourceRoot.userData.__annotations;
  }
  sourceRoot.updateMatrixWorld(true);

  const matMap = new Map<THREE.Material, THREE.Material>();
  let namedCounter = 0;
  const sharedMaterial = (src: THREE.Material): THREE.Material => {
    const existing = matMap.get(src);
    if (existing) return existing;
    const cloned = src.clone();
    if (!cloned.name || cloned.name.trim().length === 0) {
      const preset = String(cloned.userData?.preset ?? 'pbr');
      const hex = (cloned as THREE.MeshStandardMaterial).color?.getHexString?.() ?? String(++namedCounter);
      cloned.name = `${preset}_${hex}`;
    }
    matMap.set(src, cloned);
    return cloned;
  };
  const resolveMat = (mat: THREE.Material | THREE.Material[]): THREE.Material | THREE.Material[] =>
    Array.isArray(mat) ? mat.map(sharedMaterial) : sharedMaterial(mat);

  const staticBuckets = new Map<THREE.Material, { geos: THREE.BufferGeometry[]; nameHint: string }>();
  const instMat4 = new THREE.Matrix4();
  const worldMat4 = new THREE.Matrix4();

  const isArticulatedHierarchy = (obj: THREE.Object3D): boolean => {
    for (let cur: THREE.Object3D | null = obj; cur; cur = cur.parent) {
      if (ARTICULATED_NAME_RE.test(cur.name || '')) return true;
      if (cur.animations && cur.animations.length > 0) return true;
    }
    return false;
  };

  sourceRoot.traverse((obj) => {
    if (obj.name.startsWith('__studio_') || obj.userData?.isEnvironmentHelper || obj.type === 'Sky') return;
    for (let anc: THREE.Object3D | null = obj.parent; anc; anc = anc.parent) {
      if (anc.userData?.isEnvironmentHelper || anc.name.startsWith('__studio_') || anc.type === 'Sky') return;
    }
    if ((obj as THREE.InstancedMesh).isInstancedMesh) {
      const inst = obj as THREE.InstancedMesh;
      const clonedMat = resolveMat(inst.material);
      for (let i = 0; i < inst.count; i++) {
        inst.getMatrixAt(i, instMat4);
        worldMat4.multiplyMatrices(inst.matrixWorld, instMat4);
        if (mergeStaticByMaterial && !Array.isArray(clonedMat) && !isArticulatedHierarchy(inst)) {
          const g = normalizeGeoForMerge(inst.geometry, worldMat4);
          if (g) {
            const bucket = staticBuckets.get(clonedMat) ?? { geos: [], nameHint: inst.name || 'inst_merged' };
            bucket.geos.push(g);
            staticBuckets.set(clonedMat, bucket);
            continue;
          }
        }
        const clone = new THREE.Mesh(inst.geometry.clone(), clonedMat);
        clone.name = `${inst.name || 'inst'}_${i}`;
        worldMat4.decompose(clone.position, clone.quaternion, clone.scale);
        clone.updateMatrixWorld(true);
        group.add(clone);
      }
      return;
    }
    const mesh = obj as THREE.Mesh;
    if (mesh.isMesh && mesh.geometry) {
      const mat = resolveMat(mesh.material);
      if (mergeStaticByMaterial && !Array.isArray(mat) && !isArticulatedHierarchy(mesh)) {
        const g = normalizeGeoForMerge(mesh.geometry, mesh.matrixWorld);
        if (g) {
          const bucket = staticBuckets.get(mat) ?? { geos: [], nameHint: mesh.name || 'static_merged' };
          bucket.geos.push(g);
          staticBuckets.set(mat, bucket);
          return;
        }
      }
      const clone = new THREE.Mesh(mesh.geometry.clone(), mat);
      clone.name = mesh.name || 'mesh';
      mesh.matrixWorld.decompose(clone.position, clone.quaternion, clone.scale);
      clone.updateMatrixWorld(true);
      group.add(clone);
    }
  });

  for (const [mat, bucket] of staticBuckets.entries()) {
    if (bucket.geos.length === 1) {
      const single = new THREE.Mesh(bucket.geos[0], mat);
      single.name = bucket.nameHint;
      group.add(single);
    } else if (bucket.geos.length > 1) {
      // Ensure uniform attributes (e.g., color vs no-color) before merging
      const withColor = bucket.geos.filter((g) => Boolean(g.getAttribute('color')));
      const noColor = bucket.geos.filter((g) => !g.getAttribute('color'));
      for (const [suffix, list] of [['vc', withColor], ['std', noColor]] as const) {
        if (list.length === 0) continue;
        if (list.length === 1) {
          const m = new THREE.Mesh(list[0], mat);
          m.name = `${bucket.nameHint}_${suffix}`;
          group.add(m);
        } else {
          const merged = mergeGeometries(list, false);
          list.forEach((g) => g.dispose());
          if (merged) {
            const m = new THREE.Mesh(merged, mat);
            m.name = `${bucket.nameHint}_${mat.name || suffix}`;
            group.add(m);
          }
        }
      }
    }
  }
  return group;
}

function exportColladaXml(root: THREE.Object3D): Uint8Array {
  const meshesXml: string[] = [];
  const nodesXml: string[] = [];
  let idx = 0;
  root.updateMatrixWorld(true);
  root.traverse((obj) => {
    const mesh = obj as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    const geo = mesh.geometry.clone();
    geo.applyMatrix4(mesh.matrixWorld);
    const nonIdx = geo.index ? geo.toNonIndexed() : geo;
    const pos = nonIdx.getAttribute('position');
    const norm = nonIdx.getAttribute('normal');
    if (!pos) return;
    const id = `mesh_${idx++}`;
    const posVals: string[] = [];
    const normVals: string[] = [];
    const triIdx: number[] = [];
    for (let i = 0; i < pos.count; i++) {
      posVals.push(pos.getX(i).toFixed(5), pos.getY(i).toFixed(5), pos.getZ(i).toFixed(5));
      if (norm) normVals.push(norm.getX(i).toFixed(5), norm.getY(i).toFixed(5), norm.getZ(i).toFixed(5));
      else normVals.push('0', '1', '0');
      triIdx.push(i, i);
    }
    const triCount = Math.floor(pos.count / 3);
    meshesXml.push(`
    <geometry id="${id}" name="${mesh.name || id}">
      <mesh>
        <source id="${id}-pos"><float_array id="${id}-pos-arr" count="${posVals.length}">${posVals.join(' ')}</float_array><technique_common><accessor source="#${id}-pos-arr" count="${pos.count}" stride="3"><param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/></accessor></technique_common></source>
        <source id="${id}-norm"><float_array id="${id}-norm-arr" count="${normVals.length}">${normVals.join(' ')}</float_array><technique_common><accessor source="#${id}-norm-arr" count="${pos.count}" stride="3"><param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/></accessor></technique_common></source>
        <vertices id="${id}-verts"><input semantic="POSITION" source="#${id}-pos"/></vertices>
        <triangles count="${triCount}"><input semantic="VERTEX" source="#${id}-verts" offset="0"/><input semantic="NORMAL" source="#${id}-norm" offset="1"/><p>${triIdx.join(' ')}</p></triangles>
      </mesh>
    </geometry>`);
    nodesXml.push(`<node id="${id}-node" name="${mesh.name || id}"><instance_geometry url="#${id}"/></node>`);
    geo.dispose();
  });

  const xml = `<?xml version="1.0" encoding="utf-8"?>
<COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
  <asset><up_axis>Y_UP</up_axis></asset>
  <library_geometries>${meshesXml.join('\n')}</library_geometries>
  <library_visual_scenes><visual_scene id="Scene" name="Scene">${nodesXml.join('\n')}</visual_scene></library_visual_scenes>
  <scene><instance_visual_scene url="#Scene"/></scene>
</COLLADA>`;
  return strToU8(xml);
}

function export3mfPackage(root: THREE.Object3D): Uint8Array {
  const objectsXml: string[] = [];
  const buildItems: string[] = [];
  let objId = 1;
  root.updateMatrixWorld(true);
  root.traverse((obj) => {
    const mesh = obj as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    const geo = mesh.geometry.clone();
    geo.applyMatrix4(mesh.matrixWorld);
    const nonIdx = geo.index ? geo.toNonIndexed() : geo;
    const pos = nonIdx.getAttribute('position');
    if (!pos) return;
    const verts: string[] = [];
    const tris: string[] = [];
    // 3MF is Z-up; convert (x, y, z) Y-up -> (x, -z, y)
    for (let i = 0; i < pos.count; i++) {
      verts.push(`<vertex x="${pos.getX(i).toFixed(5)}" y="${(-pos.getZ(i)).toFixed(5)}" z="${pos.getY(i).toFixed(5)}"/>`);
    }
    for (let t = 0; t + 2 < pos.count; t += 3) {
      tris.push(`<triangle v1="${t}" v2="${t + 1}" v3="${t + 2}"/>`);
    }
    objectsXml.push(`<object id="${objId}" type="model"><mesh><vertices>${verts.join('')}</vertices><triangles>${tris.join('')}</triangles></mesh></object>`);
    buildItems.push(`<item objectid="${objId}"/>`);
    objId++;
    geo.dispose();
  });

  const modelXml = `<?xml version="1.0" encoding="UTF-8"?>
<model unit="meter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
  <resources>${objectsXml.join('\n')}</resources>
  <build>${buildItems.join('\n')}</build>
</model>`;
  const relsXml = `<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Target="/3D/3dmodel.model" Id="rel0" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>
</Relationships>`;
  const typesXml = `<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
</Types>`;
  return zipSync({
    '[Content_Types].xml': strToU8(typesXml),
    '_rels/.rels': strToU8(relsXml),
    '3D/3dmodel.model': strToU8(modelXml)
  });
}

function exportAsciiFbx(root: THREE.Object3D): Uint8Array {
  const objects: string[] = [];
  const conns: string[] = [];
  let modelId = 1000;
  let geoId = 2000;
  root.updateMatrixWorld(true);
  root.traverse((obj) => {
    const mesh = obj as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    const geo = mesh.geometry.clone();
    geo.applyMatrix4(mesh.matrixWorld);
    const nonIdx = geo.index ? geo.toNonIndexed() : geo;
    const pos = nonIdx.getAttribute('position');
    if (!pos) return;
    const vArr: string[] = [];
    const pIdx: number[] = [];
    for (let i = 0; i < pos.count; i++) {
      vArr.push(pos.getX(i).toFixed(5), pos.getY(i).toFixed(5), pos.getZ(i).toFixed(5));
      if (i % 3 === 2) {
        pIdx.push(i - 2, i - 1, -i - 1);
      } else if (i % 3 === 0 || i % 3 === 1) {
        // handled when i % 3 === 2
      }
    }
    const gId = geoId++;
    const mId = modelId++;
    objects.push(`
  Geometry: ${gId}, "Geometry::${mesh.name || 'mesh'}", "Mesh" {
    Vertices: *${vArr.length} { a: ${vArr.join(',')} }
    PolygonVertexIndex: *${pIdx.length} { a: ${pIdx.join(',')} }
  }
  Model: ${mId}, "Model::${mesh.name || 'mesh'}", "Mesh" {
    Version: 232
  }`);
    conns.push(`C: "OO",${gId},${mId}`);
    conns.push(`C: "OO",${mId},0`);
    geo.dispose();
  });

  const fbx = `; FBX 7.4.0 project file
FBXHeaderExtension:  {
  FBXHeaderVersion: 1003
  FBXVersion: 7400
}
Objects:  {${objects.join('\n')}
}
Connections:  {
  ${conns.join('\n  ')}
}
`;
  return strToU8(fbx);
}

/**
 * Exports scene + animations to ANY requested format:
 * glb, gltf, obj, stl, ply, usdz, dae, 3mf, fbx, off, json
 */
export async function exportSceneFormat(
  scene: THREE.Scene,
  format: string,
  animations: THREE.AnimationClip[] = [],
  modelStem = 'model'
): Promise<{ bytes: Uint8Array; mimeType: string; extension: string; mtlText?: string }> {
  const ext = format.toLowerCase().replace(/^\./, '');
  const group = collectExportGroup(scene, ext === 'glb' || ext === 'gltf');
  if (group.children.length === 0) {
    throw new Error(`Cannot export empty 3D scene (0 user meshes) as '.${ext}'. Build or import a model first.`);
  }

  try {
    if (ext === 'glb' || ext === 'gltf') {
      const binary = ext === 'glb';
      const exporter = new GLTFExporter();
      const result = await exporter.parseAsync(group, { binary, animations });
      if (binary) {
        const out = new Uint8Array(result as ArrayBuffer);
        if (out.length === 0) throw new Error('GLB export produced 0 bytes.');
        return { bytes: out, mimeType: 'model/gltf-binary', extension: 'glb' };
      }
      const out = strToU8(JSON.stringify(result, null, 2));
      if (out.length === 0) throw new Error('GLTF export produced 0 bytes.');
      return { bytes: out, mimeType: 'model/gltf+json', extension: 'gltf' };
    }
    if (ext === 'obj') {
      const matHeaders: string[] = [];
      const mtlLines: string[] = ['# Neuron 3D Studio Companion Material Library'];
      const seenMats = new Set<string>();
      let matCounter = 0;
      group.traverse((o) => {
        const m = o as THREE.Mesh;
        if (!m.isMesh) return;
        const std = (Array.isArray(m.material) ? m.material[0] : m.material) as THREE.MeshStandardMaterial | undefined;
        if (std) {
          if (!std.name) std.name = `mat_${++matCounter}`;
          if (!seenMats.has(std.name)) {
            seenMats.add(std.name);
            const c = std.color ?? new THREE.Color('#cbd5e1');
            const hex = c.getHexString();
            const preset = String(std.userData?.preset ?? 'default');
            const r = typeof std.roughness === 'number' ? std.roughness : 0.5;
            const me = typeof std.metalness === 'number' ? std.metalness : 0.0;
            const ns = Math.round(Math.max(4, Math.pow(Math.max(0.05, 1 - r), 2) * 250));
            const opacity = std.transparent ? std.opacity : 1.0;
            const em = std.emissive ?? new THREE.Color(0x000000);
            const emInt = std.emissiveIntensity ?? 1.0;
            matHeaders.push(`# NEURON_MAT ${std.name} color=#${hex} preset=${preset} roughness=${r.toFixed(2)} metalness=${me.toFixed(2)}`);
            mtlLines.push(
              `newmtl ${std.name}`,
              `# neuron_preset ${preset}`,
              `# neuron_color #${hex}`,
              `# neuron_roughness ${r.toFixed(3)}`,
              `# neuron_metalness ${me.toFixed(3)}`,
              `Kd ${c.r.toFixed(4)} ${c.g.toFixed(4)} ${c.b.toFixed(4)}`,
              `Ks ${Math.max(0.1, me).toFixed(4)} ${Math.max(0.1, me).toFixed(4)} ${Math.max(0.1, me).toFixed(4)}`,
              `Ns ${ns}`,
              `d ${opacity.toFixed(3)}`,
              `Ke ${(em.r * emInt).toFixed(4)} ${(em.g * emInt).toFixed(4)} ${(em.b * emInt).toFixed(4)}`,
              `illum 2`,
              ''
            );
          }
        }
      });
      const safeStem = modelStem.replace(/[^A-Za-z0-9._-]/g, '_') || 'model';
      const header = [`mtllib ${safeStem}.mtl`, ...matHeaders].join('\n');
      const text = header + '\n' + new OBJExporter().parse(group);
      const out = strToU8(text);
      if (out.length <= 16) throw new Error('OBJ export produced empty geometry.');
      return {
        bytes: out,
        mimeType: 'text/plain',
        extension: 'obj',
        mtlText: mtlLines.join('\n')
      };
    }
    if (ext === 'stl') {
      const buf = new STLExporter().parse(group, { binary: true }) as DataView;
      return {
        bytes: new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength),
        mimeType: 'model/stl',
        extension: 'stl'
      };
    }
    if (ext === 'ply') {
      const res = await new Promise<ArrayBuffer>((resolve) => {
        new PLYExporter().parse(group, (r) => resolve(r as ArrayBuffer), { binary: true });
      });
      return { bytes: new Uint8Array(res), mimeType: 'application/octet-stream', extension: 'ply' };
    }
    if (ext === 'usdz') {
      const arr = await new USDZExporter().parseAsync(group);
      return { bytes: arr, mimeType: 'model/vnd.usdz+zip', extension: 'usdz' };
    }
    if (ext === 'dae') {
      return { bytes: exportColladaXml(group), mimeType: 'model/vnd.collada+xml', extension: 'dae' };
    }
    if (ext === '3mf') {
      return { bytes: export3mfPackage(group), mimeType: 'model/3mf', extension: '3mf' };
    }
    if (ext === 'fbx') {
      return { bytes: exportAsciiFbx(group), mimeType: 'application/octet-stream', extension: 'fbx' };
    }
    if (ext === 'off') {
      const lines: string[] = ['OFF'];
      const verts: string[] = [];
      const faces: string[] = [];
      let baseV = 0;
      group.traverse((obj) => {
        const m = obj as THREE.Mesh;
        if (!m.isMesh || !m.geometry) return;
        const g = m.geometry.index ? m.geometry.toNonIndexed() : m.geometry;
        const p = g.getAttribute('position');
        for (let i = 0; i < p.count; i++) {
          verts.push(`${p.getX(i).toFixed(5)} ${p.getY(i).toFixed(5)} ${p.getZ(i).toFixed(5)}`);
        }
        for (let t = 0; t + 2 < p.count; t += 3) {
          faces.push(`3 ${baseV + t} ${baseV + t + 1} ${baseV + t + 2}`);
        }
        baseV += p.count;
      });
      lines.push(`${baseV} ${faces.length} 0`, ...verts, ...faces);
      return { bytes: strToU8(lines.join('\n')), mimeType: 'text/plain', extension: 'off' };
    }
    // JSON fallback
    const jsonOut = group.toJSON();
    return { bytes: strToU8(JSON.stringify(jsonOut, null, 2)), mimeType: 'application/json', extension: 'json' };
  } finally {
    group.traverse((o) => {
      const m = o as THREE.Mesh;
      if (m.isMesh) m.geometry.dispose();
    });
  }
}

/**
 * Deterministic timestep video renderer using Vanilagy/mediabunny (WebCodecs MP4)
 * with automatic MediaRecorder WebM fallback on WebViews without WebCodecs hardware encode.
 */
export async function renderDeterministicVideo(opts: {
  canvas: HTMLCanvasElement;
  durationSec: number;
  fps: number;
  renderFrame: (timeSec: number, dt: number) => Promise<void> | void;
}): Promise<{ bytes: Uint8Array; mimeType: string; extension: string; encoder: string }> {
  const fps = Math.max(12, Math.min(60, opts.fps));
  const durationSec = Math.max(0.5, Math.min(30, opts.durationSec));
  const totalFrames = Math.max(1, Math.round(durationSec * fps));
  const dt = 1 / fps;

  // Prefer Mediabunny WebCodecs deterministic MP4 (exact frame timing, no dropped frames)
  if (typeof VideoEncoder !== 'undefined' && typeof VideoFrame !== 'undefined') {
    try {
      const target = new BufferTarget();
      const output = new Output({
        format: new Mp4OutputFormat({ fastStart: 'in-memory' }),
        target
      });
      const canvasSource = new CanvasSource(opts.canvas, {
        codec: 'avc',
        bitrate: QUALITY_HIGH,
        hardwareAcceleration: 'prefer-hardware'
      } as ConstructorParameters<typeof CanvasSource>[1]);
      output.addVideoTrack(canvasSource, { frameRate: fps });
      await output.start();

      for (let f = 0; f < totalFrames; f++) {
        await opts.renderFrame(f * dt, dt);
        await canvasSource.add(f * dt, dt);
      }
      await output.finalize();
      if (target.buffer) {
        return {
          bytes: new Uint8Array(target.buffer),
          mimeType: 'video/mp4',
          extension: 'mp4',
          encoder: 'mediabunny-webcodecs-mp4'
        };
      }
    } catch {
      // Fallback to MediaRecorder WebM cleanly
    }
  }

  // Fallback: MediaRecorder WebM
  if (typeof opts.canvas.captureStream !== 'function' || typeof MediaRecorder === 'undefined') {
    throw new Error('Neither WebCodecs MP4 nor MediaRecorder WebM capture is supported in this WebView.');
  }
  const stream = opts.canvas.captureStream(fps);
  const mime = MediaRecorder.isTypeSupported('video/webm;codecs=vp9')
    ? 'video/webm;codecs=vp9'
    : 'video/webm';
  const recorder = new MediaRecorder(stream, { mimeType: mime, videoBitsPerSecond: 4_000_000 });
  const chunks: Blob[] = [];
  recorder.ondataavailable = (ev) => {
    if (ev.data.size > 0) chunks.push(ev.data);
  };
  const stopped = new Promise<void>((res) => {
    recorder.onstop = () => res();
  });
  recorder.start();
  for (let f = 0; f < totalFrames; f++) {
    await opts.renderFrame(f * dt, dt);
    await new Promise((r) => setTimeout(r, Math.round(1000 / fps)));
  }
  recorder.stop();
  await stopped;
  const blob = new Blob(chunks, { type: mime });
  const ab = await blob.arrayBuffer();
  return {
    bytes: new Uint8Array(ab),
    mimeType: 'video/webm',
    extension: 'webm',
    encoder: 'mediarecorder-webm'
  };
}
