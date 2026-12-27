/**
 * 32-bit hash of an integer grid cell (Teschner et al. 2003, "Optimized Spatial Hashing"). Used to bucket points
 * without building string keys; a collision only adds a candidate the caller checks exactly.
 */
export const cellHash = (i: number, j: number, k: number): number =>
  (Math.imul(i, 73856093) ^ Math.imul(j, 19349663) ^ Math.imul(k, 83492791)) | 0;
