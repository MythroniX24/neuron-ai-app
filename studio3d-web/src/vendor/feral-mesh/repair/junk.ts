import type { Mesh } from "../core/mesh.js";
import { flapAt, type Flap, type FlapKind } from "./flap.js";

/**
 * Junk scattered over a whole mesh: the pieces `flapAt` recognises (see flap.ts for each kind), found for every face
 * instead of the one under a cursor. Typical in generated and scanned meshes: stray triangles, faces hanging off a
 * crowded edge, fins on single edges, knots of tiny faces.
 *
 * The defaults only take what is junk on any mesh. A kit-bashed model is made of separate parts (plates, teeth, eyes)
 * that look exactly like loose scraps to topology, and fine detail can look like crumbs; so bigger loose pieces
 * (`looseShare`) and crumbs (`kinds`) are opt-in, for raw generated or scanned meshes. Preview before removing.
 * A minor separate piece that is not junk is kept whole: it is never searched for fins or crumbs of its own.
 */

export interface FindJunkOptions {
  /** Kinds to look for. Default "loose", "hanging" and "fin"; add "crumbs" and "crumpled" for raw generated meshes. */
  kinds?: readonly FlapKind[];
  /** A separate piece with at most this many faces is junk (stray triangles). Default 3. */
  looseFaces?: number;
  /**
   * A separate piece under this share of the largest piece's faces is junk too. Default 0 (off); 0.02 is aggressive.
   * The largest piece itself never is.
   */
  looseShare?: number;
}

const DEFAULT_KINDS: readonly FlapKind[] = ["loose", "hanging", "fin"];

export function findJunk(mesh: Mesh, options: FindJunkOptions = {}): Flap[] {
  const kinds = options.kinds ?? DEFAULT_KINDS;
  if (!kinds.length || !mesh.faces.length) return [];
  const looseFaces = options.looseFaces ?? 3;
  const looseShare = options.looseShare ?? 0;
  const isLoose = (faces: number, largest: number) => faces <= looseFaces || faces < looseShare * largest;
  const taken = new Uint8Array(mesh.faces.length);
  const found: Flap[] = [];
  for (let f = 0; f < mesh.faces.length; f++) {
    if (taken[f]) continue;
    // flapAt only answers with the kinds asked for, so a piece that is not junk is still searched for fins and crumbs.
    const flap = flapAt(mesh, f, { kinds, isLoose });
    if (!flap) continue;
    for (const g of flap.faces) taken[g] = 1;
    found.push(flap);
  }
  return found;
}
