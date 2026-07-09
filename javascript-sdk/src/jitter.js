// The value-rolling ("jitter") functions the game applies to a base stat value using the shared
// MINSTD stream. These are integer-uniform rolls, NOT the multiplicative base*(1+/-jitter) formula
// often quoted (that only approximates the endpoints).

// s % (2*spread + 1) using the game's unsigned semantics; a 0 modulus is treated as 1.
function rangeMod(s, spread) {
  let modulus = 2 * spread + 1;
  if (modulus === 0) modulus = 1;
  return s % modulus;
}

// CharAttribute::Jitter — used by Char / Damage / Retaliation / Defense stores. Integer roll with
// a minimum +/-1 spread. A draw is consumed unless value or percent is 0.
export function jitterChar(value, jitterPercent, rng) {
  if (value === 0 || jitterPercent === 0) return value;

  let spread = Math.trunc(value * jitterPercent * 0.01);
  if (spread === 0) spread = 1;

  const s = rng.next();
  const rolled = rangeMod(s, spread) - spread + value;
  if (Math.abs(rolled) < 1) return value; // snap-back (the draw was still consumed)
  return rolled;
}

// SkillAttribute::Jitter — like jitterChar but without the min-1 clamp, and it still consumes a
// draw when the percent is 0 (as long as the value is non-zero).
export function jitterSkill(value, jitterPercent, rng) {
  if (value === 0) return value;

  const spread = Math.trunc(value * jitterPercent * 0.01);
  const s = rng.next(); // draw even when spread === 0

  const rolled = rangeMod(s, spread) - spread + value;
  if (Math.abs(rolled) < 1) return value;
  return rolled;
}

// Applies an item's offensive scale (attributeScalePercent + affix lootRandomizerScale) to an
// already-jittered value. The game computes (jittered * (100 + scale)) / 100 entirely in float32
// precision then truncates; the exact float form matters for exact-integer boundary cases.
export function applyScale(jittered, scalePercent) {
  const num = Math.fround(Math.fround(jittered) * Math.fround(100.0 + scalePercent));
  return Math.trunc(Math.fround(num / 100.0));
}

// The multiplicative float jitter used for damage-conversion percentages. One draw per valid
// conversion slot. factor = s*2^-31*2j + (1-j) where j = percent/100, computed in float32; the
// result is clamped to [0, 100].
export function jitterConversion(value, jitterPercent, rng) {
  if (jitterPercent <= 0.0) return value;

  const j = jitterPercent * 0.01;
  const s = rng.next();
  const factor = Math.fround(s * Math.pow(2.0, -31) * (2.0 * j) + (1.0 - j));
  const rolled = value * factor;
  if (rolled < 0.0) return 0.0;
  if (rolled > 100.0) return 100.0;
  return rolled;
}
