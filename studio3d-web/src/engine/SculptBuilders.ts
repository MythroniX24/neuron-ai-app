import * as THREE from 'three';
import { toCreasedNormals } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import type { MaterialSpec, Vec3Tuple } from '../types/studio';
import { buildPBRMaterial, getActiveSegmentScale } from './HdriAndPostFX';
import {
  bakeCavityAO,
  createCoonsPatch,
  createExtrudeSpline,
  createMultiLoft,
  createNurbsLoft,
  createRoundedBox,
  createSweepGeometry,
  createTaperedLathe,
  createWatertightLoft,
  enforceOutwardWinding,
  markSculptMethod,
  mirrorObjectX,
  safeMergeGeometries,
  seatObjectOnGround,
  unwrapObject3D
} from './ModelingDSL';
import { ProceduralKit } from './ProceduralKit';
import { DetailKit, TextureKit } from './DetailKit';

function sSeg(base: number, min = 6): number {
  return Math.max(min, Math.round(base * getActiveSegmentScale()));
}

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
  completeKit?: boolean;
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
  const isTrueSuv = style === 'suv';
  const isSuv = isTrueSuv || style === 'hatchback';
  const isHyper = style === 'hypercar';
  const isSedan = style === 'sedan';
  const L = opts.length ?? (isTrueSuv ? 4.82 : isSuv ? 4.42 : isSedan ? 4.72 : isHyper ? 4.54 : 4.48);
  const W = opts.width ?? (isTrueSuv ? 1.98 : isHyper || style === 'supercar' ? 2.0 : 1.88);
  const W2 = W * 0.5;
  const R = opts.wheelRadius ?? (isTrueSuv ? 0.39 : isSuv ? 0.36 : 0.34);
  const wheelW = opts.wheelWidth ?? (isTrueSuv ? 0.28 : isSuv ? 0.25 : 0.25);
  const wheelbase = opts.wheelbase ?? L * (isTrueSuv ? 0.61 : isSedan ? 0.61 : 0.625);
  const zFrontAxle = wheelbase * 0.52;
  const zRearAxle = -wheelbase * 0.48;
  const zFrontTip = L * 0.5;
  const zRearTip = -L * 0.5;

  const clearY = opts.groundClearance ?? (isTrueSuv ? 0.25 : isSuv ? 0.19 : isHyper ? 0.125 : 0.14);
  const noseH = opts.noseHeight ?? (isTrueSuv ? 0.92 : isSuv ? 0.84 : isSedan ? 0.72 : isHyper ? 0.49 : 0.55);
  const beltH = opts.beltHeight ?? (isTrueSuv ? 1.14 : isSuv ? 1.04 : isSedan ? 0.94 : 0.87);
  const roofH = opts.roofHeight ?? (isTrueSuv ? 1.76 : isSuv ? 1.56 : isSedan ? 1.43 : isHyper ? 1.18 : 1.24);
  const flare = opts.fenderFlare ?? (isHyper || style === 'supercar' ? 0.088 : isSuv ? 0.072 : 0.055);
  const cabinZFront = THREE.MathUtils.lerp(zRearTip, zFrontTip, opts.cabinStartFrac ?? (isTrueSuv ? 0.67 : isSuv ? 0.68 : isSedan ? 0.66 : isHyper ? 0.65 : 0.62));
  const cabinZRear = THREE.MathUtils.lerp(zRearTip, zFrontTip, opts.cabinEndFrac ?? (isTrueSuv ? 0.06 : isSuv ? 0.09 : isSedan ? 0.24 : 0.2));

  const bodyMat = buildPBRMaterial({
    preset: opts.bodyPreset ?? 'car_paint',
    color: opts.bodyColor ?? '#dc2626',
    vertexColors: true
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
    color: opts.glassColor ?? '#0b101b',
    opacity: 0.48
  });

  const group = new THREE.Group();
  group.name = `vehicle_shell_${style}`;
  group.userData.isSculptAssembly = true;

  // Wheel arch geometry parameters
  const archR = R * 1.16;
  const archHeightAt = (z: number, zAxle: number): number => {
    const dz = Math.abs(z - zAxle);
    if (dz >= archR) return 0;
    return Math.sqrt(Math.max(0, archR * archR - dz * dz));
  };
  const wheelWellMask = (z: number): { lift: number; browFlare: number; fenderEnvelopeY: number } => {
    const hF = archHeightAt(z, zFrontAxle);
    const hR = archHeightAt(z, zRearAxle);
    const h = Math.max(hF, hR);
    const dzF = Math.abs(z - zFrontAxle) / (archR * 1.38);
    const dzR = Math.abs(z - zRearAxle) / (archR * 1.44);
    const wF = dzF < 1 ? Math.pow(Math.cos(dzF * Math.PI * 0.5), 1.35) : 0;
    const wR = dzR < 1 ? Math.pow(Math.cos(dzR * Math.PI * 0.5), 1.35) : 0;
    const brow = Math.max(wF, wR) * flare;
    // Continuous outer fender crest envelope arching smoothly OVER both front & rear wheel cutouts
    const fenderEnvelopeY = Math.max(wF, wR) > 0.01 ? R + archR * (0.28 + 0.72 * Math.max(wF, wR)) + 0.072 : 0;
    return { lift: h > 0 ? R + h : 0, browFlare: brow, fenderEnvelopeY };
  };
  const halfSpanAt = (z: number): number => {
    const t = Math.max(0, Math.min(1, (z - zRearTip) / Math.max(0.1, zFrontTip - zRearTip)));
    const noseTaper = t > 0.8 ? Math.pow((t - 0.8) / 0.2, 1.8) * 0.16 : 0;
    const tailTaper = t < 0.14 ? Math.pow((0.14 - t) / 0.14, 1.6) * 0.11 : 0;
    return W2 - noseTaper - tailTaper + wheelWellMask(z).browFlare;
  };

  // Smooth lower bodywork longitudinal profile builder with TRUE open hollow cockpit tub
  const zHoodStart = zFrontTip - 0.14;
  const zHoodEnd = cabinZFront + 0.05;
  const zStations = 84;
  const uSamples = 20;
  const gridHalf: THREE.Vector3[][] = [];

  for (let iv = 0; iv <= zStations; iv++) {
    const t = iv / zStations; // 0 = rear tip, 1 = front tip
    const z = THREE.MathUtils.lerp(zRearTip, zFrontTip, t);
    const noseTaper = t > 0.78 ? Math.pow((t - 0.78) / 0.22, 1.75) * (isSuv ? 0.11 : 0.175) : 0;
    const tailTaper = t < 0.15 ? Math.pow((0.15 - t) / 0.15, 1.55) * (isSuv ? 0.07 : 0.115) : 0;
    const { lift, browFlare, fenderEnvelopeY } = wheelWellMask(z);

    // Beltline, hood, and rear trunk/deck elevation curve by body style
    const tCabFront = cabinZFrontNorm(cabinZFront, zRearTip, zFrontTip);
    const tCabRear = cabinZFrontNorm(cabinZRear, zRearTip, zFrontTip);
    const frontSlant = t > tCabFront
      ? THREE.MathUtils.lerp(
          beltH,
          noseH,
          Math.pow((t - tCabFront) / Math.max(0.08, 1 - tCabFront), isSuv ? 1.15 : 0.9)
        )
      : beltH + (isSuv ? 0.035 : 0.055) * Math.sin(t * Math.PI);

    const deckY =
      isSedan && t < tCabRear
        ? THREE.MathUtils.lerp(beltH * 0.92, beltH + 0.025, t / Math.max(0.08, tCabRear))
        : t < 0.15
          ? THREE.MathUtils.lerp(beltH + 0.055, beltH * 0.96, (0.15 - t) / 0.15)
          : frontSlant;
    const bottomY = Math.max(clearY + (t > 0.9 || t < 0.1 ? 0.038 : 0), lift > 0 ? lift : clearY);
    const halfSpan = W2 - noseTaper - tailTaper + browFlare;
    const crownX = Math.max(0.32, halfSpan * 0.82);
    // Deep wheelhouse recess so wheel barrels/tires sit cleanly clear inside arches
    const wellRecess = lift > 0 ? Math.min(wheelW * 1.14, (lift - clearY) * 0.72) : 0;

    // Fender crest ALWAYS arches cleanly above wheel wells (prevents open gaps above front/rear tires)
    const fenderCrestY = Math.max(deckY + 0.014, bottomY + 0.068, fenderEnvelopeY);
    const fenderShoulderY = Math.max(bottomY + 0.05, fenderCrestY * 0.935 + bottomY * 0.065);

    // Sculpted side door waist / air-channel pinch between front & rear arches
    const zWaistRear = zRearAxle + archR * 1.12;
    const zWaistFront = zFrontAxle - archR * 1.12;
    const cokePinch =
      !isSuv && lift <= 0 && z > zWaistRear && z < zWaistFront
        ? Math.sin((Math.PI * (z - zWaistRear)) / Math.max(0.25, zWaistFront - zWaistRear)) * (isHyper ? 0.062 : 0.048)
        : 0;

    // Hollow cockpit well cutout inside [cabinZRear .. cabinZFront] so painted chassis NEVER slices seats/dash
    const cabSpanRear = Math.min(Math.max(0, (z - (cabinZRear - 0.02)) / 0.11), 1);
    const cabSpanFront = Math.min(Math.max(0, (cabinZFront + 0.02 - z) / 0.11), 1);
    const smoothStep = (v: number) => v * v * (3 - 2 * v);
    const cockpitOpenFrac = smoothStep(cabSpanRear) * smoothStep(cabSpanFront);

    // Shallow center-only hood recess so Coons-patch hood panel fits flush between high outer fenders
    const inHoodBay = z >= cabinZFront - 0.02 && z <= zFrontTip - 0.1;
    const centerDrop = inHoodBay ? -0.026 : 0;
    const solidCenterDeckY = Math.max(clearY + 0.14, deckY + centerDrop);
    const sunkenFloorY = clearY + 0.068;
    const centerDeckY = THREE.MathUtils.lerp(solidCenterDeckY, sunkenFloorY, cockpitOpenFrac);
    const innerShoulderY = THREE.MathUtils.lerp(
      Math.max(bottomY > clearY + 0.05 ? fenderCrestY * 0.88 + solidCenterDeckY * 0.12 : solidCenterDeckY, solidCenterDeckY + 0.018),
      clearY + 0.12,
      cockpitOpenFrac
    );
    const doorSillCrestY = cockpitOpenFrac > 0.25 ? Math.max(fenderShoulderY, beltH * 0.99) : fenderCrestY;

    const yFrac = (frac: number) => {
      const lowBound = bottomY + 0.012 + frac * 0.042;
      return Math.max(lowBound, bottomY + (fenderShoulderY - bottomY) * frac);
    };
    const ctrlPts: Vec3Tuple[] = [
      [0, Math.max(clearY, bottomY * 0.25 + clearY * 0.75), z],
      [Math.max(0.24, halfSpan - wellRecess - 0.16), bottomY, z],
      [Math.max(0.32, halfSpan - wellRecess - 0.02), bottomY + 0.012, z],
      [Math.max(0.34, halfSpan - wellRecess * 0.42) * 0.96, yFrac(0.22), z],
      [halfSpan * (0.985 - cokePinch * 0.92), yFrac(0.49), z],
      [halfSpan * (1.012 - cokePinch * 0.28), yFrac(0.78), z],
      [halfSpan * 0.965, fenderShoulderY, z],
      [crownX * 0.985, doorSillCrestY, z],
      [THREE.MathUtils.lerp(crownX * 0.54, crownX * 0.76, cockpitOpenFrac), innerShoulderY, z],
      [0, centerDeckY, z]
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
    return markSculptMethod(creased, 'vehicle_body');
  };

  const bodyGeo = buildSymmetricSkin(gridHalf);
  bakeCavityAO(bodyGeo, 0.35);
  const bodyMesh = new THREE.Mesh(bodyGeo, bodyMat);
  bodyMesh.name = 'car_chassis_body';
  group.add(bodyMesh);

  // Flush body-hugging carbon-fiber wheel-arch lip trims clear outside tire sidewall
  const archLipGeo = markSculptMethod(new THREE.TorusGeometry(archR * 1.035, 0.011, 12, 32, Math.PI), 'kit_part');
  archLipGeo.rotateY(Math.PI / 2);
  const frontLipX = halfSpanAt(zFrontAxle) + 0.012;
  const rearLipX = halfSpanAt(zRearAxle) + 0.012;
  [
    [-frontLipX, R, zFrontAxle],
    [frontLipX, R, zFrontAxle],
    [-rearLipX, R, zRearAxle],
    [rearLipX, R, zRearAxle]
  ].forEach(([fx, fy, fz], idx) => {
    const lip = new THREE.Mesh(archLipGeo, trimMat);
    lip.position.set(fx, fy, fz);
    lip.name = `wheel_arch_flare_${idx}`;
    group.add(lip);
  });

  // Enclosed dark wheelhouse splash barrels & inner bulkheads strictly INBOARD of tire/rim clearance
  const linerWidth = 0.075;
  const linerGeo = markSculptMethod(
    new THREE.CylinderGeometry(archR * 0.96, archR * 0.96, linerWidth, 26, 1, false, 0, Math.PI),
    'kit_part'
  );
  linerGeo.rotateZ(Math.PI / 2);
  const linerCapGeo = markSculptMethod(new THREE.CircleGeometry(archR * 0.95, 24, 0, Math.PI), 'kit_part');
  linerCapGeo.rotateY(Math.PI / 2);
  const frontInboardX = halfSpanAt(zFrontAxle) - wheelW * 1.32;
  const rearInboardX = halfSpanAt(zRearAxle) - wheelW * 1.32;
  [
    [-frontInboardX, R, zFrontAxle, -1],
    [frontInboardX, R, zFrontAxle, 1],
    [-rearInboardX, R, zRearAxle, -1],
    [rearInboardX, R, zRearAxle, 1]
  ].forEach(([lx, ly, lz, sideSign], idx) => {
    const liner = new THREE.Mesh(linerGeo, darkLinerMat);
    liner.position.set(lx, ly, lz);
    liner.name = `wheel_liner_${idx}`;
    group.add(liner);

    const innerWall = new THREE.Mesh(linerCapGeo, darkLinerMat);
    innerWall.rotation.y = sideSign < 0 ? 0 : Math.PI;
    innerWall.position.set(lx - sideSign * (linerWidth * 0.52), ly, lz);
    innerWall.name = `wheel_liner_wall_${idx}`;
    group.add(innerWall);
  });

  // Separate sculpted Coons Patch front hood dome sitting seamlessly inside the high front fenders
  const hoodMidZ = (zHoodStart + zHoodEnd) * 0.5;
  const hoodGeo = createCoonsPatch(
    [[0, beltH + 0.02, zHoodEnd + 0.02], [W2 * 0.45, beltH + 0.008, zHoodEnd + 0.02]],
    [[0, noseH + 0.015, zHoodStart - 0.06], [W2 * 0.36, noseH + 0.002, zHoodStart - 0.06]],
    [[0, noseH + 0.015, zHoodStart - 0.06], [0, THREE.MathUtils.lerp(noseH, beltH, 0.58) + 0.032, hoodMidZ], [0, beltH + 0.02, zHoodEnd + 0.02]],
    [[W2 * 0.36, noseH + 0.002, zHoodStart - 0.06], [W2 * 0.42, THREE.MathUtils.lerp(noseH, beltH, 0.54) + 0.014, hoodMidZ], [W2 * 0.45, beltH + 0.008, zHoodEnd + 0.02]],
    { thickness: 0.012, mirrorX: true, resU: 16, resV: 18 }
  );
  bakeCavityAO(hoodGeo, 0.24);
  const hood = new THREE.Mesh(hoodGeo, bodyMat);
  hood.name = 'sculpted_hood_panel';
  group.add(hood);

  // Sculpted contoured front air-dam surround & rear taillight aero fascia (zero boxy slabs!)
  const frontNoseSpan = halfSpanAt(zFrontTip - 0.14) * 0.72;
  const frontFasciaGeo = createExtrudeSpline(
    [
      [-frontNoseSpan, clearY + 0.02],
      [-frontNoseSpan * 0.86, noseH - 0.08],
      [frontNoseSpan * 0.86, noseH - 0.08],
      [frontNoseSpan, clearY + 0.02]
    ],
    { depth: 0.12, curveMode: 'fillet', cornerRadius: 0.05, bevelSize: 0.015, bevelThickness: 0.015, bevelSegments: 2, curveSegments: 8 }
  );
  const frontFascia = new THREE.Mesh(frontFasciaGeo, darkLinerMat);
  frontFascia.position.set(0, 0, zFrontTip - 0.13);
  frontFascia.name = 'front_fascia_recess';
  group.add(frontFascia);

  const rearSpan = halfSpanAt(zRearTip + 0.12) * 0.78;
  const rearFasciaGeo = createExtrudeSpline(
    [
      [-rearSpan, beltH * 0.72],
      [-rearSpan * 0.94, beltH * 0.94],
      [rearSpan * 0.94, beltH * 0.94],
      [rearSpan, beltH * 0.72]
    ],
    { depth: 0.1, curveMode: 'fillet', cornerRadius: 0.035, bevelSize: 0.012, bevelThickness: 0.012, bevelSegments: 2, curveSegments: 8 }
  );
  const rearFascia = new THREE.Mesh(rearFasciaGeo, darkLinerMat);
  rearFascia.position.set(0, 0, zRearTip + 0.1);
  rearFascia.name = 'rear_fascia_panel';
  group.add(rearFascia);

  if (!isSuv && !isSedan) {
    // Aerodynamic carbon side intake aero blades ahead of rear wheels
    const bladeSection: [number, number][] = [
      [-0.018, -0.18],
      [0.024, -0.22],
      [0.028, 0.2],
      [-0.016, 0.16]
    ];
    const bladePath: Vec3Tuple[] = [
      [W2 * 0.93, clearY + 0.16, zRearAxle + archR * 1.15],
      [W2 * 0.97, beltH * 0.56, zRearAxle + archR * 1.2],
      [W2 * 0.92, beltH * 0.88, zRearAxle + archR * 1.1]
    ];
    const bladeR = new THREE.Mesh(
      createSweepGeometry(bladeSection, bladePath, { segments: 14, capEnds: true }),
      trimMat
    );
    bladeR.name = 'side_intake_right';
    const bladeL = mirrorObjectX(bladeR);
    bladeL.name = 'side_intake_left';
    group.add(bladeR, bladeL);
  }

  // Front carbon splitter lip & contoured side aero rocker skirts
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
  splitter.position.set(0, clearY - 0.02, 0);
  splitter.name = 'front_aero_splitter';
  group.add(splitter);

  const skirtLen = wheelbase - archR * 2.18;
  if (skirtLen > 0.35) {
    const skirtProfile: [number, number][] = [[-0.032, -0.02], [0.044, -0.02], [0.028, 0.026], [-0.028, 0.022]];
    const skirtRGeo = createSweepGeometry(
      skirtProfile,
      [
        [W2 * 0.96, clearY + 0.015, zRearAxle + archR * 1.1],
        [W2 * 0.93, clearY + 0.015, (zFrontAxle + zRearAxle) * 0.5],
        [W2 * 0.96, clearY + 0.015, zFrontAxle - archR * 1.1]
      ],
      { segments: 16, capEnds: true }
    );
    const skirtR = new THREE.Mesh(skirtRGeo, trimMat);
    skirtR.name = 'side_skirt_right';
    const skirtL = mirrorObjectX(skirtR);
    skirtL.name = 'side_skirt_left';
    group.add(skirtR, skirtL);
  }

  // Swept rear diffuser valance + aerodynamic strakes
  const diffGeo = createExtrudeSpline(
    [
      [-rearSpan * 0.96, -0.045],
      [rearSpan * 0.96, -0.045],
      [rearSpan * 0.88, 0.055],
      [-rearSpan * 0.88, 0.055]
    ],
    { depth: 0.18, curveMode: 'fillet', cornerRadius: 0.022, bevelSize: 0.008, bevelThickness: 0.008, bevelSegments: 2, curveSegments: 6 }
  );
  const diffuserBase = new THREE.Mesh(diffGeo, trimMat);
  diffuserBase.position.set(0, clearY + 0.045, zRearTip + 0.06);
  diffuserBase.rotation.x = 0.2;
  diffuserBase.name = 'rear_diffuser';
  group.add(diffuserBase);
  const strakeGeo = createRoundedBox(0.016, 0.09, 0.18, 0.006, 2);
  [-0.36, -0.14, 0.14, 0.36].forEach((fx) => {
    const strake = new THREE.Mesh(strakeGeo, glossBlackMat);
    strake.position.set(fx, clearY + 0.035, zRearTip + 0.045);
    strake.rotation.x = 0.2;
    group.add(strake);
  });

  // Flush Curved Glass Panels (true 2-box upright D-pillar glasshouse for SUV/hatchback vs fastback for coupe/supercar)
  const roofHalfW = W2 * (isSuv ? 0.78 : 0.66);
  const beltCabHalfW = W2 * (isSuv ? 0.90 : 0.88);
  const roofPeakZFront = THREE.MathUtils.lerp(cabinZRear, cabinZFront, isTrueSuv ? 0.74 : isSuv ? 0.7 : 0.62);
  const roofPeakZRear = THREE.MathUtils.lerp(cabinZRear, cabinZFront, isTrueSuv ? 0.07 : isSuv ? 0.12 : 0.32);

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

  // 3. Flush side cabin windows inset slightly inboard of pillars (right mirrored across X -> left)
  const sideWinRGeo = createCoonsPatch(
    [[roofHalfW * 0.89, roofH + 0.002, roofPeakZFront - 0.04], [roofHalfW * 0.89, roofH + 0.002, roofPeakZRear + 0.04]],
    [[beltCabHalfW * 0.835, beltH + 0.008, cabinZFront - 0.07], [beltCabHalfW * 0.835, beltH + 0.008, cabinZRear + 0.07]],
    [[beltCabHalfW * 0.835, beltH + 0.008, cabinZFront - 0.07], [roofHalfW * 0.89, roofH + 0.002, roofPeakZFront - 0.04]],
    [[beltCabHalfW * 0.835, beltH + 0.008, cabinZRear + 0.07], [roofHalfW * 0.89, roofH + 0.002, roofPeakZRear + 0.04]],
    { thickness: 0.012, resU: 10, resV: 14 }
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
  bakeCavityAO(roofSkinGeo, 0.22);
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

  if (isTrueSuv) {
    // True 2-box SUV signature: anodized roof rails, rugged side running boards & brushed skid plates
    const railLen = Math.max(0.8, roofPeakZFront - roofPeakZRear - 0.12);
    const railZ = (roofPeakZFront + roofPeakZRear) * 0.5;
    const railGeo = createRoundedBox(0.04, 0.042, railLen, 0.015, 2);
    [-roofHalfW * 0.82, roofHalfW * 0.82].forEach((rx, ri) => {
      const rail = new THREE.Mesh(railGeo, chromeMat);
      rail.position.set(rx, roofH + 0.055, railZ);
      rail.name = ri === 0 ? 'suv_roof_rail_left' : 'suv_roof_rail_right';
      group.add(rail);
    });

    const boardLen = Math.max(0.6, wheelbase - R * 2.7);
    const stepGeo = createRoundedBox(0.11, 0.032, boardLen, 0.012, 2);
    [-W2 * 1.03, W2 * 1.03].forEach((sx, si) => {
      const step = new THREE.Mesh(stepGeo, trimMat);
      step.position.set(sx, clearY - 0.01, (zFrontAxle + zRearAxle) * 0.5);
      step.name = si === 0 ? 'suv_running_board_left' : 'suv_running_board_right';
      group.add(step);
    });

    const frontSkid = new THREE.Mesh(createRoundedBox(W * 0.52, 0.075, 0.14, 0.02, 2), chromeMat);
    frontSkid.position.set(0, clearY + 0.01, zFrontTip - 0.07);
    frontSkid.rotation.x = -0.35;
    frontSkid.name = 'suv_front_skid_plate';
    const rearSkid = new THREE.Mesh(createRoundedBox(W * 0.54, 0.075, 0.14, 0.02, 2), chromeMat);
    rearSkid.position.set(0, clearY + 0.02, zRearTip + 0.07);
    rearSkid.rotation.x = 0.32;
    rearSkid.name = 'suv_rear_skid_plate';
    group.add(frontSkid, rearSkid);
  }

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

  // Opaque dark charcoal cabin cockpit liner/floor/bulkhead sitting cleanly inside sunken tub
  const cockpitTub = new THREE.Mesh(
    createRoundedBox(W * 0.68, 0.028, Math.max(0.9, cabinZFront - cabinZRear) * 0.88, 0.012, 2),
    darkLinerMat
  );
  cockpitTub.position.set(0, clearY + 0.082, (cabinZFront + cabinZRear) * 0.5);
  cockpitTub.name = 'cockpit_floor_tub';
  group.add(cockpitTub);

  const centerConsole = new THREE.Mesh(
    createRoundedBox(W * 0.11, 0.14, Math.max(0.7, cabinZFront - cabinZRear) * 0.68, 0.025, 2),
    glossBlackMat
  );
  centerConsole.position.set(0, clearY + 0.15, (cabinZFront + cabinZRear) * 0.5);
  centerConsole.name = 'center_console_tunnel';
  group.add(centerConsole);

  const rearBulkhead = new THREE.Mesh(
    createRoundedBox(W * 0.68, Math.max(0.28, roofH - beltH * 0.72), 0.07, 0.02, 2),
    darkLinerMat
  );
  rearBulkhead.position.set(0, beltH * 0.78, cabinZRear + 0.08);
  rearBulkhead.name = 'cockpit_rear_bulkhead';
  group.add(rearBulkhead);

  const headliner = new THREE.Mesh(
    createRoundedBox(roofHalfW * 1.44, 0.014, Math.max(0.45, roofPeakZFront - roofPeakZRear) * 0.78, 0.006, 2),
    darkLinerMat
  );
  headliner.position.set(0, roofH - 0.028, (roofPeakZFront + roofPeakZRear) * 0.5);
  headliner.name = 'interior_headliner';
  group.add(headliner);

  // Interior Cabin (fully clear & visible through tinted windshield & side windows)
  if (opts.includeInterior !== false) {
    const cabinInterior = new THREE.Group();
    cabinInterior.name = 'interior_cabin';
    const dash = new THREE.Mesh(
      createRoundedBox(W * 0.66, 0.16, 0.34, 0.04, 2),
      buildPBRMaterial({ preset: 'leather', color: opts.interiorColor ?? '#18181b' })
    );
    dash.position.set(0, beltH - 0.1, cabinZFront - 0.25);
    cabinInterior.add(dash);

    const cluster = DetailKit.gaugeCluster({ width: 0.32, height: 0.1 });
    cluster.position.set(-W * 0.17, beltH - 0.02, cabinZFront - 0.35);
    cabinInterior.add(cluster);

    const sw = ProceduralKit.steeringWheel({ radius: 0.145 });
    sw.position.set(-W * 0.17, beltH - 0.03, cabinZFront - 0.43);
    sw.rotation.x = -0.35;
    cabinInterior.add(sw);

    const seatL = ProceduralKit.sportSeat({ scale: 0.82, accentColor: opts.bodyColor ?? '#dc2626' });
    seatL.position.set(-W * 0.18, clearY + 0.095, (cabinZFront + cabinZRear) * 0.5 - 0.08);
    const seatR = ProceduralKit.sportSeat({ scale: 0.82, accentColor: opts.bodyColor ?? '#dc2626' });
    seatR.position.set(W * 0.18, clearY + 0.095, (cabinZFront + cabinZRear) * 0.5 - 0.08);
    cabinInterior.add(seatL, seatR);
    group.add(cabinInterior);
  }

  const hlSpanX = halfSpanAt(zFrontTip - 0.24) * 0.58;
  const tlSpanX = halfSpanAt(zRearTip + 0.14) * 0.58;
  const sockets: VehicleShellResult['sockets'] = {
    wheelFL: [-halfSpanAt(zFrontAxle) + wheelW * 0.52, R, zFrontAxle],
    wheelFR: [halfSpanAt(zFrontAxle) - wheelW * 0.52, R, zFrontAxle],
    wheelRL: [-halfSpanAt(zRearAxle) + wheelW * 0.52, R, zRearAxle],
    wheelRR: [halfSpanAt(zRearAxle) - wheelW * 0.52, R, zRearAxle],
    headlightL: [-hlSpanX, noseH - 0.008, zFrontTip - 0.24],
    headlightR: [hlSpanX, noseH - 0.008, zFrontTip - 0.24],
    taillightL: [-tlSpanX, beltH * 0.85, zRearTip + 0.13],
    taillightR: [tlSpanX, beltH * 0.85, zRearTip + 0.13],
    grille: [0, clearY + (noseH - clearY) * 0.44, zFrontTip - 0.06],
    lowerGrille: [0, clearY + 0.08, zFrontTip - 0.045],
    mirrorL: [-beltCabHalfW * 0.9, beltH + 0.04, cabinZFront - 0.18],
    mirrorR: [beltCabHalfW * 0.9, beltH + 0.04, cabinZFront - 0.18],
    exhaustL: [-rearSpan * 0.48, clearY + 0.055, zRearTip + 0.05],
    exhaustR: [rearSpan * 0.48, clearY + 0.055, zRearTip + 0.05],
    spoiler: [0, beltH + 0.035, zRearTip + 0.22],
    frontPlate: [0, clearY + 0.15, zFrontTip + 0.015],
    rearPlate: [0, clearY + 0.26, zRearTip - 0.005],
    roofTop: [0, roofH + 0.055, (roofPeakZFront + roofPeakZRear) * 0.5],
    hoodTop: [0, (noseH + beltH) * 0.5 + 0.015, (zHoodStart + zHoodEnd) * 0.5]
  };

  if (opts.completeKit) {
    const placePart = (obj: THREE.Object3D, pos: Vec3Tuple) => {
      obj.position.set(pos[0], pos[1], pos[2]);
      group.add(obj);
    };
    const caliperClr = opts.bodyColor ?? '#dc2626';
    const spokeStyle = style === 'suv' || style === 'sedan' ? 'multi' : 'y_spoke';
    placePart(ProceduralKit.wheel({ side: 'left', radius: R, width: wheelW, spokeStyle, caliperColor: caliperClr }), sockets.wheelFL);
    placePart(ProceduralKit.wheel({ side: 'right', radius: R, width: wheelW, spokeStyle, caliperColor: caliperClr }), sockets.wheelFR);
    placePart(ProceduralKit.wheel({ side: 'left', radius: R, width: wheelW, spokeStyle, caliperColor: caliperClr }), sockets.wheelRL);
    placePart(ProceduralKit.wheel({ side: 'right', radius: R, width: wheelW, spokeStyle, caliperColor: caliperClr }), sockets.wheelRR);

    const hlR = ProceduralKit.headlight({ width: 0.34, height: 0.11, depth: 0.2, sweptBackDeg: -14 });
    hlR.rotation.x = 0.22;
    placePart(hlR, sockets.headlightR);
    const hlL = mirrorObjectX(hlR);
    hlL.position.set(...sockets.headlightL);
    group.add(hlL);

    placePart(ProceduralKit.taillight({ width: 0.42, height: 0.1 }), sockets.taillightR);
    placePart(ProceduralKit.taillight({ width: 0.42, height: 0.1 }), sockets.taillightL);
    placePart(ProceduralKit.grille({ width: W * 0.48, height: 0.2 }), sockets.grille);
    placePart(ProceduralKit.grille({ width: W * 0.42, height: 0.1, chromeFrame: false }), sockets.lowerGrille);
    placePart(ProceduralKit.sideMirror({ side: 'left', paintColor: opts.bodyColor ?? '#dc2626' }), sockets.mirrorL);
    placePart(ProceduralKit.sideMirror({ side: 'right', paintColor: opts.bodyColor ?? '#dc2626' }), sockets.mirrorR);
    placePart(ProceduralKit.exhaustTip({ twin: true }), sockets.exhaustR);
    placePart(ProceduralKit.exhaustTip({ twin: true }), sockets.exhaustL);
    if (!isSuv) {
      placePart(ProceduralKit.spoiler({ width: W * 0.78 }), sockets.spoiler);
    }
    placePart(DetailKit.licensePlate({ text: 'NEURON GT' }), sockets.frontPlate);
    placePart(DetailKit.licensePlate({ text: 'NEURON GT', bgColor: '#facc15' }), sockets.rearPlate);
    placePart(DetailKit.ventLouvers({ width: 0.34, height: 0.12 }), sockets.hoodTop);
    placePart(DetailKit.antennaFin({ color: opts.bodyColor ?? '#dc2626' }), sockets.roofTop);
    const wiL = DetailKit.windshieldWiper({ width: 0.5 });
    wiL.position.set(-W * 0.16, beltH + 0.025, cabinZFront + 0.03);
    const wiR = DetailKit.windshieldWiper({ width: 0.5 });
    wiR.position.set(W * 0.16, beltH + 0.025, cabinZFront + 0.03);
    group.add(wiL, wiR);
    seatObjectOnGround(group, 0);
  }

  return { group, sockets };
}

export function buildCompleteVehicle(opts: VehicleShellOptions = {}): VehicleShellResult {
  return buildVehicleShell({ ...opts, completeKit: true });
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
  g.userData.isSculptAssembly = true;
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
      const pod = new THREE.Mesh(markSculptMethod(new THREE.IcosahedronGeometry(len * 0.62, 1), 'kit_part'), leafMat);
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

export interface CharacterRigResult {
  group: THREE.Group;
  sockets: {
    headTop: Vec3Tuple;
    chestFront: Vec3Tuple;
    backPack: Vec3Tuple;
    handL: Vec3Tuple;
    handR: Vec3Tuple;
    footL: Vec3Tuple;
    footR: Vec3Tuple;
  };
}

/**
 * Multi-part articulated humanoid / mech character rig with contoured NURBS torso,
 * armored chest plate, helmet + reflective visor, joint spheres, gauntlets & boots.
 */
export function buildCharacterRig(opts: {
  style?: 'robot' | 'stylized' | 'astronaut' | 'hero';
  height?: number;
  primaryColor?: string;
  secondaryColor?: string;
  accentColor?: string;
  visorColor?: string;
} = {}): CharacterRigResult {
  const s = (opts.height ?? 1.8) / 1.8;
  const g = new THREE.Group();
  g.name = `character_rig_${opts.style ?? 'hero'}`;
  g.userData.isSculptAssembly = true;

  const armorMat = buildPBRMaterial({
    preset: opts.style === 'robot' ? 'metal' : 'car_paint',
    color: opts.primaryColor ?? '#e2e8f0',
    roughness: 0.28,
    vertexColors: true
  });
  const suitMat = buildPBRMaterial({
    preset: 'fabric',
    color: opts.secondaryColor ?? '#1e293b',
    roughness: 0.78
  });
  const trimMat = buildPBRMaterial({ preset: 'metal', color: opts.accentColor ?? '#334155', metalness: 0.8, roughness: 0.24 });
  const visorMat = buildPBRMaterial({ preset: 'tinted_glass', color: opts.visorColor ?? '#0284c7', opacity: 0.85 });
  const glowMat = buildPBRMaterial({ preset: 'emissive', color: opts.visorColor ?? '#38bdf8', emissiveIntensity: 2.8 });
  const soleMat = buildPBRMaterial({ preset: 'rubber', color: '#09090b', roughness: 0.9 });

  const makeLatheLimb = (rBot: number, rMid: number, rTop: number, len: number, mat: THREE.Material, name: string) => {
    const geo = createTaperedLathe(
      [
        [rBot * 0.65, 0],
        [rBot, len * 0.08],
        [rMid, len * 0.55],
        [rTop, len * 0.92],
        [rTop * 0.72, len]
      ],
      { segments: 20 }
    );
    const m = new THREE.Mesh(geo, mat);
    m.name = name;
    return m;
  };

  // Sculpted NURBS torso (waist -> ribcage -> broad shoulders -> collar)
  const torsoGeo = createNurbsLoft(
    [
      [[-0.14 * s, 0.92 * s, -0.09 * s], [0.14 * s, 0.92 * s, -0.09 * s], [0.14 * s, 0.92 * s, 0.1 * s], [-0.14 * s, 0.92 * s, 0.1 * s]],
      [[-0.17 * s, 1.08 * s, -0.1 * s], [0.17 * s, 1.08 * s, -0.1 * s], [0.17 * s, 1.08 * s, 0.12 * s], [-0.17 * s, 1.08 * s, 0.12 * s]],
      [[-0.22 * s, 1.28 * s, -0.12 * s], [0.22 * s, 1.28 * s, -0.12 * s], [0.22 * s, 1.28 * s, 0.15 * s], [-0.22 * s, 1.28 * s, 0.15 * s]],
      [[-0.2 * s, 1.42 * s, -0.1 * s], [0.2 * s, 1.42 * s, -0.1 * s], [0.2 * s, 1.42 * s, 0.11 * s], [-0.2 * s, 1.42 * s, 0.11 * s]]
    ],
    { closedLoop: true, resU: 20, resV: 14, capEnds: true }
  );
  bakeCavityAO(torsoGeo, 0.3);
  const torso = new THREE.Mesh(torsoGeo, armorMat);
  torso.name = 'torso_chassis';
  g.add(torso);

  // Pelvis belt block & chest emblem plate (strictly small seam overlap <= 0.02m)
  const pelvisGeo = createRoundedBox(0.32 * s, 0.14 * s, 0.22 * s, 0.03 * s, 3);
  const pelvis = new THREE.Mesh(pelvisGeo, suitMat);
  pelvis.position.set(0, 0.86 * s, 0);
  pelvis.name = 'pelvis_block';
  g.add(pelvis);

  const chestCore = new THREE.Mesh(markSculptMethod(new THREE.TorusGeometry(0.042 * s, 0.012 * s, 12, 24), 'kit_part'), glowMat);
  chestCore.position.set(0, 1.26 * s, 0.155 * s);
  chestCore.name = 'chest_arc_core';
  g.add(chestCore);

  // Neck & sculpted helmet head + wrap-around visor
  const neck = makeLatheLimb(0.065 * s, 0.058 * s, 0.062 * s, 0.11 * s, suitMat, 'neck_column');
  neck.position.set(0, 1.41 * s, 0);
  g.add(neck);

  const helmetGeo = markSculptMethod(new THREE.SphereGeometry(0.14 * s, 24, 18), 'kit_part');
  helmetGeo.scale(0.92, 1.08, 1.02);
  bakeCavityAO(helmetGeo, 0.25);
  const helmet = new THREE.Mesh(helmetGeo, armorMat);
  helmet.position.set(0, 1.63 * s, 0.01 * s);
  helmet.name = 'helmet_shell';
  g.add(helmet);

  const visorGeo = createNurbsLoft(
    [
      [[-0.095 * s, 1.59 * s, 0.08 * s], [0, 1.58 * s, 0.158 * s], [0.095 * s, 1.59 * s, 0.08 * s]],
      [[-0.098 * s, 1.66 * s, 0.075 * s], [0, 1.665 * s, 0.156 * s], [0.098 * s, 1.66 * s, 0.075 * s]]
    ],
    { closedLoop: false, resU: 16, resV: 6, capEnds: false }
  );
  const visor = new THREE.Mesh(visorGeo, visorMat);
  visor.name = 'helmet_visor';
  g.add(visor);

  // Legs (hips -> thighs -> knees -> greaves -> boots with rubber soles)
  [-1, 1].forEach((side) => {
    const label = side < 0 ? 'left' : 'right';
    const xLeg = side * 0.115 * s;

    const hipJoint = new THREE.Mesh(markSculptMethod(new THREE.SphereGeometry(0.068 * s, 16, 12), 'kit_part'), trimMat);
    hipJoint.position.set(xLeg, 0.79 * s, 0);
    hipJoint.name = `hip_joint_${label}`;
    g.add(hipJoint);

    const thigh = makeLatheLimb(0.062 * s, 0.082 * s, 0.075 * s, 0.34 * s, suitMat, `thigh_${label}`);
    thigh.position.set(xLeg, 0.44 * s, 0);
    g.add(thigh);

    const knee = new THREE.Mesh(createRoundedBox(0.11 * s, 0.09 * s, 0.11 * s, 0.025 * s, 3), trimMat);
    knee.position.set(xLeg, 0.43 * s, 0.02 * s);
    knee.name = `knee_pad_${label}`;
    g.add(knee);

    const greaveGeo = createTaperedLathe(
      [[0.056 * s, 0], [0.064 * s, 0.08 * s], [0.076 * s, 0.24 * s], [0.066 * s, 0.33 * s], [0.054 * s, 0.35 * s]],
      { segments: 20 }
    );
    bakeCavityAO(greaveGeo, 0.28);
    const greave = new THREE.Mesh(greaveGeo, armorMat);
    greave.position.set(xLeg, 0.085 * s, 0);
    greave.name = `greave_${label}`;
    g.add(greave);

    const boot = new THREE.Mesh(createRoundedBox(0.125 * s, 0.07 * s, 0.22 * s, 0.022 * s, 3), trimMat);
    boot.position.set(xLeg, 0.055 * s, 0.035 * s);
    boot.name = `boot_upper_${label}`;
    g.add(boot);

    const sole = new THREE.Mesh(createRoundedBox(0.132 * s, 0.026 * s, 0.23 * s, 0.01 * s, 2), soleMat);
    sole.position.set(xLeg, 0.013 * s, 0.035 * s);
    sole.name = `boot_sole_${label}`;
    g.add(sole);

    // Arms (shoulder pauldron -> upper arm -> elbow -> gauntlet -> hand)
    const xSh = side * 0.265 * s;
    const pauldronGeo = createRoundedBox(0.13 * s, 0.12 * s, 0.15 * s, 0.035 * s, 3);
    bakeCavityAO(pauldronGeo, 0.26);
    const pauldron = new THREE.Mesh(pauldronGeo, armorMat);
    pauldron.position.set(xSh, 1.38 * s, 0);
    pauldron.name = `shoulder_pauldron_${label}`;
    g.add(pauldron);

    const upperArm = makeLatheLimb(0.048 * s, 0.056 * s, 0.058 * s, 0.25 * s, suitMat, `upper_arm_${label}`);
    upperArm.position.set(xSh, 1.11 * s, 0);
    g.add(upperArm);

    const elbow = new THREE.Mesh(markSculptMethod(new THREE.SphereGeometry(0.048 * s, 16, 12), 'kit_part'), trimMat);
    elbow.position.set(xSh, 1.1 * s, 0);
    elbow.name = `elbow_joint_${label}`;
    g.add(elbow);

    const gauntletGeo = createTaperedLathe(
      [[0.044 * s, 0], [0.052 * s, 0.06 * s], [0.058 * s, 0.18 * s], [0.05 * s, 0.24 * s]],
      { segments: 20 }
    );
    bakeCavityAO(gauntletGeo, 0.26);
    const gauntlet = new THREE.Mesh(gauntletGeo, armorMat);
    gauntlet.position.set(xSh, 0.85 * s, 0);
    gauntlet.name = `forearm_gauntlet_${label}`;
    g.add(gauntlet);

    const hand = new THREE.Mesh(createRoundedBox(0.075 * s, 0.09 * s, 0.085 * s, 0.02 * s, 3), trimMat);
    hand.position.set(xSh, 0.8 * s, 0.01 * s);
    hand.name = `hand_${label}`;
    g.add(hand);
  });

  seatObjectOnGround(g, 0);
  return {
    group: g,
    sockets: {
      headTop: [0, 1.8 * s, 0.01 * s],
      chestFront: [0, 1.26 * s, 0.18 * s],
      backPack: [0, 1.26 * s, -0.14 * s],
      handL: [-0.265 * s, 0.78 * s, 0.03 * s],
      handR: [0.265 * s, 0.78 * s, 0.03 * s],
      footL: [-0.115 * s, 0.02 * s, 0.04 * s],
      footR: [0.115 * s, 0.02 * s, 0.04 * s]
    }
  };
}

/**
 * Industrial-design hardware builder (laptop, mirrorless camera, smartphone, smartwatch, smart speaker)
 * with chamfered unibody aluminum chassis, knurled gears, crisp Canvas UI screens, and lens glass stacks.
 */
export function buildProductShell(opts: {
  style?: 'laptop' | 'phone' | 'camera' | 'watch' | 'speaker';
  primaryColor?: string;
  accentColor?: string;
  screenTitle?: string;
  scale?: number;
} = {}): THREE.Group {
  const style = opts.style ?? 'laptop';
  const sc = opts.scale ?? 1.0;
  const g = new THREE.Group();
  g.name = `product_shell_${style}`;
  g.userData.isSculptAssembly = true;

  const bodyMat = buildPBRMaterial({
    preset: 'brushed_metal',
    color: opts.primaryColor ?? '#cbd5e1',
    metalness: 0.85,
    roughness: 0.24
  });
  const darkMat = buildPBRMaterial({ preset: 'metal', color: opts.accentColor ?? '#18181b', metalness: 0.45, roughness: 0.35 });
  const rubberMat = buildPBRMaterial({ preset: 'rubber', color: '#09090b', roughness: 0.88 });
  const glassMat = buildPBRMaterial({ preset: 'tinted_glass', color: '#0f172a', opacity: 0.78 });

  const screenTex = TextureKit.cockpitScreen(opts.screenTitle ?? 'NEURON OS', '#38bdf8');
  const screenMat = new THREE.MeshStandardMaterial({
    map: screenTex,
    emissive: new THREE.Color('#ffffff'),
    emissiveMap: screenTex,
    emissiveIntensity: 0.9,
    roughness: 0.14,
    metalness: 0.05
  });
  screenMat.userData.preset = 'emissive';

  if (style === 'camera') {
    const body = new THREE.Mesh(createRoundedBox(0.68, 0.42, 0.22, 0.032, 3), bodyMat);
    body.position.set(0, 0.22, 0);
    body.name = 'camera_body';
    g.add(body);

    const leatherGrip = new THREE.Mesh(
      createRoundedBox(0.69, 0.26, 0.23, 0.025, 3),
      buildPBRMaterial({ preset: 'leather', color: '#18181b', roughness: 0.68 })
    );
    leatherGrip.position.set(0, 0.18, 0);
    leatherGrip.name = 'camera_grip_wrap';
    g.add(leatherGrip);

    const prism = new THREE.Mesh(createRoundedBox(0.24, 0.11, 0.18, 0.025, 3), darkMat);
    prism.position.set(0, 0.46, 0);
    prism.name = 'viewfinder_prism';
    g.add(prism);

    [-0.255, 0.255].forEach((dx, i) => {
      const dialGeo = buildMechanicalGear({ teeth: 28, module: 0.0052, thickness: 0.042, boreRadius: 0.01 });
      dialGeo.rotateX(Math.PI / 2);
      const dial = new THREE.Mesh(dialGeo, darkMat);
      dial.position.set(dx, 0.45, 0);
      dial.name = `control_dial_${i}`;
      g.add(dial);
    });

    const shutterBtn = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.026, 0.03, 0.022, 20), 'kit_part'), bodyMat);
    shutterBtn.position.set(0.24, 0.44, 0.075);
    shutterBtn.name = 'shutter_release_button';
    g.add(shutterBtn);

    const hotShoe = new THREE.Mesh(createRoundedBox(0.11, 0.016, 0.11, 0.005, 2), bodyMat);
    hotShoe.position.set(0, 0.52, 0);
    hotShoe.name = 'hot_shoe_mount';
    g.add(hotShoe);

    [-0.345, 0.345].forEach((sx, si) => {
      const eyelet = new THREE.Mesh(markSculptMethod(new THREE.TorusGeometry(0.024, 0.007, 10, 20), 'kit_part'), bodyMat);
      eyelet.rotation.y = Math.PI / 2;
      eyelet.position.set(sx, 0.33, 0);
      eyelet.name = `strap_eyelet_${si}`;
      g.add(eyelet);
    });

    [[-0.24, -0.06], [0.24, -0.06], [-0.24, 0.06], [0.24, 0.06]].forEach(([fx, fz], fi) => {
      const pad = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.022, 0.024, 0.012, 16), 'kit_part'), rubberMat);
      pad.position.set(fx, 0.006, fz);
      pad.name = `base_foot_${fi}`;
      g.add(pad);
    });

    const lensBarrelGeo = createTaperedLathe(
      [[0.15, 0], [0.16, 0.04], [0.145, 0.14], [0.14, 0.22], [0.125, 0.24]],
      { segments: 28 }
    );
    lensBarrelGeo.rotateX(Math.PI / 2);
    const barrel = new THREE.Mesh(lensBarrelGeo, darkMat);
    barrel.position.set(0.03, 0.21, 0.11);
    barrel.name = 'prime_lens_barrel';
    g.add(barrel);

    const apertureCollar = new THREE.Mesh(
      buildMechanicalGear({ teeth: 40, module: 0.0072, thickness: 0.045, boreRadius: 0.125 }),
      darkMat
    );
    apertureCollar.position.set(0.03, 0.21, 0.19);
    apertureCollar.name = 'knurled_focus_collar';
    g.add(apertureCollar);

    const focusRing = new THREE.Mesh(markSculptMethod(new THREE.TorusGeometry(0.148, 0.012, 12, 32), 'kit_part'), buildPBRMaterial({ preset: 'emissive', color: '#ef4444', emissiveIntensity: 0.6 }));
    focusRing.position.set(0.03, 0.21, 0.26);
    focusRing.name = 'lens_red_ring';
    g.add(focusRing);

    const frontOptic = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.12, 0.12, 0.02, 28), 'kit_part'), glassMat);
    frontOptic.rotation.x = Math.PI / 2;
    frontOptic.position.set(0.03, 0.21, 0.34);
    frontOptic.name = 'lens_front_glass';
    g.add(frontOptic);

    const rearLcd = new THREE.Mesh(createRoundedBox(0.42, 0.26, 0.018, 0.01, 2), screenMat);
    rearLcd.position.set(-0.04, 0.2, -0.112);
    rearLcd.rotation.y = Math.PI;
    rearLcd.name = 'rear_lcd_display';
    g.add(rearLcd);
  } else if (style === 'phone') {
    const frame = new THREE.Mesh(createRoundedBox(0.38, 0.78, 0.042, 0.028, 4), bodyMat);
    frame.position.set(0, 0.4, 0);
    frame.name = 'phone_titanium_frame';
    g.add(frame);

    const display = new THREE.Mesh(createRoundedBox(0.35, 0.74, 0.008, 0.018, 3), screenMat);
    display.position.set(0, 0.4, 0.021);
    display.name = 'oled_display';
    g.add(display);

    const plateau = new THREE.Mesh(createRoundedBox(0.16, 0.16, 0.016, 0.025, 3), darkMat);
    plateau.position.set(-0.08, 0.66, -0.024);
    plateau.name = 'camera_island';
    g.add(plateau);

    [
      [-0.11, 0.69],
      [-0.11, 0.63],
      [-0.05, 0.66]
    ].forEach(([lx, ly], idx) => {
      const ring = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.024, 0.024, 0.016, 20), 'kit_part'), glassMat);
      ring.rotation.x = Math.PI / 2;
      ring.position.set(lx, ly, -0.032);
      ring.name = `camera_lens_${idx}`;
      g.add(ring);
    });
  } else if (style === 'speaker' || style === 'watch') {
    const baseGeo = createTaperedLathe(
      [[0.18, 0], [0.22, 0.04], [0.24, 0.25], [0.22, 0.48], [0.19, 0.52], [0, 0.52]],
      { segments: 32 }
    );
    const body = new THREE.Mesh(baseGeo, style === 'watch' ? bodyMat : darkMat);
    body.name = 'acoustic_enclosure';
    g.add(body);

    const grilleBand = new THREE.Mesh(
      markSculptMethod(new THREE.CylinderGeometry(0.242, 0.242, 0.36, 32, 1, false), 'kit_part'),
      buildPBRMaterial({ preset: 'fabric', color: '#334155', roughness: 0.88 })
    );
    grilleBand.position.set(0, 0.26, 0);
    grilleBand.name = 'woven_grille_mesh';
    g.add(grilleBand);

    const topPlate = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.18, 0.19, 0.02, 28), 'kit_part'), screenMat);
    topPlate.position.set(0, 0.522, 0);
    topPlate.name = 'top_control_dial';
    g.add(topPlate);

    const ledRing = new THREE.Mesh(markSculptMethod(new THREE.TorusGeometry(0.185, 0.01, 12, 32), 'kit_part'), buildPBRMaterial({ preset: 'emissive', color: '#38bdf8', emissiveIntensity: 2.2 }));
    ledRing.rotation.x = Math.PI / 2;
    ledRing.position.set(0, 0.52, 0);
    ledRing.name = 'status_led_ring';
    g.add(ledRing);
  } else {
    // Precision Unibody Laptop (default)
    const deck = new THREE.Mesh(createRoundedBox(1.18, 0.048, 0.82, 0.02, 3), bodyMat);
    deck.position.set(0, 0.036, 0);
    deck.name = 'unibody_bottom_deck';
    g.add(deck);

    // 4 rubber feet seating chassis cleanly
    [
      [-0.5, -0.34],
      [0.5, -0.34],
      [-0.5, 0.34],
      [0.5, 0.34]
    ].forEach(([fx, fz], idx) => {
      const foot = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.026, 0.026, 0.014, 16), 'kit_part'), rubberMat);
      foot.position.set(fx, 0.007, fz);
      foot.name = `rubber_foot_${idx}`;
      g.add(foot);
    });

    // Recessed trackpad & multi-row sculpted keycap island
    const trackpad = new THREE.Mesh(createRoundedBox(0.42, 0.008, 0.25, 0.012, 2), glassMat);
    trackpad.position.set(0, 0.06, 0.23);
    trackpad.name = 'glass_trackpad';
    g.add(trackpad);

    const kbWell = new THREE.Mesh(createRoundedBox(0.92, 0.008, 0.36, 0.012, 2), darkMat);
    kbWell.position.set(0, 0.058, -0.09);
    kbWell.name = 'keyboard_recess';
    g.add(kbWell);

    // Sculpted individual chiclet keys + spacebar
    const keyGeo = createRoundedBox(0.068, 0.012, 0.062, 0.006, 2);
    for (let row = 0; row < 3; row++) {
      for (let col = 0; col < 10; col++) {
        const key = new THREE.Mesh(keyGeo, rubberMat);
        key.position.set(-0.378 + col * 0.084, 0.065, -0.21 + row * 0.078);
        key.name = `keycap_${row}_${col}`;
        g.add(key);
      }
    }
    const spacebar = new THREE.Mesh(createRoundedBox(0.38, 0.012, 0.062, 0.006, 2), rubberMat);
    spacebar.position.set(0, 0.065, 0.03);
    spacebar.name = 'keycap_spacebar';
    g.add(spacebar);

    [-0.51, 0.51].forEach((sx, si) => {
      const spk = new THREE.Mesh(createRoundedBox(0.09, 0.006, 0.34, 0.01, 2), darkMat);
      spk.position.set(sx, 0.061, -0.09);
      spk.name = `speaker_grille_${si}`;
      g.add(spk);
    });

    const camDot = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.012, 0.012, 0.01, 16), 'kit_part'), glassMat);
    camDot.rotation.x = Math.PI / 2;
    camDot.position.set(0, 0.77, 0.013);
    // attach to lidPivot below so it tilts with display!

    // Precision hinge barrel + opened lid assembly tilted at 108°
    const hinge = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.02, 0.02, 0.86, 20), 'kit_part'), darkMat);
    hinge.rotation.z = Math.PI / 2;
    hinge.position.set(0, 0.066, -0.39);
    hinge.name = 'display_hinge';
    g.add(hinge);

    const lidPivot = new THREE.Group();
    lidPivot.position.set(0, 0.066, -0.39);
    lidPivot.rotation.x = -0.28;
    const lidShell = new THREE.Mesh(createRoundedBox(1.18, 0.78, 0.024, 0.018, 3), bodyMat);
    lidShell.position.set(0, 0.395, 0);
    lidShell.name = 'display_aluminum_lid';
    lidPivot.add(lidShell);

    const oledScreen = new THREE.Mesh(createRoundedBox(1.12, 0.7, 0.008, 0.01, 2), screenMat);
    oledScreen.position.set(0, 0.4, 0.012);
    oledScreen.name = 'oled_screen_panel';
    lidPivot.add(oledScreen);

    camDot.name = 'webcam_optic';
    lidPivot.add(camDot);
    g.add(lidPivot);
  }

  g.scale.setScalar(sc);
  seatObjectOnGround(g, 0);
  return g;
}

/**
 * Architectural bay / temple archway generator with stepped stone plinth, fluted lathe columns,
 * beveled keystone extrudeSpline arch, multi-pane glass transom & cornice entablature.
 */
export function buildArchBay(opts: {
  style?: 'classical' | 'modern' | 'gothic' | 'pavilion';
  width?: number;
  height?: number;
  depth?: number;
  stoneColor?: string;
  trimColor?: string;
  glowInterior?: boolean;
} = {}): THREE.Group {
  const style = opts.style ?? 'classical';
  const W = opts.width ?? 3.6;
  const H = opts.height ?? 3.8;
  const D = opts.depth ?? 1.2;
  const g = new THREE.Group();
  g.name = `arch_bay_${style}`;
  g.userData.isSculptAssembly = true;

  const stoneMat = buildPBRMaterial({
    preset: 'stone',
    color: opts.stoneColor ?? '#e7e5e4',
    roughness: 0.74,
    vertexColors: true
  });
  const marbleMat = buildPBRMaterial({ preset: 'marble', color: '#f5f5f4', roughness: 0.24 });
  const trimMat = buildPBRMaterial({ preset: 'metal', color: opts.trimColor ?? '#334155', metalness: 0.78, roughness: 0.28 });
  const glowGlassMat = buildPBRMaterial({
    preset: opts.glowInterior === false ? 'tinted_glass' : 'emissive',
    color: opts.glowInterior === false ? '#0f172a' : '#fef08a',
    emissive: '#f59e0b',
    emissiveIntensity: opts.glowInterior === false ? 0 : 1.15
  });

  // 2-stepped plinth platform
  const step1Geo = createRoundedBox(W + 0.56, 0.18, D + 0.48, 0.03, 2);
  bakeCavityAO(step1Geo, 0.28);
  const step1 = new THREE.Mesh(step1Geo, stoneMat);
  step1.position.set(0, 0.09, 0);
  step1.name = 'plinth_lower';
  g.add(step1);

  const step2Geo = createRoundedBox(W + 0.26, 0.16, D + 0.22, 0.025, 2);
  bakeCavityAO(step2Geo, 0.25);
  const step2 = new THREE.Mesh(step2Geo, stoneMat);
  step2.position.set(0, 0.26, 0);
  step2.name = 'plinth_upper';
  g.add(step2);

  // Paired columns (Torus base + tapered entasis shaft + Doric/modern capital)
  const colY0 = 0.34;
  const colH = H - 0.95;
  [-W * 0.38, W * 0.38].forEach((cx, ci) => {
    [-D * 0.26, D * 0.26].forEach((cz, ri) => {
      const colPedestal = new THREE.Mesh(createRoundedBox(0.42, 0.14, 0.42, 0.02, 2), marbleMat);
      colPedestal.position.set(cx, colY0 + 0.07, cz);
      colPedestal.name = `column_base_${ci}_${ri}`;
      g.add(colPedestal);

      const shaftGeo = createTaperedLathe(
        [
          [0.16, 0],
          [0.14, colH * 0.08],
          [0.135, colH * 0.45],
          [0.122, colH * 0.88],
          [0.155, colH * 0.96],
          [0.165, colH]
        ],
        { segments: 24 }
      );
      bakeCavityAO(shaftGeo, 0.25);
      const shaft = new THREE.Mesh(shaftGeo, stoneMat);
      shaft.position.set(cx, colY0 + 0.14, cz);
      shaft.name = `column_shaft_${ci}_${ri}`;
      g.add(shaft);
    });
  });

  // Sculpted arch lintel + beveled keystone profile
  const archSpan = W * 0.62;
  const archTopY = colY0 + 0.14 + colH;
  const archRadius = archSpan * 0.5;
  const archPts: [number, number][] = [];
  const segs = 14;
  for (let i = 0; i <= segs; i++) {
    const a = (i / segs) * Math.PI;
    archPts.push([Math.cos(a) * (archRadius + 0.24), Math.sin(a) * (archRadius + 0.22) + 0.18]);
  }
  archPts.push([-archRadius - 0.24, 0], [-archRadius, 0]);
  for (let i = segs; i >= 0; i--) {
    const a = (i / segs) * Math.PI;
    archPts.push([Math.cos(a) * archRadius, Math.sin(a) * archRadius]);
  }
  archPts.push([archRadius + 0.24, 0]);

  const archGeo = createExtrudeSpline(archPts, {
    depth: D * 0.72,
    curveMode: 'spline',
    bevelSize: 0.02,
    bevelThickness: 0.02,
    bevelSegments: 2,
    curveSegments: 6
  });
  bakeCavityAO(archGeo, 0.3);
  const archMesh = new THREE.Mesh(archGeo, stoneMat);
  archMesh.position.set(0, archTopY - 0.06, -D * 0.36);
  archMesh.name = 'sculpted_arch_voussoir';
  g.add(archMesh);

  // Interior glass lantern transom + metallic mullions
  const glassPane = new THREE.Mesh(createRoundedBox(archSpan * 0.92, colH * 0.88, 0.06, 0.015, 2), glowGlassMat);
  glassPane.position.set(0, colY0 + 0.14 + colH * 0.44, 0);
  glassPane.name = 'transom_glow_glass';
  g.add(glassPane);

  [-archSpan * 0.22, 0, archSpan * 0.22].forEach((mx, mi) => {
    const bar = new THREE.Mesh(createRoundedBox(0.055, colH * 0.9, 0.11, 0.01, 2), trimMat);
    bar.position.set(mx, colY0 + 0.14 + colH * 0.45, 0);
    bar.name = `mullion_v_${mi}`;
    g.add(bar);
  });

  // Cornice roof entablature
  const roofTopY = archTopY + archRadius + 0.36;
  const friezeGeo = createRoundedBox(W + 0.2, 0.22, D + 0.14, 0.025, 2);
  bakeCavityAO(friezeGeo, 0.22);
  const frieze = new THREE.Mesh(friezeGeo, stoneMat);
  frieze.position.set(0, roofTopY, 0);
  frieze.name = 'cornice_frieze';
  g.add(frieze);

  const capGeo = createRoundedBox(W + 0.44, 0.16, D + 0.36, 0.03, 3);
  const cap = new THREE.Mesh(capGeo, marbleMat);
  cap.position.set(0, roofTopY + 0.18, 0);
  cap.name = 'cornice_roof_cap';
  g.add(cap);

  seatObjectOnGround(g, 0);
  return g;
}

export interface SpacecraftOptions {
  style?: 'fighter' | 'interceptor' | 'shuttle' | 'freighter';
  length?: number;
  wingspan?: number;
  hullColor?: string;
  canopyColor?: string;
  accentColor?: string;
  glowColor?: string;
  weaponLoadout?: boolean;
}

export interface SpacecraftResult {
  group: THREE.Group;
  sockets: {
    cockpitCenter: Vec3Tuple;
    thrusterL: Vec3Tuple;
    thrusterR: Vec3Tuple;
    wingTipL: Vec3Tuple;
    wingTipR: Vec3Tuple;
    hardpointL: Vec3Tuple;
    hardpointR: Vec3Tuple;
    bellyMount: Vec3Tuple;
  };
}

/**
 * Watertight multi-panel spacecraft / starfighter generator with swept wings,
 * dual afterburner nacelles, tinted cockpit canopy, dorsal intake & panel-line PBR.
 */
export function buildSpacecraftAssembly(opts: SpacecraftOptions = {}): SpacecraftResult {
  const style = opts.style ?? 'fighter';
  const L = opts.length ?? (style === 'freighter' ? 8.2 : style === 'shuttle' ? 7.0 : 6.4);
  const span = opts.wingspan ?? (style === 'interceptor' ? 5.8 : style === 'freighter' ? 6.2 : 5.4);
  const hullW = style === 'freighter' ? 1.55 : style === 'shuttle' ? 1.28 : 0.92;
  const g = new THREE.Group();
  g.name = `spacecraft_${style}`;
  g.userData.isSculptAssembly = true;

  const hullMat = buildPBRMaterial({
    preset: 'brushed_metal',
    proceduralTexture: 'panel_lines',
    color: opts.hullColor ?? '#cbd5e1',
    metalness: 0.72,
    roughness: 0.28,
    triplanar: true,
    triplanarScale: 0.65
  });
  const accentMat = buildPBRMaterial({
    preset: 'car_paint',
    color: opts.accentColor ?? '#ea580c',
    roughness: 0.22
  });
  const darkMat = buildPBRMaterial({ preset: 'carbon_fiber', color: '#18181b', roughness: 0.34 });
  const canopyMat = buildPBRMaterial({
    preset: 'tinted_glass',
    color: opts.canopyColor ?? '#0284c7',
    opacity: 0.62,
    roughness: 0.04
  });
  const plasmaMat = buildPBRMaterial({
    preset: 'led_glow',
    color: opts.glowColor ?? '#38bdf8',
    emissive: opts.glowColor ?? '#38bdf8',
    emissiveIntensity: 3.6
  });

  // 1. Watertight tapered loft fuselage (+Z forward nose -> -Z stern)
  const makeStation = (z: number, w: number, h: number, yOff = 0, chine = 0.62): Vec3Tuple[] => [
    [0, yOff + h, z],
    [w * chine, yOff + h * 0.72, z],
    [w, yOff + h * 0.12, z],
    [w * 0.85, yOff - h * 0.48, z],
    [0, yOff - h * 0.65, z],
    [-w * 0.85, yOff - h * 0.48, z],
    [-w, yOff + h * 0.12, z],
    [-w * chine, yOff + h * 0.72, z]
  ];
  const noseZ = L * 0.52;
  const tailZ = -L * 0.48;
  const fuselageSections: Vec3Tuple[][] = [
    Array.from({ length: 8 }, () => [0, 0.36, noseZ] as Vec3Tuple),
    makeStation(L * 0.34, hullW * 0.28, 0.24, 0.38),
    makeStation(L * 0.12, hullW * 0.68, 0.44, 0.46),
    makeStation(-L * 0.12, hullW * 0.96, 0.52, 0.48),
    makeStation(-L * 0.34, hullW * 0.84, 0.44, 0.46),
    makeStation(tailZ, hullW * 0.6, 0.3, 0.44)
  ];
  const fuselageGeo = createWatertightLoft(fuselageSections, {
    resU: sSeg(20, 10),
    resV: sSeg(24, 12),
    creaseAngleDeg: 38
  });
  bakeCavityAO(fuselageGeo, 0.24);
  const fuselage = new THREE.Mesh(fuselageGeo, hullMat);
  fuselage.name = 'spacecraft_fuselage';
  g.add(fuselage);

  // 2. Sculpted cockpit canopy
  const cockpitY = 0.86;
  const cockpitZ = L * 0.08;
  const canopyGeo = createTaperedLathe(
    [
      [0, -0.82],
      [0.34, -0.62],
      [0.42, -0.15],
      [0.36, 0.35],
      [0.18, 0.72],
      [0, 0.86]
    ],
    { segments: sSeg(24, 12), squash: [0.95, 1.0, 0.52] }
  );
  canopyGeo.rotateX(Math.PI / 2);
  const canopy = new THREE.Mesh(canopyGeo, canopyMat);
  canopy.position.set(0, cockpitY, cockpitZ);
  canopy.name = 'cockpit_canopy';
  canopy.userData.allowOpenShell = true;
  canopy.userData.attachedTo = 'spacecraft_fuselage';
  g.add(canopy);

  // Canopy structural frame trim ring
  const frameGeo = createRoundedBox(hullW * 0.72, 0.06, 1.35, 0.025, 2);
  const canopyFrame = new THREE.Mesh(frameGeo, darkMat);
  canopyFrame.position.set(0, cockpitY - 0.1, cockpitZ - 0.04);
  canopyFrame.name = 'canopy_coaming';
  canopyFrame.userData.attachedTo = 'spacecraft_fuselage';
  g.add(canopyFrame);

  // 3. Swept main wings (left + right mirrored pair)
  const wingRootX = hullW * 0.72;
  const wingSpanOne = Math.max(0.8, span * 0.5 - wingRootX);
  const wingGeoL = createExtrudeSpline(
    [
      [0, 0.72],
      [wingSpanOne, style === 'interceptor' ? 0.55 : -0.45],
      [wingSpanOne, style === 'interceptor' ? -0.25 : -1.05],
      [0, -0.92]
    ],
    { depth: 0.09, bevel: true, bevelSize: 0.022, bevelThickness: 0.022, bevelSegments: 2, curveMode: 'fillet', cornerRadius: 0.08 }
  );
  wingGeoL.rotateX(Math.PI / 2);
  const wingL = new THREE.Mesh(wingGeoL, hullMat);
  wingL.position.set(wingRootX, 0.44, -L * 0.1);
  wingL.name = 'main_wing_L';
  wingL.userData.attachedTo = 'spacecraft_fuselage';

  const wingR = mirrorObjectX(wingL);
  wingR.name = 'main_wing_R';
  wingR.userData.attachedTo = 'spacecraft_fuselage';
  g.add(wingL, wingR);

  // Accent wingtip stripes + stabilizer fins anchored directly onto the swept wing trailing chord
  const spanRatio = 0.72;
  const wingLeadZTip = style === 'interceptor' ? 0.55 : -0.45;
  const wingTrailZTip = style === 'interceptor' ? -0.25 : -1.05;
  const zLeadAtSpan = THREE.MathUtils.lerp(0.72, wingLeadZTip, spanRatio);
  const zTrailAtSpan = THREE.MathUtils.lerp(-0.92, wingTrailZTip, spanRatio);
  const stripeLen = Math.max(0.32, Math.abs(zLeadAtSpan - zTrailAtSpan) * 0.72);
  const stripeZWorld = -L * 0.1 + THREE.MathUtils.lerp(zTrailAtSpan, zLeadAtSpan, 0.42);
  const stripeGeo = createRoundedBox(wingSpanOne * 0.24, 0.102, stripeLen, 0.012, 2);
  [-1, 1].forEach((side) => {
    const stripe = new THREE.Mesh(stripeGeo, accentMat);
    const parentWing = side > 0 ? wingL : wingR;
    stripe.position.set(side * (wingRootX + wingSpanOne * spanRatio), 0.445, stripeZWorld);
    stripe.name = side > 0 ? 'wing_accent_L' : 'wing_accent_R';
    stripe.userData.attachedTo = parentWing.name;
    stripe.userData.attachEmbedDepth = 0.03;
    g.add(stripe);

    // Cantilevered twin vertical tail stabilizers
    const finGeo = createExtrudeSpline(
      [
        [0, 0],
        [0.42, 0.68],
        [0.72, 0.68],
        [0.65, 0]
      ],
      { depth: 0.055, bevel: true, bevelSize: 0.012, bevelThickness: 0.012, curveMode: 'fillet', cornerRadius: 0.04 }
    );
    finGeo.rotateY(Math.PI / 2);
    const fin = new THREE.Mesh(finGeo, accentMat);
    fin.position.set(side * (hullW * 0.62), 0.62, -L * 0.34);
    fin.rotation.z = -side * 0.26;
    fin.name = side > 0 ? 'tail_fin_L' : 'tail_fin_R';
    fin.userData.attachedTo = 'spacecraft_fuselage';
    g.add(fin);
  });

  // 4. Twin engine nacelles + glowing afterburner plasma nozzles
  const thrusterOffX = hullW * 0.56;
  const nacelleGeo = createTaperedLathe(
    [
      [0, -0.82],
      [0.24, -0.78],
      [0.28, -0.2],
      [0.26, 0.55],
      [0.2, 0.82],
      [0, 0.86]
    ],
    { segments: sSeg(24, 12) }
  );
  nacelleGeo.rotateX(Math.PI / 2);
  const nozzleRingGeo = markSculptMethod(new THREE.TorusGeometry(0.18, 0.036, sSeg(10, 6), sSeg(24, 12)), 'kit_part');
  const plasmaCoreGeo = markSculptMethod(new THREE.CylinderGeometry(0.15, 0.17, 0.08, sSeg(20, 10)), 'kit_part');
  plasmaCoreGeo.rotateX(Math.PI / 2);

  [-1, 1].forEach((side) => {
    const tag = side > 0 ? 'L' : 'R';
    const nac = new THREE.Mesh(nacelleGeo, darkMat);
    nac.position.set(side * thrusterOffX, 0.44, -L * 0.28);
    nac.name = `engine_nacelle_${tag}`;
    nac.userData.attachedTo = 'spacecraft_fuselage';

    const ring = new THREE.Mesh(nozzleRingGeo, darkMat);
    ring.position.set(side * thrusterOffX, 0.44, tailZ - 0.12);
    ring.name = `thruster_ring_${tag}`;
    ring.userData.attachedTo = `engine_nacelle_${tag}`;

    const core = new THREE.Mesh(plasmaCoreGeo, plasmaMat);
    core.position.set(side * thrusterOffX, 0.44, tailZ - 0.1);
    core.name = `thruster_plasma_${tag}`;
    core.userData.attachedTo = `engine_nacelle_${tag}`;

    g.add(nac, ring, core);
  });

  // 5. Optional under-wing laser/ordnance pods
  if (opts.weaponLoadout !== false) {
    const podGeo = createTaperedLathe(
      [
        [0, -0.58],
        [0.065, -0.52],
        [0.075, 0.28],
        [0.03, 0.56],
        [0, 0.62]
      ],
      { segments: sSeg(16, 10) }
    );
    podGeo.rotateX(Math.PI / 2);
    [-1, 1].forEach((side) => {
      const pod = new THREE.Mesh(podGeo, darkMat);
      pod.position.set(side * (wingRootX + wingSpanOne * 0.48), 0.34, -L * 0.08);
      pod.name = `wing_ordnance_${side > 0 ? 'L' : 'R'}`;
      pod.userData.attachedTo = side > 0 ? 'main_wing_L' : 'main_wing_R';
      g.add(pod);
    });
  }

  seatObjectOnGround(g, 0);
  g.updateMatrixWorld(true);
  const box = new THREE.Box3().setFromObject(g);
  const minY = box.isEmpty() ? 0 : -box.min.y;
  const wy = 0.44 + minY;

  return {
    group: g,
    sockets: {
      cockpitCenter: [0, cockpitY + minY, cockpitZ],
      thrusterL: [thrusterOffX, wy, tailZ - 0.12],
      thrusterR: [-thrusterOffX, wy, tailZ - 0.12],
      wingTipL: [wingRootX + wingSpanOne, wy, -L * 0.22],
      wingTipR: [-(wingRootX + wingSpanOne), wy, -L * 0.22],
      hardpointL: [wingRootX + wingSpanOne * 0.48, wy - 0.1, -L * 0.08],
      hardpointR: [-(wingRootX + wingSpanOne * 0.48), wy - 0.1, -L * 0.08],
      bellyMount: [0, Math.max(0.05, wy - 0.35), 0]
    }
  };
}

/**
 * Multi-part weapon prop (sci-fi blaster, precision rifle, or energy sword).
 */
export function buildWeaponProp(opts: {
  style?: 'rifle' | 'blaster' | 'sword';
  primaryColor?: string;
  accentColor?: string;
  glowColor?: string;
} = {}): THREE.Group {
  const style = opts.style ?? 'rifle';
  const g = new THREE.Group();
  g.name = `weapon_prop_${style}`;
  g.userData.isSculptAssembly = true;

  const metalMat = buildPBRMaterial({ preset: 'brushed_metal', color: opts.primaryColor ?? '#334155', triplanar: true });
  const gripMat = buildPBRMaterial({ preset: 'rubber', color: opts.accentColor ?? '#18181b' });
  const glowMat = buildPBRMaterial({ preset: 'led_glow', color: opts.glowColor ?? '#38bdf8', emissiveIntensity: 3.2 });

  if (style === 'sword') {
    const bladeGeo = createWatertightLoft(
      [
        [[0, 0.24, 0.015], [0.045, 0.24, 0], [0, 0.24, -0.015], [-0.045, 0.24, 0]],
        [[0, 0.85, 0.014], [0.04, 0.85, 0], [0, 0.85, -0.014], [-0.04, 0.85, 0]],
        [[0, 1.15, 0], [0, 1.15, 0], [0, 1.15, 0], [0, 1.15, 0]]
      ],
      { resU: sSeg(12, 8), resV: sSeg(12, 8) }
    );
    const guard = new THREE.Mesh(createRoundedBox(0.24, 0.04, 0.06, 0.012, 2), metalMat);
    guard.position.y = 0.22;
    const hiltGeo = createTaperedLathe([[0, 0], [0.022, 0.02], [0.018, 0.12], [0.024, 0.2], [0, 0.22]], { segments: sSeg(16, 10) });
    const runeCore = new THREE.Mesh(createRoundedBox(0.018, 0.56, 0.032, 0.005, 2), glowMat);
    runeCore.position.y = 0.54;
    g.add(new THREE.Mesh(bladeGeo, metalMat), guard, new THREE.Mesh(hiltGeo, gripMat), runeCore);
    seatObjectOnGround(g, 0);
    return g;
  }

  const len = style === 'blaster' ? 0.42 : 0.92;
  const receiver = new THREE.Mesh(createRoundedBox(0.075, 0.12, len * 0.55, 0.018, 3), metalMat);
  receiver.position.set(0, 0.18, 0);
  const barrelGeo = createTaperedLathe([[0, 0], [0.018, 0.02], [0.016, len * 0.48], [0, len * 0.5]], { segments: sSeg(18, 10) });
  barrelGeo.rotateX(Math.PI / 2);
  const barrel = new THREE.Mesh(barrelGeo, metalMat);
  barrel.position.set(0, 0.2, len * 0.26);
  const grip = new THREE.Mesh(createRoundedBox(0.048, 0.14, 0.068, 0.015, 2), gripMat);
  grip.position.set(0, 0.07, -len * 0.12);
  grip.rotation.x = 0.24;
  const railCore = new THREE.Mesh(createRoundedBox(0.03, 0.024, len * 0.36, 0.006, 2), glowMat);
  railCore.position.set(0, 0.245, len * 0.05);
  g.add(receiver, barrel, grip, railCore);
  seatObjectOnGround(g, 0);
  return g;
}

/**
 * Ergonomic / designer architectural furniture generator (chair, sofa, desk, lamp).
 */
export function buildFurniturePiece(opts: {
  style?: 'ergonomic_chair' | 'lounge_sofa' | 'modern_desk' | 'table_lamp';
  primaryColor?: string;
  woodColor?: string;
  metalColor?: string;
} = {}): THREE.Group {
  const style = opts.style ?? 'ergonomic_chair';
  const g = new THREE.Group();
  g.name = `furniture_${style}`;
  g.userData.isSculptAssembly = true;

  const fabricMat = buildPBRMaterial({ preset: 'fabric', color: opts.primaryColor ?? '#334155', roughness: 0.85 });
  const woodMat = buildPBRMaterial({ preset: 'wood', color: opts.woodColor ?? '#92400e', triplanar: true });
  const metalMat = buildPBRMaterial({ preset: 'chrome', color: opts.metalColor ?? '#e2e8f0' });

  if (style === 'table_lamp') {
    const base = new THREE.Mesh(
      createTaperedLathe([[0, 0], [0.14, 0], [0.13, 0.03], [0.04, 0.06], [0.018, 0.42], [0, 0.44]], { segments: sSeg(24, 12) }),
      metalMat
    );
    const shade = new THREE.Mesh(
      createWatertightLoft(
        [
          Array.from({ length: 16 }, (_, k) => {
            const a = (k / 16) * Math.PI * 2;
            return [Math.cos(a) * 0.18, 0.36, Math.sin(a) * 0.18] as Vec3Tuple;
          }),
          Array.from({ length: 16 }, (_, k) => {
            const a = (k / 16) * Math.PI * 2;
            return [Math.cos(a) * 0.11, 0.58, Math.sin(a) * 0.11] as Vec3Tuple;
          })
        ],
        { resU: sSeg(20, 10), resV: 8, thickness: 0.012 }
      ),
      buildPBRMaterial({ preset: 'subsurface', color: opts.primaryColor ?? '#fef3c7', emissive: '#fde68a', emissiveIntensity: 0.6 })
    );
    g.add(base, shade);
    seatObjectOnGround(g, 0);
    return g;
  }

  if (style === 'modern_desk') {
    const top = new THREE.Mesh(createRoundedBox(1.5, 0.05, 0.75, 0.02, 3), woodMat);
    top.position.y = 0.74;
    g.add(top);
    [-0.66, 0.66].forEach((lx) => {
      [-0.3, 0.3].forEach((lz) => {
        const leg = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.022, 0.016, 0.72, sSeg(14, 8)), 'kit_part'), metalMat);
        leg.position.set(lx, 0.36, lz);
        g.add(leg);
      });
    });
    seatObjectOnGround(g, 0);
    return g;
  }

  const w = style === 'lounge_sofa' ? 1.95 : 0.62;
  const seat = new THREE.Mesh(createRoundedBox(w, 0.16, 0.68, 0.055, 3), fabricMat);
  seat.position.set(0, 0.42, 0);
  const back = new THREE.Mesh(createRoundedBox(w, 0.52, 0.15, 0.055, 3), fabricMat);
  back.position.set(0, 0.72, -0.28);
  back.rotation.x = -0.14;
  g.add(seat, back);

  if (style === 'lounge_sofa') {
    [-w * 0.46, w * 0.46].forEach((ax) => {
      const arm = new THREE.Mesh(createRoundedBox(0.16, 0.34, 0.68, 0.05, 3), fabricMat);
      arm.position.set(ax, 0.52, 0);
      g.add(arm);
    });
    [-w * 0.42, w * 0.42].forEach((lx) => {
      [-0.26, 0.26].forEach((lz) => {
        const leg = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.026, 0.018, 0.34, sSeg(12, 8)), 'kit_part'), woodMat);
        leg.position.set(lx, 0.17, lz);
        g.add(leg);
      });
    });
  } else {
    const stem = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(0.028, 0.032, 0.36, sSeg(16, 8)), 'kit_part'), metalMat);
    stem.position.set(0, 0.2, 0);
    g.add(stem);
    for (let i = 0; i < 5; i++) {
      const a = (i / 5) * Math.PI * 2;
      const spoke = new THREE.Mesh(createRoundedBox(0.04, 0.035, 0.32, 0.012, 2), metalMat);
      spoke.position.set(Math.sin(a) * 0.16, 0.04, Math.cos(a) * 0.16);
      spoke.rotation.y = a;
      g.add(spoke);
    }
  }
  seatObjectOnGround(g, 0);
  return g;
}

/**
 * Registers socket attachment metadata & snaps a child part cleanly to a parent socket
 * so BVH SpatialGates permits intentional socket embed without collision/floating false positives.
 */
export function attachToSocket(
  childOrWrapper: THREE.Object3D | { group?: THREE.Object3D },
  parentOrName: THREE.Object3D | { group?: THREE.Object3D } | string,
  opts: { socket?: Vec3Tuple; embedDepth?: number; offset?: Vec3Tuple } = {}
): THREE.Object3D | null {
  const child = unwrapObject3D(childOrWrapper);
  if (!child) return null;
  const parentName =
    typeof parentOrName === 'string'
      ? parentOrName
      : unwrapObject3D(parentOrName)?.name || 'parent_assembly';
  child.userData.attachedTo = parentName;
  child.userData.embedDepth = opts.embedDepth ?? 0.04;
  if (opts.socket) {
    child.position.set(
      opts.socket[0] + (opts.offset?.[0] ?? 0),
      opts.socket[1] + (opts.offset?.[1] ?? 0),
      opts.socket[2] + (opts.offset?.[2] ?? 0)
    );
    child.updateMatrixWorld(true);
  }
  return child;
}

export const SculptBuilders = {
  vehicleShell: buildVehicleShell,
  completeVehicle: buildCompleteVehicle,
  wingAirfoil: buildWingAirfoil,
  gear: buildMechanicalGear,
  tree: buildProceduralTree,
  characterRig: buildCharacterRig,
  productShell: buildProductShell,
  archBay: buildArchBay,
  spacecraft: buildSpacecraftAssembly,
  weaponProp: buildWeaponProp,
  furniture: buildFurniturePiece
};
