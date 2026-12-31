import * as THREE from 'three';
import type { MaterialSpec } from '../types/studio';
import { buildPBRMaterial, getActiveSegmentScale } from './HdriAndPostFX';
import {
  createCoonsPatch,
  createExtrudeSpline,
  createNurbsLoft,
  createRoundedBox,
  createSweepGeometry,
  createTaperedLathe,
  markSculptMethod
} from './ModelingDSL';

function kSeg(base: number, min = 6): number {
  return Math.max(min, Math.round(base * getActiveSegmentScale()));
}

export interface WheelKitOptions {
  radius?: number;
  width?: number;
  rimRatio?: number;
  spokeCount?: number;
  spokeStyle?: 'twin_5' | 'y_spoke' | '5_spoke' | 'turbine' | 'multi';
  tireColor?: string;
  rimPreset?: MaterialSpec['preset'];
  rimColor?: string;
  caliperColor?: string;
  brakeDisc?: boolean;
  side?: 'left' | 'right';
}

/**
 * Multi-part realistic automotive/vehicle wheel + tire + ventilated brake rotor + caliper.
 * Local orientation: outer wheel face points along +X when side='right', or -X when side='left'.
 */
export function buildWheelAssembly(opts: WheelKitOptions = {}): THREE.Group {
  const R = Math.max(0.12, opts.radius ?? 0.34);
  const W = Math.max(0.08, opts.width ?? 0.25);
  const halfW = W * 0.5;
  const rimR = R * Math.min(0.82, Math.max(0.48, opts.rimRatio ?? 0.68));
  const style = opts.spokeStyle ?? 'twin_5';
  const spokeCount = Math.max(4, Math.min(12, opts.spokeCount ?? (style === 'multi' ? 10 : 5)));

  const group = new THREE.Group();
  group.name = `wheel_${opts.side ?? 'right'}`;
  group.userData.isKitLeafAssembly = true;

  // 1. Curved cross-section tire (lathe revolved around Y, rotated so Y -> +X)
  const tireMat = buildPBRMaterial({ preset: 'tire_tread', color: opts.tireColor ?? '#18181b' });
  const tireProfile: Array<[number, number]> = [
    [rimR * 0.98, -halfW * 0.88],
    [rimR + (R - rimR) * 0.38, -halfW * 1.01],
    [R * 0.97, -halfW * 0.93],
    [R, -halfW * 0.72],
    [R, 0],
    [R, halfW * 0.72],
    [R * 0.97, halfW * 0.93],
    [rimR + (R - rimR) * 0.38, halfW * 1.01],
    [rimR * 0.98, halfW * 0.88],
    [rimR * 0.94, halfW * 0.8],
    [rimR * 0.94, -halfW * 0.8],
    [rimR * 0.98, -halfW * 0.88]
  ];
  const tireGeo = markSculptMethod(
    new THREE.LatheGeometry(
      tireProfile.map(([r, y]) => new THREE.Vector2(r, y)),
      kSeg(36, 16)
    ),
    'lathe'
  );
  tireGeo.rotateZ(-Math.PI / 2);
  tireGeo.computeVertexNormals();
  const tireMesh = new THREE.Mesh(tireGeo, tireMat);
  tireMesh.name = 'tire';
  group.add(tireMesh);

  // 2. Stepped alloy outer barrel + inner recess
  const rimMat = buildPBRMaterial({
    preset: opts.rimPreset ?? 'brushed_metal',
    color: opts.rimColor ?? '#d4d4d8',
    metalness: 0.92,
    roughness: 0.18
  });
  const innerBarrelMat = buildPBRMaterial({ preset: 'metal', color: '#27272a', roughness: 0.38 });

  const barrelPts: Array<[number, number]> = [
    [rimR * 0.96, -halfW * 0.82],
    [rimR * 0.92, -halfW * 0.75],
    [rimR * 0.88, -halfW * 0.2],
    [rimR * 0.88, halfW * 0.55],
    [rimR * 0.95, halfW * 0.78],
    [rimR * 0.99, halfW * 0.86],
    [rimR * 0.96, halfW * 0.88],
    [rimR * 0.92, halfW * 0.8],
    [rimR * 0.92, -halfW * 0.78],
    [rimR * 0.96, -halfW * 0.82]
  ];
  const barrelGeo = markSculptMethod(
    new THREE.LatheGeometry(
      barrelPts.map(([r, y]) => new THREE.Vector2(r, y)),
      kSeg(36, 16)
    ),
    'lathe'
  );
  barrelGeo.rotateZ(-Math.PI / 2);
  barrelGeo.computeVertexNormals();
  const barrelMesh = new THREE.Mesh(barrelGeo, rimMat);
  barrelMesh.name = 'rim_barrel';
  group.add(barrelMesh);

  // Dark inner drum cleanly inset inside rim_barrel with radial clearance
  const drumGeo = markSculptMethod(
    new THREE.CylinderGeometry(rimR * 0.8, rimR * 0.8, W * 0.54, kSeg(28, 14), 1, false),
    'kit_part'
  );
  drumGeo.rotateZ(Math.PI / 2);
  const drumMesh = new THREE.Mesh(drumGeo, innerBarrelMat);
  drumMesh.position.x = -W * 0.14;
  drumMesh.name = 'rim_inner_drum';
  group.add(drumMesh);

  // 3. Sculpted alloy center hub & beveled spoke arms
  const spokeContainer = new THREE.Group();
  spokeContainer.name = 'rim_spokes';
  spokeContainer.position.x = halfW * 0.74;

  const spokeLen = rimR * 0.9 - rimR * 0.22;
  const buildSpoke = (angleRad: number, widthScale = 1) => {
    const wRoot = rimR * 0.13 * widthScale;
    const wTip = rimR * 0.08 * widthScale;
    const armGeo = createExtrudeSpline(
      [
        [rimR * 0.19, -wRoot],
        [rimR * 0.93, -wTip],
        [rimR * 0.95, 0],
        [rimR * 0.93, wTip],
        [rimR * 0.19, wRoot]
      ],
      {
        depth: W * 0.075,
        curveMode: 'fillet',
        cornerRadius: 0.008,
        bevelSize: 0.006,
        bevelThickness: 0.006,
        bevelSegments: 1,
        curveSegments: 4,
        steps: 1
      }
    );
    armGeo.rotateY(-Math.PI / 2);
    // Slight concave dish toward outer lip
    const arm = new THREE.Mesh(armGeo, rimMat);
    arm.rotation.order = 'XYZ';
    arm.rotation.z = -0.14;
    const armPivot = new THREE.Group();
    armPivot.rotation.x = angleRad;
    armPivot.add(arm);
    return armPivot;
  };

  for (let i = 0; i < spokeCount; i++) {
    const baseAngle = (i / spokeCount) * Math.PI * 2;
    if (style === 'twin_5' || style === 'y_spoke') {
      const spread = style === 'y_spoke' ? 0.16 : 0.11;
      spokeContainer.add(buildSpoke(baseAngle - spread, 0.76));
      spokeContainer.add(buildSpoke(baseAngle + spread, 0.76));
    } else if (style === 'turbine') {
      const s = buildSpoke(baseAngle, 0.95);
      s.children[0].rotation.y = 0.22;
      spokeContainer.add(s);
    } else {
      spokeContainer.add(buildSpoke(baseAngle, spokeLen > 0 ? 1.0 : 1.0));
    }
  }
  group.add(spokeContainer);

  // Hub cap & lug bolts
  const hubGeo = markSculptMethod(new THREE.CylinderGeometry(rimR * 0.24, rimR * 0.27, W * 0.16, 24), 'kit_part');
  hubGeo.rotateZ(-Math.PI / 2);
  const hub = new THREE.Mesh(hubGeo, rimMat);
  hub.position.x = halfW * 0.71;
  hub.name = 'hub_cap';
  group.add(hub);

  const badgeMat = buildPBRMaterial({ preset: 'car_paint', color: opts.caliperColor ?? '#1e293b' });
  const centerBadgeGeo = markSculptMethod(new THREE.CylinderGeometry(rimR * 0.11, rimR * 0.11, W * 0.03, 20), 'kit_part');
  centerBadgeGeo.rotateZ(-Math.PI / 2);
  const centerBadge = new THREE.Mesh(centerBadgeGeo, badgeMat);
  centerBadge.position.x = halfW * 0.79;
  group.add(centerBadge);

  const chromeMat = buildPBRMaterial({ preset: 'chrome' });
  const lugGeo = markSculptMethod(new THREE.CylinderGeometry(rimR * 0.028, rimR * 0.028, W * 0.06, 8), 'kit_part');
  lugGeo.rotateZ(-Math.PI / 2);
  for (let i = 0; i < 5; i++) {
    const a = (i / 5) * Math.PI * 2;
    const lug = new THREE.Mesh(lugGeo, chromeMat);
    lug.position.set(halfW * 0.77, Math.sin(a) * rimR * 0.17, Math.cos(a) * rimR * 0.17);
    group.add(lug);
  }

  // 4. Ventilated brake rotor & painted brake caliper
  if (opts.brakeDisc !== false) {
    const rotorMat = buildPBRMaterial({ preset: 'brake_disc' });
    const rotorGeo = markSculptMethod(new THREE.CylinderGeometry(rimR * 0.74, rimR * 0.74, W * 0.09, kSeg(32, 14)), 'kit_part');
    rotorGeo.rotateZ(-Math.PI / 2);
    const rotor = new THREE.Mesh(rotorGeo, rotorMat);
    rotor.position.x = halfW * 0.28;
    rotor.name = 'brake_rotor';
    group.add(rotor);

    const caliperMat = buildPBRMaterial({ preset: 'car_paint', color: opts.caliperColor ?? '#dc2626' });
    const calGeo = createRoundedBox(W * 0.16, rimR * 0.44, rimR * 0.26, 0.015, 2);
    const caliper = new THREE.Mesh(calGeo, caliperMat);
    caliper.position.set(halfW * 0.3, rimR * 0.24, -rimR * 0.42);
    caliper.rotation.x = 0.45;
    caliper.name = 'brake_caliper';
    group.add(caliper);
  }

  if (opts.side === 'left') {
    group.rotation.y = Math.PI;
  }

  return group;
}

export interface HeadlightKitOptions {
  width?: number;
  height?: number;
  depth?: number;
  drlColor?: string;
  sweptBackDeg?: number;
}

/**
 * Multi-layered glass + dark reflector bucket + projector lenses + glowing DRL strip.
 */
export function buildHeadlightAssembly(opts: HeadlightKitOptions = {}): THREE.Group {
  const w = opts.width ?? 0.36;
  const h = opts.height ?? 0.13;
  const d = opts.depth ?? 0.22;
  const g = new THREE.Group();
  g.name = 'headlight_assembly';
  g.userData.isKitLeafAssembly = true;

  const housingMat = buildPBRMaterial({ preset: 'metal', color: '#090d16', roughness: 0.32 });
  const chromeMat = buildPBRMaterial({ preset: 'chrome' });
  const lensMat = buildPBRMaterial({ preset: 'tinted_glass', color: '#dbeafe', opacity: 0.42, roughness: 0.02 });
  const drlMat = buildPBRMaterial({ preset: 'led_glow', color: opts.drlColor ?? '#f8fafc', emissiveIntensity: 3.4 });

  // Recessed dark bowl contoured inward to wrap swept fenders cleanly
  const housingGeo = createExtrudeSpline(
    [
      [-w * 0.48, -h * 0.3],
      [w * 0.42, -h * 0.42],
      [w * 0.48, h * 0.38],
      [-w * 0.38, h * 0.44]
    ],
    { depth: d * 0.48, curveMode: 'fillet', cornerRadius: h * 0.22, bevelSize: 0.006, bevelThickness: 0.006, bevelSegments: 2, curveSegments: 8, steps: 1 }
  );
  housingGeo.translate(0, 0, -d * 0.52);
  g.add(new THREE.Mesh(housingGeo, housingMat));

  // Twin LED projector bezels + spherical optics
  const bezelGeo = markSculptMethod(new THREE.TorusGeometry(h * 0.21, h * 0.038, kSeg(12, 6), kSeg(24, 12)), 'kit_part');
  const bulbGeo = markSculptMethod(new THREE.SphereGeometry(h * 0.175, kSeg(18, 10), kSeg(14, 8)), 'kit_part');
  [-w * 0.16, w * 0.14].forEach((ox, idx) => {
    const zShift = idx === 1 ? -d * 0.05 : 0;
    const bezel = new THREE.Mesh(bezelGeo, chromeMat);
    bezel.position.set(ox, h * 0.02, -d * 0.02 + zShift);
    g.add(bezel);
    const bulb = new THREE.Mesh(bulbGeo, drlMat);
    bulb.scale.z = 0.68;
    bulb.position.set(ox, h * 0.02, -d * 0.03 + zShift);
    g.add(bulb);
  });

  // Angular daytime running light (DRL) blade
  const drlGeo = createSweepGeometry(
    [
      [-0.011, -0.009],
      [0.011, -0.009],
      [0.011, 0.009],
      [-0.011, 0.009]
    ],
    [
      [-w * 0.42, -h * 0.16, d * 0.04],
      [-w * 0.08, -h * 0.3, d * 0.06],
      [w * 0.32, -h * 0.26, 0],
      [w * 0.42, h * 0.2, -d * 0.08]
    ],
    { segments: 20 }
  );
  g.add(new THREE.Mesh(drlGeo, drlMat));

  // Sculpted wrap-around polycarbonate Coons-patch outer lens (flush contour, zero flat box protrusion)
  const coverGeo = createCoonsPatch(
    [[-w * 0.45, h * 0.44, d * 0.03], [0, h * 0.46, d * 0.09], [w * 0.48, h * 0.38, -d * 0.08]],
    [[-w * 0.48, -h * 0.32, d * 0.05], [0, -h * 0.36, d * 0.1], [w * 0.44, -h * 0.4, -d * 0.06]],
    [[-w * 0.48, -h * 0.32, d * 0.05], [-w * 0.46, 0.06 * h, d * 0.06], [-w * 0.45, h * 0.44, d * 0.03]],
    [[w * 0.44, -h * 0.4, -d * 0.06], [w * 0.47, -0.02 * h, -d * 0.07], [w * 0.48, h * 0.38, -d * 0.08]],
    { thickness: d * 0.065, resU: 14, resV: 10 }
  );
  g.add(new THREE.Mesh(coverGeo, lensMat));

  if (opts.sweptBackDeg) {
    g.rotation.y = THREE.MathUtils.degToRad(opts.sweptBackDeg);
  }
  return g;
}

export function buildTaillightAssembly(opts: { width?: number; height?: number; depth?: number; ledColor?: string } = {}): THREE.Group {
  const w = opts.width ?? 0.42;
  const h = opts.height ?? 0.11;
  const d = opts.depth ?? 0.14;
  const g = new THREE.Group();
  g.name = 'taillight_assembly';
  g.userData.isKitLeafAssembly = true;

  const bodyMat = buildPBRMaterial({ preset: 'metal', color: '#09090b', roughness: 0.25 });
  const redGlow = buildPBRMaterial({
    preset: 'led_glow',
    color: opts.ledColor ?? '#ef4444',
    emissive: opts.ledColor ?? '#ef4444',
    emissiveIntensity: 3.6
  });
  const smokedLens = buildPBRMaterial({ preset: 'tinted_glass', color: '#450a0a', opacity: 0.52 });

  const backGeo = createExtrudeSpline(
    [
      [-w * 0.48, -h * 0.36],
      [w * 0.46, -h * 0.46],
      [w * 0.5, h * 0.42],
      [-w * 0.45, h * 0.46]
    ],
    { depth: d * 0.55, curveMode: 'fillet', cornerRadius: h * 0.24, bevelSize: 0.008, bevelThickness: 0.008, bevelSegments: 2, curveSegments: 6, steps: 1 }
  );
  backGeo.translate(0, 0, d * 0.06);
  g.add(new THREE.Mesh(backGeo, bodyMat));

  const barGeo = createSweepGeometry(
    [
      [-0.011, -0.011],
      [0.011, -0.011],
      [0.011, 0.011],
      [-0.011, 0.011]
    ],
    [
      [-w * 0.42, 0, -d * 0.26],
      [0, h * 0.12, -d * 0.3],
      [w * 0.42, 0, -d * 0.24]
    ],
    { segments: 18 }
  );
  const topBar = new THREE.Mesh(barGeo, redGlow);
  topBar.position.y = h * 0.15;
  const botBar = new THREE.Mesh(barGeo, redGlow);
  botBar.position.y = -h * 0.15;
  g.add(topBar, botBar);

  // Curved smoked wrap-around tail lens shell
  const coverGeo = createCoonsPatch(
    [[-w * 0.46, h * 0.46, -d * 0.24], [0, h * 0.48, -d * 0.34], [w * 0.49, h * 0.42, -d * 0.22]],
    [[-w * 0.48, -h * 0.38, -d * 0.24], [0, -h * 0.42, -d * 0.34], [w * 0.46, -h * 0.46, -d * 0.22]],
    [[-w * 0.48, -h * 0.38, -d * 0.24], [-w * 0.46, h * 0.46, -d * 0.24]],
    [[w * 0.46, -h * 0.46, -d * 0.22], [w * 0.49, h * 0.42, -d * 0.22]],
    { thickness: d * 0.08, resU: 12, resV: 8 }
  );
  g.add(new THREE.Mesh(coverGeo, smokedLens));
  return g;
}

export function buildGrilleAssembly(opts: {
  width?: number;
  height?: number;
  depth?: number;
  slats?: number;
  chromeFrame?: boolean;
  frameColor?: string;
} = {}): THREE.Group {
  const w = opts.width ?? 1.05;
  const h = opts.height ?? 0.3;
  const d = opts.depth ?? 0.1;
  const slats = Math.max(2, Math.min(8, opts.slats ?? 4));
  const g = new THREE.Group();
  g.name = 'front_grille';
  g.userData.isKitLeafAssembly = true;

  const frameMat = buildPBRMaterial({
    preset: opts.chromeFrame === false ? 'carbon_fiber' : 'chrome',
    color: opts.frameColor ?? (opts.chromeFrame === false ? '#18181b' : '#e2e8f0')
  });
  const backingMat = buildPBRMaterial({ preset: 'metal', color: '#09090b', proceduralTexture: 'grille', roughness: 0.7 });

  // Outer hexagonal swept bezel frame
  const outerShape = createExtrudeSpline(
    [
      [-w * 0.42, h * 0.5],
      [w * 0.42, h * 0.5],
      [w * 0.5, 0],
      [w * 0.4, -h * 0.5],
      [-w * 0.4, -h * 0.5],
      [-w * 0.5, 0]
    ],
    {
      depth: d,
      curveMode: 'fillet',
      cornerRadius: h * 0.18,
      bevelSize: 0.015,
      bevelThickness: 0.015,
      bevelSegments: 2,
      curveSegments: 6,
      steps: 1,
      holes: [
        [
          [-w * 0.38, h * 0.38],
          [w * 0.38, h * 0.38],
          [w * 0.44, 0],
          [w * 0.36, -h * 0.38],
          [-w * 0.36, -h * 0.38],
          [-w * 0.44, 0]
        ]
      ]
    }
  );
  g.add(new THREE.Mesh(outerShape, frameMat));

  // Recessed honeycomb core
  const coreGeo = createRoundedBox(w * 0.88, h * 0.82, d * 0.35, 0.02, 2);
  const core = new THREE.Mesh(coreGeo, backingMat);
  core.position.z = -d * 0.15;
  g.add(core);

  // Horizontal aero louvers
  const slatGeo = createRoundedBox(w * 0.84, 0.016, d * 0.45, 0.006, 2);
  for (let i = 0; i < slats; i++) {
    const frac = slats === 1 ? 0 : i / (slats - 1) - 0.5;
    const slat = new THREE.Mesh(slatGeo, frameMat);
    slat.position.set(0, frac * h * 0.62, d * 0.08);
    g.add(slat);
  }
  return g;
}

export function buildSideMirrorAssembly(opts: {
  paintColor?: string;
  paintPreset?: MaterialSpec['preset'];
  scale?: number;
  side?: 'left' | 'right';
} = {}): THREE.Group {
  const s = opts.scale ?? 1.0;
  const g = new THREE.Group();
  g.name = `side_mirror_${opts.side ?? 'right'}`;
  g.userData.isKitLeafAssembly = true;

  const paintMat = buildPBRMaterial({ preset: opts.paintPreset ?? 'car_paint', color: opts.paintColor ?? '#dc2626' });
  const trimMat = buildPBRMaterial({ preset: 'metal', color: '#18181b', roughness: 0.35 });
  const glassMat = buildPBRMaterial({ preset: 'chrome', roughness: 0.02 });
  const turnMat = buildPBRMaterial({ preset: 'led_glow', color: '#f59e0b', emissive: '#f59e0b', emissiveIntensity: 2.2 });

  // Aerodynamic mounting stalk
  const stalkGeo = createRoundedBox(0.11 * s, 0.045 * s, 0.08 * s, 0.012 * s, 2);
  const stalk = new THREE.Mesh(stalkGeo, trimMat);
  stalk.position.set(0.04 * s, -0.02 * s, 0);
  stalk.rotation.z = 0.25;
  g.add(stalk);

  // Sculpted teardrop cap
  const capGeo = createTaperedLathe(
    [
      [0.01, -0.07 * s],
      [0.07 * s, -0.05 * s],
      [0.095 * s, 0.02 * s],
      [0.06 * s, 0.09 * s],
      [0.005, 0.11 * s]
    ],
    { segments: 24, squash: [1.0, 0.72, 1.35] }
  );
  capGeo.rotateZ(-Math.PI / 2);
  const cap = new THREE.Mesh(capGeo, paintMat);
  cap.position.set(0.12 * s, 0.02 * s, 0);
  g.add(cap);

  // Reflective mirror glass inset
  const mirrorGeo = createRoundedBox(0.13 * s, 0.082 * s, 0.015 * s, 0.018 * s, 2);
  const mirror = new THREE.Mesh(mirrorGeo, glassMat);
  mirror.position.set(0.13 * s, 0.02 * s, -0.052 * s);
  g.add(mirror);

  // LED turn signal accent
  const ledGeo = createRoundedBox(0.11 * s, 0.012 * s, 0.014 * s, 0.004 * s, 2);
  const led = new THREE.Mesh(ledGeo, turnMat);
  led.position.set(0.14 * s, 0.02 * s, 0.074 * s);
  g.add(led);

  if (opts.side === 'left') {
    g.children.forEach((child) => {
      child.position.x = -child.position.x;
      child.rotation.z = -child.rotation.z;
    });
  }
  return g;
}

export function buildSpoilerAssembly(opts: {
  width?: number;
  chord?: number;
  height?: number;
  color?: string;
  preset?: MaterialSpec['preset'];
} = {}): THREE.Group {
  const w = opts.width ?? 1.48;
  const c = opts.chord ?? 0.28;
  const h = opts.height ?? 0.22;
  const g = new THREE.Group();
  g.name = 'rear_spoiler';
  g.userData.isKitLeafAssembly = true;

  const wingMat = buildPBRMaterial({ preset: opts.preset ?? 'carbon_fiber', color: opts.color ?? '#18181b' });
  const pylonMat = buildPBRMaterial({ preset: 'metal', color: '#18181b', roughness: 0.28 });

  // Cambered airfoil lofted horizontally along X
  const foilPoints: [number, number][] = [
    [-c * 0.5, 0.01],
    [-c * 0.2, 0.028],
    [c * 0.2, 0.012],
    [c * 0.5, -0.008],
    [c * 0.15, -0.016],
    [-c * 0.3, -0.01]
  ];
  const wingGeo = createExtrudeSpline(foilPoints, {
    depth: w,
    curveMode: 'spline',
    bevelSize: 0.008,
    bevelThickness: 0.008,
    bevelSegments: 2,
    curveSegments: 10,
    steps: 1
  });
  wingGeo.rotateY(Math.PI / 2);
  const wing = new THREE.Mesh(wingGeo, wingMat);
  wing.position.y = h;
  wing.rotation.x = 0.08;
  g.add(wing);

  // Twin upright pylons
  const pylonGeo = createExtrudeSpline(
    [
      [-c * 0.3, 0],
      [c * 0.2, 0],
      [c * 0.1, h],
      [-c * 0.25, h]
    ],
    { depth: 0.032, curveMode: 'fillet', cornerRadius: 0.012, bevelSize: 0.004, bevelThickness: 0.004, bevelSegments: 1, curveSegments: 4, steps: 1 }
  );
  pylonGeo.rotateY(Math.PI / 2);
  [-w * 0.26, w * 0.26].forEach((px) => {
    const pylon = new THREE.Mesh(pylonGeo, pylonMat);
    pylon.position.x = px;
    g.add(pylon);
  });

  // Angled side endplates
  const plateGeo = createExtrudeSpline(
    [
      [-c * 0.62, -0.05],
      [c * 0.58, -0.03],
      [c * 0.54, 0.09],
      [-c * 0.52, 0.07]
    ],
    { depth: 0.018, curveMode: 'fillet', cornerRadius: 0.02, bevelSize: 0.004, bevelThickness: 0.004, bevelSegments: 1, curveSegments: 5, steps: 1 }
  );
  plateGeo.rotateY(Math.PI / 2);
  [-w * 0.51, w * 0.51].forEach((ex) => {
    const plate = new THREE.Mesh(plateGeo, wingMat);
    plate.position.set(ex, h, 0);
    g.add(plate);
  });

  return g;
}

export function buildExhaustTipAssembly(opts: { radius?: number; length?: number; twin?: boolean; preset?: MaterialSpec['preset'] } = {}): THREE.Group {
  const r = opts.radius ?? 0.048;
  const len = opts.length ?? 0.18;
  const g = new THREE.Group();
  g.name = 'exhaust_tip';
  g.userData.isKitLeafAssembly = true;

  const chromeMat = buildPBRMaterial({ preset: opts.preset ?? 'chrome', roughness: 0.12 });
  const sootMat = buildPBRMaterial({ preset: 'clay', color: '#09090b', roughness: 0.95 });

  const makeSingleTip = (ox: number) => {
    const pipeGeo = createTaperedLathe(
      [
        [r * 0.72, -len * 0.5],
        [r * 0.96, -len * 0.45],
        [r, len * 0.42],
        [r * 0.88, len * 0.5],
        [r * 0.82, len * 0.44],
        [r * 0.8, 0]
      ],
      { segments: 24 }
    );
    pipeGeo.rotateX(Math.PI / 2);
    const outer = new THREE.Mesh(pipeGeo, chromeMat);
    outer.position.x = ox;
    const innerCore = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(r * 0.79, r * 0.79, len * 0.5, 18), 'kit_part'), sootMat);
    innerCore.rotation.x = Math.PI / 2;
    innerCore.position.set(ox, 0, len * 0.15);
    g.add(outer, innerCore);
  };

  if (opts.twin !== false) {
    makeSingleTip(-r * 1.15);
    makeSingleTip(r * 1.15);
  } else {
    makeSingleTip(0);
  }
  return g;
}

export function buildSportSeatAssembly(opts: { color?: string; accentColor?: string; scale?: number } = {}): THREE.Group {
  const s = opts.scale ?? 1.0;
  const g = new THREE.Group();
  g.name = 'sport_seat';
  g.userData.isKitLeafAssembly = true;

  const leatherMat = buildPBRMaterial({ preset: 'leather', color: opts.color ?? '#1f2937' });
  const accentMat = buildPBRMaterial({ preset: 'leather', color: opts.accentColor ?? '#dc2626' });

  // Seat base cushion
  const cushion = new THREE.Mesh(createRoundedBox(0.46 * s, 0.11 * s, 0.48 * s, 0.04 * s, 3), leatherMat);
  cushion.position.set(0, 0.055 * s, 0);
  g.add(cushion);

  // Raised thigh bolsters
  const bolsterGeo = createRoundedBox(0.09 * s, 0.13 * s, 0.46 * s, 0.03 * s, 3);
  [-0.22 * s, 0.22 * s].forEach((bx) => {
    const b = new THREE.Mesh(bolsterGeo, accentMat);
    b.position.set(bx, 0.095 * s, 0);
    g.add(b);
  });

  // Sculpted reclining backrest via multi-section NURBS
  const backGeo = createNurbsLoft(
    [
      [[-0.22 * s, 0.06 * s, -0.22 * s], [-0.14 * s, 0.06 * s, -0.27 * s], [0.14 * s, 0.06 * s, -0.27 * s], [0.22 * s, 0.06 * s, -0.22 * s]],
      [[-0.24 * s, 0.36 * s, -0.28 * s], [-0.14 * s, 0.36 * s, -0.34 * s], [0.14 * s, 0.36 * s, -0.34 * s], [0.24 * s, 0.36 * s, -0.28 * s]],
      [[-0.19 * s, 0.68 * s, -0.35 * s], [-0.11 * s, 0.68 * s, -0.4 * s], [0.11 * s, 0.68 * s, -0.4 * s], [0.19 * s, 0.68 * s, -0.35 * s]]
    ],
    { thickness: 0.085 * s, resU: kSeg(16, 8), resV: kSeg(18, 8) }
  );
  const back = new THREE.Mesh(backGeo, leatherMat);
  g.add(back);

  // Integrated headrest
  const headrest = new THREE.Mesh(createRoundedBox(0.22 * s, 0.22 * s, 0.1 * s, 0.045 * s, 3), accentMat);
  headrest.position.set(0, 0.8 * s, -0.37 * s);
  headrest.rotation.x = -0.18;
  g.add(headrest);

  return g;
}

export function buildSteeringWheelAssembly(opts: { radius?: number; color?: string } = {}): THREE.Group {
  const r = opts.radius ?? 0.17;
  const g = new THREE.Group();
  g.name = 'steering_wheel';
  g.userData.isKitLeafAssembly = true;
  const leatherMat = buildPBRMaterial({ preset: 'leather', color: opts.color ?? '#18181b' });
  const alumMat = buildPBRMaterial({ preset: 'brushed_metal', color: '#cbd5e1' });

  const rim = new THREE.Mesh(markSculptMethod(new THREE.TorusGeometry(r, r * 0.11, kSeg(14, 8), kSeg(36, 16)), 'kit_part'), leatherMat);
  g.add(rim);

  const hub = new THREE.Mesh(markSculptMethod(new THREE.CylinderGeometry(r * 0.28, r * 0.3, r * 0.25, kSeg(20, 10)), 'kit_part'), leatherMat);
  hub.rotation.x = Math.PI / 2;
  g.add(hub);

  [0, Math.PI, Math.PI * 1.5].forEach((ang) => {
    const spoke = new THREE.Mesh(createRoundedBox(r * 0.82, r * 0.14, r * 0.1, 0.008, 2), alumMat);
    spoke.position.set(Math.cos(ang) * r * 0.5, Math.sin(ang) * r * 0.5, 0);
    spoke.rotation.z = ang;
    g.add(spoke);
  });

  return g;
}

export const ProceduralKit = {
  wheel: buildWheelAssembly,
  headlight: buildHeadlightAssembly,
  taillight: buildTaillightAssembly,
  grille: buildGrilleAssembly,
  sideMirror: buildSideMirrorAssembly,
  spoiler: buildSpoilerAssembly,
  exhaustTip: buildExhaustTipAssembly,
  sportSeat: buildSportSeatAssembly,
  steeringWheel: buildSteeringWheelAssembly
};
