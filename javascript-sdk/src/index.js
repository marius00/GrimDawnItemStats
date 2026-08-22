// High-level entry point for computing an item's real, seed-applied stats.
//
// Supply the raw stat fields for the item's base record and (optionally) its prefix, suffix and
// modifier (blacksmith bonus) records as plain objects mapping `field -> value`, exactly as parsed
// from the game database. Values are given as strings (or numbers): numeric fields are parsed automatically and
// the few text fields (e.g. conversion in/out damage types) are used as-is.
//
// Returns the rolled stats as an array of { field, value } in the game's draw order. An array
// (rather than an object) preserves the sequence and keeps the rare repeated "chance of" proc
// lines from being lost.

import { compute, computePetBonus, DRAW_ORDER_KEYS } from './engine.js';

export { compute, computePetBonus, DRAW_ORDER_KEYS };

// The jitter percent an item's own base record rolls at.
const BASE_RECORD_JITTER_PERCENT = 20.0;

// An affix rolls its contributions at its own lootRandomizerJitter; a record without that field
// does not jitter at all (fixed value, no draw).
function affixJitter(affix) {
  const raw = affix?.lootRandomizerJitter;
  const pct = raw == null || raw === '' ? NaN : Number(raw);
  return Number.isFinite(pct) ? pct : 0.0;
}

/**
 * @param {Object<string,string>} baseStats  Base item record fields. Required.
 * @param {Object<string,string>|null} prefix Prefix affix fields, or null.
 * @param {Object<string,string>|null} suffix Suffix affix fields, or null.
 * @param {number} seed  The item's seed.
 * @param {Object<string,string>|null} [modifier] Modifier (blacksmith bonus) fields, or null.
 * @returns {Array<{field: string, value: number}>} Rolled stats in draw order.
 */
export function calculate(baseStats, prefix, suffix, seed, modifier = null) {
  if (baseStats == null) throw new Error('baseStats is required');

  const { stats, procLines } = compute(baseStats, seed, prefix ?? null, suffix ?? null, modifier ?? null);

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

/**
 * Rolls the item's "Bonus to All Pets" block.
 *
 * An item's base record, prefix and suffix can each carry a `petBonusName` field naming a pet
 * bonus record; pass the stat object of each record that has one. Every source rolls from its own
 * stream primed with the ITEM seed, so the pet block is independent of the item's own stats, and
 * contributions from several sources are summed per field.
 *
 * @param {Object} petRecords
 * @param {Object<string,string>|null} petRecords.base   Fields of the record named by the BASE
 *   record's petBonusName.
 * @param {Object<string,string>|null} petRecords.prefix Fields of the record named by the PREFIX's
 *   petBonusName.
 * @param {Object<string,string>|null} petRecords.suffix Fields of the record named by the SUFFIX's
 *   petBonusName.
 * @param {Object<string,string>|null} prefix The prefix affix record's own fields — its
 *   lootRandomizerJitter is the jitter for `petRecords.prefix`.
 * @param {Object<string,string>|null} suffix The suffix affix record's own fields — its
 *   lootRandomizerJitter is the jitter for `petRecords.suffix`.
 * @param {number} seed The item's seed.
 * @returns {Array<{field: string, value: number}>} Rolled pet stats in draw order; empty when the
 *   item has no pet bonus.
 */
export function calculatePetBonus(petRecords, prefix, suffix, seed) {
  const sources = [];
  if (petRecords?.base) sources.push({ stats: petRecords.base, jitterPercent: BASE_RECORD_JITTER_PERCENT });
  if (petRecords?.prefix) sources.push({ stats: petRecords.prefix, jitterPercent: affixJitter(prefix) });
  if (petRecords?.suffix) sources.push({ stats: petRecords.suffix, jitterPercent: affixJitter(suffix) });
  if (sources.length === 0) return [];

  const { stats } = computePetBonus(sources, seed);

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

  return entries;
}
