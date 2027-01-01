import * as THREE from 'three';
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js';
import { RGBELoader } from 'three/examples/jsm/loaders/RGBELoader.js';
import { EXRLoader } from 'three/examples/jsm/loaders/EXRLoader.js';
import { Sky } from 'three/examples/jsm/objects/Sky.js';
import { Reflector } from 'three/examples/jsm/objects/Reflector.js';
import { CSM } from 'three/examples/jsm/csm/CSM.js';
import {
  BloomEffect,
  EffectComposer,
  EffectPass,
  RenderPass,
  SMAAEffect,
  ToneMappingEffect,
  ToneMappingMode
} from 'postprocessing';
import { N8AOPostPass } from 'n8ao';
import { SSRPass } from 'three/examples/jsm/postprocessing/SSRPass.js';
import { BokehPass } from 'three/examples/jsm/postprocessing/BokehPass.js';
import { EffectComposer as ThreeEffectComposer } from 'three/examples/jsm/postprocessing/EffectComposer.js';
import { RenderPass as ThreeRenderPass } from 'three/examples/jsm/postprocessing/RenderPass.js';
import { OutputPass } from 'three/examples/jsm/postprocessing/OutputPass.js';
import type { EnvironmentSpec, MaterialSpec, PolyTarget, StudioCapabilities } from '../types/studio';

let activeMaterialPolyTarget: PolyTarget = 'high_poly';

export function setActiveMaterialPolyTarget(target: PolyTarget = 'high_poly') {
  activeMaterialPolyTarget = target;
}

export function getActiveMaterialPolyTarget(): PolyTarget {
  return activeMaterialPolyTarget;
}

export function getActiveSegmentScale(): number {
  switch (activeMaterialPolyTarget) {
    case 'low_poly':
      return 0.48;
    case 'game_optimized':
      return 0.72;
    case 'high_poly':
    default:
      return 1.0;
  }
}

interface ProcTextureMaps {
  map?: THREE.CanvasTexture;
  normalMap?: THREE.CanvasTexture;
  roughnessMap?: THREE.CanvasTexture;
  bumpMap?: THREE.CanvasTexture;
  byteSize?: number;
}

const PROC_TEX_LRU_CAP = 32;
const MAX_PROC_TEX_BYTES = 48 * 1024 * 1024;
const procTextureCache = new Map<string, ProcTextureMaps>();
let procTextureCacheBytes = 0;

function estimateMapBytes(entry: ProcTextureMaps): number {
  let bytes = 0;
  for (const tex of [entry.map, entry.normalMap, entry.roughnessMap, entry.bumpMap]) {
    const img = tex?.image as { width?: number; height?: number } | undefined;
    if (img?.width && img?.height) {
      bytes += img.width * img.height * 4;
    }
  }
  return bytes || 262144;
}

function cacheProcTextures(key: string, val: ProcTextureMaps) {
  if (procTextureCache.has(key)) {
    const prev = procTextureCache.get(key);
    procTextureCacheBytes -= prev?.byteSize ?? 0;
    procTextureCache.delete(key);
  }
  const sz = estimateMapBytes(val);
  val.byteSize = sz;
  procTextureCache.set(key, val);
  procTextureCacheBytes += sz;
  while (procTextureCache.size > PROC_TEX_LRU_CAP || procTextureCacheBytes > MAX_PROC_TEX_BYTES) {
    const oldestKey = procTextureCache.keys().next().value;
    if (oldestKey === undefined) break;
    const old = procTextureCache.get(oldestKey);
    old?.map?.dispose();
    old?.bumpMap?.dispose();
    old?.normalMap?.dispose();
    old?.roughnessMap?.dispose();
    procTextureCacheBytes = Math.max(0, procTextureCacheBytes - (old?.byteSize ?? 0));
    procTextureCache.delete(oldestKey);
  }
}

export function generateSeamlessFloorTex(): THREE.CanvasTexture {
  const size = 512;
  const c = document.createElement('canvas');
  c.width = size;
  c.height = size;
  const ctx = c.getContext('2d')!;
  const grad = ctx.createRadialGradient(size * 0.5, size * 0.5, 16, size * 0.5, size * 0.5, size * 0.5);
  grad.addColorStop(0, 'rgba(0, 0, 0, 0.72)');
  grad.addColorStop(0.55, 'rgba(0, 0, 0, 0.36)');
  grad.addColorStop(0.85, 'rgba(0, 0, 0, 0.08)');
  grad.addColorStop(1, 'rgba(0, 0, 0, 0)');
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, size, size);
  const t = new THREE.CanvasTexture(c);
  t.colorSpace = THREE.SRGBColorSpace;
  return t;
}

function generateProceduralMaps(
  kind: NonNullable<MaterialSpec['proceduralTexture']>,
  baseHex = '#ffffff',
  polyTarget: PolyTarget = activeMaterialPolyTarget
): ProcTextureMaps {
  const key = `${kind}:${baseHex}:${polyTarget}`;
  const cached = procTextureCache.get(key);
  if (cached) return cached;

  const isMicroTex =
    kind === 'car_flake' || kind === 'carbon_fiber' || kind === 'fabric' || kind === 'tire_tread' || kind === 'asphalt';
  const size = polyTarget === 'low_poly' ? 128 : isMicroTex ? 256 : 512;
  const colorCanvas = document.createElement('canvas');
  colorCanvas.width = size;
  colorCanvas.height = size;
  const ctx = colorCanvas.getContext('2d')!;

  const bumpCanvas = document.createElement('canvas');
  bumpCanvas.width = size;
  bumpCanvas.height = size;
  const bctx = bumpCanvas.getContext('2d')!;

  const normCanvas = document.createElement('canvas');
  normCanvas.width = size;
  normCanvas.height = size;
  const nctx = normCanvas.getContext('2d')!;
  nctx.fillStyle = 'rgb(128, 128, 255)';
  nctx.fillRect(0, 0, size, size);

  let hasColor = true;
  let hasBump = true;
  let hasNormal = false;

  ctx.fillStyle = baseHex;
  ctx.fillRect(0, 0, size, size);
  bctx.fillStyle = '#808080';
  bctx.fillRect(0, 0, size, size);

  if (kind === 'wood') {
    ctx.fillStyle = '#7a4b2a';
    ctx.fillRect(0, 0, size, size);
    for (let y = 0; y < size; y++) {
      const wave = Math.sin(y * 0.14 + Math.sin(y * 0.04) * 3.5) * 0.5 + 0.5;
      const shade = Math.floor(85 + wave * 55);
      ctx.fillStyle = `rgb(${Math.min(255, shade + 48)}, ${Math.min(255, Math.floor(shade * 0.65))}, ${Math.floor(shade * 0.36)})`;
      ctx.fillRect(0, y, size, 1);
      const b = Math.floor(100 + wave * 60);
      bctx.fillStyle = `rgb(${b},${b},${b})`;
      bctx.fillRect(0, y, size, 1);
    }
  } else if (kind === 'brushed_metal') {
    for (let y = 0; y < size; y++) {
      const v = Math.floor(168 + ((Math.sin(y * 7.3) * 43758.5) % 1) * 48);
      ctx.fillStyle = `rgb(${v},${v},${v})`;
      ctx.fillRect(0, y, size, 1);
      bctx.fillStyle = `rgb(${v},${v},${v})`;
      bctx.fillRect(0, y, size, 1);
    }
  } else if (kind === 'brick') {
    ctx.fillStyle = '#b9b2a8';
    ctx.fillRect(0, 0, size, size);
    bctx.fillStyle = '#404040';
    bctx.fillRect(0, 0, size, size);
    const rows = 8;
    const cols = 4;
    const rh = size / rows;
    const cw = size / cols;
    for (let r = 0; r < rows; r++) {
      const offset = (r % 2) * (cw * 0.5);
      for (let c = -1; c <= cols; c++) {
        const tint = ((r * 7 + c * 13) & 15) - 8;
        ctx.fillStyle = `rgb(${155 + tint},${74 + tint},${56 + tint})`;
        ctx.fillRect(c * cw + offset + 3, r * rh + 3, cw - 6, rh - 6);
        bctx.fillStyle = '#d8d8d8';
        bctx.fillRect(c * cw + offset + 3, r * rh + 3, cw - 6, rh - 6);
      }
    }
  } else if (kind === 'checker') {
    hasBump = false;
    const step = 32;
    for (let y = 0; y < size; y += step) {
      for (let x = 0; x < size; x += step) {
        const dark = ((x / step + y / step) & 1) === 0;
        ctx.fillStyle = dark ? '#262b36' : '#e2e8f0';
        ctx.fillRect(x, y, step, step);
      }
    }
  } else if (kind === 'fabric') {
    for (let y = 0; y < size; y += 4) {
      for (let x = 0; x < size; x += 4) {
        const weave = ((x + y) / 4) % 2 === 0 ? 185 : 155;
        ctx.fillStyle = `rgb(${weave},${weave},${weave + 8})`;
        ctx.fillRect(x, y, 3, 3);
        bctx.fillStyle = `rgb(${weave},${weave},${weave})`;
        bctx.fillRect(x, y, 3, 3);
      }
    }
  } else if (kind === 'carbon_fiber') {
    const step = 8;
    for (let y = 0; y < size; y += step) {
      for (let x = 0; x < size; x += step) {
        const tone = ((x / step + y / step) % 2 === 0) ? 28 : 54;
        ctx.fillStyle = `rgb(${tone},${tone + 2},${tone + 6})`;
        ctx.fillRect(x, y, step, step);
        const b = tone * 3;
        bctx.fillStyle = `rgb(${b},${b},${b})`;
        bctx.fillRect(x, y, step, step);
      }
    }
  } else if (kind === 'marble') {
    hasBump = false;
    ctx.fillStyle = '#ece9e4';
    ctx.fillRect(0, 0, size, size);
    ctx.strokeStyle = 'rgba(110, 108, 114, 0.35)';
    ctx.lineWidth = 2;
    for (let i = 0; i < 14; i++) {
      ctx.beginPath();
      let x = (i * 47) % size;
      let y = 0;
      ctx.moveTo(x, y);
      for (let s = 1; s <= 12; s++) {
        y = (s / 12) * size;
        x += Math.sin(s * 0.9 + i) * 18;
        ctx.lineTo(x, y);
      }
      ctx.stroke();
    }
  } else if (kind === 'car_flake') {
    hasColor = false;
    hasBump = false;
    hasNormal = true;
    let seed = 1337;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) >>> 0;
      return seed / 4294967296;
    };
    for (let i = 0; i < 7500; i++) {
      const fx = Math.floor(rand() * size);
      const fy = Math.floor(rand() * size);
      const nx = Math.floor(96 + rand() * 64);
      const ny = Math.floor(96 + rand() * 64);
      nctx.fillStyle = `rgb(${nx},${ny},255)`;
      nctx.fillRect(fx, fy, 1.5, 1.5);
    }
  } else if (kind === 'tire_tread') {
    hasColor = false;
    hasBump = false;
    hasNormal = true;
    nctx.fillStyle = 'rgb(74, 74, 240)';
    const band = 18;
    for (let y = 0; y < size; y += band * 2) {
      // Twin longitudinal water channels
      nctx.fillRect(size * 0.44 - 5, y, 10, band);
      nctx.fillRect(size * 0.56 - 5, y, 10, band);
      // Angled chevron shoulder blocks
      nctx.beginPath();
      nctx.moveTo(6, y);
      nctx.lineTo(size * 0.4 - 6, y + band);
      nctx.lineTo(size * 0.4 - 6, y + band + 8);
      nctx.lineTo(6, y + 8);
      nctx.fill();

      nctx.beginPath();
      nctx.moveTo(size - 6, y);
      nctx.lineTo(size * 0.6 + 6, y + band);
      nctx.lineTo(size * 0.6 + 6, y + band + 8);
      nctx.lineTo(size - 6, y + 8);
      nctx.fill();
    }
  } else if (kind === 'asphalt') {
    hasColor = true;
    ctx.fillStyle = '#20242c';
    ctx.fillRect(0, 0, size, size);
    bctx.fillStyle = '#707070';
    bctx.fillRect(0, 0, size, size);
    let seed = 918273;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) >>> 0;
      return seed / 4294967296;
    };
    for (let i = 0; i < 4200; i++) {
      const ax = rand() * size;
      const ay = rand() * size;
      const tone = Math.floor(24 + rand() * 34);
      const b = Math.floor(90 + rand() * 110);
      ctx.fillStyle = `rgb(${tone},${tone + 2},${tone + 5})`;
      ctx.fillRect(ax, ay, 2, 2);
      bctx.fillStyle = `rgb(${b},${b},${b})`;
      bctx.fillRect(ax, ay, 2, 2);
    }
  } else if (kind === 'leather') {
    hasColor = false;
    hasBump = true;
    let seed = 554433;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) >>> 0;
      return seed / 4294967296;
    };
    for (let i = 0; i < 1600; i++) {
      const lx = rand() * size;
      const ly = rand() * size;
      const r = 2 + rand() * 3;
      const v = Math.floor(110 + rand() * 70);
      bctx.fillStyle = `rgb(${v},${v},${v})`;
      bctx.beginPath();
      bctx.arc(lx, ly, r, 0, Math.PI * 2);
      bctx.fill();
    }
  } else if (kind === 'grille') {
    hasColor = true;
    hasBump = true;
    ctx.fillStyle = '#090b0e';
    ctx.fillRect(0, 0, size, size);
    bctx.fillStyle = '#202020';
    bctx.fillRect(0, 0, size, size);
    const step = 16;
    ctx.strokeStyle = '#334155';
    ctx.lineWidth = 3;
    bctx.strokeStyle = '#d8d8d8';
    bctx.lineWidth = 3;
    for (let y = 0; y <= size + step; y += step) {
      for (let x = 0; x <= size + step; x += step) {
        const ox = ((Math.round(y / step) % 2) * step) / 2;
        ctx.strokeRect(x + ox, y, step * 0.72, step * 0.72);
        bctx.strokeRect(x + ox, y, step * 0.72, step * 0.72);
      }
    }
  } else if (kind === 'skin') {
    hasColor = false;
    hasBump = true;
    let seed = 776655;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) >>> 0;
      return seed / 4294967296;
    };
    for (let i = 0; i < 3600; i++) {
      const px = rand() * size;
      const py = rand() * size;
      const tone = Math.floor(116 + rand() * 34);
      bctx.fillStyle = `rgb(${tone},${tone},${tone})`;
      bctx.fillRect(px, py, 2, 2);
    }
  } else if (kind === 'stone') {
    hasColor = true;
    hasBump = true;
    ctx.fillStyle = '#9ca3af';
    ctx.fillRect(0, 0, size, size);
    let seed = 112233;
    const rand = () => {
      seed = (seed * 1664525 + 1013904223) >>> 0;
      return seed / 4294967296;
    };
    for (let i = 0; i < 5500; i++) {
      const sx = rand() * size;
      const sy = rand() * size;
      const v = Math.floor(115 + rand() * 75);
      const b = Math.floor(80 + rand() * 140);
      ctx.fillStyle = `rgb(${v},${v},${v - 3})`;
      ctx.fillRect(sx, sy, 3 + rand() * 3, 2 + rand() * 3);
      bctx.fillStyle = `rgb(${b},${b},${b})`;
      bctx.fillRect(sx, sy, 3, 3);
    }
  } else if (kind === 'panel_lines') {
    hasColor = true;
    hasBump = true;
    const gridCount = 4;
    const step = size / gridCount;
    for (let r = 0; r < gridCount; r++) {
      for (let c = 0; c < gridCount; c++) {
        const px = c * step;
        const py = r * step;
        const shade = ((r * 3 + c * 5) % 3 === 0) ? 'rgba(255,255,255,0.06)' : 'rgba(15,23,42,0.06)';
        ctx.fillStyle = shade;
        ctx.fillRect(px + 2, py + 2, step - 4, step - 4);
        ctx.strokeStyle = 'rgba(15, 23, 42, 0.32)';
        ctx.lineWidth = Math.max(1.2, size / 180);
        ctx.strokeRect(px + 1, py + 1, step - 2, step - 2);
        bctx.strokeStyle = '#383838';
        bctx.lineWidth = Math.max(1.5, size / 150);
        bctx.strokeRect(px + 1, py + 1, step - 2, step - 2);
      }
    }
  }

  const entry: ProcTextureMaps = {};
  if (hasColor) {
    const map = new THREE.CanvasTexture(colorCanvas);
    map.wrapS = THREE.RepeatWrapping;
    map.wrapT = THREE.RepeatWrapping;
    map.colorSpace = THREE.SRGBColorSpace;
    map.anisotropy = 4;
    entry.map = map;
  }
  if (hasBump) {
    const bumpMap = new THREE.CanvasTexture(bumpCanvas);
    bumpMap.wrapS = THREE.RepeatWrapping;
    bumpMap.wrapT = THREE.RepeatWrapping;
    entry.bumpMap = bumpMap;
  }
  if (hasNormal) {
    const normalMap = new THREE.CanvasTexture(normCanvas);
    normalMap.wrapS = THREE.RepeatWrapping;
    normalMap.wrapT = THREE.RepeatWrapping;
    entry.normalMap = normalMap;
  }

  cacheProcTextures(key, entry);
  return entry;
}

const materialCache = new Map<string, THREE.MeshPhysicalMaterial>();

export function clearMaterialCache() {
  materialCache.forEach((m) => m.dispose());
  materialCache.clear();
}

export function buildPBRMaterial(spec: MaterialSpec = {}): THREE.MeshPhysicalMaterial {
  const preset = spec.preset ?? 'default';
  const effectivePolyTarget = spec.polyTarget ?? activeMaterialPolyTarget;
  const effectiveFlat =
    spec.flatShading !== undefined
      ? spec.flatShading
      : effectivePolyTarget === 'low_poly' &&
        preset !== 'glass' &&
        preset !== 'tinted_glass' &&
        preset !== 'crystal' &&
        preset !== 'water' &&
        preset !== 'chrome';
  const colorKey = spec.color ? new THREE.Color(spec.color).getHexString() : 'default';
  const cacheKey = JSON.stringify({
    preset,
    color: colorKey,
    roughness: spec.roughness,
    metalness: spec.metalness,
    clearcoat: spec.clearcoat,
    clearcoatRoughness: spec.clearcoatRoughness,
    transmission: spec.transmission,
    ior: spec.ior,
    thickness: spec.thickness,
    emissive: spec.emissive,
    emissiveIntensity: spec.emissiveIntensity,
    opacity: spec.opacity,
    transparent: spec.transparent,
    sheen: spec.sheen,
    anisotropy: spec.anisotropy,
    iridescence: spec.iridescence,
    vertexColors: Boolean(spec.vertexColors),
    proceduralTexture: spec.proceduralTexture ?? (effectivePolyTarget === 'low_poly' ? 'none' : 'auto'),
    textureRepeat: spec.textureRepeat ?? null,
    triplanar: spec.triplanar ?? null,
    triplanarScale: spec.triplanarScale ?? null,
    envMapIntensity: spec.envMapIntensity,
    flatShading: effectiveFlat,
    polyTarget: effectivePolyTarget
  });
  const cachedMat = materialCache.get(cacheKey);
  if (cachedMat) return cachedMat;

  const params: THREE.MeshPhysicalMaterialParameters = {
    color: spec.color ?? '#d0d7de',
    metalness: 0.05,
    roughness: 0.5
  };

  switch (preset) {
    case 'metal':
      params.color = spec.color ?? '#9aa5b1';
      params.metalness = 0.92;
      params.roughness = 0.24;
      break;
    case 'brushed_metal':
      params.color = spec.color ?? '#adb5bd';
      params.metalness = 0.94;
      params.roughness = 0.32;
      params.anisotropy = 0.85;
      break;
    case 'chrome':
      params.color = spec.color ?? '#f1f5f9';
      params.metalness = 1.0;
      params.roughness = 0.05;
      break;
    case 'gold':
      params.color = spec.color ?? '#f5c542';
      params.metalness = 1.0;
      params.roughness = 0.16;
      break;
    case 'copper':
      params.color = spec.color ?? '#d97757';
      params.metalness = 0.98;
      params.roughness = 0.2;
      break;
    case 'glass':
      params.color = spec.color ?? '#dbeafe';
      params.metalness = 0.06;
      params.roughness = 0.04;
      params.reflectivity = 1.0;
      params.clearcoat = 1.0;
      params.clearcoatRoughness = 0.03;
      params.envMapIntensity = 2.0;
      params.opacity = 0.36;
      params.transparent = true;
      params.depthWrite = false;
      break;
    case 'crystal':
      params.color = spec.color ?? '#e0f2fe';
      params.metalness = 0.0;
      params.roughness = 0.03;
      params.transmission = 0.94;
      params.ior = 1.85;
      params.thickness = 0.6;
      params.transparent = true;
      break;
    case 'water':
      params.color = spec.color ?? '#0ea5e9';
      params.metalness = 0.0;
      params.roughness = 0.06;
      params.transmission = 0.85;
      params.ior = 1.333;
      params.thickness = 1.2;
      params.transparent = true;
      break;
    case 'wood':
      params.color = spec.color ?? '#a47148';
      params.metalness = 0.0;
      params.roughness = 0.72;
      break;
    case 'ceramic':
      params.color = spec.color ?? '#f8fafc';
      params.metalness = 0.0;
      params.roughness = 0.15;
      params.clearcoat = 0.9;
      params.clearcoatRoughness = 0.08;
      break;
    case 'plastic':
      params.color = spec.color ?? '#3b82f6';
      params.metalness = 0.0;
      params.roughness = 0.35;
      params.clearcoat = 0.35;
      break;
    case 'rubber':
      params.color = spec.color ?? '#1e293b';
      params.metalness = 0.0;
      params.roughness = 0.88;
      break;
    case 'fabric':
      params.color = spec.color ?? '#475569';
      params.metalness = 0.0;
      params.roughness = 0.92;
      params.sheen = 0.75;
      params.sheenColor = new THREE.Color('#cbd5e1');
      break;
    case 'carbon_fiber':
      params.color = spec.color ?? '#18181b';
      params.metalness = 0.25;
      params.roughness = 0.28;
      params.clearcoat = 0.85;
      params.clearcoatRoughness = 0.12;
      break;
    case 'marble':
      params.color = spec.color ?? '#f3f1ed';
      params.metalness = 0.0;
      params.roughness = 0.18;
      params.clearcoat = 0.55;
      break;
    case 'emissive':
      params.color = spec.color ?? '#38bdf8';
      params.emissive = new THREE.Color(spec.emissive ?? spec.color ?? '#38bdf8');
      params.emissiveIntensity = spec.emissiveIntensity ?? 2.2;
      params.roughness = 0.25;
      break;
    case 'clay':
      params.color = spec.color ?? '#cbd5e1';
      params.metalness = 0.0;
      params.roughness = 0.82;
      break;
    case 'subsurface':
      params.color = spec.color ?? '#fda4af';
      params.roughness = 0.38;
      params.transmission = 0.28;
      params.thickness = 0.8;
      params.ior = 1.4;
      break;
    case 'car_paint':
      params.color = spec.color ?? '#dc2626';
      params.metalness = 0.65;
      params.roughness = 0.2;
      params.clearcoat = 1.0;
      params.clearcoatRoughness = 0.035;
      params.envMapIntensity = 1.35;
      break;
    case 'tinted_glass':
      params.color = spec.color ?? '#0b1220';
      params.metalness = 0.14;
      params.roughness = 0.035;
      params.reflectivity = 1.0;
      params.clearcoat = 1.0;
      params.clearcoatRoughness = 0.02;
      params.envMapIntensity = 2.25;
      params.opacity = 0.46;
      params.transparent = true;
      params.depthWrite = false;
      break;
    case 'skin':
      params.color = spec.color ?? '#eab696';
      params.metalness = 0.0;
      params.roughness = 0.48;
      params.sheen = 0.25;
      params.sheenColor = new THREE.Color('#fecdd3');
      break;
    case 'stone':
      params.color = spec.color ?? '#9ca3af';
      params.metalness = 0.02;
      params.roughness = 0.85;
      break;
    case 'tire_tread':
      params.color = spec.color ?? '#18181b';
      params.metalness = 0.02;
      params.roughness = 0.86;
      break;
    case 'brake_disc':
      params.color = spec.color ?? '#9ca3af';
      params.metalness = 0.94;
      params.roughness = 0.26;
      params.anisotropy = 0.9;
      break;
    case 'leather':
      params.color = spec.color ?? '#27272a';
      params.metalness = 0.0;
      params.roughness = 0.56;
      params.sheen = 0.35;
      params.sheenColor = new THREE.Color('#52525b');
      break;
    case 'asphalt':
      params.color = spec.color ?? '#1c2026';
      params.metalness = 0.02;
      params.roughness = 0.88;
      break;
    case 'led_glow':
      params.color = spec.color ?? '#f8fafc';
      params.emissive = new THREE.Color(spec.emissive ?? spec.color ?? '#ffffff');
      params.emissiveIntensity = spec.emissiveIntensity ?? 3.2;
      params.roughness = 0.15;
      params.clearcoat = 0.9;
      break;
  }

  if (spec.color !== undefined) params.color = spec.color;
  if (spec.metalness !== undefined) params.metalness = spec.metalness;
  if (spec.roughness !== undefined) params.roughness = spec.roughness;
  if (spec.transmission !== undefined) params.transmission = spec.transmission;
  if (spec.ior !== undefined) params.ior = spec.ior;
  if (spec.thickness !== undefined) params.thickness = spec.thickness;
  if (spec.clearcoat !== undefined) params.clearcoat = spec.clearcoat;
  if (spec.clearcoatRoughness !== undefined) params.clearcoatRoughness = spec.clearcoatRoughness;
  if (spec.emissive !== undefined) params.emissive = new THREE.Color(spec.emissive);
  if (spec.emissiveIntensity !== undefined) params.emissiveIntensity = spec.emissiveIntensity;
  if (spec.opacity !== undefined) {
    params.opacity = spec.opacity;
    if (spec.opacity < 1.0) params.transparent = true;
  }
  if (spec.transparent !== undefined) params.transparent = spec.transparent;
  if (spec.wireframe !== undefined) params.wireframe = spec.wireframe;
  if (spec.doubleSided) params.side = THREE.DoubleSide;
  if (spec.vertexColors !== undefined) params.vertexColors = spec.vertexColors;
  if (spec.sheen !== undefined) params.sheen = spec.sheen;
  if (spec.sheenColor !== undefined) params.sheenColor = new THREE.Color(spec.sheenColor);
  if (spec.anisotropy !== undefined) params.anisotropy = spec.anisotropy;
  if (spec.iridescence !== undefined) params.iridescence = spec.iridescence;
  if (spec.envMapIntensity !== undefined) params.envMapIntensity = spec.envMapIntensity;
  if (effectiveFlat) params.flatShading = true;

  const autoTex: MaterialSpec['proceduralTexture'] | undefined =
    spec.proceduralTexture === 'none' || (effectivePolyTarget === 'low_poly' && !spec.proceduralTexture)
      ? undefined
      : spec.proceduralTexture
        ? spec.proceduralTexture
        : preset === 'car_paint'
          ? 'car_flake'
          : preset === 'brake_disc'
            ? 'brushed_metal'
            : preset === 'wood' ||
                preset === 'brushed_metal' ||
                preset === 'fabric' ||
                preset === 'carbon_fiber' ||
                preset === 'marble' ||
                preset === 'tire_tread' ||
                preset === 'leather' ||
                preset === 'asphalt' ||
                preset === 'skin' ||
                preset === 'stone'
              ? preset
              : undefined;

  if (autoTex) {
    const maps = generateProceduralMaps(autoTex, typeof params.color === 'string' ? params.color : '#ffffff', effectivePolyTarget);
    const rep =
      spec.textureRepeat ??
      (autoTex === 'car_flake'
        ? [28, 28]
        : autoTex === 'tire_tread'
          ? [12, 3]
          : autoTex === 'asphalt'
            ? [18, 18]
            : [2, 2]);
    if (maps.map) {
      params.map = maps.map;
      maps.map.repeat.set(rep[0], rep[1]);
    }
    if (maps.bumpMap) {
      params.bumpMap = maps.bumpMap;
      maps.bumpMap.repeat.set(rep[0], rep[1]);
      params.bumpScale = autoTex === 'asphalt' ? 0.015 : 0.025;
    }
    if (maps.normalMap) {
      params.normalMap = maps.normalMap;
      maps.normalMap.repeat.set(rep[0], rep[1]);
      params.normalScale = autoTex === 'car_flake' ? new THREE.Vector2(0.16, 0.16) : new THREE.Vector2(0.85, 0.85);
    }
  }

  const mat = new THREE.MeshPhysicalMaterial(params);
  mat.name = `${preset}_${colorKey}`;
  mat.userData.preset = preset;

  const useTriplanar =
    spec.triplanar === true ||
    (spec.triplanar !== false &&
      Boolean(autoTex) &&
      (autoTex === 'brushed_metal' ||
        autoTex === 'carbon_fiber' ||
        autoTex === 'stone' ||
        autoTex === 'wood' ||
        autoTex === 'asphalt' ||
        autoTex === 'panel_lines') &&
      Boolean(params.map || params.bumpMap));

  if (useTriplanar) {
    const triScale = Math.max(0.1, spec.triplanarScale ?? (autoTex === 'asphalt' ? 1.8 : 2.4));
    mat.customProgramCacheKey = () => `neuron_triplanar_${triScale.toFixed(2)}`;
    mat.onBeforeCompile = (shader) => {
      shader.uniforms.uTriScale = { value: triScale };
      shader.vertexShader = shader.vertexShader
        .replace(
          '#include <common>',
          `#include <common>
uniform float uTriScale;
varying vec3 vTriPos;
varying vec3 vTriNorm;`
        )
        .replace(
          '#include <begin_vertex>',
          `#include <begin_vertex>
vTriPos = position * uTriScale;
vTriNorm = normalize(normal);`
        );
      shader.fragmentShader = shader.fragmentShader
        .replace(
          '#include <common>',
          `#include <common>
varying vec3 vTriPos;
varying vec3 vTriNorm;
vec3 triWeights(vec3 n) {
  vec3 w = pow(abs(n) + 1e-4, vec3(4.0));
  return w / max(w.x + w.y + w.z, 1e-4);
}
vec4 sampleTriplanarTex(sampler2D tex, vec3 p, vec3 n) {
  vec3 w = triWeights(n);
  return texture2D(tex, p.zy) * w.x + texture2D(tex, p.xz) * w.y + texture2D(tex, p.xy) * w.z;
}`
        )
        .replace(
          '#include <map_fragment>',
          `#ifdef USE_MAP
  diffuseColor *= sampleTriplanarTex(map, vTriPos, vTriNorm);
#endif`
        )
        .replace(
          'texture2D( bumpMap, vBumpMapUv )',
          'sampleTriplanarTex( bumpMap, vTriPos, vTriNorm )'
        );
    };
  }

  materialCache.set(cacheKey, mat);
  return mat;
}

export class EnvironmentController {
  private pmrem: THREE.PMREMGenerator;
  private studioEnvTex: THREE.Texture | null = null;
  private customEnvTex: THREE.Texture | null = null;
  private skyMesh: Sky | null = null;
  private skyPmremCache = new Map<string, THREE.Texture>();
  private keyLight: THREE.DirectionalLight;
  private fillLight: THREE.DirectionalLight;
  private rimLight: THREE.DirectionalLight;
  private hemiLight: THREE.HemisphereLight;
  private csm: CSM | null = null;
  private sceneBoundingRadius = 3.0;
  private groundMesh: THREE.Mesh | null = null;
  private groundReflector: Reflector | null = null;
  private contactShadowMesh: THREE.Mesh | null = null;
  private contactShadowTex: THREE.CanvasTexture | null = null;
  private defaultStageDisc: THREE.Mesh | null = null;
  private waterActive = false;

  setWaterActive(active: boolean) {
    this.waterActive = active;
    if (this.groundMesh) {
      this.groundMesh.visible = Boolean(this.currentSpec.groundPlane?.enabled && !this.waterActive);
    }
    if (this.groundReflector) {
      this.groundReflector.visible = Boolean(this.currentSpec.groundPlane?.enabled && !this.waterActive);
    }
    if (active && this.defaultStageDisc) {
      this.defaultStageDisc.visible = false;
    }
    if (active && this.contactShadowMesh) {
      this.contactShadowMesh.visible = false;
    }
  }

  private composer: EffectComposer | null = null;
  private n8aoPass: N8AOPostPass | null = null;
  private ssrComposer: ThreeEffectComposer | null = null;
  private currentSpec: EnvironmentSpec = {
    hdriPreset: 'studio',
    shadows: 'standard',
    ao: true,
    bloom: false,
    ssr: false,
    exposure: 1.18
  };
  private dofConfig = { enabled: false, focusDistance: 6, fStop: 2.8, aperture: 0.0005 };
  private envReadyPromise: Promise<void> = Promise.resolve();
  private composerFailedBlack = false;

  constructor(
    private renderer: THREE.WebGLRenderer,
    private scene: THREE.Scene,
    private camera: THREE.PerspectiveCamera,
    private caps: StudioCapabilities
  ) {
    this.pmrem = new THREE.PMREMGenerator(renderer);
    this.pmrem.compileEquirectangularShader();

    this.hemiLight = new THREE.HemisphereLight(0xdbeafe, 0x1e293b, 0.55);
    this.keyLight = new THREE.DirectionalLight(0xfff7ed, 2.6);
    this.keyLight.position.set(8, 14, 9);
    this.keyLight.castShadow = true;
    this.keyLight.shadow.mapSize.set(2048, 2048);
    this.keyLight.shadow.bias = -0.0004;
    this.keyLight.shadow.normalBias = 0.025;
    this.keyLight.shadow.camera.near = 0.5;
    this.keyLight.shadow.camera.far = 80;
    const d = 14;
    this.keyLight.shadow.camera.left = -d;
    this.keyLight.shadow.camera.right = d;
    this.keyLight.shadow.camera.top = d;
    this.keyLight.shadow.camera.bottom = -d;

    this.fillLight = new THREE.DirectionalLight(0xbfdbfe, 0.85);
    this.fillLight.position.set(-10, 6, -4);

    this.rimLight = new THREE.DirectionalLight(0xffffff, 1.1);
    this.rimLight.position.set(0, 7, -12);

    this.scene.add(this.hemiLight, this.keyLight, this.fillLight, this.rimLight);
    this.envReadyPromise = this.applyEnvironment(this.currentSpec);
  }

  async ensureEnvironmentReady() {
    await this.envReadyPromise;
    if (!this.scene.environment && this.studioEnvTex) {
      this.scene.environment = this.studioEnvTex;
    }
  }

  getSpec(): EnvironmentSpec {
    return this.currentSpec;
  }

  getPrimarySunLight(): THREE.DirectionalLight {
    return this.keyLight;
  }

  setDof(dof: { enabled: boolean; focusDistance?: number; fStop?: number; aperture?: number }) {
    this.dofConfig = {
      enabled: dof.enabled,
      focusDistance: dof.focusDistance ?? 6,
      fStop: dof.fStop ?? 2.8,
      aperture: dof.aperture ?? 0.0004
    };
  }

  async applyEnvironment(spec: EnvironmentSpec) {
    this.currentSpec = { ...this.currentSpec, ...spec };
    const preset = this.currentSpec.hdriPreset ?? 'studio';
    this.renderer.toneMappingExposure = this.currentSpec.exposure ?? 1.18;

    // 1. Custom HDRI bytes if uploaded (.hdr / .exr / .png / .jpg)
    if (this.currentSpec.hdriDataBase64) {
      await this.loadCustomHdri(this.currentSpec.hdriDataBase64, this.currentSpec.hdriExtension ?? 'hdr');
    } else {
      // Built-in Pro Automotive/Product Softbox HDRI Studio via PMREM
      if (!this.studioEnvTex) {
        const lightStudio = new THREE.Scene();
        lightStudio.background = new THREE.Color('#090d16');
        const roomEnv = new RoomEnvironment();
        lightStudio.add(roomEnv);

        // Long overhead softbox light strips for crisp glossy clearcoat specular ribbons
        const stripGeo = new THREE.PlaneGeometry(14, 2.2);
        const warmSoft = new THREE.MeshBasicMaterial({ color: new THREE.Color(2.4, 2.35, 2.25), side: THREE.DoubleSide, toneMapped: false });
        const coolSoft = new THREE.MeshBasicMaterial({ color: new THREE.Color(1.9, 2.2, 2.6), side: THREE.DoubleSide, toneMapped: false });
        const overheadMain = new THREE.Mesh(stripGeo, warmSoft);
        overheadMain.position.set(0, 7.5, 0);
        overheadMain.rotation.x = Math.PI / 2;
        const leftRimBox = new THREE.Mesh(stripGeo, coolSoft);
        leftRimBox.position.set(-7.5, 3.2, 0);
        leftRimBox.rotation.y = Math.PI / 2;
        const rightKeyBox = new THREE.Mesh(stripGeo, warmSoft);
        rightKeyBox.position.set(7.5, 3.8, 2);
        rightKeyBox.rotation.y = -Math.PI / 2;
        lightStudio.add(overheadMain, leftRimBox, rightKeyBox);

        this.studioEnvTex = this.pmrem.fromScene(lightStudio, 0.035).texture;
        stripGeo.dispose();
        warmSoft.dispose();
        coolSoft.dispose();
        roomEnv.dispose();
      }

      if (preset === 'sunny_sky' || preset === 'golden_hour' || preset === 'sunset' || preset === 'overcast') {
        this.setupSkyDome(preset, this.currentSpec);
      } else {
        this.removeSkyDome();
        this.scene.environment = this.studioEnvTex;
        if (preset === 'night_moon') {
          this.scene.background = new THREE.Color(this.currentSpec.background ?? '#070b14');
          this.scene.environmentIntensity = 0.4;
          this.keyLight.color.set('#cbd5e1');
          this.keyLight.intensity = 1.4;
          this.hemiLight.intensity = 0.25;
        } else if (preset === 'dramatic_rim') {
          this.scene.background = new THREE.Color(this.currentSpec.background ?? '#09090b');
          this.scene.environmentIntensity = 0.55;
          this.keyLight.intensity = 3.2;
          this.fillLight.intensity = 0.35;
          this.rimLight.intensity = 2.4;
        } else if (preset === 'warehouse') {
          this.scene.background = new THREE.Color(this.currentSpec.background ?? '#1a1f28');
          this.scene.environmentIntensity = 1.15;
          this.keyLight.intensity = 2.1;
          this.fillLight.intensity = 0.9;
        } else if (preset === 'showroom_white') {
          this.scene.background = new THREE.Color(this.currentSpec.background ?? '#e2e8f0');
          this.scene.environmentIntensity = 1.15;
          this.keyLight.color.set('#ffffff');
          this.keyLight.intensity = 2.6;
          this.fillLight.intensity = 1.25;
          this.rimLight.intensity = 1.3;
          this.hemiLight.intensity = 0.85;
        } else {
          // studio default — calibrated brighter cyclorama & fill so dark metallic coats retain specular shape
          this.scene.background = new THREE.Color(this.currentSpec.background ?? '#1e2736');
          this.scene.environmentIntensity = 1.25;
          this.keyLight.color.set('#fff7ed');
          this.keyLight.intensity = 2.85;
          this.fillLight.intensity = 1.22;
          this.rimLight.intensity = 1.45;
          this.hemiLight.intensity = 0.78;
        }
      }
    }

    if (this.currentSpec.background && (preset === 'sunny_sky' || preset === 'golden_hour' || preset === 'sunset' || preset === 'overcast')) {
      // Allow explicit solid color override if set
      if (this.currentSpec.background.startsWith('#')) {
        this.scene.background = new THREE.Color(this.currentSpec.background);
      }
    }

    // 2. Fog
    if (this.currentSpec.fogDensity && this.currentSpec.fogDensity > 0) {
      this.scene.fog = new THREE.FogExp2(this.currentSpec.fogColor ?? '#cbd5e1', this.currentSpec.fogDensity);
    } else {
      this.scene.fog = null;
    }

    // 3. Shadows (Standard vs CSM Cascaded) with adaptive bias/normalBias scaling off scene radius
    const shadowMode = this.currentSpec.shadows ?? 'standard';
    const dynamicNormalBias = Math.min(0.08, Math.max(0.015, this.sceneBoundingRadius * 0.004));
    const mapRes = this.currentSpec.shadowQuality === 'crisp' ? 2048 : 1024;
    this.keyLight.shadow.bias = -0.0003;
    this.keyLight.shadow.normalBias = dynamicNormalBias;
    if (this.csm) {
      this.csm.dispose();
      this.csm = null;
    }
    if (shadowMode === 'off') {
      this.renderer.shadowMap.enabled = false;
      this.keyLight.castShadow = false;
    } else if (shadowMode === 'csm') {
      this.renderer.shadowMap.enabled = true;
      this.keyLight.castShadow = false;
      const sunDir = this.keyLight.position.clone().normalize().negate();
      this.csm = new CSM({
        maxFar: Math.min(this.camera.far, Math.max(24, this.sceneBoundingRadius * 3.5)),
        cascades: 3,
        mode: 'practical',
        parent: this.scene,
        shadowMapSize: mapRes,
        lightDirection: sunDir,
        camera: this.camera
      });
      this.csm.lightIntensity = this.keyLight.intensity * 0.65;
      for (const l of this.csm.lights) {
        l.shadow.bias = -0.0003;
        l.shadow.normalBias = dynamicNormalBias;
      }
    } else {
      this.renderer.shadowMap.enabled = true;
      this.keyLight.castShadow = true;
      this.keyLight.shadow.mapSize.set(mapRes === 2048 ? 2048 : 1536, mapRes === 2048 ? 2048 : 1536);
    }

    // 4. Ground plane / Planar Reflector mirror + default showroom pedestal & contact shadow
    this.setupGroundPlane(this.currentSpec.groundPlane);
    this.updateContactShadow();
  }

  updateContactShadow(userBounds?: THREE.Box3, waterActive?: boolean) {
    if (waterActive !== undefined) this.waterActive = waterActive;
    const isWater = this.waterActive;
    if (this.groundMesh) {
      this.groundMesh.visible = Boolean(this.currentSpec.groundPlane?.enabled && !isWater);
    }
    if (this.groundReflector) {
      this.groundReflector.visible = Boolean(this.currentSpec.groundPlane?.enabled && !isWater);
    }
    if (this.currentSpec.contactShadow === false) {
      if (this.contactShadowMesh) this.contactShadowMesh.visible = false;
      if (this.defaultStageDisc) this.defaultStageDisc.visible = false;
      return;
    }

    const box = userBounds ?? (() => {
      const b = new THREE.Box3();
      this.scene.traverse((o) => {
        if (o.name.startsWith('__studio_') || o.userData?.isEnvironmentHelper || o.type === 'Sky') return;
        const m = o as THREE.Mesh;
        if (m.isMesh && m.visible) b.expandByObject(m);
      });
      return b;
    })();

    if (box.isEmpty()) {
      if (this.contactShadowMesh) this.contactShadowMesh.visible = false;
      if (this.defaultStageDisc) this.defaultStageDisc.visible = false;
      return;
    }

    const size = box.getSize(new THREE.Vector3());
    const center = box.getCenter(new THREE.Vector3());
    const sphere = box.getBoundingSphere(new THREE.Sphere());
    this.sceneBoundingRadius = Math.max(1.0, sphere.radius);
    const dynamicNormalBias = Math.min(0.08, Math.max(0.015, this.sceneBoundingRadius * 0.004));
    this.keyLight.shadow.bias = -0.0003;
    this.keyLight.shadow.normalBias = dynamicNormalBias;
    if (this.csm) {
      this.csm.maxFar = Math.min(this.camera.far, Math.max(24, this.sceneBoundingRadius * 3.5));
      for (const l of this.csm.lights) {
        l.shadow.bias = -0.0003;
        l.shadow.normalBias = dynamicNormalBias;
      }
      this.csm.updateFrustums();
    }
    const yFloor = this.currentSpec.groundPlane?.enabled ? (this.currentSpec.groundPlane.y ?? box.min.y) : box.min.y;

    if (!this.contactShadowTex) {
      this.contactShadowTex = generateSeamlessFloorTex();
    }
    if (!this.contactShadowMesh) {
      const geo = new THREE.PlaneGeometry(1, 1);
      geo.rotateX(-Math.PI / 2);
      const mat = new THREE.MeshBasicMaterial({
        map: this.contactShadowTex,
        transparent: true,
        depthWrite: false,
        opacity: 0.9
      });
      this.contactShadowMesh = new THREE.Mesh(geo, mat);
      this.contactShadowMesh.name = '__studio_contact_shadow';
      this.contactShadowMesh.userData.isEnvironmentHelper = true;
      this.contactShadowMesh.renderOrder = -1;
      this.scene.add(this.contactShadowMesh);
    }
    this.contactShadowMesh.visible = !isWater;
    this.contactShadowMesh.position.set(center.x, yFloor + 0.002, center.z);
    this.contactShadowMesh.scale.set(Math.max(1.2, size.x * 1.45), 1, Math.max(1.2, size.z * 1.38));

    // Subtle built-in showroom floor plinth when no explicit groundPlane or ocean water is active
    const hasCustomGround = Boolean(this.currentSpec.groundPlane?.enabled);
    if (!hasCustomGround && !isWater) {
      if (!this.defaultStageDisc) {
        const radius = 1;
        const discGeo = new THREE.CylinderGeometry(radius, radius * 1.02, 0.04, 56);
        const discMat = buildPBRMaterial({
          preset: 'asphalt',
          color: this.currentSpec.hdriPreset === 'showroom_white' ? '#cbd5e1' : '#1b2230',
          roughness: 0.42,
          metalness: 0.12
        });
        this.defaultStageDisc = new THREE.Mesh(discGeo, discMat);
        this.defaultStageDisc.receiveShadow = true;
        this.defaultStageDisc.name = '__studio_showroom_stage';
        this.defaultStageDisc.userData.isEnvironmentHelper = true;
        this.scene.add(this.defaultStageDisc);
      }
      const rSpan = Math.max(2.2, Math.hypot(size.x, size.z) * 0.72);
      this.defaultStageDisc.visible = true;
      this.defaultStageDisc.position.set(center.x, yFloor - 0.02, center.z);
      this.defaultStageDisc.scale.set(rSpan, 1, rSpan);
    } else if (this.defaultStageDisc) {
      this.defaultStageDisc.visible = false;
    }
  }

  private setupSkyDome(preset: string, spec: EnvironmentSpec) {
    // Keep Sky ONLY in an isolated temporary scratch scene for PMREM baking so its 10,000m BoxGeometry
    // never enters this.scene bounds, BVH collision checks, camera auto-framing, or 3D exports.
    this.removeSkyDome();
    if (!this.skyMesh) {
      this.skyMesh = new Sky();
      this.skyMesh.scale.setScalar(10000);
      this.skyMesh.userData.isEnvironmentHelper = true;
    }
    const uniforms = this.skyMesh.material.uniforms;
    const elevation =
      spec.sunElevationDeg ??
      (preset === 'golden_hour' ? 8 : preset === 'sunset' ? 2.5 : preset === 'overcast' ? 42 : 38);
    const azimuth = spec.sunAzimuthDeg ?? 180;
    uniforms['turbidity'].value = preset === 'overcast' ? 12 : preset === 'sunset' ? 8 : 2.5;
    uniforms['rayleigh'].value = preset === 'golden_hour' ? 2.6 : preset === 'sunset' ? 3.5 : 1.2;
    uniforms['mieCoefficient'].value = preset === 'overcast' ? 0.015 : 0.005;
    uniforms['mieDirectionalG'].value = 0.82;

    const phi = THREE.MathUtils.degToRad(90 - elevation);
    const theta = THREE.MathUtils.degToRad(azimuth);
    const sunPos = new THREE.Vector3().setFromSphericalCoords(1, phi, theta);
    uniforms['sunPosition'].value.copy(sunPos);

    this.keyLight.position.copy(sunPos).multiplyScalar(25);
    this.keyLight.intensity = spec.sunIntensity ?? (preset === 'overcast' ? 1.4 : preset === 'sunset' ? 2.1 : 3.0);
    this.keyLight.color.set(preset === 'golden_hour' || preset === 'sunset' ? '#ffedd5' : '#ffffff');

    const skyKey = `${preset}:${elevation.toFixed(1)}:${azimuth.toFixed(1)}`;
    let envTex = this.skyPmremCache.get(skyKey);
    if (!envTex) {
      const scratchSkyScene = new THREE.Scene();
      scratchSkyScene.add(this.skyMesh);
      const envRT = this.pmrem.fromScene(scratchSkyScene, 0.04);
      scratchSkyScene.remove(this.skyMesh);
      envTex = envRT.texture;
      if (this.skyPmremCache.size >= 8) {
        const oldest = this.skyPmremCache.keys().next().value;
        if (oldest !== undefined) {
          this.skyPmremCache.get(oldest)?.dispose();
          this.skyPmremCache.delete(oldest);
        }
      }
      this.skyPmremCache.set(skyKey, envTex);
    }
    this.customEnvTex = envTex;
    this.scene.environment = envTex;
    this.scene.background = envTex;
    this.scene.environmentIntensity = preset === 'overcast' ? 0.9 : 1.15;
  }

  private removeSkyDome() {
    if (this.skyMesh && this.skyMesh.parent) {
      this.skyMesh.parent.remove(this.skyMesh);
    }
  }

  private async loadCustomHdri(base64: string, ext: string) {
    const binStr = atob(base64);
    const bytes = new Uint8Array(binStr.length);
    for (let i = 0; i < binStr.length; i++) bytes[i] = binStr.charCodeAt(i);
    const blob = new Blob([bytes]);
    const url = URL.createObjectURL(blob);
    try {
      const lower = ext.toLowerCase();
      let rawTex: THREE.Texture;
      if (lower.endsWith('exr')) {
        rawTex = await new EXRLoader().loadAsync(url);
      } else if (lower.endsWith('hdr')) {
        rawTex = await new RGBELoader().loadAsync(url);
      } else {
        rawTex = await new THREE.TextureLoader().loadAsync(url);
        rawTex.colorSpace = THREE.SRGBColorSpace;
      }
      rawTex.mapping = THREE.EquirectangularReflectionMapping;
      const env = this.pmrem.fromEquirectangular(rawTex).texture;
      rawTex.dispose();
      this.customEnvTex?.dispose();
      this.customEnvTex = env;
      this.removeSkyDome();
      this.scene.environment = env;
      this.scene.background = env;
    } finally {
      URL.revokeObjectURL(url);
    }
  }

  private setupGroundPlane(ground?: EnvironmentSpec['groundPlane']) {
    if (this.groundMesh) {
      this.groundMesh.parent?.remove(this.groundMesh);
      this.groundMesh.geometry.dispose();
      (this.groundMesh.material as THREE.Material).dispose();
      this.groundMesh = null;
    }
    if (this.groundReflector) {
      this.groundReflector.parent?.remove(this.groundReflector);
      this.groundReflector.dispose();
      this.groundReflector = null;
    }
    if (!ground || !ground.enabled) return;

    const size = ground.size ?? 80;
    const y = ground.y ?? 0;
    const geo = new THREE.PlaneGeometry(size, size);
    if (ground.mirror) {
      this.groundReflector = new Reflector(geo, {
        clipBias: 0.003,
        textureWidth: 512,
        textureHeight: 512,
        color: ground.material?.color ? new THREE.Color(ground.material.color) : 0x556677
      });
      this.groundReflector.rotation.x = -Math.PI / 2;
      this.groundReflector.position.y = y;
      this.groundReflector.name = '__studio_ground_mirror';
      this.groundReflector.visible = !this.waterActive;
      this.scene.add(this.groundReflector);
    } else {
      const mat = buildPBRMaterial(
        ground.material ?? { preset: 'default', color: '#1e293b', roughness: 0.78, metalness: 0.05 }
      );
      this.groundMesh = new THREE.Mesh(geo, mat);
      this.groundMesh.rotation.x = -Math.PI / 2;
      this.groundMesh.position.y = y;
      this.groundMesh.receiveShadow = true;
      this.groundMesh.name = '__studio_ground';
      this.groundMesh.visible = !this.waterActive;
      this.scene.add(this.groundMesh);
    }
  }

  setupCsmMaterial(mat: THREE.Material) {
    if (this.csm) {
      try {
        this.csm.setupMaterial(mat);
      } catch {
        // Ignore custom ShaderMaterial
      }
    }
  }

  render(width: number, height: number, overridePost = true) {
    if (this.csm) this.csm.update();

    const useSSR = overridePost && this.currentSpec.ssr && this.caps.webgl2;
    const useDOF = overridePost && this.dofConfig.enabled;
    if (useSSR || useDOF) {
      try {
        const comp = new ThreeEffectComposer(this.renderer);
        comp.setSize(width, height);
        comp.addPass(new ThreeRenderPass(this.scene, this.camera));
        if (useSSR) {
          const selects: THREE.Mesh[] = [];
          this.scene.traverse((o) => {
            if ((o as THREE.Mesh).isMesh && !o.name.startsWith('__studio_')) selects.push(o as THREE.Mesh);
          });
          const ssr = new SSRPass({
            renderer: this.renderer,
            scene: this.scene,
            camera: this.camera,
            width,
            height,
            groundReflector: null,
            selects
          });
          ssr.maxDistance = 12;
          ssr.opacity = 0.65;
          comp.addPass(ssr);
        }
        if (useDOF) {
          const bokeh = new BokehPass(this.scene, this.camera, {
            focus: this.dofConfig.focusDistance,
            aperture: this.dofConfig.aperture,
            maxblur: 0.015
          });
          comp.addPass(bokeh);
        }
        comp.addPass(new OutputPass());
        comp.render();
        comp.dispose();
        return;
      } catch {
        // Fall through to postprocessing / direct render
      }
    }

    const usePost = overridePost && !this.composerFailedBlack && (this.currentSpec.ao || this.currentSpec.bloom);
    if (usePost && this.caps.webgl2) {
      try {
        if (!this.composer) {
          this.composer = new EffectComposer(this.renderer, { frameBufferType: this.caps.halfFloatFBO ? THREE.HalfFloatType : THREE.UnsignedByteType });
        }
        this.composer.setSize(width, height, false);
        this.composer.removeAllPasses();
        this.composer.addPass(new RenderPass(this.scene, this.camera));
        if (this.currentSpec.ao) {
          if (!this.n8aoPass) {
            this.n8aoPass = new N8AOPostPass(this.scene, this.camera, width, height);
          }
          this.n8aoPass.setSize(width, height);
          this.n8aoPass.configuration.aoRadius = 1.4;
          this.n8aoPass.configuration.distanceFalloff = 1.0;
          this.n8aoPass.configuration.intensity = 1.45;
          this.composer.addPass(this.n8aoPass);
        }
        const effects = [];
        if (this.currentSpec.bloom) {
          effects.push(
            new BloomEffect({
              intensity: this.currentSpec.bloomIntensity ?? 0.5,
              luminanceThreshold: 0.92
            })
          );
        }
        effects.push(new SMAAEffect());
        this.composer.addPass(new EffectPass(this.camera, ...effects));
        this.composer.render();

        // Sanity probe: if HalfFloat EffectComposer / N8AO renders pitch black on buggy mobile GL drivers,
        // permanently bypass composer to guarantee clean lit PBR captures.
        const gl = this.renderer.getContext();
        if (gl && this.hasVisibleUserGeometry()) {
          const bufW = gl.drawingBufferWidth || width;
          const bufH = gl.drawingBufferHeight || height;
          const px = new Uint8Array(4);
          let nonDark = 0;
          for (const [fx, fy] of [[0.5, 0.5], [0.38, 0.45], [0.62, 0.45], [0.5, 0.62]]) {
            gl.readPixels(Math.floor(bufW * fx), Math.floor(bufH * fy), 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
            const luma = 0.2126 * px[0] + 0.7152 * px[1] + 0.0722 * px[2];
            if (luma > 18) nonDark++;
          }
          if (nonDark === 0) {
            this.composerFailedBlack = true;
            this.trimTemporaryCaches();
            this.renderer.render(this.scene, this.camera);
            gl.finish();
            return;
          }
        }
        return;
      } catch {
        this.composer?.dispose();
        this.composer = null;
      }
    }

    this.renderer.render(this.scene, this.camera);
    const gl = this.renderer.getContext();
    if (gl) gl.finish();
  }

  private hasVisibleUserGeometry(): boolean {
    let found = false;
    this.scene.traverse((o) => {
      if (!found && !o.name.startsWith('__studio_') && (o as THREE.Mesh).isMesh && o.visible) {
        found = true;
      }
    });
    return found;
  }

  trimTemporaryCaches() {
    this.composer?.dispose();
    this.composer = null;
    this.n8aoPass = null;
    this.ssrComposer?.dispose();
    this.ssrComposer = null;
  }

  dispose() {
    this.studioEnvTex?.dispose();
    this.skyPmremCache.forEach((t) => t.dispose());
    this.skyPmremCache.clear();
    this.customEnvTex = null;
    this.pmrem.dispose();
    this.composer?.dispose();
    this.ssrComposer?.dispose();
    this.csm?.dispose();
    this.groundReflector?.dispose();
    this.contactShadowTex?.dispose();
  }
}
