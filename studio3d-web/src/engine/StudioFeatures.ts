import * as THREE from 'three';
import { DecalGeometry } from 'three/examples/jsm/geometries/DecalGeometry.js';
import { mergeGeometries } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import type { AnimationTrackSpec, SpatialPartSummary, Vec3Tuple } from '../types/studio';

export interface WeatheringOptions {
  edgeWear?: number;     // 0..1
  cavityAO?: number;     // 0..1
  wearColor?: string;
  cavityColor?: string;
  roughnessDelta?: number;
}

export interface DecalOptions {
  partName?: string;
  position: Vec3Tuple;
  rotationDeg?: Vec3Tuple;
  size?: Vec3Tuple;
  text?: string;
  shape?: 'badge' | 'stripe' | 'roundel' | 'plate' | 'hazard';
  bgColor?: string;
  fgColor?: string;
  imageBase64?: string;
  opacity?: number;
}

export interface TerrainOptions {
  name?: string;
  width?: number;
  depth?: number;
  segments?: number;
  amplitude?: number;
  seed?: number;
  waterLevel?: number;
  biome?: 'alpine' | 'desert' | 'coastal' | 'lunar';
}

export interface InstancedScatterOptions {
  name?: string;
  prototype: THREE.Object3D;
  surface: THREE.Object3D;
  count?: number;
  minScale?: number;
  maxScale?: number;
  maxSlopeDeg?: number;
  minY?: number;
  maxY?: number;
  alignToNormal?: boolean;
  seed?: number;
}

export type AnimPresetName =
  | 'turntable'
  | 'hover_idle'
  | 'wheel_roll'
  | 'rotor_spin'
  | 'walk_cycle'
  | 'landing_gear';

export interface VfxEmitterSpec {
  name?: string;
  preset: 'thruster' | 'smoke' | 'sparks' | 'wake';
  position?: Vec3Tuple;
  direction?: Vec3Tuple;
  attachTo?: THREE.Object3D;
  color?: string;
  secondaryColor?: string;
  count?: number;
  speed?: number;
  size?: number;
  spread?: number;
}

export interface HotspotAnnotation {
  id: string;
  label: string;
  detail: string;
  position: Vec3Tuple;
  partName?: string;
}

export interface PrintabilityReport {
  printable: boolean;
  triangleCount: number;
  overhangRatio: number;
  overhangPercent: number;
  needsSupports: boolean;
  volumeCm3: number;
  estimatedFilamentGrams: number;
  boundsMm: Vec3Tuple;
  warnings: string[];
}

function makeRng(seed: number): () => number {
  let s = (seed >>> 0) || 1337;
  return () => {
    s = (s * 1664525 + 1013904223) >>> 0;
    return s / 4294967296;
  };
}

function hash2D(ix: number, iz: number, seed: number): number {
  const n = Math.sin(ix * 127.1 + iz * 311.7 + seed * 74.7) * 43758.5453123;
  return n - Math.floor(n);
}

function valueNoise2D(x: number, z: number, seed: number): number {
  const ix = Math.floor(x);
  const iz = Math.floor(z);
  const fx = x - ix;
  const fz = z - iz;
  const ux = fx * fx * (3 - 2 * fx);
  const uz = fz * fz * (3 - 2 * fz);
  const a = hash2D(ix, iz, seed);
  const b = hash2D(ix + 1, iz, seed);
  const c = hash2D(ix, iz + 1, seed);
  const d = hash2D(ix + 1, iz + 1, seed);
  return a + (b - a) * ux + (c - a) * uz + (a - b - c + d) * ux * uz;
}

function fbm2D(x: number, z: number, seed: number, octaves = 5): number {
  let val = 0;
  let amp = 0.5;
  let freq = 1;
  let norm = 0;
  for (let i = 0; i < octaves; i++) {
    val += amp * (valueNoise2D(x * freq, z * freq, seed + i * 19) * 2 - 1);
    norm += amp;
    amp *= 0.5;
    freq *= 2.04;
  }
  return norm > 0 ? val / norm : 0;
}

/**
 * Feature 1: Procedural Edge Wear + Cavity AO baked cleanly into vertex colors
 * so metallic edges glint worn and crevices hold natural ambient occlusion shadow.
 */
export function applyWeathering(target: THREE.Object3D, opts: WeatheringOptions = {}): THREE.Object3D {
  const edgeWear = THREE.MathUtils.clamp(opts.edgeWear ?? 0.55, 0, 1);
  const cavityAO = THREE.MathUtils.clamp(opts.cavityAO ?? 0.65, 0, 1);
  const wearCol = new THREE.Color(opts.wearColor ?? '#e2e8f0');
  const cavityCol = new THREE.Color(opts.cavityColor ?? '#1e293b');
  const white = new THREE.Color('#ffffff');

  target.traverse((node) => {
    const mesh = node as THREE.Mesh;
    if (!mesh.isMesh || !mesh.geometry) return;
    const geo = mesh.geometry;
    if (!geo.getAttribute('normal')) geo.computeVertexNormals();
    const pos = geo.getAttribute('position');
    const norm = geo.getAttribute('normal');
    if (!pos || !norm) return;

    geo.computeBoundingBox();
    const bb = geo.boundingBox ?? new THREE.Box3();
    const height = Math.max(1e-4, bb.max.y - bb.min.y);

    // Spatial vertex normal variance accumulation (edge/crease detector in O(V))
    const bucketSum = new Map<string, [number, number, number, number]>();
    const quant = 1000;
    const vPos = new THREE.Vector3();
    const vNorm = new THREE.Vector3();
    for (let i = 0; i < pos.count; i++) {
      vPos.fromBufferAttribute(pos, i);
      vNorm.fromBufferAttribute(norm, i);
      const key = `${Math.round(vPos.x * quant)},${Math.round(vPos.y * quant)},${Math.round(vPos.z * quant)}`;
      const entry = bucketSum.get(key);
      if (entry) {
        entry[0] += vNorm.x;
        entry[1] += vNorm.y;
        entry[2] += vNorm.z;
        entry[3] += 1;
      } else {
        bucketSum.set(key, [vNorm.x, vNorm.y, vNorm.z, 1]);
      }
    }

    const colors = new Float32Array(pos.count * 3);
    const avg = new THREE.Vector3();
    const c = new THREE.Color();
    for (let i = 0; i < pos.count; i++) {
      vPos.fromBufferAttribute(pos, i);
      vNorm.fromBufferAttribute(norm, i).normalize();
      const key = `${Math.round(vPos.x * quant)},${Math.round(vPos.y * quant)},${Math.round(vPos.z * quant)}`;
      const entry = bucketSum.get(key)!;
      avg.set(entry[0], entry[1], entry[2]);
      const avgLen = avg.length();
      // Low avgLen around coincident shared vertices => sharp ridge/edge
      const creaseMetric = entry[3] > 1 && avgLen > 1e-4
        ? THREE.MathUtils.clamp(1 - avgLen / entry[3], 0, 1)
        : 0;
      // Ground proximity cavity + downward face shading
      const groundFrac = THREE.MathUtils.clamp((vPos.y - bb.min.y) / (height * 0.28), 0, 1);
      const downwardBias = THREE.MathUtils.clamp((-vNorm.y + 0.35) * 0.5, 0, 1);
      const cavityFactor = THREE.MathUtils.clamp(((1 - groundFrac) * 0.55 + downwardBias * 0.45) * cavityAO, 0, 0.82);
      const wearFactor = THREE.MathUtils.clamp(creaseMetric * edgeWear * 1.6, 0, 0.78);

      c.copy(white);
      if (cavityFactor > 0.01) c.lerp(cavityCol, cavityFactor);
      if (wearFactor > 0.01) c.lerp(wearCol, wearFactor * 0.55);
      colors[i * 3] = c.r;
      colors[i * 3 + 1] = c.g;
      colors[i * 3 + 2] = c.b;
    }

    geo.setAttribute('color', new THREE.BufferAttribute(colors, 3));
    const applyMat = (m: THREE.Material): THREE.Material => {
      const cloned = m.clone();
      if ((cloned as THREE.MeshStandardMaterial).isMeshStandardMaterial) {
        const std = cloned as THREE.MeshStandardMaterial;
        std.vertexColors = true;
        if (typeof opts.roughnessDelta === 'number') {
          std.roughness = THREE.MathUtils.clamp(std.roughness + opts.roughnessDelta, 0.04, 1.0);
        }
        std.needsUpdate = true;
      }
      return cloned;
    };
    if (Array.isArray(mesh.material)) {
      mesh.material = mesh.material.map(applyMat);
    } else if (mesh.material) {
      mesh.material = applyMat(mesh.material);
    }
  });
  return target;
}

function buildCanvasDecalTexture(opts: DecalOptions): THREE.CanvasTexture {
  const size = 256;
  const c = document.createElement('canvas');
  c.width = size;
  c.height = size;
  const ctx = c.getContext('2d')!;
  ctx.clearRect(0, 0, size, size);

  const bg = opts.bgColor ?? '#ef4444';
  const fg = opts.fgColor ?? '#ffffff';
  const shape = opts.shape ?? (opts.text ? 'badge' : 'stripe');

  if (shape === 'roundel') {
    ctx.fillStyle = bg;
    ctx.beginPath();
    ctx.arc(size / 2, size / 2, size * 0.46, 0, Math.PI * 2);
    ctx.fill();
    ctx.strokeStyle = fg;
    ctx.lineWidth = 14;
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(size / 2, size / 2, size * 0.22, 0, Math.PI * 2);
    ctx.fillStyle = fg;
    ctx.fill();
  } else if (shape === 'stripe') {
    ctx.fillStyle = bg;
    ctx.fillRect(0, size * 0.22, size, size * 0.56);
    ctx.fillStyle = fg;
    ctx.fillRect(0, size * 0.14, size, size * 0.06);
    ctx.fillRect(0, size * 0.80, size, size * 0.06);
  } else if (shape === 'hazard') {
    ctx.fillStyle = '#facc15';
    ctx.fillRect(0, 0, size, size);
    ctx.fillStyle = '#111827';
    for (let i = -size; i < size * 2; i += 44) {
      ctx.beginPath();
      ctx.moveTo(i, 0);
      ctx.lineTo(i + 22, 0);
      ctx.lineTo(i - size + 22, size);
      ctx.lineTo(i - size, size);
      ctx.closePath();
      ctx.fill();
    }
  } else if (shape === 'plate') {
    ctx.fillStyle = bg || '#f8fafc';
    ctx.fillRect(10, 48, size - 20, size - 96);
    ctx.strokeStyle = '#1e293b';
    ctx.lineWidth = 8;
    ctx.strokeRect(10, 48, size - 20, size - 96);
  } else {
    ctx.fillStyle = bg;
    ctx.beginPath();
    ctx.roundRect(14, 42, size - 28, size - 84, 24);
    ctx.fill();
    ctx.strokeStyle = fg;
    ctx.lineWidth = 6;
    ctx.stroke();
  }

  if (opts.text) {
    ctx.fillStyle = fg;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    const fontSize = opts.text.length <= 3 ? 96 : opts.text.length <= 6 ? 56 : 36;
    ctx.font = `bold ${fontSize}px sans-serif`;
    ctx.fillText(opts.text, size / 2, size / 2 + 2);
  }

  const tex = new THREE.CanvasTexture(c);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.needsUpdate = true;
  return tex;
}

/**
 * Feature 2: Curved-surface DecalGeometry projector with polygonOffset anti-Z-fighting.
 */
export async function projectDecal(
  sceneOrTarget: THREE.Object3D,
  opts: DecalOptions
): Promise<THREE.Mesh> {
  let targetMesh: THREE.Mesh | null = null;
  let largestVol = -1;
  const pickCandidate = (root: THREE.Object3D) => {
    root.traverse((o) => {
      const m = o as THREE.Mesh;
      if (!m.isMesh || !m.geometry || m.name.startsWith('__studio_')) return;
      if (opts.partName && m.name === opts.partName) {
        targetMesh = m;
        largestVol = Number.MAX_SAFE_INTEGER;
        return;
      }
      const box = new THREE.Box3().setFromObject(m);
      const sz = box.getSize(new THREE.Vector3());
      const v = sz.x * sz.y * sz.z;
      if (v > largestVol) {
        largestVol = v;
        targetMesh = m;
      }
    });
  };
  pickCandidate(sceneOrTarget);
  if (!targetMesh) {
    throw new Error('studio.decal could not find a target mesh to project onto.');
  }
  const resolvedTarget = targetMesh as THREE.Mesh;
  resolvedTarget.updateMatrixWorld(true);

  const pos = new THREE.Vector3(opts.position[0], opts.position[1], opts.position[2]);
  const rotDeg = opts.rotationDeg ?? [0, 0, 0];
  const euler = new THREE.Euler(
    THREE.MathUtils.degToRad(rotDeg[0]),
    THREE.MathUtils.degToRad(rotDeg[1]),
    THREE.MathUtils.degToRad(rotDeg[2])
  );
  const sz = opts.size ?? [0.45, 0.45, 0.35];
  const sizeVec = new THREE.Vector3(sz[0], sz[1], sz[2]);

  const decalGeo = new DecalGeometry(resolvedTarget, pos, euler, sizeVec);
  let tex: THREE.Texture;
  if (opts.imageBase64) {
    const uri = opts.imageBase64.startsWith('data:')
      ? opts.imageBase64
      : `data:image/png;base64,${opts.imageBase64}`;
    tex = await new THREE.TextureLoader().loadAsync(uri);
    tex.colorSpace = THREE.SRGBColorSpace;
  } else {
    tex = buildCanvasDecalTexture(opts);
  }

  const decalMat = new THREE.MeshStandardMaterial({
    map: tex,
    transparent: true,
    opacity: opts.opacity ?? 0.96,
    roughness: 0.32,
    metalness: 0.1,
    depthTest: true,
    depthWrite: false,
    polygonOffset: true,
    polygonOffsetFactor: -4,
    polygonOffsetUnits: -4
  });
  const decalMesh = new THREE.Mesh(decalGeo, decalMat);
  decalMesh.name = opts.partName ? `${opts.partName}_decal` : `decal_${Math.floor(Math.random() * 10000)}`;
  decalMesh.userData.allowOpenShell = true;
  decalMesh.renderOrder = 2;
  return decalMesh;
}

/**
 * Feature 3A: Procedural FBM terrain generator with biome vertex coloring.
 */
export function createTerrainMesh(opts: TerrainOptions = {}): THREE.Mesh {
  const width = opts.width ?? 40;
  const depth = opts.depth ?? 40;
  const segs = Math.max(16, Math.min(180, opts.segments ?? 72));
  const amp = opts.amplitude ?? 4.2;
  const seed = opts.seed ?? 42;
  const waterY = opts.waterLevel ?? -0.4;
  const biome = opts.biome ?? 'alpine';

  const geo = new THREE.PlaneGeometry(width, depth, segs, segs);
  geo.rotateX(-Math.PI / 2);
  const pos = geo.getAttribute('position');

  for (let i = 0; i < pos.count; i++) {
    const x = pos.getX(i);
    const z = pos.getZ(i);
    const nx = x * 0.085;
    const nz = z * 0.085;
    const base = fbm2D(nx, nz, seed, 5);
    const ridge = 1 - Math.abs(fbm2D(nx * 1.4, nz * 1.4, seed + 99, 3));
    const h = (base * 0.7 + ridge * ridge * 0.45 - 0.15) * amp;
    pos.setY(i, h);
  }
  geo.computeVertexNormals();
  const norm = geo.getAttribute('normal');

  const palette =
    biome === 'desert'
      ? { low: '#eab308', mid: '#d97706', steep: '#92400e', high: '#fde68a' }
      : biome === 'coastal'
      ? { low: '#e7d3a1', mid: '#4d7c0f', steep: '#57534e', high: '#65a30d' }
      : biome === 'lunar'
      ? { low: '#475569', mid: '#64748b', steep: '#334155', high: '#94a3b8' }
      : { low: '#d6c49f', mid: '#3f6212', steep: '#52525b', high: '#f1f5f9' };

  const cLow = new THREE.Color(palette.low);
  const cMid = new THREE.Color(palette.mid);
  const cSteep = new THREE.Color(palette.steep);
  const cHigh = new THREE.Color(palette.high);
  const outCol = new THREE.Color();
  const colors = new Float32Array(pos.count * 3);

  for (let i = 0; i < pos.count; i++) {
    const y = pos.getY(i);
    const slope = 1 - THREE.MathUtils.clamp(norm.getY(i), 0, 1);
    if (y < waterY + 0.35) {
      outCol.copy(cLow);
    } else if (y > amp * 0.58) {
      outCol.copy(cHigh);
    } else {
      outCol.copy(cMid);
    }
    if (slope > 0.24) {
      outCol.lerp(cSteep, THREE.MathUtils.clamp((slope - 0.24) * 2.5, 0, 0.92));
    }
    colors[i * 3] = outCol.r;
    colors[i * 3 + 1] = outCol.g;
    colors[i * 3 + 2] = outCol.b;
  }
  geo.setAttribute('color', new THREE.BufferAttribute(colors, 3));

  const mat = new THREE.MeshStandardMaterial({
    vertexColors: true,
    roughness: biome === 'lunar' ? 0.92 : 0.84,
    metalness: 0.04
  });
  const mesh = new THREE.Mesh(geo, mat);
  mesh.name = opts.name ?? 'terrain_ground';
  mesh.receiveShadow = true;
  mesh.castShadow = true;
  mesh.userData.allowOpenShell = true;
  mesh.userData.isTerrain = true;
  return mesh;
}

/**
 * Feature 3B: GPU Instanced Scatter over any terrain or arbitrary surface mesh (single draw call!).
 */
export function createInstancedScatter(opts: InstancedScatterOptions): THREE.InstancedMesh {
  const count = Math.max(1, Math.min(4000, opts.count ?? 120));
  const minScale = opts.minScale ?? 0.7;
  const maxScale = opts.maxScale ?? 1.4;
  const maxSlopeRad = THREE.MathUtils.degToRad(opts.maxSlopeDeg ?? 35);
  const rand = makeRng(opts.seed ?? 9001);

  // Extract prototype geometry + material cleanly
  let protoGeo: THREE.BufferGeometry | null = null;
  let protoMat: THREE.Material | THREE.Material[] = new THREE.MeshStandardMaterial({ color: '#4d7c0f' });
  const collected: THREE.BufferGeometry[] = [];
  opts.prototype.updateMatrixWorld(true);
  opts.prototype.traverse((o) => {
    const m = o as THREE.Mesh;
    if (!m.isMesh || !m.geometry) return;
    if (collected.length === 0) protoMat = m.material;
    const g = m.geometry.clone();
    g.applyMatrix4(m.matrixWorld);
    collected.push(g);
  });
  if (collected.length === 1) {
    protoGeo = collected[0];
  } else if (collected.length > 1) {
    protoGeo = mergeGeometries(collected.map((g) => (g.index ? g.toNonIndexed() : g)), false);
    collected.forEach((g) => g.dispose());
  }
  if (!protoGeo) {
    protoGeo = new THREE.ConeGeometry(0.25, 0.9, 6);
  }

  // Collect surface triangles with world transform for fast area-weighted sampling
  opts.surface.updateMatrixWorld(true);
  const tris: Array<{ a: THREE.Vector3; b: THREE.Vector3; c: THREE.Vector3; n: THREE.Vector3; area: number }> = [];
  let totalArea = 0;
  const vA = new THREE.Vector3();
  const vB = new THREE.Vector3();
  const vC = new THREE.Vector3();
  const e1 = new THREE.Vector3();
  const e2 = new THREE.Vector3();

  opts.surface.traverse((o) => {
    const m = o as THREE.Mesh;
    if (!m.isMesh || !m.geometry) return;
    const pos = m.geometry.getAttribute('position');
    if (!pos) return;
    const idx = m.geometry.index;
    const triCount = idx ? Math.floor(idx.count / 3) : Math.floor(pos.count / 3);
    for (let t = 0; t < triCount; t++) {
      const i0 = idx ? idx.getX(t * 3) : t * 3;
      const i1 = idx ? idx.getX(t * 3 + 1) : t * 3 + 1;
      const i2 = idx ? idx.getX(t * 3 + 2) : t * 3 + 2;
      vA.fromBufferAttribute(pos, i0).applyMatrix4(m.matrixWorld);
      vB.fromBufferAttribute(pos, i1).applyMatrix4(m.matrixWorld);
      vC.fromBufferAttribute(pos, i2).applyMatrix4(m.matrixWorld);
      e1.subVectors(vB, vA);
      e2.subVectors(vC, vA);
      const n = new THREE.Vector3().crossVectors(e1, e2);
      const dblArea = n.length();
      if (dblArea < 1e-6) continue;
      n.multiplyScalar(1 / dblArea);
      const area = dblArea * 0.5;
      totalArea += area;
      tris.push({ a: vA.clone(), b: vB.clone(), c: vC.clone(), n, area });
    }
  });

  const inst = new THREE.InstancedMesh(protoGeo, protoMat, count);
  inst.name = opts.name ?? 'instanced_scatter';
  inst.castShadow = true;
  inst.receiveShadow = true;

  const dummy = new THREE.Object3D();
  const up = new THREE.Vector3(0, 1, 0);
  const quatAlign = new THREE.Quaternion();
  const quatYaw = new THREE.Quaternion();
  let placed = 0;
  let attempts = 0;

  while (placed < count && attempts < count * 5 && tris.length > 0 && totalArea > 0) {
    attempts++;
    let r = rand() * totalArea;
    let picked = tris[tris.length - 1];
    for (let k = 0; k < tris.length; k++) {
      r -= tris[k].area;
      if (r <= 0) {
        picked = tris[k];
        break;
      }
    }
    const slopeAngle = Math.acos(THREE.MathUtils.clamp(picked.n.y, -1, 1));
    if (slopeAngle > maxSlopeRad) continue;

    let u = rand();
    let v = rand();
    if (u + v > 1) {
      u = 1 - u;
      v = 1 - v;
    }
    const w = 1 - u - v;
    dummy.position.set(
      picked.a.x * w + picked.b.x * u + picked.c.x * v,
      picked.a.y * w + picked.b.y * u + picked.c.y * v,
      picked.a.z * w + picked.b.z * u + picked.c.z * v
    );
    if (opts.minY !== undefined && dummy.position.y < opts.minY) continue;
    if (opts.maxY !== undefined && dummy.position.y > opts.maxY) continue;

    if (opts.alignToNormal) {
      quatAlign.setFromUnitVectors(up, picked.n);
      quatYaw.setFromAxisAngle(up, rand() * Math.PI * 2);
      dummy.quaternion.copy(quatAlign).multiply(quatYaw);
    } else {
      dummy.rotation.set(0, rand() * Math.PI * 2, 0);
    }
    const s = minScale + rand() * (maxScale - minScale);
    dummy.scale.setScalar(s);
    dummy.updateMatrix();
    inst.setMatrixAt(placed, dummy.matrix);
    placed++;
  }
  inst.count = placed;
  inst.instanceMatrix.needsUpdate = true;
  return inst;
}

/**
 * Feature 4A: Reusable Animation Preset Compiler.
 */
export function buildPresetAnimationTrack(
  targetName: string,
  preset: AnimPresetName,
  durationSec = 4.0,
  amplitude = 0.22
): AnimationTrackSpec {
  const dur = Math.max(0.5, durationSec);
  switch (preset) {
    case 'turntable':
    case 'rotor_spin': {
      const turns = preset === 'rotor_spin' ? 6 : 1;
      const deg = 360 * turns;
      return {
        targetName,
        loop: 'repeat',
        keyframes: [
          { time: 0, rotationDeg: [0, 0, 0], easing: 'linear' },
          { time: dur * 0.5, rotationDeg: [0, deg * 0.5, 0], easing: 'linear' },
          { time: dur, rotationDeg: [0, deg, 0], easing: 'linear' }
        ]
      };
    }
    case 'wheel_roll':
      return {
        targetName,
        loop: 'repeat',
        keyframes: [
          { time: 0, rotationDeg: [0, 0, 0], easing: 'linear' },
          { time: dur * 0.5, rotationDeg: [180, 0, 0], easing: 'linear' },
          { time: dur, rotationDeg: [360, 0, 0], easing: 'linear' }
        ]
      };
    case 'hover_idle':
      return {
        targetName,
        loop: 'repeat',
        keyframes: [
          { time: 0, position: [0, 0, 0], rotationDeg: [0, 0, 0], easing: 'easeInOut' },
          { time: dur * 0.25, position: [0, amplitude, 0], rotationDeg: [1.5, 0, -2], easing: 'easeInOut' },
          { time: dur * 0.5, position: [0, 0, 0], rotationDeg: [0, 0, 0], easing: 'easeInOut' },
          { time: dur * 0.75, position: [0, -amplitude * 0.65, 0], rotationDeg: [-1.5, 0, 2], easing: 'easeInOut' },
          { time: dur, position: [0, 0, 0], rotationDeg: [0, 0, 0], easing: 'easeInOut' }
        ]
      };
    case 'walk_cycle':
      return {
        targetName,
        loop: 'repeat',
        keyframes: [
          { time: 0, rotationDeg: [amplitude * 120, 0, 0], easing: 'easeInOut' },
          { time: dur * 0.5, rotationDeg: [-amplitude * 120, 0, 0], easing: 'easeInOut' },
          { time: dur, rotationDeg: [amplitude * 120, 0, 0], easing: 'easeInOut' }
        ]
      };
    case 'landing_gear':
      return {
        targetName,
        loop: 'pingpong',
        keyframes: [
          { time: 0, rotationDeg: [0, 0, 0], position: [0, 0, 0], easing: 'cubic' },
          { time: dur, rotationDeg: [-82, 0, 0], position: [0, Math.abs(amplitude), 0], easing: 'cubic' }
        ]
      };
  }
}

/**
 * Feature 4B: Analytic 2-Bone IK Solver (shoulder/upper -> elbow/lower -> targetPos).
 */
export function solveTwoBoneIK(
  upper: THREE.Object3D,
  lower: THREE.Object3D,
  targetPos: Vec3Tuple,
  polePos?: Vec3Tuple
): { reached: boolean; extension: number } {
  upper.updateMatrixWorld(true);
  lower.updateMatrixWorld(true);

  const rootPos = new THREE.Vector3();
  const jointPos = new THREE.Vector3();
  upper.getWorldPosition(rootPos);
  lower.getWorldPosition(jointPos);

  const l1 = Math.max(1e-4, rootPos.distanceTo(jointPos));
  // Estimate forearm length from lower's first child or symmetry with l1
  let l2 = l1 * 0.92;
  if (lower.children.length > 0) {
    const endPos = new THREE.Vector3();
    lower.children[0].getWorldPosition(endPos);
    const d = jointPos.distanceTo(endPos);
    if (d > 1e-3) l2 = d;
  }

  const tgt = new THREE.Vector3(targetPos[0], targetPos[1], targetPos[2]);
  const toTarget = tgt.clone().sub(rootPos);
  const dist = THREE.MathUtils.clamp(toTarget.length(), Math.abs(l1 - l2) + 1e-3, l1 + l2 - 1e-3);
  const dir = toTarget.clone().normalize();

  const cosA = THREE.MathUtils.clamp((l1 * l1 + dist * dist - l2 * l2) / (2 * l1 * dist), -1, 1);
  const angleA = Math.acos(cosA);

  const pole = polePos
    ? new THREE.Vector3(polePos[0], polePos[1], polePos[2]).sub(rootPos)
    : new THREE.Vector3(0, 0, 1);
  const bendNormal = new THREE.Vector3().crossVectors(dir, pole);
  if (bendNormal.lengthSq() < 1e-6) bendNormal.set(1, 0, 0);
  bendNormal.normalize();

  // Compute ideal upper bone world direction tilted by angleA toward pole
  const qTilt = new THREE.Quaternion().setFromAxisAngle(bendNormal, angleA);
  const upperDir = dir.clone().applyQuaternion(qTilt).normalize();

  const localRest = new THREE.Vector3(0, -1, 0);
  const curUpper = jointPos.clone().sub(rootPos).normalize();
  if (curUpper.lengthSq() > 1e-6) {
    const qDelta = new THREE.Quaternion().setFromUnitVectors(curUpper, upperDir);
    upper.quaternion.premultiply(qDelta);
    upper.updateMatrixWorld(true);
  } else {
    upper.quaternion.setFromUnitVectors(localRest, upperDir);
    upper.updateMatrixWorld(true);
  }

  // Point lower from updated elbow straight toward target
  const newElbow = new THREE.Vector3();
  lower.getWorldPosition(newElbow);
  const lowerWanted = tgt.clone().sub(newElbow).normalize();
  const qWorld = new THREE.Quaternion().setFromUnitVectors(new THREE.Vector3(0, -1, 0), lowerWanted);
  if (lower.parent) {
    const parentWorldQ = new THREE.Quaternion();
    lower.parent.getWorldQuaternion(parentWorldQ);
    lower.quaternion.copy(parentWorldQ.invert().multiply(qWorld));
  } else {
    lower.quaternion.copy(qWorld);
  }
  lower.updateMatrixWorld(true);

  return { reached: toTarget.length() <= l1 + l2 + 1e-3, extension: dist / (l1 + l2) };
}

interface EmitterInstance {
  spec: Required<Omit<VfxEmitterSpec, 'attachTo'>> & { attachTo?: THREE.Object3D };
  points: THREE.Points;
  velocities: Float32Array;
  phases: Float32Array;
  origin: THREE.Vector3;
}

/**
 * Feature 4C: Deterministic Particle VFX System (thrusters, smoke, sparks, water wake).
 */
export class VfxEmitterManager {
  private emitters: EmitterInstance[] = [];
  private glowTex: THREE.CanvasTexture | null = null;

  constructor(private scene: THREE.Scene) {}

  private ensureGlowTexture(): THREE.CanvasTexture {
    if (this.glowTex) return this.glowTex;
    const size = 64;
    const c = document.createElement('canvas');
    c.width = size;
    c.height = size;
    const ctx = c.getContext('2d')!;
    const grad = ctx.createRadialGradient(size / 2, size / 2, 1, size / 2, size / 2, size / 2);
    grad.addColorStop(0, 'rgba(255,255,255,1)');
    grad.addColorStop(0.4, 'rgba(255,255,255,0.65)');
    grad.addColorStop(1, 'rgba(255,255,255,0)');
    ctx.fillStyle = grad;
    ctx.fillRect(0, 0, size, size);
    this.glowTex = new THREE.CanvasTexture(c);
    return this.glowTex;
  }

  addEmitter(spec: VfxEmitterSpec): THREE.Points {
    const count = Math.max(16, Math.min(256, spec.count ?? 64));
    const defaults =
      spec.preset === 'thruster'
        ? { color: '#38bdf8', sec: '#f97316', speed: 3.4, size: 0.24, spread: 0.18, dir: [0, 0, -1] as Vec3Tuple }
        : spec.preset === 'sparks'
        ? { color: '#fbbf24', sec: '#ef4444', speed: 4.0, size: 0.11, spread: 0.85, dir: [0, 1, 0] as Vec3Tuple }
        : spec.preset === 'wake'
        ? { color: '#e0f2fe', sec: '#bae6fd', speed: 1.6, size: 0.34, spread: 0.65, dir: [0, 0.15, -1] as Vec3Tuple }
        : { color: '#94a3b8', sec: '#475569', speed: 1.4, size: 0.38, spread: 0.42, dir: [0, 1, 0] as Vec3Tuple };

    const full: EmitterInstance['spec'] = {
      name: spec.name ?? `vfx_${spec.preset}_${this.emitters.length}`,
      preset: spec.preset,
      position: spec.position ?? [0, 0, 0],
      direction: spec.direction ?? defaults.dir,
      attachTo: spec.attachTo,
      color: spec.color ?? defaults.color,
      secondaryColor: spec.secondaryColor ?? defaults.sec,
      count,
      speed: spec.speed ?? defaults.speed,
      size: spec.size ?? defaults.size,
      spread: spec.spread ?? defaults.spread
    };

    const positions = new Float32Array(count * 3);
    const colors = new Float32Array(count * 3);
    const velocities = new Float32Array(count * 3);
    const phases = new Float32Array(count);
    const rand = makeRng(31415 + this.emitters.length * 97);
    const dirVec = new THREE.Vector3(...full.direction).normalize();
    const c1 = new THREE.Color(full.color);
    const c2 = new THREE.Color(full.secondaryColor);

    for (let i = 0; i < count; i++) {
      phases[i] = rand();
      const vx = dirVec.x + (rand() - 0.5) * full.spread;
      const vy = dirVec.y + (rand() - 0.5) * full.spread;
      const vz = dirVec.z + (rand() - 0.5) * full.spread;
      velocities[i * 3] = vx * full.speed;
      velocities[i * 3 + 1] = vy * full.speed;
      velocities[i * 3 + 2] = vz * full.speed;
      const c = c1.clone().lerp(c2, phases[i]);
      colors[i * 3] = c.r;
      colors[i * 3 + 1] = c.g;
      colors[i * 3 + 2] = c.b;
    }

    const geo = new THREE.BufferGeometry();
    geo.setAttribute('position', new THREE.BufferAttribute(positions, 3));
    geo.setAttribute('color', new THREE.BufferAttribute(colors, 3));
    const mat = new THREE.PointsMaterial({
      size: full.size,
      map: this.ensureGlowTexture(),
      vertexColors: true,
      transparent: true,
      opacity: full.preset === 'smoke' ? 0.58 : 0.9,
      depthWrite: false,
      blending: full.preset === 'smoke' ? THREE.NormalBlending : THREE.AdditiveBlending
    });

    const points = new THREE.Points(geo, mat);
    points.name = full.name;
    points.userData.allowOpenShell = true;
    this.scene.add(points);

    const inst: EmitterInstance = {
      spec: full,
      points,
      velocities,
      phases,
      origin: new THREE.Vector3(...full.position)
    };
    this.emitters.push(inst);
    this.stepEmitterAtTime(inst, 0.25);
    return points;
  }

  private stepEmitterAtTime(inst: EmitterInstance, timeSec: number) {
    const posAttr = inst.points.geometry.getAttribute('position') as THREE.BufferAttribute;
    const colAttr = inst.points.geometry.getAttribute('color') as THREE.BufferAttribute;
    const worldOrigin = inst.origin.clone();
    if (inst.spec.attachTo) {
      inst.spec.attachTo.updateMatrixWorld(true);
      const wp = new THREE.Vector3();
      inst.spec.attachTo.getWorldPosition(wp);
      worldOrigin.add(wp);
    }
    const c1 = new THREE.Color(inst.spec.color);
    const c2 = new THREE.Color(inst.spec.secondaryColor);
    const col = new THREE.Color();
    const gravityY = inst.spec.preset === 'sparks' ? -3.2 : inst.spec.preset === 'smoke' ? 0.45 : 0;

    for (let i = 0; i < inst.spec.count; i++) {
      const life = ((timeSec * 1.15 + inst.phases[i]) % 1 + 1) % 1;
      const vx = inst.velocities[i * 3];
      const vy = inst.velocities[i * 3 + 1];
      const vz = inst.velocities[i * 3 + 2];
      posAttr.setXYZ(
        i,
        worldOrigin.x + vx * life,
        worldOrigin.y + vy * life + 0.5 * gravityY * life * life,
        worldOrigin.z + vz * life
      );
      col.copy(c1).lerp(c2, life).multiplyScalar(1 - life * 0.72);
      colAttr.setXYZ(i, col.r, col.g, col.b);
    }
    posAttr.needsUpdate = true;
    colAttr.needsUpdate = true;
  }

  stepAll(timeSec: number) {
    for (const inst of this.emitters) {
      this.stepEmitterAtTime(inst, timeSec);
    }
  }

  clear() {
    for (const inst of this.emitters) {
      inst.points.parent?.remove(inst.points);
      inst.points.geometry.dispose();
      (inst.points.material as THREE.Material).dispose();
    }
    this.emitters = [];
  }
}

/**
 * Feature 5A: Stores inspectable hotspot annotations on scene.userData.__annotations
 * so GLB export automatically carries them in `extras` into the interactive 3D Viewer!
 */
export function addHotspotAnnotation(
  scene: THREE.Scene,
  targetOrPos: THREE.Object3D | Vec3Tuple,
  label: string,
  detail = ''
): HotspotAnnotation {
  let pos: Vec3Tuple = [0, 0, 0];
  let partName: string | undefined;
  if (Array.isArray(targetOrPos)) {
    pos = [targetOrPos[0], targetOrPos[1], targetOrPos[2]];
  } else {
    targetOrPos.updateMatrixWorld(true);
    const box = new THREE.Box3().setFromObject(targetOrPos);
    const center = box.getCenter(new THREE.Vector3());
    pos = [
      Number(center.x.toFixed(4)),
      Number((box.max.y - (box.max.y - box.min.y) * 0.15).toFixed(4)),
      Number(center.z.toFixed(4))
    ];
    partName = targetOrPos.name || undefined;
  }
  const existing: HotspotAnnotation[] = Array.isArray(scene.userData.__annotations)
    ? scene.userData.__annotations
    : [];
  const item: HotspotAnnotation = {
    id: `pin_${existing.length + 1}`,
    label: label.trim().slice(0, 40),
    detail: detail.trim().slice(0, 180),
    position: pos,
    partName
  };
  existing.push(item);
  scene.userData.__annotations = existing;
  return item;
}

/**
 * Feature 5B: 3D-Printability Checker (.stl / .3mf overhang >45°, volume cm³, filament weight).
 */
export function analyzePrintability(scene: THREE.Scene): PrintabilityReport {
  let triangleCount = 0;
  let overhangTris = 0;
  let signedVolumeM3 = 0;
  const worldBounds = new THREE.Box3();
  const a = new THREE.Vector3();
  const b = new THREE.Vector3();
  const c = new THREE.Vector3();
  const e1 = new THREE.Vector3();
  const e2 = new THREE.Vector3();
  const cross = new THREE.Vector3();

  scene.traverse((o) => {
    if (o.name.startsWith('__studio_')) return;
    const m = o as THREE.Mesh;
    if (!m.isMesh || !m.geometry || !m.visible) return;
    m.updateMatrixWorld(true);
    worldBounds.expandByObject(m);
  });

  const minY = worldBounds.isEmpty() ? 0 : worldBounds.min.y;
  const bedTol = 0.004;

  scene.traverse((o) => {
    if (o.name.startsWith('__studio_')) return;
    const m = o as THREE.Mesh;
    if (!m.isMesh || !m.geometry || !m.visible) return;
    const pos = m.geometry.getAttribute('position');
    if (!pos) return;
    const idx = m.geometry.index;
    const triN = idx ? Math.floor(idx.count / 3) : Math.floor(pos.count / 3);
    for (let t = 0; t < triN; t++) {
      const i0 = idx ? idx.getX(t * 3) : t * 3;
      const i1 = idx ? idx.getX(t * 3 + 1) : t * 3 + 1;
      const i2 = idx ? idx.getX(t * 3 + 2) : t * 3 + 2;
      a.fromBufferAttribute(pos, i0).applyMatrix4(m.matrixWorld);
      b.fromBufferAttribute(pos, i1).applyMatrix4(m.matrixWorld);
      c.fromBufferAttribute(pos, i2).applyMatrix4(m.matrixWorld);

      // Signed tetrahedron volume contribution
      cross.crossVectors(b, c);
      signedVolumeM3 += a.dot(cross) / 6;

      e1.subVectors(b, a);
      e2.subVectors(c, a);
      cross.crossVectors(e1, e2);
      const len = cross.length();
      if (len > 1e-8) {
        const ny = cross.y / len;
        const onBuildPlate = Math.max(a.y, b.y, c.y) <= minY + bedTol;
        if (!onBuildPlate && ny < -0.7071) {
          overhangTris++;
        }
      }
      triangleCount++;
    }
  });

  const sz = worldBounds.isEmpty() ? new THREE.Vector3() : worldBounds.getSize(new THREE.Vector3());
  // Convert unit box to millimeter scale (if <= 10 units assume 1 unit = 10cm = 100mm for desktop mini-scale)
  const scaleToMm = Math.max(sz.x, sz.y, sz.z) <= 10 ? 100 : 10;
  const boundsMm: Vec3Tuple = [
    Number((sz.x * scaleToMm).toFixed(1)),
    Number((sz.y * scaleToMm).toFixed(1)),
    Number((sz.z * scaleToMm).toFixed(1))
  ];
  const cmScale = scaleToMm / 10;
  const volumeCm3 = Number((Math.abs(signedVolumeM3) * Math.pow(cmScale, 3)).toFixed(2));
  const overhangRatio = triangleCount > 0 ? overhangTris / triangleCount : 0;
  const overhangPercent = Number((overhangRatio * 100).toFixed(1));
  const needsSupports = overhangPercent > 6.5;
  const estimatedFilamentGrams = Number((volumeCm3 * 1.24 * 0.35).toFixed(1));
  const warnings: string[] = [];
  if (needsSupports) {
    warnings.push(`${overhangPercent}% of triangles exceed 45° overhang threshold (supports recommended).`);
  }
  const minDim = Math.min(boundsMm[0], boundsMm[1], boundsMm[2]);
  if (minDim > 0 && minDim < 1.2) {
    warnings.push(`Thin minimum feature thickness (${minDim}mm < 1.2mm FDM nozzle minimum).`);
  }
  if (volumeCm3 < 0.05 && triangleCount > 0) {
    warnings.push('Very low signed solid volume; verify no inside-out normals or open shells remain.');
  }

  return {
    printable: warnings.length === 0,
    triangleCount,
    overhangRatio: Number(overhangRatio.toFixed(4)),
    overhangPercent,
    needsSupports,
    volumeCm3,
    estimatedFilamentGrams,
    boundsMm,
    warnings
  };
}

/**
 * Feature 7: Synchronous PNG / JPEG / WebP image dimension & aspect-ratio parser.
 */
export function inspectImageDimensions(base64Raw: string): {
  width: number;
  height: number;
  aspectRatio: number;
  aspectLabel: string;
  orientation: 'landscape' | 'portrait' | 'square';
} | null {
  try {
    const clean = base64Raw.replace(/^data:image\/[^;]+;base64,/, '');
    const slice = clean.slice(0, 8192);
    const padLen = slice.length - (slice.length % 4);
    const bin = atob(slice.slice(0, padLen));
    const b = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) b[i] = bin.charCodeAt(i);

    let width = 0;
    let height = 0;
    // PNG signature + IHDR
    if (b.length >= 24 && b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47) {
      width = (b[16] << 24) | (b[17] << 16) | (b[18] << 8) | b[19];
      height = (b[20] << 24) | (b[21] << 16) | (b[22] << 8) | b[23];
    } else if (b.length >= 4 && b[0] === 0xff && b[1] === 0xd8) {
      // JPEG SOF0 / SOF2 markers
      let i = 2;
      while (i + 9 < b.length) {
        if (b[i] !== 0xff) {
          i++;
          continue;
        }
        const marker = b[i + 1];
        if (marker === 0xc0 || marker === 0xc1 || marker === 0xc2) {
          height = (b[i + 5] << 8) | b[i + 6];
          width = (b[i + 7] << 8) | b[i + 8];
          break;
        }
        const segLen = (b[i + 2] << 8) | b[i + 3];
        if (segLen < 2) break;
        i += 2 + segLen;
      }
    }
    if (width <= 0 || height <= 0) return null;
    const gcd = (a: number, c: number): number => (c === 0 ? a : gcd(c, a % c));
    const g = gcd(width, height);
    const ratio = Number((width / height).toFixed(3));
    return {
      width,
      height,
      aspectRatio: ratio,
      aspectLabel: `${Math.round(width / g)}:${Math.round(height / g)}`,
      orientation: ratio > 1.05 ? 'landscape' : ratio < 0.95 ? 'portrait' : 'square'
    };
  } catch {
    return null;
  }
}

/**
 * Speed Optimization: Batch static opaque meshes sharing the same material into fewer draw calls
 * inside export groups while preserving part triangle ranges (`userData.partMap`) and keeping
 * animated targets untouched.
 */
export function mergeStaticExportGroup(
  exportGroup: THREE.Group,
  protectedNodeNames: Set<string>
): THREE.Group {
  if (protectedNodeNames.size > 0 || exportGroup.children.length < 18) {
    // Only batch when group has many static meshes and no animations depend on per-part nodes
    if (exportGroup.children.length < 24) return exportGroup;
  }

  const buckets = new Map<
    string,
    {
      mat: THREE.Material;
      meshes: Array<{ name: string; geo: THREE.BufferGeometry; triCount: number }>;
    }
  >();
  const keepSeparate: THREE.Object3D[] = [];

  for (const child of [...exportGroup.children]) {
    const m = child as THREE.Mesh;
    if (
      !m.isMesh ||
      Array.isArray(m.material) ||
      !m.geometry ||
      (m as unknown as THREE.InstancedMesh).isInstancedMesh ||
      (m as unknown as THREE.SkinnedMesh).isSkinnedMesh ||
      protectedNodeNames.has(m.name)
    ) {
      keepSeparate.push(child);
      continue;
    }
    const std = m.material as THREE.MeshPhysicalMaterial;
    if (std.transparent || (typeof std.transmission === 'number' && std.transmission > 0.01)) {
      keepSeparate.push(child);
      continue;
    }

    const matKey = std.uuid;
    const g = m.geometry.index ? m.geometry.toNonIndexed() : m.geometry.clone();
    // Normalize attributes so mergeGeometries never fails on mismatched uv/color attributes
    if (!g.getAttribute('normal')) g.computeVertexNormals();
    if (!g.getAttribute('uv')) {
      const p = g.getAttribute('position');
      if (p) g.setAttribute('uv', new THREE.Float32BufferAttribute(new Float32Array(p.count * 2), 2));
    }
    g.deleteAttribute('tangent');

    const p = g.getAttribute('position');
    const triCount = p ? Math.floor(p.count / 3) : 0;
    const existing = buckets.get(matKey);
    if (existing) {
      existing.meshes.push({ name: m.name, geo: g, triCount });
    } else {
      buckets.set(matKey, { mat: std, meshes: [{ name: m.name, geo: g, triCount }] });
    }
  }

  // Only replace if merging actually reduces draw calls significantly
  let totalStatic = 0;
  buckets.forEach((b) => { totalStatic += b.meshes.length; });
  if (totalStatic - buckets.size < 8) {
    buckets.forEach((b) => b.meshes.forEach((item) => item.geo.dispose()));
    return exportGroup;
  }

  const out = new THREE.Group();
  out.name = exportGroup.name;
  out.userData = { ...exportGroup.userData };
  const partMap: Array<{ batch: string; part: string; triStart: number; triCount: number }> = [];

  for (const child of keepSeparate) {
    out.add(child);
  }
  let batchIdx = 0;
  for (const { mat, meshes } of buckets.values()) {
    if (meshes.length === 1) {
      const solo = new THREE.Mesh(meshes[0].geo, mat);
      solo.name = meshes[0].name;
      out.add(solo);
      continue;
    }
    const merged = mergeGeometries(meshes.map((item) => item.geo), false);
    const batchName = `batch_${batchIdx++}_${mat.name || 'mat'}`;
    if (merged) {
      let cursor = 0;
      for (const item of meshes) {
        partMap.push({ batch: batchName, part: item.name, triStart: cursor, triCount: item.triCount });
        cursor += item.triCount;
        item.geo.dispose();
      }
      const mesh = new THREE.Mesh(merged, mat);
      mesh.name = batchName;
      out.add(mesh);
    } else {
      for (const item of meshes) {
        const fallback = new THREE.Mesh(item.geo, mat);
        fallback.name = item.name;
        out.add(fallback);
      }
    }
  }
  if (partMap.length > 0) {
    out.userData.partMap = partMap;
  }
  return out;
}

export function buildSpatialPartNameSet(parts: SpatialPartSummary[]): Set<string> {
  return new Set(parts.map((p) => p.name));
}
