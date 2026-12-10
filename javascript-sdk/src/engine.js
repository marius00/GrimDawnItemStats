// Replays the game's shared MINSTD stream over an item's rollable stats in the exact draw order
// used by the game engine, producing the real seed-applied stat values.
//
// Draw order (per store, then field order within a store):
// Char -> flat added-damage min/max pairs -> damage %-modifiers -> retaliation flat min/max pairs
// -> retaliation Dur (Slow/DoT) block -> retaliation %-modifiers -> retaliation Reflex (CC) block
// -> Defense (block modifiers first, then resists) -> conversions -> Skill (deferred, rolls last).
// Offensive damage modifiers and flat added damage take the item's attributeScalePercent after
// jitter; retaliation and block never scale; conversions use a float multiplicative jitter.

import { MinstdRandom } from './minstd.js';
import { jitterChar, jitterSkill, applyScale, jitterConversion } from './jitter.js';

const BASE_JITTER_PERCENT = 20.0;

const CHAR = [
  'characterStrength', 'characterDexterity', 'characterIntelligence', 'characterLife', 'characterMana',
  'characterStrengthModifier', 'characterDexterityModifier', 'characterIntelligenceModifier', 'characterLifeModifier',
  'characterManaModifier', 'characterLifeMultModifier', 'characterOffensiveAbility', 'characterDefensiveAbility',
  'characterOffensiveAbilityModifier', 'characterDefensiveAbilityModifier', 'characterLifeRegen', 'characterLifeRegenModifier',
  'characterManaRegenModifier', 'characterConstitutionModifier', 'characterHealIncreasePercent', 'characterTotalSpeedModifier',
  'characterAttackSpeedModifier', 'characterAttackSpeedMaxModifier', 'characterSpellCastSpeedModifier', 'characterSpellCastSpeedMaxModifier',
  'characterRunSpeedModifier', 'characterRunSpeedMaxModifier', 'characterDefensiveBlockRecoveryReduction', 'characterEnergyAbsorptionPercent',
  'characterDodgePercent', 'characterDeflectProjectile', 'characterManaLimitReserve', 'characterManaLimitReserveModifier',
];

// offensivePhysical is FIXED (weapon base damage) only when the item's Class is a Weapon* class;
// on armor/jewelry it is a real jittered+scaled flat pair (handled in compute()).
const FLAT = [
  'offensivePhysical',
  'offensiveBonusPhysical', 'offensivePierce', 'offensiveFire', 'offensiveCold', 'offensiveLightning',
  'offensivePoison', 'offensiveLife', 'offensiveAether', 'offensiveChaos', 'offensiveElemental',
];

const SLOWFLAT = [
  'offensiveSlowPhysical', 'offensiveSlowBleeding', 'offensiveSlowFire', 'offensiveSlowCold',
  'offensiveSlowLightning', 'offensiveSlowPoison', 'offensiveSlowLife', 'offensiveSlowAether', 'offensiveSlowChaos',
  'offensiveSlowLifeLeach', 'offensiveSlowManaLeach',
];

const OFFREFLEX = [
  'offensiveStun', 'offensiveKnockdown', 'offensiveSleep', 'offensiveFreeze', 'offensivePetrify',
];

// [field, scaled] — speed slows scale by attributeScalePercent, ability reductions do not.
const OFFSLOW = [
  ['offensiveSlowTotalSpeed', true], ['offensiveSlowAttackSpeed', true],
  ['offensiveSlowSpellCastSpeed', true], ['offensiveSlowRunSpeed', true],
  ['offensiveSlowOffensiveAbility', false], ['offensiveSlowDefensiveAbility', false],
];

const DMG = [
  'offensiveTotalDamageModifier', 'offensiveCritDamageModifier',
  'offensivePhysicalModifier', 'offensivePierceModifier', 'offensiveFireModifier', 'offensiveColdModifier', 'offensiveLightningModifier',
  'offensivePoisonModifier', 'offensiveLifeModifier', 'offensiveAetherModifier', 'offensiveChaosModifier', 'offensiveElementalModifier',
  'offensiveSlowPhysicalModifier', 'offensiveSlowPhysicalDurationModifier',
  'offensiveSlowBleedingModifier', 'offensiveSlowBleedingDurationModifier',
  'offensiveSlowFireModifier', 'offensiveSlowFireDurationModifier',
  'offensiveSlowColdModifier', 'offensiveSlowColdDurationModifier',
  'offensiveSlowLightningModifier', 'offensiveSlowLightningDurationModifier',
  'offensiveSlowPoisonModifier', 'offensiveSlowPoisonDurationModifier',
  'offensiveSlowLifeModifier', 'offensiveSlowLifeDurationModifier',
  'offensiveSlowAetherModifier', 'offensiveSlowChaosModifier',
];

// offensive{Type}Modifier fields that get the chance/non-chance proc-line split (a chance-bearing
// source becomes its own line rather than being summed into the merged total).
const MODIFIER_CHANCE_SPLIT_FIELDS = new Set([
  'offensivePhysicalModifier', 'offensivePierceModifier', 'offensiveFireModifier', 'offensiveColdModifier',
  'offensiveLightningModifier', 'offensivePoisonModifier', 'offensiveLifeModifier', 'offensiveAetherModifier',
  'offensiveChaosModifier', 'offensiveElementalModifier',
]);

const LEECH = ['offensiveLifeLeech'];

const OFFREDUC = [
  'offensivePhysicalReductionPercent', 'offensiveElementalReductionPercent',
  'offensiveTotalDamageReductionPercent', 'offensiveTotalDamageReductionAbsolute',
  'offensiveTotalResistanceReductionPercent', 'offensiveTotalResistanceReductionAbsolute',
  'offensivePhysicalResistanceReductionPercent', 'offensivePhysicalResistanceReductionAbsolute',
  'offensiveElementalResistanceReductionPercent', 'offensiveElementalResistanceReductionAbsolute',
];

const RETALFLAT = [
  'retaliationPhysical', 'retaliationPierce', 'retaliationFire', 'retaliationCold', 'retaliationLightning',
  'retaliationPoison', 'retaliationLife', 'retaliationAether', 'retaliationChaos', 'retaliationElemental',
];

const RETALDUR = [
  'retaliationSlowPhysical', 'retaliationSlowPierce', 'retaliationSlowFire', 'retaliationSlowCold',
  'retaliationSlowLightning', 'retaliationSlowPoison', 'retaliationSlowLife', 'retaliationSlowAether',
  'retaliationSlowChaos', 'retaliationSlowBleeding',
];


const RETALDUR_PCT = ['retaliationSlowAttackSpeed', 'retaliationSlowRunSpeed'];

const RETALMOD = [
  'retaliationTotalDamageModifier',
  'retaliationPhysicalModifier', 'retaliationPierceModifier', 'retaliationFireModifier', 'retaliationColdModifier',
  'retaliationLightningModifier', 'retaliationPoisonModifier', 'retaliationLifeModifier', 'retaliationAetherModifier',
  'retaliationChaosModifier', 'retaliationElementalModifier',
];

// retaliationDamageMultModifier draws AFTER the Defense store, not with the rest of RETALMOD.
const RETAL_DAMAGE_MULT_POST_DEF = ['retaliationDamageMultModifier'];

const RETALREFLEX = ['retaliationStun', 'retaliationFreeze', 'retaliationConfusion'];

const DEF = [
  'defensiveBlockModifier', 'defensiveBlockAmountModifier', 'defensiveProtectionModifier',
  'defensiveAbsorptionModifier',
  'defensivePhysical', 'defensivePierce', 'defensiveFire', 'defensiveCold', 'defensiveLightning',
  'defensivePoison', 'defensiveLife', 'defensiveAether', 'defensiveChaos',
  'defensiveElementalResistance', 'defensiveBleeding',
  'defensiveSlowLifeLeach', 'defensiveSlowManaLeach',
  'defensiveManaBurn', 'defensiveAllResistance',
  'defensivePhysicalModifier', 'defensivePierceModifier', 'defensiveFireModifier', 'defensiveColdModifier',
  'defensiveLightningModifier', 'defensivePoisonModifier', 'defensiveLifeModifier', 'defensiveAetherModifier',
  'defensiveChaosModifier', 'defensiveElementalModifier', 'defensiveBleedingModifier',
  'defensiveSlowLifeLeachModifier', 'defensiveSlowManaLeachModifier',
  'defensivePhysicalDuration', 'defensiveFireDuration', 'defensiveColdDuration', 'defensiveLightningDuration',
  'defensivePoisonDuration', 'defensiveLifeDuration', 'defensiveAetherDuration', 'defensiveChaosDuration',
  'defensiveBleedingDuration', 'defensiveSlowLifeLeachDuration', 'defensiveSlowManaLeachDuration',
  'defensivePhysicalDurationModifier', 'defensiveFireDurationModifier', 'defensiveColdDurationModifier',
  'defensiveLightningDurationModifier', 'defensivePoisonDurationModifier', 'defensiveLifeDurationModifier',
  'defensiveAetherDurationModifier', 'defensiveChaosDurationModifier', 'defensiveBleedingDurationModifier',
  'defensiveSlowLifeLeachDurationModifier', 'defensiveSlowManaLeachDurationModifier',
  'defensiveDisruption', 'defensiveStun', 'defensiveStunModifier', 'defensiveFreeze',
  'defensiveTrap', 'defensivePetrify', 'defensiveSleep', 'defensiveSleepModifier',
  'defensiveKnockdown', 'defensiveKnockdownModifier', 'defensiveTaunt', 'defensiveFear',
  'defensiveConfusion', 'defensiveConvert', 'defensiveTotalSpeedResistance', 'defensiveCrowdControl',
  'defensiveReflect', 'defensiveReflectModifier', 'defensivePercentCurrentLife', 'defensivePercentReflectionResistance',
];

// Shield block fields read straight from the raw table with no jitter at all — fixed, 0 draws.
const BLOCK_FIXED = new Set(['defensiveBlock', 'defensiveBlockChance', 'blockAbsorption', 'blockRecoveryTime']);

const CONV = ['conversionPercentage', 'conversionPercentage2'];

const SKILL = [
  'skillCooldownReduction', 'skillManaCostReduction', 'skillComboChargeSpendReduction',
  'skillProjectileSpeedModifier', 'skillCooldownReductionModifier', 'skillManaCostReductionModifier',
];

// Only these skill fields draw EARLY when affix-sourced; the rest draw at the deferred SKILL slot.
const SKILL_EARLY = new Set(['skillCooldownReduction', 'skillManaCostReduction']);

// Pseudo-field for the affix armour draw; reported as AFFIX_ARMOR_FIELD.
const AFFIX_ARMOR = 'defensiveProtection';
// An affix's other armour field, drawn and shown with AFFIX_ARMOR.
const AFFIX_BONUS_ARMOR = 'defensiveBonusProtection';
/** Result key for armour added by a prefix, suffix or modifier, shown as its own "+N Armor" line. */
export const AFFIX_ARMOR_FIELD = 'defensiveProtectionBonus';
const AFFIX_ARMOR_JITTER = 20.0;

// crit/total damage modifiers do NOT take item scale.
// offensiveTotalDamageModifier (+% All Damage) DOES take attributeScalePercent: checked in game on five
// items (e.g. Preserver Crest, scale 40: record 37 -> 51). Only crit damage stays unscaled.
const NON_SCALING = new Set(['offensiveCritDamageModifier']);

const FIXED = new Set([
  'characterBaseAttackSpeed', 'characterManaRegen', 'characterConstitution', 'characterAttackSpeed',
  'characterSpellCastSpeed', 'characterRunSpeed', 'characterIncreasedExperience', 'characterIncreasedGold',
  'characterLightRadius', 'characterGlobalReqReduction', 'characterLevelReqReduction', 'characterModifierPoints',
  'defensiveProtection',
]);

const STAT_PREFIXES = [
  'offensive', 'defensive', 'retaliation', 'character', 'skill', 'conversion', 'blockAbsorption', 'blockRecovery',
];

const COSMETIC_PREFIXES = [
  'augment', 'modif', 'item', 'drop', 'physics', 'mesh', 'bitmap', 'baseTexture', 'bumpTexture', 'glowTexture', 'shader',
  'weaponTrail', 'hitSound', 'swipeSound', 'blockSound', 'attackEffect', 'basicProjectile', 'actor', 'casts', 'maxTransparency',
  'outline', 'scale', 'templateName', 'Class', 'FileDescription', 'levelRequirement', 'itemLevel', 'armorClassification',
  'characterBaseAttackSpeedTag', 'armorFemaleMesh', 'armorMaleMesh', 'decoration', 'attributeScalePercent', 'petBonusName',
];

// Build the ordered list of { kind, field, scales } describing every store's draw sequence.
function buildOrder() {
  const order = [];
  for (const f of CHAR) order.push({ kind: 'Char', field: f, scales: false });
  for (const f of FLAT) order.push({ kind: 'Flat', field: f, scales: true });
  // Rolled stats that sit outside the type tables. Each slot was measured in game against
  // tooltips of 56 test items (all rolled values reproduced); the kind says how it rolls.
  // % of current life (Min/Max pair, scaled), after the flat damage pairs.
  order.push({ kind: 'Flat', field: 'offensivePercentCurrentLife', scales: true });
  for (const f of SLOWFLAT) order.push({ kind: 'SlowFlat', field: f, scales: true });
  // Energy burn (one value, scaled), after the flat damage-over-time pairs.
  order.push({ kind: 'OffSlow', field: 'offensiveManaBurnDrain', scales: true });
  for (const f of DMG) order.push({ kind: 'Dmg', field: f, scales: !NON_SCALING.has(f) });
  for (const f of LEECH) order.push({ kind: 'Leech', field: f, scales: false });
  for (const f of OFFREFLEX) order.push({ kind: 'OffReflex', field: f, scales: false });
  // Confuse target (seconds, Min/Max pair, unscaled) and +% stun duration (scaled).
  order.push({ kind: 'RetalFlat', field: 'offensiveConfusion', scales: false });
  order.push({ kind: 'Dmg', field: 'offensiveStunModifier', scales: true });
  for (const [f, scaled] of OFFSLOW) order.push({ kind: 'OffSlow', field: f, scales: scaled });
  // Reduced target's armour (one value, unscaled; duration and chance fixed).
  order.push({ kind: 'OffReduc', field: 'offensiveSlowDefensiveReduction', scales: false });
  for (const f of OFFREDUC) order.push({ kind: 'OffReduc', field: f, scales: false });
  // Target fumble (one value, unscaled; duration fixed).
  order.push({ kind: 'OffReflex', field: 'offensiveFumble', scales: false });
  for (const f of RETALFLAT) order.push({ kind: 'RetalFlat', field: f, scales: false });
  for (const f of RETALDUR) order.push({ kind: 'RetalDur', field: f, scales: false });
  // Energy leech retaliation over time (per-second value rolled, duration fixed).
  order.push({ kind: 'RetalDur', field: 'retaliationSlowManaLeach', scales: false });
  for (const f of RETALMOD) order.push({ kind: 'RetalMod', field: f, scales: false });
  for (const f of RETALDUR_PCT) order.push({ kind: 'RetalDur', field: f, scales: false });
  for (const f of RETALREFLEX) order.push({ kind: 'RetalReflex', field: f, scales: false });
  // Terrify retaliation (seconds, unscaled).
  order.push({ kind: 'RetalReflex', field: 'retaliationFear', scales: false });
  // Armour from an affix ("+9 Armor" under a belt's own fixed "62 Armor"): rolled even though
  // the two affixes that carry it have no lootRandomizerJitter, unlike every other field on a
  // jitter-less affix. Measured in game on four belts (two seeds of an armour-chance belt, two of
  // a plain one): each needs exactly this one draw before the resistances, and every jitter from
  // 10% to 20% reproduces all twelve values while 25% does not. The base's own armour stays fixed.
  order.push({ kind: 'Def', field: AFFIX_ARMOR, scales: false });
  for (const f of DEF) order.push({ kind: 'Def', field: f, scales: false });
  for (const f of RETAL_DAMAGE_MULT_POST_DEF) order.push({ kind: 'RetalMod', field: f, scales: false });
  for (const f of CONV) order.push({ kind: 'Conv', field: f, scales: false });
  for (const f of SKILL) order.push({ kind: 'Skill', field: f, scales: false });
  return order;
}

const ORDER = buildOrder();

// The DB stat keys the engine emits, in draw order — used to order the public output.
export const DRAW_ORDER_KEYS = (() => {
  const keys = [];
  for (const e of ORDER) {
    if (e.kind === 'Flat' || e.kind === 'RetalFlat' || e.kind === 'SlowFlat') { keys.push(e.field + 'Min', e.field + 'Max'); }
    else if (e.kind === 'RetalDur') { keys.push(e.field + 'Min', e.field + 'DurationMin', e.field + 'Chance'); }
    else if (e.kind === 'RetalReflex') { keys.push(e.field + 'Min', e.field + 'Chance'); }
    else if (e.kind === 'OffReflex') { keys.push(e.field + 'Min', e.field + 'Chance'); }
    else if (e.kind === 'OffSlow') { keys.push(e.field + 'Min', e.field + 'DurationMin', e.field + 'Chance'); }
    else if (e.kind === 'Leech') { keys.push(e.field + 'Min'); }
    else if (e.kind === 'OffReduc') { keys.push(e.field + 'Min', e.field + 'DurationMin'); }
    else keys.push(e.field);
  }
  return keys;
})();

const MODELED = (() => {
  const m = new Set();
  for (const k of DRAW_ORDER_KEYS) m.add(k);
  return m;
})();

function isFixed(f) {
  if (FIXED.has(f)) return true;
  if (f.startsWith('character') && f.endsWith('ReqReduction')) return true;
  if (f.startsWith('offensiveBase') && (f.endsWith('Min') || f.endsWith('Max'))) return true;
  if (BLOCK_FIXED.has(f)) return true;
  if (f.startsWith('offensiveSlow') && f.endsWith('DurationMin')) return true;
  if (f.startsWith('offensive') && f.endsWith('RatioMin')) return true;
  if (f.endsWith('Chance') && !f.endsWith('GlobalChance') &&
      (f.startsWith('offensive') || f.startsWith('retaliation') || f.startsWith('skill'))) return true;
  if (f === 'offensiveGlobalChance' || f === 'retaliationGlobalChance') return true;
  if ((f.startsWith('offensive') || f.startsWith('retaliation')) && f.endsWith('Global')) return true;
  return false;
}

function isConcerning(f) {
  if (COSMETIC_PREFIXES.some((p) => f.startsWith(p))) return false;
  if (MODELED.has(f) || isFixed(f)) return false;
  if (f.startsWith('conversion')) return false;
  return STAT_PREFIXES.some((p) => f.startsWith(p));
}

function roundAway(x) {
  return x < 0 ? -Math.round(-x) : Math.round(x);
}

function isNumeric(raw) {
  return raw !== '' && raw !== null && raw !== undefined && !isNaN(raw);
}

// dict: plain object of field -> string value, or null. Numeric strings become numbers; the rest
// (e.g. conversion in/out types) are kept as text.
function parseStats(dict) {
  const values = Object.create(null);
  const text = Object.create(null);
  if (dict) {
    for (const k of Object.keys(dict)) {
      const raw = dict[k];
      // A field written as 0 is the same as a field left out. Raw DBR files carry explicit zeros
      // ("offensiveColdChance,0,") that the game ignores; kept, a Chance of 0 turned an affix's
      // flat damage into a "0% chance" line and dropped it from the item's own damage.
      if (isNumeric(raw)) { const n = Number(raw); if (n !== 0) values[k] = n; }
      else if (raw) { values[k] = 0; text[k] = String(raw); }
    }
  }
  return { values, text };
}

// Computes the rolled stats. Returns { stats, procLines, unmodeled }.
export function compute(baseDict, seed, prefixDict = null, suffixDict = null, modifierDict = null) {
  return computeCore(baseDict, seed, prefixDict, suffixDict, modifierDict, BASE_JITTER_PERCENT, null);
}

// Strips the `pet` field-name prefix the game database applies to every field of a pet bonus
// record (petoffensiveTotalDamageModifier -> offensiveTotalDamageModifier). Already-unprefixed
// rows pass through untouched, as do non-stat rows such as pettemplateName.
function normalizePetFields(dict) {
  const out = Object.create(null);
  for (const key of Object.keys(dict ?? {})) {
    let name = key;
    if (key.startsWith('pet')) {
      const bare = key.slice(3);
      if (STAT_PREFIXES.some((p) => bare.startsWith(p))) name = bare;
    }
    out[name] = dict[key];
  }
  return out;
}

/**
 * Rolls an item's "Bonus to All Pets" block from the pet bonus records its base record, prefix and
 * suffix point at, plus the item's seed.
 *
 * Each source rolls from its OWN stream primed with the ITEM seed, starting at draw 1: the pet
 * stream is independent of the item's own stat stream (neither consumes the other's draws) and,
 * with several sources, every source restarts at draw 1. Within a source the fields draw in the
 * same store/field order and with the same per-kind mechanics as regular item stats, at that
 * source's own jitter percent, and with no attributeScalePercent / lootRandomizerScale scaling.
 * Contributions from several sources are summed per field into one displayed line, so the order of
 * `sources` does not matter.
 *
 * @param {Array<{stats: Object<string,string>, jitterPercent: number}>} sources One entry per
 *   contributing petBonusName record. jitterPercent is 20 when the item's base record names it, or
 *   the affix's own lootRandomizerJitter when a prefix/suffix does (absent -> 0: fixed, no draw).
 * @param {number} seed The ITEM's seed (there is no separate pet seed).
 * @returns {{stats: Object<string,number>, procLines: Array, conversionLines: Array, unmodeled: string[]}}
 */
export function computePetBonus(sources, seed) {
  const stats = Object.create(null);
  const procLines = [];
  const conversionLines = [];
  const unmodeled = [];

  for (const source of sources ?? []) {
    const one = computeCore(normalizePetFields(source.stats), seed, null, null, null,
      source.jitterPercent ?? 0.0, 0.0);
    for (const key of Object.keys(one.stats)) {
      // Rolled values merge into one line; zero-draw echoed fields (Chance, DurationMin, resist
      // caps) are taken once — summing those would double a duration or a chance.
      if (isFixed(key)) {
        if (!(key in stats)) stats[key] = one.stats[key];
      } else {
        stats[key] = (stats[key] ?? 0) + one.stats[key];
      }
    }
    procLines.push(...one.procLines);
    conversionLines.push(...one.conversionLines);
    for (const f of one.unmodeled) if (!unmodeled.includes(f)) unmodeled.push(f);
  }

  unmodeled.sort();
  return { stats, procLines, conversionLines, unmodeled };
}

// The shared roll pass. `baseJitterPercent` is the jitter percent of the record supplied as
// `baseDict`: the 20% constant for an item's base record, the referencing affix's
// lootRandomizerJitter for an affix-sourced pet bonus. A non-null `scalePercentOverride` replaces
// the record's own attributeScalePercent.
function computeCore(baseDict, seed, prefixDict, suffixDict, modifierDict, baseJitterPercent, scalePercentOverride) {
  const { values, text } = parseStats(baseDict);
  const hasPrefix = prefixDict != null;
  const hasSuffix = suffixDict != null;
  const hasModifier = modifierDict != null;
  const { values: pValues } = parseStats(prefixDict);
  const { values: sValues, text: sText } = parseStats(suffixDict);
  const { text: pText } = parseStats(prefixDict);
  const { values: mValues, text: mText } = parseStats(modifierDict);

  const pfxPct = pValues['lootRandomizerJitter'] ?? 0.0;
  const sfxPct = sValues['lootRandomizerJitter'] ?? 0.0;
  const modPct = mValues['lootRandomizerJitter'] ?? 0.0;
  const affixScaleAdd = (pValues['lootRandomizerScale'] ?? 0.0) + (sValues['lootRandomizerScale'] ?? 0.0)
    + (mValues['lootRandomizerScale'] ?? 0.0);
  const sp = scalePercentOverride ?? ((values['attributeScalePercent'] ?? 0.0) + affixScaleAdd);

  const rng = new MinstdRandom(seed);
  const result = Object.create(null);
  const procLines = [];
  // Every damage conversion pair, with its types: an item can convert more than one pair under
  // the same field (the base's Physical to Cold and an affix's Physical to Acid).
  const conversionLines = [];
  const handledDur = new Set();
  // Chance fields whose sources went onto their own "N% Chance of ..." lines: not echoed.
  const splitChance = new Set();

  const has = (o, f) => Object.prototype.hasOwnProperty.call(o, f);
  const get = (o, f) => (has(o, f) ? o[f] : 0.0);
  const sources = () => [values, pValues, sValues, mValues];
  const identity = (v) => v;

  // Each source's jittered value for a single-value field, drawn base, prefix, suffix, modifier;
  // NaN for a source that does not carry it (and so draws nothing).
  const drawParts = (key) => {
    const parts = [NaN, NaN, NaN, NaN];
    if (has(values, key)) parts[0] = jitterChar(values[key], baseJitterPercent, rng);
    if (hasPrefix && has(pValues, key)) parts[1] = jitterChar(pValues[key], pfxPct, rng);
    if (hasSuffix && has(sValues, key)) parts[2] = jitterChar(sValues[key], sfxPct, rng);
    if (hasModifier && has(mValues, key)) parts[3] = jitterChar(mValues[key], modPct, rng);
    return parts;
  };

  // True when a "N% Chance of ..." source sits beside another source of the same stat. The game
  // shows the chance source on its own line then, never added into the other's figure: measured in
  // game on a Maleficus whose prefix gives 13 Reduced target's Resistances and whose suffix gives an
  // 8% Chance of 23 (two lines, not 36).
  const chanceSplits = (field, parts) => {
    const srcs = sources();
    let n = 0, c = 0;
    for (let i = 0; i < 4; i++) {
      if (Number.isNaN(parts[i])) continue;
      n++;
      if (get(srcs[i], field + 'Chance') > 0) c++;
    }
    return n >= 2 && c > 0;
  };

  // Sums the sources' parts, except that when chanceSplits holds each chance-bearing source becomes
  // its own proc line (its value shaped as the total would be). Returns the total of the parts left,
  // or null when none is left.
  const splitChanceParts = (field, parts, shape) => {
    const srcs = sources();
    const split = chanceSplits(field, parts);
    let tot = 0.0, any = false;
    for (let i = 0; i < 4; i++) {
      if (Number.isNaN(parts[i])) continue;
      if (split && get(srcs[i], field + 'Chance') > 0) {
        const durF = field + 'DurationMin';
        procLines.push({ field, min: shape(parts[i]), max: null, durationMin: has(srcs[i], durF) ? srcs[i][durF] : null, chance: srcs[i][field + 'Chance'] });
        continue;
      }
      any = true;
      tot += parts[i];
    }
    if (split) splitChance.add(field + 'Chance');
    return any ? tot : null;
  };
  const scalarPresent = (f) => has(values, f) || has(pValues, f) || has(sValues, f) || has(mValues, f);
  const isOffhand = text['Class'] === 'WeaponArmor_Offhand';

  // A relic's own skill fields draw early too, where an affix's do: measured in game on the four
  // relics with a base Skill Energy Cost (Eye of the Storm on three seeds, and the three others):
  // the cost takes the draw straight after the Char stats, ahead of the damage. On every other
  // item the base record's skill fields draw at the deferred Skill position.
  const isRelic = text['Class'] === 'ItemArtifact';
  const pfxHasSkill = hasPrefix && [...SKILL_EARLY].some((f) => has(pValues, f));
  const sfxHasSkill = hasSuffix && [...SKILL_EARLY].some((f) => has(sValues, f));
  const baseHasSkill = isRelic && [...SKILL_EARLY].some((f) => has(values, f));
  let skillEarlyDone = !(pfxHasSkill || sfxHasSkill || baseHasSkill);
  const skillEarly = Object.create(null);
  function drawSkillEarly() {
    if (skillEarlyDone) return;
    skillEarlyDone = true;
    // A relic's own part (kept apart from the affix sum; a relic carries no affixes, so where it
    // falls against theirs has never been seen).
    if (baseHasSkill)
      for (const f of SKILL_EARLY)
        if (has(values, f)) skillEarly['B:' + f] = jitterSkill(values[f], baseJitterPercent, rng);
    if (pfxHasSkill)
      for (const f of SKILL_EARLY)
        if (has(pValues, f)) {
          const j = jitterSkill(pValues[f], pfxPct, rng);
          skillEarly[f] = (skillEarly[f] ?? 0) + j;
          skillEarly['P:' + f] = j;
        }
    if (sfxHasSkill)
      for (const f of SKILL_EARLY)
        if (has(sValues, f)) {
          const j = jitterSkill(sValues[f], sfxPct, rng);
          skillEarly[f] = (skillEarly[f] ?? 0) + j;
          skillEarly['S:' + f] = j;
        }
  }

  for (const e of ORDER) {
    switch (e.kind) {
      case 'Flat': {
        if (e.field === 'offensivePhysical' && typeof text['Class'] === 'string' && text['Class'].startsWith('Weapon'))
          break; // weapon base physical: fixed
        // An affix's weapon physical damage on armour or jewellery is not a stat: the game
        // neither shows nor rolls it (278 game-built items with a weapon prefix on a non-weapon
        // match only with no draw for it). A shield still draws and shows it.
        if (e.field === 'offensiveBonusPhysical' && typeof text['Class'] === 'string' && text['Class'].startsWith('Armor'))
          break;
        const minF = e.field + 'Min', maxF = e.field + 'Max', chF = e.field + 'Chance';
        // A source with a Max but no Min is no damage at all: the game neither shows nor
        // rolls it (four faction chest pieces carry offensiveFireMax/LightningMax alone,
        // and every other stat on them needs the draw it would have taken).
        const anyPresent = has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF);
        if (!anyPresent) break;
        drawSkillEarly();
        let fMin = 0.0, fSpread = 0.0, anyDrawn = false;
        const accumulateFlat = (src, pct, active, isBase) => {
          if (!active) return;
          if (!has(src, minF)) return;
          const mn = get(src, minF), mx = get(src, maxF);
          const jMn = jitterChar(mn, pct, rng);
          const jSpread = jitterChar(Math.max(0.0, mx - mn), pct, rng);
          if ((hasPrefix || hasSuffix || hasModifier) && has(src, chF)) {
            let sMin = applyScale(jMn, sp);
            const sMax = Math.trunc(sMin + jSpread);
            sMin = Math.trunc(sMin);
            procLines.push({ field: e.field, min: sMin, max: sMax === sMin ? null : sMax, durationMin: null, chance: src[chF] });
            return;
          }
          anyDrawn = true;
          fMin += jMn;
          fSpread += jSpread;
        };
        accumulateFlat(values, baseJitterPercent, true, true);
        accumulateFlat(pValues, pfxPct, hasPrefix, false);
        accumulateFlat(sValues, sfxPct, hasSuffix, false);
        accumulateFlat(mValues, modPct, hasModifier, false);
        if (!anyDrawn) break;
        fMin = applyScale(fMin, sp);
        result[minF] = Math.trunc(fMin);
        result[maxF] = Math.trunc(fMin + fSpread);
        break;
      }
      case 'SlowFlat': {
        // An off-hand does not draw or show its own base record's SlowFlat pair, but an affix's
        // pair on it rolls and shows as usual (measured in game on two off-hand bases and on an
        // off-hand with a burn prefix).
        const minF = e.field + 'Min', maxF = e.field + 'Max', durF = e.field + 'DurationMin', slowChF = e.field + 'Chance';
        if (has(values, minF) && !has(values, durF)) break;
        const anyPresent = has(values, minF) || has(values, maxF) || has(pValues, minF) || has(pValues, maxF)
          || has(sValues, minF) || has(sValues, maxF) || has(mValues, minF) || has(mValues, maxF);
        if (!anyPresent) break;
        drawSkillEarly();
        let fMin = 0.0, fSpread = 0.0, anyDrawn = false;
        const accumulateSlowFlat = (src, pct) => {
          if (!has(src, minF) && !has(src, maxF)) return;
          const mn = get(src, minF), mx = get(src, maxF);
          const jMn = jitterChar(mn, pct, rng);
          const jSpread = jitterChar(Math.max(0.0, mx - mn), pct, rng);
          if ((hasPrefix || hasSuffix || hasModifier) && has(src, slowChF)) {
            let sMin = applyScale(jMn, sp);
            const sMax = Math.trunc(sMin + jSpread);
            sMin = Math.trunc(sMin);
            procLines.push({ field: e.field, min: sMin, max: sMax === sMin ? null : sMax, durationMin: has(src, durF) ? src[durF] : null, chance: src[slowChF] });
            return;
          }
          anyDrawn = true;
          fMin += jMn;
          fSpread += jSpread;
        };
        if (!isOffhand) accumulateSlowFlat(values, baseJitterPercent);
        if (hasPrefix) accumulateSlowFlat(pValues, pfxPct);
        if (hasSuffix) accumulateSlowFlat(sValues, sfxPct);
        if (hasModifier) accumulateSlowFlat(mValues, modPct);
        if (!anyDrawn) break;
        fMin = applyScale(fMin, sp);
        result[minF] = Math.trunc(fMin);
        result[maxF] = Math.trunc(fMin + fSpread);
        break;
      }
      case 'RetalFlat': {
        const minF = e.field + 'Min', maxF = e.field + 'Max';
        const anyPresent = has(values, minF) || has(values, maxF) || has(pValues, minF) || has(pValues, maxF)
          || has(sValues, minF) || has(sValues, maxF) || has(mValues, minF) || has(mValues, maxF);
        if (!anyPresent) break;
        drawSkillEarly();
        let rMin = 0.0, rSpread = 0.0;
        const mins = [NaN, NaN, NaN, NaN];
        const spreads = [0, 0, 0, 0];
        const accumulateRetal = (i, src, pct, active) => {
          if (!active) return;
          if (!has(src, minF) && !has(src, maxF)) return;
          const mn = get(src, minF), mx = get(src, maxF);
          mins[i] = jitterChar(mn, pct, rng);
          spreads[i] = jitterChar(Math.max(0.0, mx - mn), pct, rng);
        };
        accumulateRetal(0, values, baseJitterPercent, true);
        accumulateRetal(1, pValues, pfxPct, hasPrefix);
        accumulateRetal(2, sValues, sfxPct, hasSuffix);
        accumulateRetal(3, mValues, modPct, hasModifier);
        // A "N% Chance of ... Retaliation" source beside a plain one is its own line.
        const split = chanceSplits(e.field, mins);
        const rsrcs = sources();
        let anyPlain = false;
        for (let i = 0; i < 4; i++) {
          if (Number.isNaN(mins[i])) continue;
          if (split && get(rsrcs[i], e.field + 'Chance') > 0) {
            const pMin = Math.trunc(mins[i]), pMax = Math.trunc(mins[i] + spreads[i]);
            const durF = e.field + 'DurationMin';
            procLines.push({ field: e.field, min: pMin, max: pMax === pMin ? null : pMax, durationMin: has(rsrcs[i], durF) ? rsrcs[i][durF] : null, chance: rsrcs[i][e.field + 'Chance'] });
            continue;
          }
          anyPlain = true;
          rMin += mins[i];
          rSpread += spreads[i];
        }
        if (split) splitChance.add(e.field + 'Chance');
        if (!anyPlain) break;
        result[minF] = Math.trunc(rMin);
        result[maxF] = Math.trunc(rMin + rSpread);
        break;
      }
      case 'RetalDur':
      case 'RetalReflex':
      case 'OffReflex': {
        // A base retaliation over time with no duration is not a stat: the game neither
        // shows nor rolls it (two faction focuses carry retaliationSlowFireMin alone). The
        // same rule the damage over time already follows.
        const minF = e.field + 'Min';
        if (e.kind === 'RetalDur' && has(values, minF) && !has(values, e.field + 'DurationMin')) break;
        if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
        drawSkillEarly();
        let tot = 0.0;
        const maxF = e.field + 'Max';
        if (e.kind === 'OffReflex' && (has(values, maxF) || has(pValues, maxF) || has(sValues, maxF) || has(mValues, maxF))) {
          // A Min/Max pair (e.g. Malkadarr's Dreadblade, freeze 1-2 s): each source rolls its min and then
          // its spread, as for flat damage, so the upper end is rolled rather than copied from the record.
          let spread = 0.0;
          const srcs = [[values, baseJitterPercent, true], [pValues, pfxPct, hasPrefix], [sValues, sfxPct, hasSuffix], [mValues, modPct, hasModifier]];
          for (const [src, pct, active] of srcs) {
            if (!active || !has(src, minF)) continue;
            const mn = src[minF];
            tot += jitterChar(mn, pct, rng);
            spread += jitterChar(Math.max(0.0, (has(src, maxF) ? src[maxF] : 0) - mn), pct, rng);
          }
          result[maxF] = roundAway(tot) + roundAway(spread);
        } else {
          const t = splitChanceParts(e.field, drawParts(minF), e.kind === 'RetalDur' ? roundAway : identity);
          if (t === null) break;
          tot = t;
        }

        // Only a retaliation over time rounds its rolled value. A target's stun, freeze and the
        // like keep the fraction: Juggernaut's 0.7 s stun rolls to the 1.7 s the game shows
        // (rounded, it read 2), and every other base of theirs is whole.
        result[minF] = e.kind === 'RetalDur' ? roundAway(tot) : tot;
        const comps = e.kind === 'RetalDur' ? ['DurationMin', 'Chance'] : ['Chance'];
        for (const comp of comps) {
          const cf = e.field + comp;
          if (splitChance.has(cf)) continue;
          if (has(values, cf)) result[cf] = values[cf];
          else if (has(pValues, cf)) result[cf] = pValues[cf];
          else if (has(sValues, cf)) result[cf] = sValues[cf];
          else if (has(mValues, cf)) result[cf] = mValues[cf];
        }
        break;
      }
      case 'Conv': {
        const sfx = e.field.endsWith('2') ? '2' : '';
        const inKey = 'conversionInType' + sfx, outKey = 'conversionOutType' + sfx;
        const acc = new Map();
        const accOrder = [];
        const pairOf = new Map();
        const accumulateConv = (srcVals, srcText, pct, active) => {
          if (!active) return;
          const v = get(srcVals, e.field);
          const inType = srcText[inKey];
          const outType = srcText[outKey];
          if (!inType || v === 0.0) return; // invalid: destroyed, no draw
          drawSkillEarly();
          const key = inType + ' ' + (outType ?? '');
          if (!acc.has(key)) { accOrder.push(key); pairOf.set(key, [inType, outType ?? '']); }
          acc.set(key, (acc.get(key) ?? 0) + jitterConversion(v, pct, rng));
        };
        accumulateConv(values, text, baseJitterPercent, true);
        accumulateConv(pValues, pText, pfxPct, hasPrefix);
        accumulateConv(sValues, sText, sfxPct, hasSuffix);
        accumulateConv(mValues, mText, modPct, hasModifier);
        if (accOrder.length === 0) break;
        // The field carries the first pair, as it always has; every pair, the first included, is
        // also listed with its damage types so none is lost.
        result[e.field] = acc.get(accOrder[0]);
        for (const k of accOrder) {
          const [inType, outType] = pairOf.get(k);
          conversionLines.push({ field: e.field, inType, outType, value: acc.get(k) });
        }
        break;
      }
      case 'Leech': {
        const minF = e.field + 'Min';
        if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
        drawSkillEarly();
        const tot = splitChanceParts(e.field, drawParts(minF), identity);
        if (tot !== null) result[minF] = tot; // no scale
        break;
      }
      case 'OffSlow': {
        const minF = e.field + 'Min';
        if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
        drawSkillEarly();
        const shape = e.scales ? (v) => applyScale(v, sp) : roundAway;
        const tot = splitChanceParts(e.field, drawParts(minF), shape);
        if (tot === null) break;
        result[minF] = shape(tot);
        for (const comp of ['DurationMin', 'Chance']) {
          const cf = e.field + comp;
          if (splitChance.has(cf)) continue;
          if (has(values, cf)) result[cf] = values[cf];
          else if (has(pValues, cf)) result[cf] = pValues[cf];
          else if (has(sValues, cf)) result[cf] = sValues[cf];
          else if (has(mValues, cf)) result[cf] = mValues[cf];
        }
        break;
      }
      case 'OffReduc': {
        const minF = e.field + 'Min', durF = e.field + 'DurationMin';
        if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
        drawSkillEarly();
        const tot = splitChanceParts(e.field, drawParts(minF), identity);
        if (tot === null) break;
        result[minF] = tot; // no scale
        if (has(values, durF)) result[durF] = values[durF];
        else if (has(pValues, durF)) result[durF] = pValues[durF];
        else if (has(sValues, durF)) result[durF] = sValues[durF];
        else if (has(mValues, durF)) result[durF] = mValues[durF];
        break;
      }
      default: {
        // Scalar kinds: Char / Dmg / Def / RetalMod / Skill. Each source has its own value and
        // jitter percent, then summed. Draw order differs by store: Char/Skill/RetalMod draw
        // prefix -> suffix -> base (base last); Dmg and Def draw base first, then prefix, suffix.
        const f = e.field;
        if (e.kind === 'Def' && f === AFFIX_ARMOR) {
          let armor = 0.0, anyArmor = false;
          // An affix's defensiveBonusProtection is the same armour: drawn in this slot at the same
          // 20%, added to the same "+N Armor" line (82 game-built items with an a036a/a043a/a048a
          // suffix; all 82 shown values, and the resistances after them, match only this way, not
          // at the affix's own jitter). On a base record it stays fixed and takes no draw.
          for (const [src, active] of [[pValues, hasPrefix], [sValues, hasSuffix], [mValues, hasModifier]]) {
            if (!active) continue;
            for (const af of [f, AFFIX_BONUS_ARMOR]) {
              if (!has(src, af)) continue;
              if (!anyArmor) drawSkillEarly();
              anyArmor = true;
              armor += jitterChar(src[af], AFFIX_ARMOR_JITTER, rng);
            }
          }
          if (anyArmor) result[AFFIX_ARMOR_FIELD] = armor;
          break;
        }
        if (!scalarPresent(f)) break;
        if (e.kind !== 'Char') drawSkillEarly();
        const pv = get(pValues, f), sv = get(sValues, f), mv = get(mValues, f), bv = get(values, f);
        if (e.kind === 'Dmg' && handledDur.has(f)) break;
        if (e.kind === 'Dmg' && f.startsWith('offensiveSlow') && f.endsWith('Modifier') && !f.endsWith('DurationModifier')) {
          const durF = f.slice(0, -'Modifier'.length) + 'DurationModifier';
          if (scalarPresent(durF)) {
            let vTot = 0.0, dTot = 0.0;
            const accumulatePair = (src, pct, active) => {
              if (!active) return;
              vTot += jitterChar(get(src, f), pct, rng);
              dTot += jitterChar(get(src, durF), pct, rng);
            };
            accumulatePair(values, baseJitterPercent, true);
            accumulatePair(pValues, pfxPct, hasPrefix);
            accumulatePair(sValues, sfxPct, hasSuffix);
            accumulatePair(mValues, modPct, hasModifier);
            result[f] = e.scales ? applyScale(vTot, sp) : vTot;
            result[durF] = applyScale(dTot, sp);
            handledDur.add(durF);
            break;
          }
        }
        let pj, sj, mj, bj;
        if (e.kind === 'Skill') {
          const early = SKILL_EARLY.has(f) && (pfxHasSkill || sfxHasSkill || baseHasSkill);
          if (early) {
            mj = hasModifier ? jitterSkill(mv, modPct, rng) : 0.0;
            bj = baseHasSkill ? (skillEarly['B:' + f] ?? 0.0) : jitterSkill(bv, baseJitterPercent, rng);
            const earlyParts = [
              has(values, f) ? bj : NaN,
              ('P:' + f) in skillEarly ? skillEarly['P:' + f] : NaN,
              ('S:' + f) in skillEarly ? skillEarly['S:' + f] : NaN,
              hasModifier && has(mValues, f) ? mj : NaN,
            ];
            if (chanceSplits(f, earlyParts)) {
              const t = splitChanceParts(f, earlyParts, identity);
              if (t !== null) result[f] = t;
              break;
            }
            result[f] = (skillEarly[f] ?? 0) + mj + bj;
            break;
          }
          pj = hasPrefix ? jitterSkill(pv, pfxPct, rng) : 0.0;
          sj = hasSuffix ? jitterSkill(sv, sfxPct, rng) : 0.0;
          mj = hasModifier ? jitterSkill(mv, modPct, rng) : 0.0;
          bj = jitterSkill(bv, baseJitterPercent, rng);
        } else if (e.kind === 'Dmg' || e.kind === 'Def' || e.kind === 'RetalMod') {
          bj = jitterChar(bv, baseJitterPercent, rng);
          pj = hasPrefix ? jitterChar(pv, pfxPct, rng) : 0.0;
          sj = hasSuffix ? jitterChar(sv, sfxPct, rng) : 0.0;
          mj = hasModifier ? jitterChar(mv, modPct, rng) : 0.0;
        } else {
          pj = hasPrefix ? jitterChar(pv, pfxPct, rng) : 0.0;
          sj = hasSuffix ? jitterChar(sv, sfxPct, rng) : 0.0;
          mj = hasModifier ? jitterChar(mv, modPct, rng) : 0.0;
          bj = jitterChar(bv, baseJitterPercent, rng);
        }
        if (!MODIFIER_CHANCE_SPLIT_FIELDS.has(f)) {
          // A "N% Chance of ..." source beside a plain one of the same stat is its own line.
          const parts = [
            has(values, f) ? bj : NaN,
            hasPrefix && has(pValues, f) ? pj : NaN,
            hasSuffix && has(sValues, f) ? sj : NaN,
            hasModifier && has(mValues, f) ? mj : NaN,
          ];
          if (chanceSplits(f, parts)) {
            const shape = e.scales ? (v) => applyScale(v, sp) : identity;
            const t = splitChanceParts(f, parts, shape);
            if (t !== null) result[f] = shape(t);
            break;
          }
        }
        if (MODIFIER_CHANCE_SPLIT_FIELDS.has(f) && (hasPrefix || hasSuffix || hasModifier)) {
          const chF = f + 'Chance';
          let tot = 0.0, any = false;
          for (const [src, j] of [[values, bj], [pValues, pj], [sValues, sj], [mValues, mj]]) {
            if (!has(src, f)) continue;
            if (has(src, chF) && src[chF] > 0)
              procLines.push({ field: f, min: e.scales ? applyScale(j, sp) : j, max: null, durationMin: null, chance: src[chF] });
            else { any = true; tot += j; }
          }
          if (any) result[f] = e.scales ? applyScale(tot, sp) : tot;
          break;
        }
        const total = pj + sj + mj + bj;
        result[f] = e.scales ? applyScale(total, sp) : total;
        break;
      }
    }
  }

  // Echo fixed (zero-draw) fields at their base/prefix/suffix value; collect unmodeled fields.
  const unmodeled = [];
  const allFields = new Set([...Object.keys(values), ...Object.keys(pValues), ...Object.keys(sValues),
    ...Object.keys(mValues)]);
  for (const field of allFields) {
    if (has(result, field)) continue;
    if (splitChance.has(field)) continue;
    if (isFixed(field) && STAT_PREFIXES.some((p) => field.startsWith(p))) {
      // Energy Regenerated per second does not roll, but every source of it adds up: the
      // game shows a base's 3.8 and a prefix's 1.8 as 5.6 (32 items, every one a sum).
      // The other fixed fields keep the first source's value, as before.
      if (field === 'characterManaRegen') result[field] = get(values, field) + get(pValues, field) + get(sValues, field) + get(mValues, field);
      else if (has(values, field)) result[field] = values[field];
      else if (has(pValues, field)) result[field] = pValues[field];
      else if (has(sValues, field)) result[field] = sValues[field];
      else if (has(mValues, field)) result[field] = mValues[field];
    } else if (isConcerning(field)) {
      unmodeled.push(field);
    }
  }
  unmodeled.sort();

  return { stats: result, procLines, conversionLines, unmodeled };
}
