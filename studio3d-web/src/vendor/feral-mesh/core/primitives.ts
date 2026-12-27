import { DEFAULT_MATERIAL, MeshBuilder, polygonNormal, type Mesh } from "./mesh.js";
import { add, dot, scale, type V2, type V3 } from "./vec.js";

// Maya-default sized primitives (centimeters, Y up). Faces wind
// counter-clockwise seen from outside; UVs follow Maya's familiar layouts.

export interface CubeParams { width: number; height: number; depth: number; subdivisionsWidth: number; subdivisionsHeight: number; subdivisionsDepth: number }
export interface SphereParams { radius: number; subdivisionsAxis: number; subdivisionsHeight: number }
export interface CylinderParams { radius: number; height: number; subdivisionsAxis: number; subdivisionsHeight: number; subdivisionsCaps: number; roundCap?: boolean }
export interface ConeParams { radius: number; height: number; subdivisionsAxis: number; subdivisionsHeight: number; subdivisionsCaps: number }
export interface PlaneParams { width: number; height: number; subdivisionsWidth: number; subdivisionsHeight: number }
export interface TorusParams { radius: number; sectionRadius: number; subdivisionsAxis: number; subdivisionsHeight: number; twist: number }
export interface PipeParams { radius: number; height: number; thickness: number; subdivisionsAxis: number; subdivisionsHeight: number }
export interface DiscParams { radius: number; subdivisionsAxis: number; subdivisionsCaps: number }
export interface PyramidParams { sideLength: number; height: number; numberOfSides: number; subdivisionsHeight: number; subdivisionsCaps: number }
export interface PrismParams { sideLength: number; length: number; numberOfSides: number; subdivisionsHeight: number; subdivisionsCaps: number }
export interface HelixParams { coils: number; height: number; width: number; radius: number; subdivisionsAxis: number; subdivisionsCoil: number; direction: number }
export interface PlatonicParams { radius: number; type: number }

export const PRIMITIVE_DEFAULTS = {
  cube: { width: 1, height: 1, depth: 1, subdivisionsWidth: 1, subdivisionsHeight: 1, subdivisionsDepth: 1 } as CubeParams,
  sphere: { radius: 1, subdivisionsAxis: 20, subdivisionsHeight: 20 } as SphereParams,
  cylinder: { radius: 1, height: 2, subdivisionsAxis: 20, subdivisionsHeight: 1, subdivisionsCaps: 0 } as CylinderParams,
  cone: { radius: 1, height: 2, subdivisionsAxis: 20, subdivisionsHeight: 1, subdivisionsCaps: 0 } as ConeParams,
  plane: { width: 1, height: 1, subdivisionsWidth: 10, subdivisionsHeight: 10 } as PlaneParams,
  torus: { radius: 1, sectionRadius: 0.5, subdivisionsAxis: 20, subdivisionsHeight: 20, twist: 0 } as TorusParams,
  pipe: { radius: 1, height: 2, thickness: 0.5, subdivisionsAxis: 20, subdivisionsHeight: 1 } as PipeParams,
  disc: { radius: 1, subdivisionsAxis: 20, subdivisionsCaps: 1 } as DiscParams,
  pyramid: { sideLength: 1, height: 1, numberOfSides: 4, subdivisionsHeight: 1, subdivisionsCaps: 0 } as PyramidParams,
  prism: { sideLength: 1, length: 2, numberOfSides: 3, subdivisionsHeight: 1, subdivisionsCaps: 0 } as PrismParams,
  helix: { coils: 3, height: 2, width: 2, radius: 0.4, subdivisionsAxis: 8, subdivisionsCoil: 50, direction: 1 } as HelixParams,
  platonic: { radius: 1, type: 3 } as PlatonicParams,
};

export type PrimitiveKind = keyof typeof PRIMITIVE_DEFAULTS;

const int = (value: number, min: number, max = 512) => Math.max(min, Math.min(max, Math.round(Number(value) || min)));
const positive = (value: number, fallback: number) => (Number.isFinite(value) && value > 0 ? value : fallback);

class Welder {
  private keys = new Map<string, number>();
  constructor(private builder: MeshBuilder) {}
  vertex(p: V3): number {
    const key = p.map((x) => Math.round(x * 1e6)).join(",");
    let id = this.keys.get(key);
    if (id === undefined) { id = this.builder.vertex(p); this.keys.set(key, id); }
    return id;
  }
}

function orientedFace(b: MeshBuilder, vertices: number[], uvs: number[], expected: V3) {
  const n = polygonNormal(vertices.map((v) => b.positions[v]));
  if (dot(n, expected) < 0) { vertices = [...vertices].reverse(); uvs = [...uvs].reverse(); }
  b.face(vertices, uvs, DEFAULT_MATERIAL);
}

/** Grid patch from origin along u and v, uv rectangle [u0,v0]-[u1,v1]. */
function gridPatch(b: MeshBuilder, weld: Welder, origin: V3, u: V3, v: V3, nu: number, nv: number, uvMin: V2, uvMax: V2, normal: V3) {
  const ids: number[][] = [], tids: number[][] = [];
  for (let j = 0; j <= nv; j++) {
    const row: number[] = [], trow: number[] = [];
    for (let i = 0; i <= nu; i++) {
      row.push(weld.vertex(add(origin, add(scale(u, i / nu), scale(v, j / nv)))));
      trow.push(b.uv([uvMin[0] + (uvMax[0] - uvMin[0]) * i / nu, uvMin[1] + (uvMax[1] - uvMin[1]) * j / nv]));
    }
    ids.push(row); tids.push(trow);
  }
  for (let j = 0; j < nv; j++) for (let i = 0; i < nu; i++) {
    orientedFace(b, [ids[j][i], ids[j][i + 1], ids[j + 1][i + 1], ids[j + 1][i]], [tids[j][i], tids[j][i + 1], tids[j + 1][i + 1], tids[j + 1][i]], normal);
  }
}

export function createCube(params: Partial<CubeParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.cube, ...params };
  const w = positive(p.width, 1), h = positive(p.height, 1), d = positive(p.depth, 1);
  const sw = int(p.subdivisionsWidth, 1), sh = int(p.subdivisionsHeight, 1), sd = int(p.subdivisionsDepth, 1);
  const b = new MeshBuilder(), weld = new Welder(b);
  const x = w / 2, y = h / 2, z = d / 2;
  // Maya-like cross: column (front, top, back, bottom) with right/left wings.
  gridPatch(b, weld, [-x, -y, z], [w, 0, 0], [0, h, 0], sw, sh, [0.375, 0], [0.625, 0.25], [0, 0, 1]);
  gridPatch(b, weld, [-x, y, z], [w, 0, 0], [0, 0, -d], sw, sd, [0.375, 0.25], [0.625, 0.5], [0, 1, 0]);
  gridPatch(b, weld, [-x, y, -z], [w, 0, 0], [0, -h, 0], sw, sh, [0.375, 0.5], [0.625, 0.75], [0, 0, -1]);
  gridPatch(b, weld, [-x, -y, -z], [w, 0, 0], [0, 0, d], sw, sd, [0.375, 0.75], [0.625, 1], [0, -1, 0]);
  gridPatch(b, weld, [x, -y, z], [0, 0, -d], [0, h, 0], sd, sh, [0.625, 0], [0.875, 0.25], [1, 0, 0]);
  gridPatch(b, weld, [-x, -y, -z], [0, 0, d], [0, h, 0], sd, sh, [0.125, 0], [0.375, 0.25], [-1, 0, 0]);
  b.smoothAngle = 30;
  return b.build();
}

export function createPlane(params: Partial<PlaneParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.plane, ...params };
  const w = positive(p.width, 1), h = positive(p.height, 1);
  const b = new MeshBuilder(), weld = new Welder(b);
  gridPatch(b, weld, [-w / 2, 0, h / 2], [w, 0, 0], [0, 0, -h], int(p.subdivisionsWidth, 1), int(p.subdivisionsHeight, 1), [0, 0], [1, 1], [0, 1, 0]);
  return b.build();
}

/** Ring point for revolved shapes: angle grows to the right seen from outside. */
const ring = (radius: number, y: number, t: number, offset = 0): V3 => [Math.cos((t + offset) * Math.PI * 2) * radius, y, -Math.sin((t + offset) * Math.PI * 2) * radius];

export function createSphere(params: Partial<SphereParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.sphere, ...params };
  const r = positive(p.radius, 1), na = int(p.subdivisionsAxis, 3), nh = int(p.subdivisionsHeight, 2);
  const b = new MeshBuilder();
  const rows: number[][] = [];
  for (let j = 0; j <= nh; j++) {
    const phi = Math.PI * j / nh, y = -Math.cos(phi) * r, rr = Math.sin(phi) * r;
    if (j === 0 || j === nh) { rows.push([b.vertex([0, y, 0])]); continue; }
    rows.push(Array.from({ length: na }, (_, i) => b.vertex(ring(rr, y, i / na))));
  }
  // One shared UV grid (column na duplicates column 0 for the seam); pole corners get their own UVs.
  const grid: number[][] = [];
  for (let j = 1; j < nh; j++) grid[j] = Array.from({ length: na + 1 }, (_, i) => b.uv([i / na, j / nh]));
  const uv = (i: number, j: number) => grid[j][i];
  for (let j = 0; j < nh; j++) for (let i = 0; i < na; i++) {
    const i1 = (i + 1) % na;
    if (j === 0) {
      b.face([rows[0][0], rows[1][i1], rows[1][i]], [b.uv([(i + 0.5) / na, 0]), uv(i + 1, 1), uv(i, 1)], DEFAULT_MATERIAL);
    } else if (j === nh - 1) {
      b.face([rows[j][i], rows[j][i1], rows[nh][0]], [uv(i, j), uv(i + 1, j), b.uv([(i + 0.5) / na, 1])], DEFAULT_MATERIAL);
    } else {
      b.face([rows[j][i], rows[j][i1], rows[j + 1][i1], rows[j + 1][i]], [uv(i, j), uv(i + 1, j), uv(i + 1, j + 1), uv(i, j + 1)], DEFAULT_MATERIAL);
    }
  }
  b.smoothAngle = 180;
  return b.build();
}

/** Circular cap with optional concentric rings; outer ring vertices are given. */
function cap(b: MeshBuilder, outer: number[], y: number, radius: number, rings: number, up: boolean, uvCenter: V2, uvRadius: number, offset = 0) {
  const na = outer.length;
  const normal: V3 = [0, up ? 1 : -1, 0];
  const uvFor = (i: number, k: number): V2 => {
    const t = i / na, rr = uvRadius * k;
    return [uvCenter[0] + Math.cos(t * Math.PI * 2) * rr * (up ? 1 : 1), uvCenter[1] + Math.sin(t * Math.PI * 2) * rr * (up ? 1 : -1)];
  };
  if (rings <= 0) {
    orientedFace(b, [...outer], outer.map((_, i) => b.uv(uvFor(i, 1))), normal);
    return;
  }
  let previous = outer, previousT = outer.map((_, i) => b.uv(uvFor(i, 1)));
  for (let k = rings; k >= 1; k--) {
    const f = k / (rings + 1);
    const current = Array.from({ length: na }, (_, i) => b.vertex(ring(radius * f, y, i / na, offset)));
    const currentT = current.map((_, i) => b.uv(uvFor(i, f)));
    for (let i = 0; i < na; i++) {
      const i1 = (i + 1) % na;
      orientedFace(b, [previous[i], previous[i1], current[i1], current[i]], [previousT[i], previousT[i1], currentT[i1], currentT[i]], normal);
    }
    previous = current; previousT = currentT;
  }
  const center = b.vertex([0, y, 0]), centerT = b.uv(uvCenter);
  for (let i = 0; i < na; i++) {
    const i1 = (i + 1) % na;
    orientedFace(b, [previous[i], previous[i1], center], [previousT[i], previousT[i1], centerT], normal);
  }
}

function revolvedSides(b: MeshBuilder, radiusAt: (j: number) => number, yAt: (j: number) => number, na: number, nh: number, uvRect: [V2, V2], offset = 0) {
  const rows: number[][] = [];
  const uvRows: number[][] = [];
  for (let j = 0; j <= nh; j++) {
    const r = radiusAt(j), y = yAt(j);
    rows.push(r <= 1e-9 ? [b.vertex([0, y, 0])] : Array.from({ length: na }, (_, i) => b.vertex(ring(r, y, i / na, offset))));
    uvRows.push(Array.from({ length: na + 1 }, (_, i) => b.uv([uvRect[0][0] + (uvRect[1][0] - uvRect[0][0]) * i / na, uvRect[0][1] + (uvRect[1][1] - uvRect[0][1]) * j / nh])));
  }
  for (let j = 0; j < nh; j++) for (let i = 0; i < na; i++) {
    const i1 = (i + 1) % na, lo = rows[j], hi = rows[j + 1];
    if (lo.length === 1) b.face([lo[0], hi[i1], hi[i]], [uvRows[j][i], uvRows[j + 1][i + 1], uvRows[j + 1][i]], DEFAULT_MATERIAL);
    else if (hi.length === 1) b.face([lo[i], lo[i1], hi[0]], [uvRows[j][i], uvRows[j][i + 1], uvRows[j + 1][i]], DEFAULT_MATERIAL);
    else b.face([lo[i], lo[i1], hi[i1], hi[i]], [uvRows[j][i], uvRows[j][i + 1], uvRows[j + 1][i + 1], uvRows[j + 1][i]], DEFAULT_MATERIAL);
  }
  return rows;
}

export function createCylinder(params: Partial<CylinderParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.cylinder, ...params };
  const r = positive(p.radius, 1), h = positive(p.height, 2), na = int(p.subdivisionsAxis, 3), nh = int(p.subdivisionsHeight, 1), nc = int(p.subdivisionsCaps, 0, 64);
  const b = new MeshBuilder();
  const rows = revolvedSides(b, () => r, (j) => -h / 2 + h * j / nh, na, nh, [[0.375, 0.3125], [0.625, 0.6875]]);
  cap(b, rows[0], -h / 2, r, nc, false, [0.5, 0.15625], 0.15625);
  cap(b, rows[nh], h / 2, r, nc, true, [0.5, 0.84375], 0.15625);
  b.smoothAngle = 30;
  return b.build();
}

export function createCone(params: Partial<ConeParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.cone, ...params };
  const r = positive(p.radius, 1), h = positive(p.height, 2), na = int(p.subdivisionsAxis, 3), nh = int(p.subdivisionsHeight, 1), nc = int(p.subdivisionsCaps, 0, 64);
  const b = new MeshBuilder();
  const rows = revolvedSides(b, (j) => r * (1 - j / nh), (j) => -h / 2 + h * j / nh, na, nh, [[0, 0.5], [1, 1]]);
  cap(b, rows[0], -h / 2, r, nc, false, [0.25, 0.25], 0.24);
  b.smoothAngle = 30;
  return b.build();
}

export function createDisc(params: Partial<DiscParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.disc, ...params };
  const r = positive(p.radius, 1), na = int(p.subdivisionsAxis, 3), nc = int(p.subdivisionsCaps, 0, 64);
  const b = new MeshBuilder();
  const outer = Array.from({ length: na }, (_, i) => b.vertex(ring(r, 0, i / na)));
  cap(b, outer, 0, r, Math.max(0, nc - 1), true, [0.5, 0.5], 0.5);
  return b.build();
}

export function createTorus(params: Partial<TorusParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.torus, ...params };
  const R = positive(p.radius, 1), r = positive(p.sectionRadius, 0.5), na = int(p.subdivisionsAxis, 3), nh = int(p.subdivisionsHeight, 3);
  const twist = (Number(p.twist) || 0) * Math.PI / 180;
  const b = new MeshBuilder();
  const ids: number[][] = [];
  for (let i = 0; i < na; i++) {
    const row: number[] = [];
    for (let j = 0; j < nh; j++) {
      const a = (j / nh) * Math.PI * 2 + twist;
      const radial = R + Math.cos(a) * r, y = Math.sin(a) * r;
      row.push(b.vertex(ring(radial, y, i / na)));
    }
    ids.push(row);
  }
  const uv: number[][] = [];
  for (let i = 0; i <= na; i++) { const row: number[] = []; for (let j = 0; j <= nh; j++) row.push(b.uv([i / na, j / nh])); uv.push(row); }
  for (let i = 0; i < na; i++) for (let j = 0; j < nh; j++) {
    const i1 = (i + 1) % na, j1 = (j + 1) % nh;
    b.face([ids[i][j], ids[i1][j], ids[i1][j1], ids[i][j1]], [uv[i][j], uv[i + 1][j], uv[i + 1][j + 1], uv[i][j + 1]], DEFAULT_MATERIAL);
  }
  b.smoothAngle = 180;
  return b.build();
}

export function createPipe(params: Partial<PipeParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.pipe, ...params };
  const R = positive(p.radius, 1), h = positive(p.height, 2), t = Math.min(positive(p.thickness, 0.5), R * 0.999);
  const na = int(p.subdivisionsAxis, 3), nh = int(p.subdivisionsHeight, 1), ri = R - t;
  const b = new MeshBuilder();
  const outer = revolvedSides(b, () => R, (j) => -h / 2 + h * j / nh, na, nh, [[0, 0.5], [1, 1]]);
  const inner = revolvedSides(b, () => ri, (j) => -h / 2 + h * j / nh, na, nh, [[0, 0], [1, 0.4]]);
  // Inner wall faces inward.
  const innerStart = b.faces.length - na * nh;
  for (let f = innerStart; f < b.faces.length; f++) { b.faces[f] = [...b.faces[f]].reverse(); b.faceUVs[f] = [...b.faceUVs[f]].reverse(); }
  for (const [rowO, rowI, up] of [[outer[0], inner[0], false], [outer[nh], inner[nh], true]] as const) {
    // Annulus UVs shared around the ring.
    const v0 = up ? 0.45 : 0.41;
    const outerUV = Array.from({ length: na + 1 }, (_, i) => b.uv([i / na, v0]));
    const innerUV = Array.from({ length: na + 1 }, (_, i) => b.uv([i / na, v0 + 0.03]));
    for (let i = 0; i < na; i++) {
      const i1 = (i + 1) % na;
      orientedFace(b, [rowO[i], rowO[i1], rowI[i1], rowI[i]], [outerUV[i], outerUV[i + 1], innerUV[i + 1], innerUV[i]], [0, up ? 1 : -1, 0]);
    }
  }
  b.smoothAngle = 30;
  return b.build();
}

/** Radius of a regular polygon with the given side length. */
const circumradius = (side: number, sides: number) => side / (2 * Math.sin(Math.PI / sides));

export function createPyramid(params: Partial<PyramidParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.pyramid, ...params };
  const n = int(p.numberOfSides, 3, 64), h = positive(p.height, 1), nh = int(p.subdivisionsHeight, 1), nc = int(p.subdivisionsCaps, 0, 64);
  const r = circumradius(positive(p.sideLength, 1), n);
  const b = new MeshBuilder();
  // A four-sided pyramid has its sides facing the axes, like Maya's.
  const offset = n === 4 ? 0.5 / n : 0;
  const rows = revolvedSides(b, (j) => r * (1 - j / nh), (j) => -h / 2 + h * j / nh, n, nh, [[0, 0.5], [1, 1]], offset);
  cap(b, rows[0], -h / 2, r, nc, false, [0.25, 0.25], 0.24, offset);
  b.smoothAngle = 30;
  return b.build();
}

export function createPrism(params: Partial<PrismParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.prism, ...params };
  const n = int(p.numberOfSides, 3, 64), l = positive(p.length, 2), nh = int(p.subdivisionsHeight, 1), nc = int(p.subdivisionsCaps, 0, 64);
  const r = circumradius(positive(p.sideLength, 1), n);
  const b = new MeshBuilder();
  const rows = revolvedSides(b, () => r, (j) => -l / 2 + l * j / nh, n, nh, [[0, 0.5], [1, 1]], 0.25);
  cap(b, rows[0], -l / 2, r, nc, false, [0.25, 0.25], 0.24, 0.25);
  cap(b, rows[nh], l / 2, r, nc, true, [0.75, 0.25], 0.24, 0.25);
  b.smoothAngle = 30;
  return b.build();
}

const unitV = (v: V3): V3 => { const l = Math.hypot(v[0], v[1], v[2]) || 1; return [v[0] / l, v[1] / l, v[2] / l]; };
const minus = (a: V3, c: V3): V3 => [a[0] - c[0], a[1] - c[1], a[2] - c[2]];
const crossV = (a: V3, c: V3): V3 => [a[1] * c[2] - a[2] * c[1], a[2] * c[0] - a[0] * c[2], a[0] * c[1] - a[1] * c[0]];

/** Flip the whole mesh if its signed volume is negative. */
function outward(mesh: Mesh): Mesh {
  let volume = 0;
  for (const face of mesh.faces) {
    const a = mesh.positions[face[0]];
    for (let i = 1; i + 1 < face.length; i++) volume += dot(a, crossV(mesh.positions[face[i]], mesh.positions[face[i + 1]]));
  }
  if (volume >= 0) return mesh;
  return { ...mesh, faces: mesh.faces.map((f) => [...f].reverse()), faceUVs: mesh.faceUVs.map((f) => [...f].reverse()) };
}

/** Tube swept along a helix (springs, threads). */
export function createHelix(params: Partial<HelixParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.helix, ...params };
  const coils = Math.max(0.1, Number(p.coils) || 3), h = positive(p.height, 2), R = positive(p.width, 2) / 2, r = Math.min(positive(p.radius, 0.4), R * 0.999);
  const na = int(p.subdivisionsAxis, 3), steps = Math.max(2, Math.round(int(p.subdivisionsCoil, 4) * coils));
  const dir = (Number(p.direction) || 1) >= 0 ? 1 : -1;
  const b = new MeshBuilder();
  const center = (t: number): V3 => { const a = t * coils * Math.PI * 2 * dir; return [Math.cos(a) * R, -h / 2 + h * t, -Math.sin(a) * R]; };
  const rings: number[][] = [];
  for (let i = 0; i <= steps; i++) {
    const t = i / steps, c = center(t);
    const tangent = unitV(minus(center(Math.min(1, t + 1e-3)), center(Math.max(0, t - 1e-3))));
    let out: V3 = [c[0], 0, c[2]];
    out = unitV(minus(out, scale(tangent, dot(out, tangent))));
    const side = crossV(tangent, out);
    rings.push(Array.from({ length: na }, (_, k) => {
      const a = (k / na) * Math.PI * 2;
      return b.vertex(add(c, add(scale(out, Math.cos(a) * r), scale(side, Math.sin(a) * r))));
    }));
  }
  const uv = (i: number, k: number) => b.uv([k / na, i / steps]);
  for (let i = 0; i < steps; i++) for (let k = 0; k < na; k++) {
    const k1 = (k + 1) % na;
    b.face([rings[i][k], rings[i + 1][k], rings[i + 1][k1], rings[i][k1]], [uv(i, k), uv(i + 1, k), uv(i + 1, k + 1), uv(i, k + 1)], DEFAULT_MATERIAL);
  }
  const ends: Array<[number[], V3]> = [[rings[0], unitV(minus(center(0), center(1e-3)))], [rings[steps], unitV(minus(center(1), center(1 - 1e-3)))]];
  for (const [loop, normal] of ends) orientedFace(b, [...loop], loop.map((_, k) => b.uv([0.5 + Math.cos(k / na * Math.PI * 2) * 0.1, 0.5 + Math.sin(k / na * Math.PI * 2) * 0.1])), normal);
  b.smoothAngle = 60;
  // Make the side walls agree with the caps (outward).
  const mesh = b.build();
  const sideCount = steps * na;
  let volume = 0;
  for (let f = 0; f < sideCount; f++) {
    const face = mesh.faces[f], a = mesh.positions[face[0]];
    for (let i = 1; i + 1 < face.length; i++) volume += dot(a, crossV(mesh.positions[face[i]], mesh.positions[face[i + 1]]));
  }
  if (volume < 0) for (let f = 0; f < sideCount; f++) { mesh.faces[f] = [...mesh.faces[f]].reverse(); mesh.faceUVs[f] = [...mesh.faceUVs[f]].reverse(); }
  return outward(mesh);
}

/** Platonic solids: 0 tetrahedron, 1 octahedron, 2 dodecahedron, 3 icosahedron. */
export function createPlatonic(params: Partial<PlatonicParams> = {}): Mesh {
  const p = { ...PRIMITIVE_DEFAULTS.platonic, ...params };
  const r = positive(p.radius, 1), type = Math.max(0, Math.min(3, Math.round(Number(p.type) || 0)));
  const phi = (1 + Math.sqrt(5)) / 2;
  let verts: V3[] = [], faces: number[][] = [];
  if (type === 0) {
    verts = [[1, 1, 1], [-1, -1, 1], [-1, 1, -1], [1, -1, -1]];
    faces = [[0, 1, 3], [0, 2, 1], [0, 3, 2], [1, 2, 3]];
  } else if (type === 1) {
    verts = [[1, 0, 0], [-1, 0, 0], [0, 1, 0], [0, -1, 0], [0, 0, 1], [0, 0, -1]];
    faces = [[0, 2, 4], [2, 1, 4], [1, 3, 4], [3, 0, 4], [2, 0, 5], [1, 2, 5], [3, 1, 5], [0, 3, 5]];
  } else if (type === 3) {
    verts = [[-1, phi, 0], [1, phi, 0], [-1, -phi, 0], [1, -phi, 0], [0, -1, phi], [0, 1, phi], [0, -1, -phi], [0, 1, -phi], [phi, 0, -1], [phi, 0, 1], [-phi, 0, -1], [-phi, 0, 1]];
    faces = [[0, 11, 5], [0, 5, 1], [0, 1, 7], [0, 7, 10], [0, 10, 11], [1, 5, 9], [5, 11, 4], [11, 10, 2], [10, 7, 6], [7, 1, 8], [3, 9, 4], [3, 4, 2], [3, 2, 6], [3, 6, 8], [3, 8, 9], [4, 9, 5], [2, 4, 11], [6, 2, 10], [8, 6, 7], [9, 8, 1]];
  } else {
    // Dodecahedron = dual of the icosahedron: one pentagon per icosahedron vertex.
    const ico = createPlatonic({ radius: 1, type: 3 });
    const centers = ico.faces.map((f) => unitV(f.reduce<V3>((sum, v) => add(sum, ico.positions[v]), [0, 0, 0])));
    verts = centers;
    faces = ico.positions.map((_, v) => {
      const around = ico.faces.map((f, i) => (f.includes(v) ? i : -1)).filter((i) => i >= 0);
      const n = unitV(ico.positions[v]);
      const u = unitV(minus(centers[around[0]], scale(n, dot(centers[around[0]], n))));
      const w = crossV(n, u);
      const angle = (i: number) => Math.atan2(dot(centers[i], w), dot(centers[i], u));
      return around.sort((a, c) => angle(a) - angle(c));
    });
  }
  const b = new MeshBuilder();
  for (const v of verts) b.vertex(scale(unitV(v), r));
  for (const f of faces) {
    const nrm = unitV(f.reduce<V3>((sum, v) => add(sum, b.positions[v]), [0, 0, 0]));
    const uvs = f.map((_, k) => b.uv([0.5 + Math.cos(k / f.length * Math.PI * 2) * 0.5, 0.5 + Math.sin(k / f.length * Math.PI * 2) * 0.5]));
    orientedFace(b, [...f], uvs, nrm);
  }
  b.smoothAngle = 30;
  return b.build();
}

export function createPrimitive(kind: PrimitiveKind, params: Record<string, number> = {}): Mesh {
  switch (kind) {
    case "pyramid": return createPyramid(params);
    case "prism": return createPrism(params);
    case "helix": return createHelix(params);
    case "platonic": return createPlatonic(params);
    case "cube": return createCube(params);
    case "sphere": return createSphere(params);
    case "cylinder": return createCylinder(params);
    case "cone": return createCone(params);
    case "plane": return createPlane(params);
    case "torus": return createTorus(params);
    case "pipe": return createPipe(params);
    case "disc": return createDisc(params);
  }
}
