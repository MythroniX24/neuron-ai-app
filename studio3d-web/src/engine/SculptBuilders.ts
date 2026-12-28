import * as THREE from 'three';
import { toCreasedNormals } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import type { MaterialSpec, Vec3Tuple } from '../types/studio';
import { buildPBRMaterial } from './HdriAndPostFX';
import {
  createCoonsPatch,
  createExtrudeSpline,
  createNurbsLoft,
  createRoundedBox,
  createSweepGeometry,
  enforceOutwardWinding,
  mirrorObjectX,
  safeMergeGeometries
} from './ModelingDSL';
import { ProceduralKit } from './ProceduralKit';
import { DetailKit } from './DetailKit';

export interface VehicleShellOptions {
  style?: 'supercar' | 'coupe' | 'sedan' | 'suv' | 'hypercar' | 'hatchback';
  length?: number;
  width?: number;
  wheelRadius?: number;
  wheelWidth?: number;
  wheelbase?: number;
  groundClearance?: number;
  noseHeight?: number;
  beltHeight?: number;
  roofHeight?: number;
  cabinStartFrac?: number;
  cabinEndFrac?: number;
  fenderFlare?: number;
  bodyColor?: string;
  bodyPreset?: MaterialSpec['preset'];
  accentColor?: string;
  trimPreset?: MaterialSpec['preset'];
  glassColor?: string;
  interiorColor?: string;
  includeInterior?: boolean;
}

export interface VehicleShellResult {
  group: THREE.Group;
  sockets: {
    wheelFL: Vec3Tuple;
    wheelFR: Vec3Tuple;
    wheelRL: Vec3Tuple;
    wheelRR: Vec3Tuple;
    headlightL: Vec3Tuple;
    headlightR: Vec3Tuple;
    taillightL: Vec3Tuple;
    taillightR: Vec3Tuple;
    grille: Vec3Tuple;
    lowerGrille: Vec3Tuple;
    mirrorL: Vec3Tuple;
    mirrorR: Vec3Tuple;
    exhaustL: Vec3Tuple;
    exhaustR: Vec3Tuple;
    spoiler: Vec3Tuple;
    frontPlate: Vec3Tuple;
    rearPlate: Vec3Tuple;
    roofTop: Vec3Tuple;
    hoodTop: Vec3Tuple;
  };
}

/**
 * Parametric Class-A multi-panel automotive bodywork sculptor with continuous
 * semicircular wheel-well fender arches, flared muscular haunches, split hood,
 * carbon aero splitter/skirts/diffuser, tinted flush greenhouse glass + A/B/C pillars,
 * door shut-line seams & handles, wheelhouse inner liners, interior cabin, and aligned hardpoints.
 */
export function buildVehicleShell(opts: VehicleShellOptions = {}): VehicleShellResult {
  const style = opts.style ?? 'supercar';
  const isSuv = style === 'suv' || style === 'hatchback';
  const L = opts.length ?? (isSuv ? 4.65 : 4.48);
  const W = opts.width ?? (style === 'hypercar' || style === 'supercar' ? 1.98 : 1.88);
  const W2 = W * 0.5;
  const R = opts.wheelRadius ?? (isSuv ? 0.38 : 0.34);
  const wheelW = opts.wheelWidth ?? (isSuv ? 0.27 : 0.25);
  const wheelbase = opts.wheelbase ?? L * 0.62;
  const zFrontAxle = wheelbase * 0.52;
  const zRearAxle = -wheelbase * 0.48;
  const zFrontTip = L * 0.5;
  const zRearTip = -L * 0.5;

  const clearY = opts.groundClearance ?? (isSuv ? 0.22 : 0.14);
  const noseH = opts.noseHeight ?? (isSuv ? 0.84 : 0.56);
  const beltH = opts.beltHeight ?? (isSuv ? 1.06 : 0.88);
  const roofH = opts.roofHeight ?? (isSuv ? 1.66 : style === 'sedan' ? 1.42 : 1.24);
  const flare = opts.fenderFlare ?? (style === 'supercar' || style === 'hypercar' ? 0.08 : 0.055);
  const cabinZFront = THREE.MathUtils.lerp(zRearTip, zFrontTip, opts.cabinStartFrac ?? (isSuv ? 0.68 : 0.62));
  const cabinZRear = THREE.MathUtils.lerp(zRearTip, zFrontTip, opts.cabinEndFrac ?? (isSuv ? 0.14 : 0.2));

  const bodyMat = buildPBRMaterial({
    preset: opts.bodyPreset ?? 'car_paint',
    color: opts.bodyColor ?? '#dc2626'
  });
  const trimMat = buildPBRMaterial({
    preset: opts.trimPreset ?? 'carbon_fiber',
    color: opts.accentColor ?? '#18181b'
  });
  const glossBlackMat = buildPBRMaterial({ preset: 'metal', color: '#09090b', metalness: 0.35, roughness: 0.18 });
  const darkLinerMat = buildPBRMaterial({ preset: 'rubber', color: '#09090b', roughness: 0.92 });
  const chromeMat = buildPBRMaterial({ preset: 'chrome' });
  const glassMat = buildPBRMaterial({
    preset: 'tinted_glass',
    color: opts.glassColor ?? '#0f172a',
    opacity: 0.62
  });

  const group = new THREE.Group();
  group.name = `vehicle_shell_${style}`;

  // Wheel arch geometry parameters
  const archR = R * 1.18;
  const archHeightAt = (z: number, zAxle: number): number => {
    const dz = Math.abs(z - zAxle);
    if (dz >= archR) return 0;
    return Math.sqrt(Math.max(0, archR * archR - dz * dz));
  };
  const wheelWellMask = (z: number): { lift: number; browFlare: number } => {
    const hF = archHeightAt(z, zFrontAxle);
    const hR = archHeightAt(z, zRearAxle);
    const h = Math.max(hF, hR);
    const dzF = Math.abs(z - zFrontAxle) / (archR * 1.35);
    const dzR = Math.abs(z - zRearAxle) / (archR * 1.42);
    const brow =
      Math.max(
        dzF < 1 ? Math.cos(dzF * Math.PI * 0.5) : 0,
        dzR < 1 ? Math.cos(dzR * Math.PI * 0.5) : 0
      ) * flare;
    return { lift: h > 0 ? R + h : 0, browFlare: brow };
  };

  // Smooth lower bodywork longitudinal profile builder (half-body X >= 0 mirrored cleanly across X=0)
  const zHoodStart = zFrontTip - 0.14;
  const zHoodEnd = cabinZFront + 0.05;
  const zStations = 68;
  const uSamples = 11;
  const gridHalf: THREE.Vector3[][] = [];

  for (let iv = 0; iv <= zStations; iv++) {
    const t = iv / zStations; // 0 = rear tip, 1 = front tip
    const z = THREE.MathUtils.lerp(zRearTip, zFrontTip, t);
    const noseTaper = t > 0.8 ? Math.pow((t - 0.8) / 0.2, 1.8) * 0.16 : 0;
    const tailTaper = t < 0.14 ? Math.pow((0.14 - t) / 0.14, 1.6) * 0.11 : 0;
    const { lift, browFlare } = wheelWellMask(z);

    // Beltline & hood elevation curve
    const frontSlant = t > cabinZFrontNorm(cabinZFront, zRearTip, zFrontTip)
      ? THREE.MathUtils.lerp(
          beltH,
          noseH,
          Math.pow((t - cabinZFrontNorm(cabinZFront, zRearTip, zFrontTip)) / Math.max(0.08, 1 - cabinZFrontNorm(cabinZFront, zRearTip, zFrontTip)), 0.85)
        )
      : beltH + (isSuv ? 0.04 : 0.06) * Math.sin(t * Math.PI);

    const deckY = t < 0.15 ? THREE.MathUtils.lerp(beltH + 0.06, beltH, (0.15 - t) / 0.15) : frontSlant;
    const bottomY = Math.max(clearY + (t > 0.9 || t < 0.1 ? 0.04 : 0), lift > 0 ? lift : clearY);
    const halfSpan = W2 - noseTaper - tailTaper + browFlare;
    const crownX = Math.max(0.28, halfSpan * 0.84);
    const wellRecess = lift > 0 ? Math.min(wheelW * 0.85, (lift - clearY) * 0.55) : 0;

    // Cross section points from bottom center (x=0) -> arch well/sill -> side rocker -> beltline -> top deck center (x=0)
    const inHoodBay = z >= cabinZFront - 0.04 && z <= zFrontTip - 0.08;
    const deckDrop = inHoodBay ? -0.095 : 0;
    const ctrlPts: Vec3Tuple[] = [
      [0, Math.max(clearY, bottomY * 0.35 + clearY * 0.65), z],
      [Math.max(0.25, halfSpan - wellRecess - 0.14), bottomY, z],
      [Math.max(0.32, halfSpan - wellRecess), bottomY + 0.015, z],
      [halfSpan * 0.98, Math.max(bottomY + 0.04, clearY + (deckY - clearY) * 0.48), z],
      [crownX, deckY * 0.9 + deckDrop, z],
      [0, deckY + deckDrop, z]
    ];

    const curve = new THREE.CatmullRomCurve3(
      ctrlPts.map(([px, py, pz]) => new THREE.Vector3(px, py, pz)),
      false,
      'catmullrom',
      0.35
    );
    const row: THREE.Vector3[] = [];
    for (let iu = 0; iu < uSamples; iu++) {
      row.push(curve.getPoint(iu / (uSamples - 1)));
    }
    gridHalf.push(row);
  }

  function cabinZFrontNorm(val: number, min: number, max: number): number {
    return (val - min) / Math.max(0.1, max - min);
  }

  // Convert half-grid to one seamless closed circumferential loop per station (zero seam walls -> 0 non-manifold edges)
  const buildSymmetricSkin = (half: THREE.Vector3[][]): THREE.BufferGeometry => {
    const rows = half.length;
    const hCols = half[0].length;
    const fullLoops: THREE.Vector3[][] = [];
    for (let r = 0; r < rows; r++) {
      const right = half[r];
      const loop: THREE.Vector3[] = [];
      for (let c = 0; c < hCols; c++) loop.push(right[c]);
      for (let c = hCols - 2; c >= 1; c--) {
        const p = right[c];
        loop.push(new THREE.Vector3(-p.x, p.y, p.z));
      }
      fullLoops.push(loop);
    }
    const cols = fullLoops[0].length;
    const pos: number[] = [];
    const uv: number[] = [];
    const idx: number[] = [];

    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const p = fullLoops[r][c];
        pos.push(p.x, p.y, p.z);
        uv.push(c / cols, r / (rows - 1));
      }
    }
    for (let r = 0; r < rows - 1; r++) {
      for (let c = 0; c < cols; c++) {
        const cNext = (c + 1) % cols;
        const a = r * cols + c;
        const b = r * cols + cNext;
        const d = (r + 1) * cols + c;
        const e = (r + 1) * cols + cNext;
        idx.push(a, b, d, b, e, d);
      }
    }
    const capLoop = (rowIdx: number, reverse: boolean) => {
      const loop = fullLoops[rowIdx];
      let cy = 0;
      let cz = 0;
      for (const p of loop) {
        cy += p.y;
        cz += p.z;
      }
      const centerVert = pos.length / 3;
      pos.push(0, cy / loop.length, cz / loop.length);
      uv.push(0.5, rowIdx === 0 ? 0 : 1);
      for (let c = 0; c < cols; c++) {
        const v0 = rowIdx * cols + c;
        const v1 = rowIdx * cols + ((c + 1) % cols);
        if (reverse) idx.push(centerVert, v1, v0);
        else idx.push(centerVert, v0, v1);
      }
    };
    capLoop(0, true);
    capLoop(rows - 1, false);

    const skinGeo = new THREE.BufferGeometry();
    skinGeo.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3));
    skinGeo.setAttribute('uv', new THREE.Float32BufferAttribute(uv, 2));
    skinGeo.setIndex(idx);
    skinGeo.computeVertexNormals();
    enforceOutwardWinding(skinGeo);
    const creased = toCreasedNormals(skinGeo, THREE.MathUtils.degToRad(34));
    skinGeo.dispose();
    return creased;
  };

  const bodyMesh = new THREE.Mesh(buildSymmetricSkin(gridHalf), bodyMat);
  bodyMesh.name = 'car_chassis_body';
  group.add(bodyMesh);

  // Inner dark wheelhouse arch splash liners positioned strictly inboard behind each wheel
  const linerGeo = new THREE.CylinderGeometry(archR * 0.86, archR * 0.86, 0.04, 20, 1, false, 0, Math.PI);
  linerGeo.rotateZ(Math.PI / 2);
  [
    [-W2 + wheelW * 1.18, R, zFrontAxle],
    [W2 - wheelW * 1.18, R, zFrontAxle],
    [-W2 + wheelW * 1.18, R, zRearAxle],
    [W2 - wheelW * 1.18, R, zRearAxle]
  ].forEach(([lx, ly, lz], idx) => {
    const liner = new THREE.Mesh(linerGeo, darkLinerMat);
    liner.position.set(lx, ly, lz);
    liner.name = `wheel_liner_${idx}`;
    group.add(liner);
  });

  // Separate sculpted Coons Patch front hood dome sitting cleanly above recessed hood bay
  const hoodMidZ = (zHoodStart + zHoodEnd) * 0.5;
  const hoodGeo = createCoonsPatch(
    [[0, beltH + 0.028, zHoodEnd + 0.05], [W2 * 0.58, beltH + 0.015, zHoodEnd + 0.05]],
    [[0, noseH + 0.032, zHoodStart - 0.05], [W2 * 0.48, noseH + 0.018, zHoodStart - 0.05]],
    [[0, noseH + 0.032, zHoodStart - 0.05], [0, THREE.MathUtils.lerp(noseH, beltH, 0.62) + 0.048, hoodMidZ], [0, beltH + 0.028, zHoodEnd + 0.05]],
    [[W2 * 0.48, noseH + 0.018, zHoodStart - 0.05], [W2 * 0.54, THREE.MathUtils.lerp(noseH, beltH, 0.58) + 0.026, hoodMidZ], [W2 * 0.58, beltH + 0.015, zHoodEnd + 0.05]],
    { thickness: 0.014, mirrorX: true, resU: 16, resV: 18 }
  );
  const hood = new THREE.Mesh(hoodGeo, bodyMat);
  hood.name = 'sculpted_hood_panel';
  group.add(hood);

  // Front carbon splitter lip & side aero rocker skirts
  const splitterGeo = createExtrudeSpline(
    [
      [-W2 * 0.86, zFrontTip - 0.38],
      [-W2 * 0.72, zFrontTip + 0.07],
      [0, zFrontTip + 0.11],
      [W2 * 0.72, zFrontTip + 0.07],
      [W2 * 0.86, zFrontTip - 0.38],
      [W2 * 0.7, zFrontTip - 0.44],
      [-W2 * 0.7, zFrontTip - 0.44]
    ],
    { depth: 0.032, curveMode: 'fillet', cornerRadius: 0.06, bevelSize: 0.008, bevelThickness: 0.008, bevelSegments: 2, curveSegments: 8 }
  );
  splitterGeo.rotateX(Math.PI / 2);
  const splitter = new THREE.Mesh(splitterGeo, trimMat);
  splitter.position.set(0, clearY - 0.025, 0);
  splitter.name = 'front_aero_splitter';
  group.add(splitter);

  const skirtLen = wheelbase - archR * 2.15;
  if (skirtLen > 0.35) {
    const skirtGeo = createRoundedBox(0.085, 0.048, skirtLen, 0.014, 2);
    [-W2 * 1.01, W2 * 1.01].forEach((sx, si) => {
      const skirt = new THREE.Mesh(skirtGeo, trimMat);
      skirt.position.set(sx, clearY + 0.01, (zFrontAxle + zRearAxle) * 0.5);
      skirt.name = si === 0 ? 'side_skirt_left' : 'side_skirt_right';
      group.add(skirt);
    });
  }

  // Rear diffuser valance + 4 aerodynamic strakes
  const diffuserBase = new THREE.Mesh(createRoundedBox(W * 0.78, 0.1, 0.2, 0.02, 2), trimMat);
  diffuserBase.position.set(0, clearY + 0.04, zRearTip + 0.06);
  diffuserBase.rotation.x = 0.2;
  diffuserBase.name = 'rear_diffuser';
  group.add(diffuserBase);
  const strakeGeo = createRoundedBox(0.016, 0.1, 0.2, 0.006, 2);
  [-0.36, -0.14, 0.14, 0.36].forEach((fx) => {
    const strake = new THREE.Mesh(strakeGeo, glossBlackMat);
    strake.position.set(fx, clearY + 0.032, zRearTip + 0.04);
    strake.rotation.x = 0.2;
    group.add(strake);
  });

  // Flush Curved Glass Panels (hollow shell cabin so interior seats/dash stay collision-free!)
  const roofHalfW = W2 * (isSuv ? 0.72 : 0.66);
  const beltCabHalfW = W2 * 0.88;
  const roofPeakZFront = THREE.MathUtils.lerp(cabinZRear, cabinZFront, isSuv ? 0.7 : 0.62);
  const roofPeakZRear = THREE.MathUtils.lerp(cabinZRear, cabinZFront, isSuv ? 0.18 : 0.32);

  // 1. Sloped curved front windshield
  const windshieldGeo = createCoonsPatch(
    [[0, roofH + 0.03, roofPeakZFront], [roofHalfW * 0.92, roofH + 0.006, roofPeakZFront]],
    [[0, beltH + 0.01, cabinZFront + 0.02], [beltCabHalfW * 0.85, beltH - 0.005, cabinZFront]],
    [[0, beltH + 0.01, cabinZFront + 0.02], [0, THREE.MathUtils.lerp(beltH, roofH, 0.56), (cabinZFront + roofPeakZFront) * 0.5], [0, roofH + 0.03, roofPeakZFront]],
    [[beltCabHalfW * 0.85, beltH - 0.005, cabinZFront], [THREE.MathUtils.lerp(beltCabHalfW * 0.85, roofHalfW * 0.92, 0.52), THREE.MathUtils.lerp(beltH, roofH, 0.53), (cabinZFront + roofPeakZFront) * 0.5], [roofHalfW * 0.92, roofH + 0.006, roofPeakZFront]],
    { thickness: 0.016, mirrorX: true, resU: 14, resV: 14 }
  );
  const windshield = new THREE.Mesh(windshieldGeo, glassMat);
  windshield.name = 'front_windshield_glass';
  group.add(windshield);

  // 2. Curved fastback rear glass
  const rearGlassGeo = createCoonsPatch(
    [[0, roofH + 0.03, roofPeakZRear], [roofHalfW * 0.92, roofH + 0.006, roofPeakZRear]],
    [[0, beltH + 0.015, cabinZRear - 0.02], [beltCabHalfW * 0.84, beltH - 0.005, cabinZRear]],
    [[0, beltH + 0.015, cabinZRear - 0.02], [0, THREE.MathUtils.lerp(beltH, roofH, 0.54), (cabinZRear + roofPeakZRear) * 0.5], [0, roofH + 0.03, roofPeakZRear]],
    [[beltCabHalfW * 0.84, beltH - 0.005, cabinZRear], [THREE.MathUtils.lerp(beltCabHalfW * 0.84, roofHalfW * 0.92, 0.5), THREE.MathUtils.lerp(beltH, roofH, 0.52), (cabinZRear + roofPeakZRear) * 0.5], [roofHalfW * 0.92, roofH + 0.006, roofPeakZRear]],
    { thickness: 0.016, mirrorX: true, resU: 14, resV: 14 }
  );
  const rearGlass = new THREE.Mesh(rearGlassGeo, glassMat);
  rearGlass.name = 'rear_windshield_glass';
  group.add(rearGlass);

  // 3. Flush side cabin windows (right mirrored across X -> left)
  const sideWinRGeo = createCoonsPatch(
    [[roofHalfW * 0.93, roofH + 0.006, roofPeakZFront - 0.02], [roofHalfW * 0.93, roofH + 0.006, roofPeakZRear + 0.02]],
    [[beltCabHalfW * 0.86, beltH, cabinZFront - 0.05], [beltCabHalfW * 0.86, beltH, cabinZRear + 0.05]],
    [[beltCabHalfW * 0.86, beltH, cabinZFront - 0.05], [roofHalfW * 0.93, roofH + 0.006, roofPeakZFront - 0.02]],
    [[beltCabHalfW * 0.86, beltH, cabinZRear + 0.05], [roofHalfW * 0.93, roofH + 0.006, roofPeakZRear + 0.02]],
    { thickness: 0.016, resU: 10, resV: 14 }
  );
  const sideWinR = new THREE.Mesh(sideWinRGeo, glassMat);
  sideWinR.name = 'side_window_right';
  const sideWinL = mirrorObjectX(sideWinR);
  sideWinL.name = 'side_window_left';
  group.add(sideWinR, sideWinL);

  // Sculpted painted roof cap skin sitting flush above greenhouse
  const roofSkinGeo = createCoonsPatch(
    [[0, roofH + 0.045, roofPeakZRear + 0.04], [roofHalfW * 0.94, roofH + 0.008, roofPeakZRear + 0.04]],
    [[0, roofH + 0.042, roofPeakZFront - 0.02], [roofHalfW * 0.92, roofH + 0.008, roofPeakZFront - 0.02]],
    [[0, roofH + 0.042, roofPeakZFront - 0.02], [0, roofH + 0.058, (roofPeakZFront + roofPeakZRear) * 0.5], [0, roofH + 0.045, roofPeakZRear + 0.04]],
    [[roofHalfW * 0.92, roofH + 0.008, roofPeakZFront - 0.02], [roofHalfW * 0.95, roofH + 0.016, (roofPeakZFront + roofPeakZRear) * 0.5], [roofHalfW * 0.94, roofH + 0.008, roofPeakZRear + 0.04]],
    { thickness: 0.025, mirrorX: true, resU: 14, resV: 14 }
  );
  const roofSkin = new THREE.Mesh(roofSkinGeo, bodyMat);
  roofSkin.name = 'roof_panel';
  group.add(roofSkin);

  // Sculpted A-pillars, C-pillars, & window framing swept along outer cabin arch
  const pillarSection: [number, number][] = [[-0.016, -0.014], [0.016, -0.014], [0.016, 0.014], [-0.016, 0.014]];
  const pillarRGeo = createSweepGeometry(
    pillarSection,
    [
      [beltCabHalfW * 0.91, beltH + 0.018, cabinZFront - 0.03],
      [roofHalfW * 0.985, roofH + 0.018, roofPeakZFront],
      [roofHalfW * 0.985, roofH + 0.018, roofPeakZRear],
      [beltCabHalfW * 0.91, beltH + 0.022, cabinZRear + 0.02]
    ],
    { segments: 18 }
  );
  const pillarR = new THREE.Mesh(pillarRGeo, glossBlackMat);
  pillarR.name = 'roof_pillar_right';
  const pillarL = mirrorObjectX(pillarR);
  pillarL.name = 'roof_pillar_left';
  group.add(pillarR, pillarL);

  // Recessed door shutline seam grooves & sculpted flush door handles
  const doorHandleGeo = createRoundedBox(0.038, 0.024, 0.16, 0.008, 2);
  const doorSeamGeo = createSweepGeometry(
    [[-0.006, -0.006], [0.006, -0.006], [0.006, 0.006], [-0.006, 0.006]],
    [
      [W2 * 0.97, beltH * 0.94, cabinZFront - 0.18],
      [W2 * 0.98, clearY + 0.16, cabinZFront - 0.18],
      [W2 * 0.98, clearY + 0.16, cabinZRear + 0.16],
      [W2 * 0.97, beltH * 0.94, cabinZRear + 0.16]
    ],
    { segments: 14, closedPath: false }
  );
  const seamR = new THREE.Mesh(doorSeamGeo, glossBlackMat);
  seamR.name = 'door_seam_right';
  const seamL = mirrorObjectX(seamR);
  seamL.name = 'door_seam_left';
  group.add(seamR, seamL);

  [-W2 * 0.98, W2 * 0.98].forEach((hx, hi) => {
    const handle = new THREE.Mesh(doorHandleGeo, chromeMat);
    handle.position.set(hx, beltH * 0.85, (cabinZFront + cabinZRear) * 0.35);
    handle.name = hi === 0 ? 'door_handle_left' : 'door_handle_right';
    group.add(handle);
  });

  // Interior Cabin (visible through tinted windshield & side windows)
  if (opts.includeInterior !== false) {
    const cabinInterior = new THREE.Group();
    cabinInterior.name = 'interior_cabin';
    const dash = new THREE.Mesh(
      createRoundedBox(W * 0.68, 0.16, 0.36, 0.04, 2),
      buildPBRMaterial({ preset: 'leather', color: opts.interiorColor ?? '#18181b' })
    );
    dash.position.set(0, beltH - 0.1, cabinZFront - 0.25);
    cabinInterior.add(dash);

    const cluster = DetailKit.gaugeCluster({ width: 0.32, height: 0.1 });
    cluster.position.set(-W * 0.17, beltH - 0.02, cabinZFront - 0.36);
    cabinInterior.add(cluster);

    const sw = ProceduralKit.steeringWheel({ radius: 0.15 });
    sw.position.set(-W * 0.17, beltH - 0.03, cabinZFront - 0.44);
    sw.rotation.x = -0.35;
    cabinInterior.add(sw);

    const seatL = ProceduralKit.sportSeat({ scale: 0.85, accentColor: opts.bodyColor ?? '#dc2626' });
    seatL.position.set(-W * 0.18, clearY + 0.06, (cabinZFront + cabinZRear) * 0.5 - 0.08);
    const seatR = ProceduralKit.sportSeat({ scale: 0.85, accentColor: opts.bodyColor ?? '#dc2626' });
    seatR.position.set(W * 0.18, clearY + 0.06, (cabinZFront + cabinZRear) * 0.5 - 0.08);
    cabinInterior.add(seatL, seatR);
    group.add(cabinInterior);
  }

  return {
    group,
    sockets: {
      wheelFL: [-W2 + wheelW * 0.36, R, zFrontAxle],
      wheelFR: [W2 - wheelW * 0.36, R, zFrontAxle],
      wheelRL: [-W2 + wheelW * 0.36, R, zRearAxle],
      wheelRR: [W2 - wheelW * 0.36, R, zRearAxle],
      headlightL: [-W2 * 0.62, noseH + 0.04, zFrontTip - 0.22],
      headlightR: [W2 * 0.62, noseH + 0.04, zFrontTip - 0.22],
      taillightL: [-W2 * 0.58, beltH * 0.88, zRearTip + 0.12],
      taillightR: [W2 * 0.58, beltH * 0.88, zRearTip + 0.12],
      grille: [0, clearY + (noseH - clearY) * 0.46, zFrontTip - 0.04],
      lowerGrille: [0, clearY + 0.09, zFrontTip - 0.03],
      mirrorL: [-beltCabHalfW * 0.9, beltH + 0.04, cabinZFront - 0.18],
      mirrorR: [beltCabHalfW * 0.9, beltH + 0.04, cabinZFront - 0.18],
      exhaustL: [-W2 * 0.52, clearY + 0.06, zRearTip + 0.04],
      exhaustR: [W2 * 0.52, clearY + 0.06, zRearTip + 0.04],
      spoiler: [0, beltH + 0.04, zRearTip + 0.22],
      frontPlate: [0, clearY + 0.16, zFrontTip + 0.02],
      rearPlate: [0, clearY + 0.28, zRearTip - 0.01],
      roofTop: [0, roofH + 0.06, (roofPeakZFront + roofPeakZRear) * 0.5],
      hoodTop: [0, (noseH + beltH) * 0.5 + 0.02, (zHoodStart + zHoodEnd) * 0.5]
    }
  };
}

/**
 * NACA 4-digit cambered aerodynamic wing/fin generator (jets, planes, drones, spoilers).
 */
export function buildWingAirfoil(opts: {
  span?: number;
  rootChord?: number;
  tipChord?: number;
  sweepBackDeg?: number;
  dihedralDeg?: number;
  thicknessRatio?: number;
  camber?: number;
  mirrorX?: boolean;
} = {}): THREE.BufferGeometry {
  const span = opts.span ?? 2.4;
  const cRoot = opts.rootChord ?? 1.1;
  const cTip = opts.tipChord ?? 0.45;
  const sweepZ = Math.tan(THREE.MathUtils.degToRad(opts.sweepBackDeg ?? 28)) * span;
  const dy = Math.tan(THREE.MathUtils.degToRad(opts.dihedralDeg ?? 4)) * span;
  const tRatio = opts.thicknessRatio ?? 0.12;
  const camber = opts.camber ?? 0.03;

  const nacaSection = (xFrac: number, chord: number): [number, number] => {
    const t = tRatio;
    const yt =
      5 * t * (0.2969 * Math.sqrt(xFrac) - 0.126 * xFrac - 0.3516 * xFrac * xFrac + 0.2843 * Math.pow(xFrac, 3) - 0.1015 * Math.pow(xFrac, 4));
    const yc = camber * (1 - Math.pow(2 * xFrac - 1, 2));
    return [yt * chord, yc * chord];
  };

  const makeStation = (spanX: number, chord: number, offsetZ: number, offsetY: number): Vec3Tuple[] => {
    const loop: Vec3Tuple[] = [];
    const n = 10;
    for (let i = 0; i <= n; i++) {
      const f = i / n;
      const [yt, yc] = nacaSection(f, chord);
      loop.push([spanX, offsetY + yc + yt, offsetZ + (0.5 - f) * chord]);
    }
    for (let i = n - 1; i >= 1; i--) {
      const f = i / n;
      const [yt, yc] = nacaSection(f, chord);
      loop.push([spanX, offsetY + yc - yt, offsetZ + (0.5 - f) * chord]);
    }
    return loop;
  };

  const s0 = makeStation(0, cRoot, 0, 0);
  const s1 = makeStation(span * 0.5, THREE.MathUtils.lerp(cRoot, cTip, 0.5), -sweepZ * 0.5, dy * 0.5);
  const s2 = makeStation(span, cTip, -sweepZ, dy);
  return createNurbsLoft([s0, s1, s2], {
    closedLoop: true,
    capEnds: true,
    mirrorX: Boolean(opts.mirrorX),
    resU: 24,
    resV: 16
  });
}

/**
 * Real involute/trapezoidal toothed mechanical spur gear with bore & spoke cutouts.
 */
export function buildMechanicalGear(opts: {
  module?: number;
  teeth?: number;
  thickness?: number;
  boreRadius?: number;
} = {}): THREE.BufferGeometry {
  const teeth = Math.max(6, Math.min(72, Math.round(opts.teeth ?? 20)));
  const mod = Math.max(0.01, opts.module ?? 0.04);
  const pitchR = (mod * teeth) * 0.5;
  const add = mod * 0.9;
  const ded = mod * 1.1;
  const rOut = pitchR + add;
  const rRoot = Math.max(0.05, pitchR - ded);
  const thick = opts.thickness ?? mod * 2.5;
  const pts: [number, number][] = [];

  for (let i = 0; i < teeth; i++) {
    const a0 = (i / teeth) * Math.PI * 2;
    const step = (Math.PI * 2) / teeth;
    pts.push([Math.cos(a0 + step * 0.1) * rRoot, Math.sin(a0 + step * 0.1) * rRoot]);
    pts.push([Math.cos(a0 + step * 0.25) * rOut, Math.sin(a0 + step * 0.25) * rOut]);
    pts.push([Math.cos(a0 + step * 0.5) * rOut, Math.sin(a0 + step * 0.5) * rOut]);
    pts.push([Math.cos(a0 + step * 0.65) * rRoot, Math.sin(a0 + step * 0.65) * rRoot]);
  }

  const bore = Math.min(rRoot * 0.65, opts.boreRadius ?? pitchR * 0.24);
  const holes: Array<Array<[number, number]>> = [];
  if (bore > 0.01) {
    const holePts: [number, number][] = Array.from({ length: 16 }, (_, k) => {
      const a = (k / 16) * Math.PI * 2;
      return [Math.cos(a) * bore, Math.sin(a) * bore];
    });
    holes.push(holePts);
  }
  return createExtrudeSpline(pts, {
    depth: thick,
    curveMode: 'polygon',
    bevel: true,
    bevelSize: Math.min(0.01, mod * 0.15),
    bevelThickness: Math.min(0.01, thick * 0.12),
    bevelSegments: 2,
    curveSegments: 4,
    holes
  });
}

/**
 * Recursive parametric tree builder with tapered spline bark branches & sculpted foliage pods.
 */
export function buildProceduralTree(opts: {
  height?: number;
  trunkRadius?: number;
  levels?: number;
  seed?: number;
  foliageColor?: string;
  barkColor?: string;
} = {}): THREE.Group {
  const h = opts.height ?? 3.8;
  const r0 = opts.trunkRadius ?? 0.24;
  const maxLvl = Math.max(1, Math.min(3, opts.levels ?? 2));
  let seed = (opts.seed ?? 101) >>> 0;
  const rand = () => {
    seed = (seed * 1664525 + 1013904223) >>> 0;
    return seed / 4294967296;
  };

  const g = new THREE.Group();
  g.name = 'procedural_tree';
  const barkMat = buildPBRMaterial({ preset: 'wood', color: opts.barkColor ?? '#5c4033' });
  const leafMat = buildPBRMaterial({ preset: 'subsurface', color: opts.foliageColor ?? '#2e7d32', roughness: 0.68, transmission: 0.15 });
  const sec: [number, number][] = Array.from({ length: 10 }, (_, k) => {
    const a = (k / 10) * Math.PI * 2;
    return [Math.cos(a), Math.sin(a)];
  });

  const growBranch = (origin: THREE.Vector3, dir: THREE.Vector3, len: number, rad: number, lvl: number) => {
    const mid = origin
      .clone()
      .addScaledVector(dir, len * 0.5)
      .add(new THREE.Vector3((rand() - 0.5) * len * 0.2, 0, (rand() - 0.5) * len * 0.2));
    const tip = origin.clone().addScaledVector(dir, len);
    const branchGeo = createSweepGeometry(
      sec,
      [[origin.x, origin.y, origin.z], [mid.x, mid.y, mid.z], [tip.x, tip.y, tip.z]],
      {
        segments: 12,
        scaleFn: (t) => rad * (1 - t * 0.58),
        capEnds: true
      }
    );
    g.add(new THREE.Mesh(branchGeo, barkMat));

    if (lvl >= maxLvl) {
      const pod = new THREE.Mesh(new THREE.IcosahedronGeometry(len * 0.62, 1), leafMat);
      pod.position.copy(tip);
      pod.scale.set(1.25, 0.85, 1.2);
      g.add(pod);
      return;
    }

    const subCount = 3;
    for (let i = 0; i < subCount; i++) {
      const yaw = (i / subCount) * Math.PI * 2 + rand() * 0.7;
      const spread = 0.45 + rand() * 0.35;
      const nextDir = new THREE.Vector3(
        dir.x + Math.cos(yaw) * spread,
        Math.max(0.45, dir.y * 0.85),
        dir.z + Math.sin(yaw) * spread
      ).normalize();
      growBranch(tip, nextDir, len * 0.68, rad * 0.6, lvl + 1);
    }
  };

  growBranch(new THREE.Vector3(0, 0, 0), new THREE.Vector3(0.03, 1, 0).normalize(), h * 0.48, r0, 0);
  return g;
}

export const SculptBuilders = {
  vehicleShell: buildVehicleShell,
  wingAirfoil: buildWingAirfoil,
  gear: buildMechanicalGear,
  tree: buildProceduralTree
};
