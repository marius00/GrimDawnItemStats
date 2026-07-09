// High-level entry point for computing an item's real, seed-applied stats.
//
// Supply the raw stat fields for the item's base record and (optionally) its prefix and suffix
// affix records as plain objects mapping `field -> value`, exactly as parsed from the game
// database. Values are given as strings (or numbers): numeric fields are parsed automatically and
// the few text fields (e.g. conversion in/out damage types) are used as-is.
//
// Returns the rolled stats as an array of { field, value } in the game's draw order. An array
// (rather than an object) preserves the sequence and keeps the rare repeated "chance of" proc
// lines from being lost.

import { compute, DRAW_ORDER_KEYS } from './engine.js';

export { compute, DRAW_ORDER_KEYS };

/**
 * @param {Object<string,string>} baseStats  Base item record fields. Required.
 * @param {Object<string,string>|null} prefix Prefix affix fields, or null.
 * @param {Object<string,string>|null} suffix Suffix affix fields, or null.
 * @param {number} seed  The item's seed.
 * @returns {Array<{field: string, value: number}>} Rolled stats in draw order.
 */
export function calculate(baseStats, prefix, suffix, seed) {
  if (baseStats == null) throw new Error('baseStats is required');

  const { stats, procLines } = compute(baseStats, seed, prefix ?? null, suffix ?? null);

  const entries = [];
  const emitted = new Set();

  for (const key of DRAW_ORDER_KEYS)
    if (Object.prototype.hasOwnProperty.call(stats, key) && !emitted.has(key)) {
      emitted.add(key);
      entries.push({ field: key, value: stats[key] });
    }

  for (const key of Object.keys(stats))
    if (!emitted.has(key)) {
      emitted.add(key);
      entries.push({ field: key, value: stats[key] });
    }

  for (const p of procLines)
    if (p.min != null) entries.push({ field: p.field, value: p.min });

  return entries;
}
