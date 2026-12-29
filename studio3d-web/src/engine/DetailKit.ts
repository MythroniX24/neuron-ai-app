import * as THREE from 'three';
import type { MaterialSpec, Vec3Tuple } from '../types/studio';
import { buildPBRMaterial } from './HdriAndPostFX';
import { createRoundedBox, createSweepGeometry, markSculptMethod } from './ModelingDSL';

export function buildPlateTexture(text = 'NEURON 01', bgHex = '#f8fafc', fgHex = '#0f172a'): THREE.CanvasTexture {
  const w = 512;
  const h = 128;
  const canvas = document.createElement('canvas');
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext('2d')!;
  ctx.fillStyle = bgHex;
  ctx.fillRect(0, 0, w, h);

  // Subtle metallic frame stripe & country tag band
  ctx.fillStyle = '#1d4ed8';
  ctx.fillRect(0, 0, 56, h);
  ctx.fillStyle = '#ffffff';
  ctx.font = 'bold 22px sans-serif';
  ctx.fillText('EV', 12, 82);

  ctx.strokeStyle = '#334155';
  ctx.lineWidth = 4;
  ctx.strokeRect(4, 4, w - 8, h - 8);

  ctx.fillStyle = fgHex;
  ctx.font = 'bold 64px monospace';
  ctx.fillText(text.slice(0, 10), 82, 88);

  const tex = new THREE.CanvasTexture(canvas);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.anisotropy = 4;
  return tex;
}

export function buildCockpitScreenTexture(title = 'NEURON DRIVE', accentHex = '#38bdf8'): THREE.CanvasTexture {
  const w = 512;
  const h = 256;
  const canvas = document.createElement('canvas');
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext('2d')!;
  ctx.fillStyle = '#070b14';
  ctx.fillRect(0, 0, w, h);

  // Telemetry grid & curved gauge arcs
  ctx.strokeStyle = accentHex;
  ctx.lineWidth = 6;
  ctx.beginPath();
  ctx.arc(135, 138, 72, Math.PI * 0.75, Math.PI * 2.1);
  ctx.stroke();

  ctx.strokeStyle = '#a855f7';
  ctx.beginPath();
  ctx.arc(375, 138, 72, Math.PI * 0.8, Math.PI * 2.05);
  ctx.stroke();

  ctx.fillStyle = '#f8fafc';
  ctx.font = 'bold 42px monospace';
  ctx.fillText('184', 94, 152);
  ctx.font = 'bold 18px sans-serif';
  ctx.fillStyle = '#94a3b8';
  ctx.fillText('KM/H', 110, 178);
  ctx.fillStyle = accentHex;
  ctx.fillText(title.slice(0, 18), 182, 42);

  const tex = new THREE.CanvasTexture(canvas);
  tex.colorSpace = THREE.SRGBColorSpace;
  return tex;
}

export function buildGaugeDialTexture(): THREE.CanvasTexture {
  return buildCockpitScreenTexture('SPORT · AERO', '#ef4444');
}

export function buildLicensePlateDetail(opts: {
  text?: string;
  width?: number;
  height?: number;
  bgColor?: string;
  textColor?: string;
} = {}): THREE.Group {
  const w = opts.width ?? 0.46;
  const h = opts.height ?? 0.11;
  const g = new THREE.Group();
  g.name = 'license_plate';
  g.userData.isKitLeafAssembly = true;

  const frameMat = buildPBRMaterial({ preset: 'metal', color: '#18181b', roughness: 0.3 });
  const frame = new THREE.Mesh(createRoundedBox(w + 0.025, h + 0.025, 0.018, 0.008, 2), frameMat);
  g.add(frame);

  const tex = buildPlateTexture(opts.text ?? 'NRN-3D', opts.bgColor ?? '#f8fafc', opts.textColor ?? '#0f172a');
  const plateMat = new THREE.MeshStandardMaterial({
    map: tex,
    roughness: 0.25,
    metalness: 0.15
  });
  const plate = new THREE.Mesh(markSculptMethod(new THREE.BoxGeometry(w, h, 0.008), 'kit_part'), plateMat);
  plate.position.z = 0.008;
  g.add(plate);
  return g;
}

export function buildVentLouversDetail(opts: {
  width?: number;
  height?: number;
  depth?: number;
  count?: number;
  angleDeg?: number;
  color?: string;
} = {}): THREE.Group {
  const w = opts.width ?? 0.42;
  const h = opts.height ?? 0.16;
  const d = opts.depth ?? 0.05;
  const count = Math.max(2, Math.min(12, opts.count ?? 5));
  const ang = THREE.MathUtils.degToRad(opts.angleDeg ?? 28);
  const g = new THREE.Group();
  g.name = 'vent_louvers';
  g.userData.isKitLeafAssembly = true;

  const cavityMat = buildPBRMaterial({ preset: 'metal', color: '#09090b', roughness: 0.8 });
  const vaneMat = buildPBRMaterial({ preset: 'carbon_fiber', color: opts.color ?? '#27272a' });

  const frame = new THREE.Mesh(createRoundedBox(w, h, d * 0.65, 0.012, 2), cavityMat);
  g.add(frame);

  const stepZ = (h * 0.78) / Math.max(1, count - 1);
  const slatGeo = createRoundedBox(w * 0.88, 0.012, d * 0.85, 0.004, 2);
  for (let i = 0; i < count; i++) {
    const slat = new THREE.Mesh(slatGeo, vaneMat);
    slat.position.set(0, -h * 0.38 + i * stepZ, d * 0.18);
    slat.rotation.x = ang;
    g.add(slat);
  }
  return g;
}

export function buildWindshieldWiperDetail(opts: { width?: number } = {}): THREE.Group {
  const w = opts.width ?? 0.52;
  const g = new THREE.Group();
  g.name = 'windshield_wiper';
  g.userData.isKitLeafAssembly = true;
  const mat = buildPBRMaterial({ preset: 'metal', color: '#111827', roughness: 0.35 });
  const rubber = buildPBRMaterial({ preset: 'rubber', color: '#09090b' });

  const arm = new THREE.Mesh(createRoundedBox(w * 0.55, 0.012, 0.018, 0.004, 2), mat);
  arm.position.set(w * 0.25, 0.01, 0);
  arm.rotation.z = 0.08;
  const blade = new THREE.Mesh(createRoundedBox(w * 0.65, 0.014, 0.012, 0.003, 2), rubber);
  blade.position.set(w * 0.52, 0.016, 0.01);
  g.add(arm, blade);
  return g;
}

export function buildAntennaFinDetail(opts: { height?: number; length?: number; color?: string; preset?: MaterialSpec['preset'] } = {}): THREE.Group {
  const h = opts.height ?? 0.075;
  const len = opts.length ?? 0.18;
  const g = new THREE.Group();
  g.name = 'antenna_fin';
  g.userData.isKitLeafAssembly = true;
  const mat = buildPBRMaterial({ preset: opts.preset ?? 'car_paint', color: opts.color ?? '#18181b' });
  const finGeo = createRoundedBox(0.032, h, len, 0.012, 2);
  const fin = new THREE.Mesh(finGeo, mat);
  fin.position.set(0, h * 0.4, 0);
  fin.rotation.x = -0.35;
  g.add(fin);
  return g;
}

export function buildGaugeClusterDetail(opts: { width?: number; height?: number } = {}): THREE.Group {
  const w = opts.width ?? 0.36;
  const h = opts.height ?? 0.12;
  const g = new THREE.Group();
  g.name = 'gauge_cluster';
  g.userData.isKitLeafAssembly = true;
  const housing = new THREE.Mesh(
    createRoundedBox(w + 0.03, h + 0.03, 0.06, 0.015, 2),
    buildPBRMaterial({ preset: 'leather', color: '#111827' })
  );
  const screenTex = buildGaugeDialTexture();
  const screenMat = new THREE.MeshStandardMaterial({
    map: screenTex,
    emissive: '#38bdf8',
    emissiveMap: screenTex,
    emissiveIntensity: 1.4,
    roughness: 0.15
  });
  const screen = new THREE.Mesh(markSculptMethod(new THREE.BoxGeometry(w, h, 0.008), 'kit_part'), screenMat);
  screen.position.z = -0.028;
  screen.rotation.y = Math.PI;
  g.add(housing, screen);
  return g;
}

export function buildFastenerRow(opts: {
  path3d: Vec3Tuple[];
  count?: number;
  radius?: number;
  type?: 'hex' | 'rivet';
  matSpec?: MaterialSpec;
}): THREE.Group {
  const g = new THREE.Group();
  g.name = 'fastener_row';
  g.userData.isKitLeafAssembly = true;
  if (opts.path3d.length < 2) return g;
  const curve = new THREE.CatmullRomCurve3(opts.path3d.map(([x, y, z]) => new THREE.Vector3(x, y, z)));
  const n = Math.max(2, Math.min(40, opts.count ?? 8));
  const r = opts.radius ?? 0.012;
  const geo =
    opts.type === 'rivet'
      ? markSculptMethod(new THREE.SphereGeometry(r, 10, 8), 'kit_part')
      : markSculptMethod(new THREE.CylinderGeometry(r, r, r * 0.9, 6), 'kit_part');
  const mat = buildPBRMaterial(opts.matSpec ?? { preset: 'chrome' });
  for (let i = 0; i < n; i++) {
    const pt = curve.getPointAt(n === 1 ? 0.5 : i / (n - 1));
    const m = new THREE.Mesh(geo, mat);
    m.position.copy(pt);
    g.add(m);
  }
  return g;
}

export function buildWireHarness(opts: {
  path3d: Vec3Tuple[];
  strandCount?: number;
  radius?: number;
  colors?: string[];
}): THREE.Group {
  const g = new THREE.Group();
  g.name = 'wire_harness';
  g.userData.isKitLeafAssembly = true;
  if (opts.path3d.length < 2) return g;
  const count = Math.max(1, Math.min(6, opts.strandCount ?? 3));
  const r = opts.radius ?? 0.015;
  const palette = opts.colors ?? ['#18181b', '#dc2626', '#2563eb', '#eab308'];
  const sec: [number, number][] = Array.from({ length: 8 }, (_, k) => {
    const a = (k / 8) * Math.PI * 2;
    return [Math.cos(a) * r, Math.sin(a) * r];
  });
  for (let i = 0; i < count; i++) {
    const ang = (i / count) * Math.PI * 2;
    const offX = count === 1 ? 0 : Math.cos(ang) * r * 1.4;
    const offY = count === 1 ? 0 : Math.sin(ang) * r * 1.4;
    const shifted = opts.path3d.map(([x, y, z]): Vec3Tuple => [x + offX, y + offY, z]);
    const geo = createSweepGeometry(sec, shifted, { segments: Math.max(14, shifted.length * 6), capEnds: true });
    const mat = buildPBRMaterial({ preset: 'rubber', color: palette[i % palette.length], roughness: 0.5 });
    g.add(new THREE.Mesh(geo, mat));
  }
  return g;
}

export const TextureKit = {
  plate: buildPlateTexture,
  cockpitScreen: buildCockpitScreenTexture,
  gaugeDial: buildGaugeDialTexture
};

export const DetailKit = {
  licensePlate: buildLicensePlateDetail,
  ventLouvers: buildVentLouversDetail,
  windshieldWiper: buildWindshieldWiperDetail,
  antennaFin: buildAntennaFinDetail,
  gaugeCluster: buildGaugeClusterDetail,
  fastenerRow: buildFastenerRow,
  wireHarness: buildWireHarness
};
