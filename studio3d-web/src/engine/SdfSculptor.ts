import * as THREE from 'three';
import { toCreasedNormals } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import type { Vec3Tuple } from '../types/studio';
import { enforceOutwardWinding, ensureUvAttribute, markSculptMethod } from './ModelingDSL';

type SdfOpKind = 'union' | 'subtract' | 'intersect';

interface SdfPrim {
  op: SdfOpKind;
  smooth: number;
  color?: [number, number, number];
  eval: (x: number, y: number, z: number) => number;
}

export interface SdfCreateOptions {
  bounds?: [Vec3Tuple, Vec3Tuple];
  resolution?: number;
  mirrorX?: boolean;
  noiseFreq?: number;
  noiseAmp?: number;
  shellThickness?: number;
}

export interface SdfPrimitiveOptions {
  op?: SdfOpKind;
  smooth?: number;
  /** Optional hex/CSS tint color blended smoothly across SDF fillets into vertex colors */
  color?: string;
}

function parseSdfColor(hex?: string): [number, number, number] | undefined {
  if (!hex) return undefined;
  const c = new THREE.Color(hex);
  return [c.r, c.g, c.b];
}

function sminPoly(a: number, b: number, k: number): number {
  if (k <= 1e-5) return Math.min(a, b);
  const h = Math.max(k - Math.abs(a - b), 0) / k;
  return Math.min(a, b) - h * h * k * 0.25;
}

function smaxPoly(a: number, b: number, k: number): number {
  return -sminPoly(-a, -b, k);
}

function pseudoNoise3D(x: number, y: number, z: number): number {
  return (
    Math.sin(x * 1.7 + Math.cos(y * 2.3)) *
    Math.cos(y * 1.9 + Math.sin(z * 1.5)) *
    Math.sin(z * 2.1 + x * 0.9)
  );
}

export class SdfFieldBuilder {
  private readonly prims: SdfPrim[] = [];
  private readonly warps: Array<(x: number, y: number, z: number) => [number, number, number]> = [];
  private readonly minB: THREE.Vector3;
  private readonly maxB: THREE.Vector3;
  private resolution: number;
  private mirrorXFlag: boolean;
  private noiseFreq: number;
  private noiseAmp: number;
  private shellThickness: number;

  constructor(opts: SdfCreateOptions = {}) {
    const b0 = opts.bounds?.[0] ?? [-1.5, -1.5, -1.5];
    const b1 = opts.bounds?.[1] ?? [1.5, 1.5, 1.5];
    this.minB = new THREE.Vector3(Math.min(b0[0], b1[0]), Math.min(b0[1], b1[1]), Math.min(b0[2], b1[2]));
    this.maxB = new THREE.Vector3(Math.max(b0[0], b1[0]), Math.max(b0[1], b1[1]), Math.max(b0[2], b1[2]));
    this.resolution = Math.max(18, Math.min(84, Math.round(opts.resolution ?? 48)));
    this.mirrorXFlag = Boolean(opts.mirrorX);
    this.noiseFreq = opts.noiseFreq ?? 0;
    this.noiseAmp = opts.noiseAmp ?? 0;
    this.shellThickness = opts.shellThickness ?? 0;
  }

  mirrorX(enabled = true): this {
    this.mirrorXFlag = enabled;
    return this;
  }

  displacement(freq: number, amplitude: number): this {
    this.noiseFreq = freq;
    this.noiseAmp = amplitude;
    return this;
  }

  /** Domain-warp bend of the vertical Y axis around horizontal 'x' (pitch) or 'z' (roll). */
  bend(axis: 'x' | 'z', amount: number): this {
    if (Math.abs(amount) < 1e-6) return this;
    this.warps.push((x, y, z) => {
      const a = y * amount;
      const c = Math.cos(-a);
      const s = Math.sin(-a);
      if (axis === 'x') {
        return [x, c * y - s * z, s * y + c * z];
      }
      return [c * x - s * y, s * x + c * y, z];
    });
    return this;
  }

  /** Domain-warp helical twist around the chosen axis. */
  twist(axis: 'x' | 'y' | 'z', amount: number): this {
    if (Math.abs(amount) < 1e-6) return this;
    this.warps.push((x, y, z) => {
      if (axis === 'y') {
        const a = y * amount;
        const c = Math.cos(-a);
        const s = Math.sin(-a);
        return [c * x - s * z, y, s * x + c * z];
      }
      if (axis === 'x') {
        const a = x * amount;
        const c = Math.cos(-a);
        const s = Math.sin(-a);
        return [x, c * y - s * z, s * y + c * z];
      }
      const a = z * amount;
      const c = Math.cos(-a);
      const s = Math.sin(-a);
      return [c * x - s * y, s * x + c * y, z];
    });
    return this;
  }

  sphere(center: Vec3Tuple, radius: number, opts: SdfPrimitiveOptions = {}): this {
    const [cx, cy, cz] = center;
    const r = Math.max(1e-4, radius);
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.08,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => Math.hypot(x - cx, y - cy, z - cz) - r
    });
    return this;
  }

  ellipsoid(center: Vec3Tuple, radii: Vec3Tuple, opts: SdfPrimitiveOptions = {}): this {
    const [cx, cy, cz] = center;
    const rx = Math.max(1e-4, radii[0]);
    const ry = Math.max(1e-4, radii[1]);
    const rz = Math.max(1e-4, radii[2]);
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.08,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => {
        const px = x - cx;
        const py = y - cy;
        const pz = z - cz;
        const k0 = Math.hypot(px / rx, py / ry, pz / rz);
        const k1 = Math.hypot(px / (rx * rx), py / (ry * ry), pz / (rz * rz));
        if (k1 < 1e-6) return -Math.min(rx, ry, rz);
        return (k0 * (k0 - 1)) / k1;
      }
    });
    return this;
  }

  capsule(a: Vec3Tuple, b: Vec3Tuple, radius: number | [number, number], opts: SdfPrimitiveOptions = {}): this {
    const [ax, ay, az] = a;
    const [bx, by, bz] = b;
    const bax = bx - ax;
    const bay = by - ay;
    const baz = bz - az;
    const baLen2 = Math.max(1e-6, bax * bax + bay * bay + baz * baz);
    const rA = Array.isArray(radius) ? radius[0] : radius;
    const rB = Array.isArray(radius) ? radius[1] : radius;
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.08,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => {
        const pax = x - ax;
        const pay = y - ay;
        const paz = z - az;
        const h = Math.max(0, Math.min(1, (pax * bax + pay * bay + paz * baz) / baLen2));
        const dx = pax - bax * h;
        const dy = pay - bay * h;
        const dz = paz - baz * h;
        const r = rA + (rB - rA) * h;
        return Math.hypot(dx, dy, dz) - r;
      }
    });
    return this;
  }

  /** Flat-ended capped cylinder aligned from point a to point b */
  cylinder(a: Vec3Tuple, b: Vec3Tuple, radius: number, opts: SdfPrimitiveOptions = {}): this {
    const [ax, ay, az] = a;
    const [bx, by, bz] = b;
    const bax = bx - ax;
    const bay = by - ay;
    const baz = bz - az;
    const baba = Math.max(1e-6, bax * bax + bay * bay + baz * baz);
    const r = Math.max(1e-4, radius);
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.06,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => {
        const pax = x - ax;
        const pay = y - ay;
        const paz = z - az;
        const paba = pax * bax + pay * bay + paz * baz;
        const qx = Math.hypot(pax * baba - bax * paba, pay * baba - bay * paba, paz * baba - baz * paba) - r * baba;
        const qy = Math.abs(paba - baba * 0.5) - baba * 0.5;
        const x2 = qx * qx;
        const y2 = qy * qy * baba;
        const d = Math.max(qx, qy) < 0 ? -Math.min(x2, y2) : (qx > 0 ? x2 : 0) + (qy > 0 ? y2 : 0);
        return (Math.sign(d) * Math.sqrt(Math.abs(d))) / baba;
      }
    });
    return this;
  }

  /** Capped tapered frustum / pointed cone centered at `center` along vertical Y axis */
  cone(
    center: Vec3Tuple,
    radiusBase: number,
    radiusTop: number,
    height: number,
    opts: SdfPrimitiveOptions = {}
  ): this {
    const [cx, cy, cz] = center;
    const h = Math.max(1e-4, height * 0.5);
    const r1 = Math.max(0, radiusBase);
    const r2 = Math.max(0, radiusTop);
    const k1x = r2;
    const k1y = h;
    const k2x = r2 - r1;
    const k2y = 2 * h;
    const k2Dot = Math.max(1e-8, k2x * k2x + k2y * k2y);
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.06,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => {
        const qx = Math.hypot(x - cx, z - cz);
        const qy = y - cy;
        const caX = qx - Math.min(qx, qy < 0 ? r1 : r2);
        const caY = Math.abs(qy) - h;
        const t = Math.max(0, Math.min(1, ((k1x - qx) * k2x + (k1y - qy) * k2y) / k2Dot));
        const cbX = qx - k1x + k2x * t;
        const cbY = qy - k1y + k2y * t;
        const s = cbX < 0 && caY < 0 ? -1 : 1;
        return s * Math.sqrt(Math.min(caX * caX + caY * caY, cbX * cbX + cbY * cbY));
      }
    });
    return this;
  }

  roundBox(center: Vec3Tuple, size: Vec3Tuple, radius = 0.06, opts: SdfPrimitiveOptions = {}): this {
    const [cx, cy, cz] = center;
    const hx = Math.max(1e-4, size[0] * 0.5 - radius);
    const hy = Math.max(1e-4, size[1] * 0.5 - radius);
    const hz = Math.max(1e-4, size[2] * 0.5 - radius);
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.06,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => {
        const qx = Math.abs(x - cx) - hx;
        const qy = Math.abs(y - cy) - hy;
        const qz = Math.abs(z - cz) - hz;
        const out = Math.hypot(Math.max(qx, 0), Math.max(qy, 0), Math.max(qz, 0));
        const inside = Math.min(Math.max(qx, Math.max(qy, qz)), 0);
        return out + inside - radius;
      }
    });
    return this;
  }

  torus(
    center: Vec3Tuple,
    majorRadius: number,
    minorRadius: number,
    axis: 'x' | 'y' | 'z' = 'y',
    opts: SdfPrimitiveOptions = {}
  ): this {
    const [cx, cy, cz] = center;
    const R = Math.max(1e-4, majorRadius);
    const r = Math.max(1e-4, minorRadius);
    this.prims.push({
      op: opts.op ?? 'union',
      smooth: opts.smooth ?? 0.06,
      color: parseSdfColor(opts.color),
      eval: (x, y, z) => {
        const dx = x - cx;
        const dy = y - cy;
        const dz = z - cz;
        let q0: number;
        let q1: number;
        if (axis === 'x') {
          q0 = Math.hypot(dy, dz) - R;
          q1 = dx;
        } else if (axis === 'z') {
          q0 = Math.hypot(dx, dy) - R;
          q1 = dz;
        } else {
          q0 = Math.hypot(dx, dz) - R;
          q1 = dy;
        }
        return Math.hypot(q0, q1) - r;
      }
    });
    return this;
  }

  private transformPoint(x: number, y: number, z: number): [number, number, number] {
    let wx = x;
    let wy = y;
    let wz = z;
    for (let i = 0; i < this.warps.length; i++) {
      [wx, wy, wz] = this.warps[i](wx, wy, wz);
    }
    return [this.mirrorXFlag ? Math.abs(wx) : wx, wy, wz];
  }

  evaluate(x: number, y: number, z: number): number {
    if (this.prims.length === 0) return 1;
    const [sx, wy, wz] = this.transformPoint(x, y, z);
    let d = this.prims[0].eval(sx, wy, wz);
    for (let i = 1; i < this.prims.length; i++) {
      const p = this.prims[i];
      const pd = p.eval(sx, wy, wz);
      if (p.op === 'subtract') {
        d = smaxPoly(d, -pd, p.smooth);
      } else if (p.op === 'intersect') {
        d = smaxPoly(d, pd, p.smooth);
      } else {
        d = sminPoly(d, pd, p.smooth);
      }
    }
    if (this.noiseAmp > 0 && this.noiseFreq > 0) {
      d += pseudoNoise3D(sx * this.noiseFreq, wy * this.noiseFreq, wz * this.noiseFreq) * this.noiseAmp;
    }
    if (this.shellThickness > 0) {
      d = Math.abs(d) - this.shellThickness * 0.5;
    }
    return d;
  }

  private evaluateColor(x: number, y: number, z: number): [number, number, number] {
    if (this.prims.length === 0) return [0.85, 0.85, 0.85];
    const [sx, wy, wz] = this.transformPoint(x, y, z);
    const p0 = this.prims[0];
    let d = p0.eval(sx, wy, wz);
    let r = p0.color?.[0] ?? 0.82;
    let g = p0.color?.[1] ?? 0.84;
    let b = p0.color?.[2] ?? 0.88;
    for (let i = 1; i < this.prims.length; i++) {
      const p = this.prims[i];
      const pd = p.eval(sx, wy, wz);
      if (p.op === 'subtract') {
        if (p.color) {
          const w = Math.max(0, Math.min(1, 1 - Math.abs(pd) / Math.max(0.025, p.smooth + 0.02)));
          r += (p.color[0] - r) * w;
          g += (p.color[1] - g) * w;
          b += (p.color[2] - b) * w;
        }
        d = smaxPoly(d, -pd, p.smooth);
      } else if (p.op === 'intersect') {
        d = smaxPoly(d, pd, p.smooth);
      } else {
        const k = Math.max(1e-5, p.smooth);
        const h = Math.max(0, Math.min(1, 0.5 + (0.5 * (d - pd)) / k));
        if (p.color) {
          r += (p.color[0] - r) * h;
          g += (p.color[1] - g) * h;
          b += (p.color[2] - b) * h;
        }
        d = sminPoly(d, pd, p.smooth);
      }
    }
    return [r, g, b];
  }

  /**
   * Dual Surface Nets isosurface extraction -> welded manifold quad-split triangles
   * with zero-shrink Taubin smoothing & analytical SDF gradient vertex normals.
   */
  toGeometry(opts: { resolution?: number; taubinPasses?: number; creaseDeg?: number } = {}): THREE.BufferGeometry {
    const res = Math.max(18, Math.min(84, Math.round(opts.resolution ?? this.resolution)));
    const sizeX = Math.max(1e-3, this.maxB.x - this.minB.x);
    const sizeY = Math.max(1e-3, this.maxB.y - this.minB.y);
    const sizeZ = Math.max(1e-3, this.maxB.z - this.minB.z);
    const maxDim = Math.max(sizeX, sizeY, sizeZ);
    // Aspect-scaled voxel resolution so elongated shapes keep sharp curvature along their long axis
    let nx = Math.max(20, Math.min(84, Math.round(res * (sizeX / maxDim))));
    let ny = Math.max(20, Math.min(84, Math.round(res * (sizeY / maxDim))));
    let nz = Math.max(20, Math.min(84, Math.round(res * (sizeZ / maxDim))));
    const maxCells = 340_000;
    const totalCells = nx * ny * nz;
    if (totalCells > maxCells) {
      const k = Math.cbrt(maxCells / totalCells);
      nx = Math.max(18, Math.floor(nx * k));
      ny = Math.max(18, Math.floor(ny * k));
      nz = Math.max(18, Math.floor(nz * k));
    }
    const dx = sizeX / nx;
    const dy = sizeY / ny;
    const dz = sizeZ / nz;

    const strideY = nx + 1;
    const strideZ = (nx + 1) * (ny + 1);
    const phi = new Float32Array((nx + 1) * (ny + 1) * (nz + 1));

    for (let iz = 0; iz <= nz; iz++) {
      const z = this.minB.z + iz * dz;
      const isZBound = iz === 0 || iz === nz;
      for (let iy = 0; iy <= ny; iy++) {
        const y = this.minB.y + iy * dy;
        const isYBound = iy === 0 || iy === ny;
        for (let ix = 0; ix <= nx; ix++) {
          const idx = iz * strideZ + iy * strideY + ix;
          if (isZBound || isYBound || ix === 0 || ix === nx) {
            // Keep domain border positive so extracted mesh stays closed & manifold
            phi[idx] = Math.max(0.05, this.evaluate(this.minB.x + ix * dx, y, z));
          } else {
            phi[idx] = this.evaluate(this.minB.x + ix * dx, y, z);
          }
        }
      }
    }

    const cellVertMap = new Int32Array(nx * ny * nz).fill(-1);
    const verts: number[] = [];

    const edgeCorners: ReadonlyArray<[number, number, number, number, number, number]> = [
      [0, 0, 0, 1, 0, 0], [0, 1, 0, 1, 1, 0], [0, 0, 1, 1, 0, 1], [0, 1, 1, 1, 1, 1],
      [0, 0, 0, 0, 1, 0], [1, 0, 0, 1, 1, 0], [0, 0, 1, 0, 1, 1], [1, 0, 1, 1, 1, 1],
      [0, 0, 0, 0, 0, 1], [1, 0, 0, 1, 0, 1], [0, 1, 0, 0, 1, 1], [1, 1, 0, 1, 1, 1]
    ];

    for (let cz = 0; cz < nz; cz++) {
      for (let cy = 0; cy < ny; cy++) {
        for (let cx = 0; cx < nx; cx++) {
          let sumX = 0;
          let sumY = 0;
          let sumZ = 0;
          let crossings = 0;

          for (let e = 0; e < 12; e++) {
            const [ax, ay, az, bx, by, bz] = edgeCorners[e];
            const va = phi[(cz + az) * strideZ + (cy + ay) * strideY + (cx + ax)];
            const vb = phi[(cz + bz) * strideZ + (cy + by) * strideY + (cx + bx)];
            if ((va < 0) === (vb < 0)) continue;
            const denom = va - vb;
            const t = Math.abs(denom) < 1e-8 ? 0.5 : Math.min(1, Math.max(0, va / denom));
            sumX += ax + (bx - ax) * t;
            sumY += ay + (by - ay) * t;
            sumZ += az + (bz - az) * t;
            crossings++;
          }

          if (crossings > 0) {
            const vx = this.minB.x + (cx + sumX / crossings) * dx;
            const vy = this.minB.y + (cy + sumY / crossings) * dy;
            const vz = this.minB.z + (cz + sumZ / crossings) * dz;
            const vIdx = verts.length / 3;
            verts.push(vx, vy, vz);
            cellVertMap[cz * nx * ny + cy * nx + cx] = vIdx;
          }
        }
      }
    }

    const getCellVert = (cx: number, cy: number, cz: number): number => {
      if (cx < 0 || cx >= nx || cy < 0 || cy >= ny || cz < 0 || cz >= nz) return -1;
      return cellVertMap[cz * nx * ny + cy * nx + cx];
    };

    const indices: number[] = [];
    const emitQuad = (v0: number, v1: number, v2: number, v3: number, flip: boolean) => {
      if (v0 < 0 || v1 < 0 || v2 < 0 || v3 < 0) return;
      if (flip) {
        indices.push(v0, v2, v1, v0, v3, v2);
      } else {
        indices.push(v0, v1, v2, v0, v2, v3);
      }
    };

    // X-axis edges
    for (let z = 1; z < nz; z++) {
      for (let y = 1; y < ny; y++) {
        for (let x = 0; x < nx; x++) {
          const a = phi[z * strideZ + y * strideY + x] < 0;
          const b = phi[z * strideZ + y * strideY + (x + 1)] < 0;
          if (a === b) continue;
          emitQuad(
            getCellVert(x, y - 1, z - 1),
            getCellVert(x, y, z - 1),
            getCellVert(x, y, z),
            getCellVert(x, y - 1, z),
            !a
          );
        }
      }
    }
    // Y-axis edges
    for (let z = 1; z < nz; z++) {
      for (let y = 0; y < ny; y++) {
        for (let x = 1; x < nx; x++) {
          const a = phi[z * strideZ + y * strideY + x] < 0;
          const b = phi[z * strideZ + (y + 1) * strideY + x] < 0;
          if (a === b) continue;
          emitQuad(
            getCellVert(x - 1, y, z - 1),
            getCellVert(x - 1, y, z),
            getCellVert(x, y, z),
            getCellVert(x, y, z - 1),
            !a
          );
        }
      }
    }
    // Z-axis edges
    for (let z = 0; z < nz; z++) {
      for (let y = 1; y < ny; y++) {
        for (let x = 1; x < nx; x++) {
          const a = phi[z * strideZ + y * strideY + x] < 0;
          const b = phi[(z + 1) * strideZ + y * strideY + x] < 0;
          if (a === b) continue;
          emitQuad(
            getCellVert(x - 1, y - 1, z),
            getCellVert(x, y - 1, z),
            getCellVert(x, y, z),
            getCellVert(x - 1, y, z),
            !a
          );
        }
      }
    }

    if (verts.length === 0 || indices.length === 0) {
      return new THREE.SphereGeometry(0.4, 24, 18);
    }

    const vCount = verts.length / 3;
    const taubinPasses = Math.max(0, Math.min(4, opts.taubinPasses ?? 2));
    if (taubinPasses > 0) {
      const nbrs: Array<number[]> = Array.from({ length: vCount }, () => []);
      for (let i = 0; i + 2 < indices.length; i += 3) {
        const a = indices[i];
        const b = indices[i + 1];
        const c = indices[i + 2];
        if (!nbrs[a].includes(b)) nbrs[a].push(b);
        if (!nbrs[a].includes(c)) nbrs[a].push(c);
        if (!nbrs[b].includes(a)) nbrs[b].push(a);
        if (!nbrs[b].includes(c)) nbrs[b].push(c);
        if (!nbrs[c].includes(a)) nbrs[c].push(a);
        if (!nbrs[c].includes(b)) nbrs[c].push(b);
      }
      const scratch = new Float32Array(verts.length);
      const stepLaplacian = (factor: number) => {
        for (let i = 0; i < vCount; i++) {
          const list = nbrs[i];
          if (list.length === 0) {
            scratch[i * 3] = verts[i * 3];
            scratch[i * 3 + 1] = verts[i * 3 + 1];
            scratch[i * 3 + 2] = verts[i * 3 + 2];
            continue;
          }
          let ax = 0, ay = 0, az = 0;
          for (const ni of list) {
            ax += verts[ni * 3];
            ay += verts[ni * 3 + 1];
            az += verts[ni * 3 + 2];
          }
          const inv = 1 / list.length;
          scratch[i * 3] = verts[i * 3] + (ax * inv - verts[i * 3]) * factor;
          scratch[i * 3 + 1] = verts[i * 3 + 1] + (ay * inv - verts[i * 3 + 1]) * factor;
          scratch[i * 3 + 2] = verts[i * 3 + 2] + (az * inv - verts[i * 3 + 2]) * factor;
        }
        for (let i = 0; i < verts.length; i++) verts[i] = scratch[i];
      };
      for (let p = 0; p < taubinPasses; p++) {
        stepLaplacian(0.5);
        stepLaplacian(-0.52);
      }
    }

    // Analytical SDF gradient vertex normals for velvety organic shading
    const normals = new Float32Array(verts.length);
    const eps = Math.min(dx, dy, dz) * 0.35;
    for (let i = 0; i < vCount; i++) {
      const x = verts[i * 3];
      const y = verts[i * 3 + 1];
      const z = verts[i * 3 + 2];
      const gx = this.evaluate(x + eps, y, z) - this.evaluate(x - eps, y, z);
      const gy = this.evaluate(x, y + eps, z) - this.evaluate(x, y - eps, z);
      const gz = this.evaluate(x, y, z + eps) - this.evaluate(x, y, z - eps);
      const len = Math.hypot(gx, gy, gz);
      if (len > 1e-7) {
        normals[i * 3] = gx / len;
        normals[i * 3 + 1] = gy / len;
        normals[i * 3 + 2] = gz / len;
      } else {
        normals[i * 3] = 0;
        normals[i * 3 + 1] = 1;
        normals[i * 3 + 2] = 0;
      }
    }

    const geo = new THREE.BufferGeometry();
    geo.setAttribute('position', new THREE.Float32BufferAttribute(verts, 3));
    geo.setAttribute('normal', new THREE.BufferAttribute(normals, 3));
    if (this.prims.some((p) => Boolean(p.color))) {
      const vertColors = new Float32Array(verts.length);
      for (let i = 0; i < vCount; i++) {
        const [cr, cg, cb] = this.evaluateColor(verts[i * 3], verts[i * 3 + 1], verts[i * 3 + 2]);
        vertColors[i * 3] = cr;
        vertColors[i * 3 + 1] = cg;
        vertColors[i * 3 + 2] = cb;
      }
      geo.setAttribute('color', new THREE.BufferAttribute(vertColors, 3));
    }
    geo.setIndex(indices);
    enforceOutwardWinding(geo);
    ensureUvAttribute(geo);
    const outGeo =
      opts.creaseDeg && opts.creaseDeg > 0 && opts.creaseDeg < 175
        ? toCreasedNormals(geo, THREE.MathUtils.degToRad(opts.creaseDeg))
        : geo;
    if (outGeo !== geo) geo.dispose();
    outGeo.computeBoundingBox();
    outGeo.computeBoundingSphere();
    return markSculptMethod(outGeo, 'sdf_surface');
  }
}

export const SdfSculptor = {
  create: (opts?: SdfCreateOptions) => new SdfFieldBuilder(opts)
};
