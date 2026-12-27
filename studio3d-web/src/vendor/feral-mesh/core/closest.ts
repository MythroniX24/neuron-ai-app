import { cross, dot, sub, type V3 } from "./vec.js";

/** Closest points on segments and triangles, with the barycentric weights repair uses to carry UVs. */

export interface SegmentHit {
  distance: number;
  /** 0 at `a`, 1 at `b`. */
  u: number;
  point: V3;
}

export interface TriangleHit {
  point: V3;
  /** Barycentric weights of a, b and c (they sum to 1). */
  u: number;
  v: number;
  w: number;
}

const share = (num: number, den: number) => {
  const t = den > 0 ? num / den : 0;
  return t > 0 ? (t < 1 ? t : 1) : 0;
};

export function segmentClosest(p: V3, a: V3, b: V3): SegmentHit {
  const ab = sub(b, a), l2 = dot(ab, ab);
  const u = l2 > 0 ? Math.max(0, Math.min(1, dot(sub(p, a), ab) / l2)) : 0;
  const point: V3 = [a[0] + ab[0] * u, a[1] + ab[1] * u, a[2] + ab[2] * u];
  return { distance: Math.hypot(p[0] - point[0], p[1] - point[1], p[2] - point[2]), u, point };
}

/** Closest point of a degenerate (needle or point) triangle: the nearest of its three edges. */
function closestOnEdges(p: V3, a: V3, b: V3, c: V3): TriangleHit {
  const e1 = segmentClosest(p, a, b), e2 = segmentClosest(p, b, c), e3 = segmentClosest(p, c, a);
  if (e1.distance <= e2.distance && e1.distance <= e3.distance) return { point: e1.point, u: 1 - e1.u, v: e1.u, w: 0 };
  if (e2.distance <= e3.distance) return { point: e2.point, u: 0, v: 1 - e2.u, w: e2.u };
  return { point: e3.point, u: e3.u, v: 0, w: 1 - e3.u };
}

/** Closest point on triangle abc (Ericson, Real-Time Collision Detection 5.1.5), robust on slivers. */
export function closestOnTriangle(p: V3, a: V3, b: V3, c: V3): TriangleHit {
  const ab = sub(b, a), ac = sub(c, a), ap = sub(p, a);
  const n = cross(ab, ac);
  const size = Math.max(dot(ab, ab), dot(ac, ac));
  if (!(dot(n, n) > 1e-20 * size * size)) return closestOnEdges(p, a, b, c);
  const d1 = dot(ab, ap), d2 = dot(ac, ap);
  if (d1 <= 0 && d2 <= 0) return { point: a, u: 1, v: 0, w: 0 };
  const bp = sub(p, b), d3 = dot(ab, bp), d4 = dot(ac, bp);
  if (d3 >= 0 && d4 <= d3) return { point: b, u: 0, v: 1, w: 0 };
  const vc = d1 * d4 - d3 * d2;
  if (vc <= 0 && d1 >= 0 && d3 <= 0) {
    const v = share(d1, d1 - d3);
    return { point: [a[0] + ab[0] * v, a[1] + ab[1] * v, a[2] + ab[2] * v], u: 1 - v, v, w: 0 };
  }
  const cp = sub(p, c), d5 = dot(ab, cp), d6 = dot(ac, cp);
  if (d6 >= 0 && d5 <= d6) return { point: c, u: 0, v: 0, w: 1 };
  const vb = d5 * d2 - d1 * d6;
  if (vb <= 0 && d2 >= 0 && d6 <= 0) {
    const w = share(d2, d2 - d6);
    return { point: [a[0] + ac[0] * w, a[1] + ac[1] * w, a[2] + ac[2] * w], u: 1 - w, v: 0, w };
  }
  const va = d3 * d6 - d5 * d4;
  if (va <= 0 && d4 - d3 >= 0 && d5 - d6 >= 0) {
    const w = share(d4 - d3, (d4 - d3) + (d5 - d6));
    return { point: [b[0] + (c[0] - b[0]) * w, b[1] + (c[1] - b[1]) * w, b[2] + (c[2] - b[2]) * w], u: 0, v: 1 - w, w };
  }
  const sum = va + vb + vc;
  if (!(sum > 0)) return closestOnEdges(p, a, b, c);
  // Rounding on a thin sliver can put the weights a hair outside the triangle: clamp them back onto it.
  let v = Math.max(0, vb / sum), w = Math.max(0, vc / sum);
  if (v + w > 1) { const total = v + w; v /= total; w /= total; }
  return { point: [a[0] + ab[0] * v + ac[0] * w, a[1] + ab[1] * v + ac[1] * w, a[2] + ab[2] * v + ac[2] * w], u: 1 - v - w, v, w };
}
