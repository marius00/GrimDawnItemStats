// The Park-Miller "minimal standard" (MINSTD) linear congruential generator, implemented with
// Schrage's method exactly as Grim Dawn does it (multiplier 16807, modulus 2147483647).
//
// The item seed is advanced once when the generator is constructed, mirroring the single priming
// iteration the game runs before any stat is rolled. Each next() call advances one more step.

const A = 16807;
const Q = 127773;
const R = 2836;
const M = 2147483647;

// One MINSTD/Schrage iteration. Every intermediate fits in a 32-bit integer, matching the game's
// integer arithmetic exactly.
export function step(s) {
  const hi = Math.trunc(s / Q);
  const lo = s % Q;
  let result = A * lo - R * hi;
  if (result < 0) result += M;
  return result;
}

export class MinstdRandom {
  // The seed is an UNSIGNED 32-bit value, and the priming iteration divides it unsigned. Seeds at
  // or above 2^31 do occur, and reinterpreting one as a negative int first gives a different
  // stream for exactly those seeds; below 2^31 the two are identical.
  constructor(seed) {
    this.state = step(seed >>> 0);
  }

  next() {
    this.state = step(this.state);
    return this.state;
  }
}
