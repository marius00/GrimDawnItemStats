package com.grimdawn.itemstats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Replays the game's shared MINSTD stream over an item's rollable stats in the exact draw order
 * used by the game engine, producing the real seed-applied stat values.
 *
 * <p>Most callers should use {@link Calculator#calculate}. This class exposes the lower-level
 * {@link #compute} used to build it.
 */
public final class ItemStatEngine {

    private ItemStatEngine() {
    }

    private static final double BASE_JITTER_PERCENT = 20.0;

    enum Kind {
        CHAR, FLAT, SLOWFLAT, DMG, LEECH, OFFREFLEX, OFFSLOW, OFFREDUC,
        RETALFLAT, RETALDUR, RETALMOD, RETALREFLEX, DEF, CONV, SKILL
    }

    static final class OrderEntry {
        final Kind kind;
        final String field;
        final boolean scales;

        OrderEntry(Kind kind, String field, boolean scales) {
            this.kind = kind;
            this.field = field;
            this.scales = scales;
        }
    }

    /** A separate "N% Chance of ..." proc contribution not merged into the totals. */
    static final class ProcLine {
        final String field;
        final Double min;
        final Double max;
        final Double durationMin;
        final double chance;

        ProcLine(String field, Double min, Double max, Double durationMin, double chance) {
            this.field = field;
            this.min = min;
            this.max = max;
            this.durationMin = durationMin;
            this.chance = chance;
        }
    }

    /**
     * One damage conversion: an item can convert more than one kind of damage under the same field
     * (the base's Physical to Cold and an affix's Physical to Acid), and the game shows each pair as
     * its own line. Sources with the same pair sum into one.
     */
    static final class ConversionLine {
        final String field;
        final String inType;
        final String outType;
        final double value;

        ConversionLine(String field, String inType, String outType, double value) {
            this.field = field;
            this.inType = inType;
            this.outType = outType;
            this.value = value;
        }
    }

    /** Result of a roll. */
    public static final class Result {
        public final Map<String, Double> stats;
        public final List<String> unmodeledFields;
        final List<ProcLine> procLines;
        final List<ConversionLine> conversionLines;

        Result(Map<String, Double> stats, List<String> unmodeledFields, List<ProcLine> procLines) {
            this(stats, unmodeledFields, procLines, new ArrayList<ConversionLine>());
        }

        Result(Map<String, Double> stats, List<String> unmodeledFields, List<ProcLine> procLines,
               List<ConversionLine> conversionLines) {
            this.stats = stats;
            this.unmodeledFields = unmodeledFields;
            this.procLines = procLines;
            this.conversionLines = conversionLines;
        }
    }

    private static final String[] CHAR = {
        "characterStrength", "characterDexterity", "characterIntelligence", "characterLife", "characterMana",
        "characterStrengthModifier", "characterDexterityModifier", "characterIntelligenceModifier", "characterLifeModifier",
        "characterManaModifier", "characterLifeMultModifier", "characterOffensiveAbility", "characterDefensiveAbility",
        "characterOffensiveAbilityModifier", "characterDefensiveAbilityModifier", "characterLifeRegen", "characterLifeRegenModifier",
        "characterManaRegenModifier", "characterConstitutionModifier", "characterHealIncreasePercent", "characterTotalSpeedModifier",
        "characterAttackSpeedModifier", "characterAttackSpeedMaxModifier", "characterSpellCastSpeedModifier", "characterSpellCastSpeedMaxModifier",
        "characterRunSpeedModifier", "characterRunSpeedMaxModifier", "characterDefensiveBlockRecoveryReduction", "characterEnergyAbsorptionPercent",
        "characterDodgePercent", "characterDeflectProjectile", "characterManaLimitReserve", "characterManaLimitReserveModifier",
    };

    private static final String[] FLAT = {
        "offensivePhysical",
        "offensiveBonusPhysical", "offensivePierce", "offensiveFire", "offensiveCold", "offensiveLightning",
        "offensivePoison", "offensiveLife", "offensiveAether", "offensiveChaos", "offensiveElemental",
    };

    private static final String[] SLOWFLAT = {
        "offensiveSlowPhysical", "offensiveSlowBleeding", "offensiveSlowFire", "offensiveSlowCold",
        "offensiveSlowLightning", "offensiveSlowPoison", "offensiveSlowLife", "offensiveSlowAether", "offensiveSlowChaos",
        "offensiveSlowLifeLeach", "offensiveSlowManaLeach",
    };

    private static final String[] OFFREFLEX = {
        "offensiveStun", "offensiveKnockdown", "offensiveSleep", "offensiveFreeze", "offensivePetrify",
    };

    private static final String[] OFFSLOW_FIELD = {
        "offensiveSlowTotalSpeed", "offensiveSlowAttackSpeed", "offensiveSlowSpellCastSpeed",
        "offensiveSlowRunSpeed", "offensiveSlowOffensiveAbility", "offensiveSlowDefensiveAbility",
    };
    private static final boolean[] OFFSLOW_SCALED = { true, true, true, true, false, false };

    private static final String[] DMG = {
        "offensiveTotalDamageModifier", "offensiveCritDamageModifier",
        "offensivePhysicalModifier", "offensivePierceModifier", "offensiveFireModifier", "offensiveColdModifier", "offensiveLightningModifier",
        "offensivePoisonModifier", "offensiveLifeModifier", "offensiveAetherModifier", "offensiveChaosModifier", "offensiveElementalModifier",
        "offensiveSlowPhysicalModifier", "offensiveSlowPhysicalDurationModifier",
        "offensiveSlowBleedingModifier", "offensiveSlowBleedingDurationModifier",
        "offensiveSlowFireModifier", "offensiveSlowFireDurationModifier",
        "offensiveSlowColdModifier", "offensiveSlowColdDurationModifier",
        "offensiveSlowLightningModifier", "offensiveSlowLightningDurationModifier",
        "offensiveSlowPoisonModifier", "offensiveSlowPoisonDurationModifier",
        "offensiveSlowLifeModifier", "offensiveSlowLifeDurationModifier",
        "offensiveSlowAetherModifier", "offensiveSlowChaosModifier",
    };

    private static final Set<String> MODIFIER_CHANCE_SPLIT_FIELDS = new HashSet<String>(Arrays.asList(
        "offensivePhysicalModifier", "offensivePierceModifier", "offensiveFireModifier", "offensiveColdModifier",
        "offensiveLightningModifier", "offensivePoisonModifier", "offensiveLifeModifier", "offensiveAetherModifier",
        "offensiveChaosModifier", "offensiveElementalModifier"));

    private static final String[] LEECH = { "offensiveLifeLeech" };

    private static final String[] OFFREDUC = {
        "offensivePhysicalReductionPercent", "offensiveElementalReductionPercent",
        "offensiveTotalDamageReductionPercent", "offensiveTotalDamageReductionAbsolute",
        "offensiveTotalResistanceReductionPercent", "offensiveTotalResistanceReductionAbsolute",
        "offensivePhysicalResistanceReductionPercent", "offensivePhysicalResistanceReductionAbsolute",
        "offensiveElementalResistanceReductionPercent", "offensiveElementalResistanceReductionAbsolute",
    };

    private static final String[] RETALFLAT = {
        "retaliationPhysical", "retaliationPierce", "retaliationFire", "retaliationCold", "retaliationLightning",
        "retaliationPoison", "retaliationLife", "retaliationAether", "retaliationChaos", "retaliationElemental",
    };

    private static final String[] RETALDUR = {
        "retaliationSlowPhysical", "retaliationSlowPierce", "retaliationSlowFire", "retaliationSlowCold",
        "retaliationSlowLightning", "retaliationSlowPoison", "retaliationSlowLife", "retaliationSlowAether",
        "retaliationSlowChaos", "retaliationSlowBleeding",
    };


    private static final String[] RETALDUR_PCT = { "retaliationSlowAttackSpeed", "retaliationSlowRunSpeed" };

    private static final String[] RETALMOD = {
        "retaliationTotalDamageModifier",
        "retaliationPhysicalModifier", "retaliationPierceModifier", "retaliationFireModifier", "retaliationColdModifier",
        "retaliationLightningModifier", "retaliationPoisonModifier", "retaliationLifeModifier", "retaliationAetherModifier",
        "retaliationChaosModifier", "retaliationElementalModifier",
    };

    private static final String[] RETAL_DAMAGE_MULT_POST_DEF = { "retaliationDamageMultModifier" };

    private static final String[] RETALREFLEX = { "retaliationStun", "retaliationFreeze", "retaliationConfusion" };

    private static final String[] DEF = {
        "defensiveBlockModifier", "defensiveBlockAmountModifier", "defensiveProtectionModifier",
        "defensiveAbsorptionModifier",
        "defensivePhysical", "defensivePierce", "defensiveFire", "defensiveCold", "defensiveLightning",
        "defensivePoison", "defensiveLife", "defensiveAether", "defensiveChaos",
        "defensiveElementalResistance", "defensiveBleeding",
        "defensiveSlowLifeLeach", "defensiveSlowManaLeach",
        "defensiveManaBurn", "defensiveAllResistance",
        "defensivePhysicalModifier", "defensivePierceModifier", "defensiveFireModifier", "defensiveColdModifier",
        "defensiveLightningModifier", "defensivePoisonModifier", "defensiveLifeModifier", "defensiveAetherModifier",
        "defensiveChaosModifier", "defensiveElementalModifier", "defensiveBleedingModifier",
        "defensiveSlowLifeLeachModifier", "defensiveSlowManaLeachModifier",
        "defensivePhysicalDuration", "defensiveFireDuration", "defensiveColdDuration", "defensiveLightningDuration",
        "defensivePoisonDuration", "defensiveLifeDuration", "defensiveAetherDuration", "defensiveChaosDuration",
        "defensiveBleedingDuration", "defensiveSlowLifeLeachDuration", "defensiveSlowManaLeachDuration",
        "defensivePhysicalDurationModifier", "defensiveFireDurationModifier", "defensiveColdDurationModifier",
        "defensiveLightningDurationModifier", "defensivePoisonDurationModifier", "defensiveLifeDurationModifier",
        "defensiveAetherDurationModifier", "defensiveChaosDurationModifier", "defensiveBleedingDurationModifier",
        "defensiveSlowLifeLeachDurationModifier", "defensiveSlowManaLeachDurationModifier",
        "defensiveDisruption", "defensiveStun", "defensiveStunModifier", "defensiveFreeze",
        "defensiveTrap", "defensivePetrify", "defensiveSleep", "defensiveSleepModifier",
        "defensiveKnockdown", "defensiveKnockdownModifier", "defensiveTaunt", "defensiveFear",
        "defensiveConfusion", "defensiveConvert", "defensiveTotalSpeedResistance", "defensiveCrowdControl",
        "defensiveReflect", "defensiveReflectModifier", "defensivePercentCurrentLife", "defensivePercentReflectionResistance",
    };

    private static final Set<String> BLOCK_FIXED = new HashSet<String>(Arrays.asList(
        "defensiveBlock", "defensiveBlockChance", "blockAbsorption", "blockRecoveryTime"));

    private static final String[] CONV = { "conversionPercentage", "conversionPercentage2" };

    private static final String[] SKILL = {
        "skillCooldownReduction", "skillManaCostReduction", "skillComboChargeSpendReduction",
        "skillProjectileSpeedModifier", "skillCooldownReductionModifier", "skillManaCostReductionModifier",
    };

    private static final Set<String> SKILL_EARLY = new java.util.LinkedHashSet<String>(Arrays.asList(
        "skillCooldownReduction", "skillManaCostReduction"));

    // offensiveTotalDamageModifier (+% All Damage) DOES take attributeScalePercent: checked in game on five
    // items (e.g. Preserver Crest, scale 40: record 37 -> 51). Only crit damage stays unscaled.
    private static final Set<String> NON_SCALING = new HashSet<String>(Arrays.asList(
        "offensiveCritDamageModifier"));

    /** Pseudo-field for the affix armour draw; reported as {@link #AFFIX_ARMOR_FIELD}. */
    private static final String AFFIX_ARMOR = "defensiveProtection";
    /** Result key for armour added by a prefix, suffix or modifier, shown as its own "+N Armor" line. */
    public static final String AFFIX_ARMOR_FIELD = "defensiveProtectionBonus";
    private static final double AFFIX_ARMOR_JITTER = 20.0;
    /** An affix's other armour field, drawn and shown with {@link #AFFIX_ARMOR}. */
    private static final String AFFIX_BONUS_ARMOR = "defensiveBonusProtection";

    private static final Set<String> FIXED = new HashSet<String>(Arrays.asList(
        "characterBaseAttackSpeed", "characterManaRegen", "characterConstitution", "characterAttackSpeed",
        "characterSpellCastSpeed", "characterRunSpeed", "characterIncreasedExperience", "characterIncreasedGold",
        "characterLightRadius", "characterGlobalReqReduction", "characterLevelReqReduction", "characterModifierPoints",
        "defensiveProtection"));

    private static final String[] STAT_PREFIXES = {
        "offensive", "defensive", "retaliation", "character", "skill", "conversion", "blockAbsorption", "blockRecovery",
    };

    private static final String[] COSMETIC_PREFIXES = {
        "augment", "modif", "item", "drop", "physics", "mesh", "bitmap", "baseTexture", "bumpTexture", "glowTexture", "shader",
        "weaponTrail", "hitSound", "swipeSound", "blockSound", "attackEffect", "basicProjectile", "actor", "casts", "maxTransparency",
        "outline", "scale", "templateName", "Class", "FileDescription", "levelRequirement", "itemLevel", "armorClassification",
        "characterBaseAttackSpeedTag", "armorFemaleMesh", "armorMaleMesh", "decoration", "attributeScalePercent", "petBonusName",
    };

    static final List<OrderEntry> ORDER = buildOrder();
    static final List<String> DRAW_ORDER_KEYS = buildDrawOrderKeys();
    private static final Set<String> MODELED = new HashSet<String>(DRAW_ORDER_KEYS);

    private static List<OrderEntry> buildOrder() {
        List<OrderEntry> order = new ArrayList<OrderEntry>();
        for (String f : CHAR) order.add(new OrderEntry(Kind.CHAR, f, false));
        for (String f : FLAT) order.add(new OrderEntry(Kind.FLAT, f, true));
        // Rolled stats that sit outside the type tables. Each slot was measured in game against
        // tooltips of 56 test items (all rolled values reproduced); the kind says how it rolls.
        // % of current life (Min/Max pair, scaled), after the flat damage pairs.
        order.add(new OrderEntry(Kind.FLAT, "offensivePercentCurrentLife", true));
        for (String f : SLOWFLAT) order.add(new OrderEntry(Kind.SLOWFLAT, f, true));
        // Energy burn (one value, scaled), after the flat damage-over-time pairs.
        order.add(new OrderEntry(Kind.OFFSLOW, "offensiveManaBurnDrain", true));
        for (String f : DMG) order.add(new OrderEntry(Kind.DMG, f, !NON_SCALING.contains(f)));
        for (String f : LEECH) order.add(new OrderEntry(Kind.LEECH, f, false));
        for (String f : OFFREFLEX) order.add(new OrderEntry(Kind.OFFREFLEX, f, false));
        // Confuse target (seconds, Min/Max pair, unscaled) and +% stun duration (scaled).
        order.add(new OrderEntry(Kind.RETALFLAT, "offensiveConfusion", false));
        order.add(new OrderEntry(Kind.DMG, "offensiveStunModifier", true));
        for (int i = 0; i < OFFSLOW_FIELD.length; i++) order.add(new OrderEntry(Kind.OFFSLOW, OFFSLOW_FIELD[i], OFFSLOW_SCALED[i]));
        // Reduced target's armour (one value, unscaled; duration and chance fixed).
        order.add(new OrderEntry(Kind.OFFREDUC, "offensiveSlowDefensiveReduction", false));
        for (String f : OFFREDUC) order.add(new OrderEntry(Kind.OFFREDUC, f, false));
        // Target fumble (one value, unscaled; duration fixed).
        order.add(new OrderEntry(Kind.OFFREFLEX, "offensiveFumble", false));
        for (String f : RETALFLAT) order.add(new OrderEntry(Kind.RETALFLAT, f, false));
        for (String f : RETALDUR) order.add(new OrderEntry(Kind.RETALDUR, f, false));
        // Energy leech retaliation over time (per-second value rolled, duration fixed).
        order.add(new OrderEntry(Kind.RETALDUR, "retaliationSlowManaLeach", false));
        for (String f : RETALMOD) order.add(new OrderEntry(Kind.RETALMOD, f, false));
        for (String f : RETALDUR_PCT) order.add(new OrderEntry(Kind.RETALDUR, f, false));
        for (String f : RETALREFLEX) order.add(new OrderEntry(Kind.RETALREFLEX, f, false));
        // Terrify retaliation (seconds, unscaled).
        order.add(new OrderEntry(Kind.RETALREFLEX, "retaliationFear", false));
        // Armour from an affix ("+9 Armor" under a belt's own fixed "62 Armor"): rolled even though
        // the two affixes that carry it have no lootRandomizerJitter, unlike every other field on a
        // jitter-less affix. Measured in game on four belts (two seeds of an armour-chance belt, two of
        // a plain one): each needs exactly this one draw before the resistances, and every jitter from
        // 10% to 20% reproduces all twelve values while 25% does not. The base's own armour stays fixed.
        order.add(new OrderEntry(Kind.DEF, AFFIX_ARMOR, false));
        for (String f : DEF) order.add(new OrderEntry(Kind.DEF, f, false));
        for (String f : RETAL_DAMAGE_MULT_POST_DEF) order.add(new OrderEntry(Kind.RETALMOD, f, false));
        for (String f : CONV) order.add(new OrderEntry(Kind.CONV, f, false));
        for (String f : SKILL) order.add(new OrderEntry(Kind.SKILL, f, false));
        return Collections.unmodifiableList(order);
    }

    private static List<String> buildDrawOrderKeys() {
        List<String> keys = new ArrayList<String>();
        for (OrderEntry e : ORDER) {
            switch (e.kind) {
                case FLAT:
                case RETALFLAT:
                case SLOWFLAT:
                    keys.add(e.field + "Min");
                    keys.add(e.field + "Max");
                    break;
                case RETALDUR:
                    keys.add(e.field + "Min");
                    keys.add(e.field + "DurationMin");
                    keys.add(e.field + "Chance");
                    break;
                case RETALREFLEX:
                case OFFREFLEX:
                    keys.add(e.field + "Min");
                    keys.add(e.field + "Chance");
                    break;
                case OFFSLOW:
                    keys.add(e.field + "Min");
                    keys.add(e.field + "DurationMin");
                    keys.add(e.field + "Chance");
                    break;
                case LEECH:
                    keys.add(e.field + "Min");
                    break;
                case OFFREDUC:
                    keys.add(e.field + "Min");
                    keys.add(e.field + "DurationMin");
                    break;
                default:
                    keys.add(e.field);
                    break;
            }
        }
        return Collections.unmodifiableList(keys);
    }

    private static boolean isFixed(String f) {
        if (FIXED.contains(f)) return true;
        if (f.startsWith("character") && f.endsWith("ReqReduction")) return true;
        if (f.startsWith("offensiveBase") && (f.endsWith("Min") || f.endsWith("Max"))) return true;
        if (BLOCK_FIXED.contains(f)) return true;
        if (f.startsWith("offensiveSlow") && f.endsWith("DurationMin")) return true;
        if (f.startsWith("offensive") && f.endsWith("RatioMin")) return true;
        if (f.endsWith("Chance") && !f.endsWith("GlobalChance")
                && (f.startsWith("offensive") || f.startsWith("retaliation") || f.startsWith("skill"))) return true;
        if (f.equals("offensiveGlobalChance") || f.equals("retaliationGlobalChance")) return true;
        if ((f.startsWith("offensive") || f.startsWith("retaliation")) && f.endsWith("Global")) return true;
        return false;
    }

    private static boolean startsWithAny(String f, String[] prefixes) {
        for (String p : prefixes) {
            if (f.startsWith(p)) return true;
        }
        return false;
    }

    private static boolean isConcerning(String f) {
        if (startsWithAny(f, COSMETIC_PREFIXES)) return false;
        if (MODELED.contains(f) || isFixed(f)) return false;
        if (f.startsWith("conversion")) return false;
        return startsWithAny(f, STAT_PREFIXES);
    }

    private static double trunc(double x) {
        return (double) (long) x;
    }

    private static double roundAway(double x) {
        return x < 0 ? -Math.round(-x) : Math.round(x);
    }

    /** The numeric fields of a record without those equal to 0 (text fields are kept). */
    private static Map<String, Double> dropZeros(Map<String, Double> m, Map<String, String> text) {
        Map<String, Double> out = new HashMap<String, Double>();
        for (Map.Entry<String, Double> kv : m.entrySet()) {
            Double v = kv.getValue();
            if ((v != null && v.doubleValue() != 0.0) || (text != null && text.containsKey(kv.getKey()))) {
                out.put(kv.getKey(), v);
            }
        }
        return out;
    }

    private static boolean has(Map<String, Double> m, String f) {
        return m.containsKey(f);
    }

    private static double get(Map<String, Double> m, String f) {
        Double v = m.get(f);
        return v == null ? 0.0 : v;
    }

    /**
     * Computes the rolled stats from the parsed base/prefix/suffix value+text maps and seed.
     * A null prefix/suffix map means the item has no such affix.
     */
    public static Result compute(Map<String, Double> values, Map<String, String> text, long seed,
                                 Map<String, Double> pValues, Map<String, String> pText,
                                 Map<String, Double> sValues, Map<String, String> sText) {
        return compute(values, text, seed, pValues, pText, sValues, sText, null, null);
    }

    /** As above, plus the modifier record (a crafted item's blacksmith bonus). */
    public static Result compute(Map<String, Double> values, Map<String, String> text, long seed,
                                 Map<String, Double> pValues, Map<String, String> pText,
                                 Map<String, Double> sValues, Map<String, String> sText,
                                 Map<String, Double> mValues, Map<String, String> mText) {
        return computeCore(values, text, seed, pValues, pText, sValues, sText, mValues, mText,
                BASE_JITTER_PERCENT, null);
    }

    /**
     * One pet-bonus source: the parsed stats of the record named by a {@code petBonusName} field,
     * together with the jitter percent of the record that named it.
     *
     * <p>Field names may carry the {@code pet} prefix the game database applies to them
     * ({@code petoffensiveTotalDamageModifier}); they are normalized internally, so unprefixed
     * names read straight from the DBR work too. The jitter is 20 when the base item record
     * carries the {@code petBonusName}, or the affix's own {@code lootRandomizerJitter} when a
     * prefix/suffix carries it (absent means 0: that source's values are fixed and draw nothing).
     */
    public static final class PetBonusSource {
        public final Map<String, Double> values;
        public final Map<String, String> text;
        public final double jitterPercent;

        public PetBonusSource(Map<String, Double> values, Map<String, String> text, double jitterPercent) {
            this.values = values;
            this.text = text;
            this.jitterPercent = jitterPercent;
        }
    }

    /**
     * Rolls an item's "Bonus to All Pets" block from the pet bonus records its base record, prefix
     * and suffix point at, plus the item's seed.
     *
     * <p>Each source rolls from its <b>own</b> stream primed with the ITEM seed, starting at draw
     * 1: the pet stream is independent of the item's own stat stream (neither consumes the other's
     * draws) and, with several sources, every source restarts at draw 1. Within a source the
     * fields draw in the same store/field order and with the same per-kind mechanics as regular
     * item stats, at that source's own jitter percent, and with no attributeScalePercent /
     * lootRandomizerScale scaling. Contributions from several sources are summed per field into one
     * displayed line. The order of {@code sources} does not matter.
     *
     * @param sources one entry per contributing {@code petBonusName} record
     * @param seed    the ITEM's seed (there is no separate pet seed)
     */
    public static Result computePetBonus(List<PetBonusSource> sources, long seed) {
        Map<String, Double> merged = new HashMap<String, Double>();
        List<ProcLine> procLines = new ArrayList<ProcLine>();
        List<ConversionLine> conversionLines = new ArrayList<ConversionLine>();
        List<String> unmodeled = new ArrayList<String>();

        for (PetBonusSource source : sources) {
            Map<String, Double> values = new HashMap<String, Double>();
            Map<String, String> text = new HashMap<String, String>();
            normalizePetFields(source.values, source.text, values, text);

            Result one = computeCore(values, text, seed, null, null, null, null, null, null,
                    source.jitterPercent, Double.valueOf(0.0));

            for (Map.Entry<String, Double> kv : one.stats.entrySet()) {
                // Rolled values merge into one line; zero-draw echoed fields (Chance, DurationMin,
                // resist caps) are taken once -- summing those would double a duration or a chance.
                if (isFixed(kv.getKey())) {
                    if (!merged.containsKey(kv.getKey())) merged.put(kv.getKey(), kv.getValue());
                } else {
                    double prev = merged.containsKey(kv.getKey()) ? merged.get(kv.getKey()) : 0.0;
                    merged.put(kv.getKey(), prev + kv.getValue());
                }
            }
            procLines.addAll(one.procLines);
            conversionLines.addAll(one.conversionLines);
            for (String f : one.unmodeledFields) {
                if (!unmodeled.contains(f)) unmodeled.add(f);
            }
        }

        Collections.sort(unmodeled);
        return new Result(merged, unmodeled, procLines, conversionLines);
    }

    /**
     * Strips the {@code pet} field-name prefix the game database applies to every field of a pet
     * bonus record ({@code petoffensiveTotalDamageModifier} -> {@code offensiveTotalDamageModifier}).
     * Already-unprefixed rows pass through untouched, as do non-stat rows like
     * {@code pettemplateName}.
     */
    private static void normalizePetFields(Map<String, Double> srcValues, Map<String, String> srcText,
                                           Map<String, Double> outValues, Map<String, String> outText) {
        if (srcValues != null) {
            for (Map.Entry<String, Double> kv : srcValues.entrySet()) {
                outValues.put(bareFieldName(kv.getKey()), kv.getValue());
            }
        }
        if (srcText != null) {
            for (Map.Entry<String, String> kv : srcText.entrySet()) {
                outText.put(bareFieldName(kv.getKey()), kv.getValue());
            }
        }
    }

    private static String bareFieldName(String field) {
        if (field.startsWith("pet")) {
            String bare = field.substring(3);
            if (startsWithAny(bare, STAT_PREFIXES)) return bare;
        }
        return field;
    }

    /**
     * The shared roll pass. {@code baseJitterPct} is the jitter percent of the record supplied as
     * {@code values}: the 20% constant for an item's base record, the referencing affix's
     * {@code lootRandomizerJitter} for an affix-sourced pet bonus. A non-null
     * {@code scalePercentOverride} replaces the record's own attributeScalePercent.
     */
    private static Result computeCore(Map<String, Double> values, Map<String, String> text, long seed,
                                      Map<String, Double> pValues, Map<String, String> pText,
                                      Map<String, Double> sValues, Map<String, String> sText,
                                      Map<String, Double> mValues, Map<String, String> mText,
                                      double baseJitterPct, Double scalePercentOverride) {
        final boolean hasPrefix = pValues != null;
        final boolean hasSuffix = sValues != null;
        final boolean hasModifier = mValues != null;
        if (pValues == null) { pValues = new HashMap<String, Double>(); pText = new HashMap<String, String>(); }
        if (sValues == null) { sValues = new HashMap<String, Double>(); sText = new HashMap<String, String>(); }
        if (mValues == null) { mValues = new HashMap<String, Double>(); mText = new HashMap<String, String>(); }
        // A field written as 0 is the same as a field left out. Raw DBR files carry explicit zeros
        // ("offensiveColdChance,0,") that the game ignores; kept, a Chance of 0 turned an affix's
        // flat damage into a "0% chance" line and dropped it from the item's own damage.
        values = dropZeros(values, text);
        pValues = dropZeros(pValues, pText);
        sValues = dropZeros(sValues, sText);
        mValues = dropZeros(mValues, mText);

        final double pfxPct = get(pValues, "lootRandomizerJitter");
        final double sfxPct = get(sValues, "lootRandomizerJitter");
        final double modPct = get(mValues, "lootRandomizerJitter");
        final double affixScaleAdd = get(pValues, "lootRandomizerScale") + get(sValues, "lootRandomizerScale")
                + get(mValues, "lootRandomizerScale");
        final double sp = scalePercentOverride != null ? scalePercentOverride.doubleValue()
                : get(values, "attributeScalePercent") + affixScaleAdd;

        final MinstdRandom rng = new MinstdRandom(seed);
        final Map<String, Double> result = new HashMap<String, Double>();
        final List<ProcLine> procLines = new ArrayList<ProcLine>();
        final List<ConversionLine> conversionLines = new ArrayList<ConversionLine>();
        // Chance fields whose sources went onto their own "N% Chance of ..." lines: not echoed.
        final Set<String> splitChance = new HashSet<String>();
        final Set<String> handledDur = new HashSet<String>();

        final boolean isOffhand = "WeaponArmor_Offhand".equals(text.get("Class"));

        // A relic's own skill fields draw early too, where an affix's do: measured in game on the four
        // relics with a base Skill Energy Cost (Eye of the Storm on three seeds, and the three others):
        // the cost takes the draw straight after the character stats, ahead of the damage. On every
        // other item the base record's skill fields draw at the deferred Skill position.
        final boolean isRelic = "ItemArtifact".equals(text.get("Class"));
        boolean pfxHasSkill = false, sfxHasSkill = false, baseHasSkill = false;
        for (String f : SKILL_EARLY) {
            if (hasPrefix && pValues.containsKey(f)) pfxHasSkill = true;
            if (hasSuffix && sValues.containsKey(f)) sfxHasSkill = true;
            if (isRelic && values.containsKey(f)) baseHasSkill = true;
        }
        final boolean[] skillEarlyDone = { !(pfxHasSkill || sfxHasSkill || baseHasSkill) };
        final Map<String, Double> skillEarly = new HashMap<String, Double>();

        // Local draw-early routine (Java 8 has no nested functions; inlined via a helper class).
        SkillEarlyDrawer earlyDrawer = new SkillEarlyDrawer(skillEarlyDone, skillEarly, pfxHasSkill,
                sfxHasSkill, baseHasSkill, values, pValues, sValues, baseJitterPct, pfxPct, sfxPct, rng);

        for (OrderEntry e : ORDER) {
            switch (e.kind) {
                case FLAT: {
                    if (e.field.equals("offensivePhysical")) {
                        String cls = text.get("Class");
                        if (cls != null && cls.startsWith("Weapon")) break;
                    }
                    // An affix's weapon physical damage on armour or jewellery is not a stat: the game
                    // neither shows nor rolls it (278 game-built items with a weapon prefix on a non-weapon
                    // match only with no draw for it). A shield still draws and shows it.
                    if (e.field.equals("offensiveBonusPhysical")) {
                        String cls = text.get("Class");
                        if (cls != null && cls.startsWith("Armor")) break;
                    }
                    String minF = e.field + "Min", maxF = e.field + "Max", chF = e.field + "Chance";
                    // A source with a Max but no Min is no damage at all: the game neither shows nor
                    // rolls it (four faction chest pieces carry offensiveFireMax/LightningMax alone,
                    // and every other stat on them needs the draw it would have taken).
                    if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
                    earlyDrawer.draw();
                    double[] acc = { 0.0, 0.0 }; // fMin, fSpread
                    boolean anyDrawn = false;
                    Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                    double[] pcts = { baseJitterPct, pfxPct, sfxPct, modPct };
                    boolean[] active = { true, hasPrefix, hasSuffix, hasModifier };
                    for (int i = 0; i < 4; i++) {
                        if (!active[i]) continue;
                        Map<String, Double> src = srcs[i];
                        if (!has(src, minF)) continue;
                        double mn = get(src, minF), mx = get(src, maxF);
                        double jMn = Jitter.charJitter(mn, pcts[i], rng);
                        double jSpread = Jitter.charJitter(Math.max(0.0, mx - mn), pcts[i], rng);
                        if ((hasPrefix || hasSuffix || hasModifier) && has(src, chF)) {
                            double sMin = Jitter.applyScale(jMn, sp);
                            double sMax = trunc(sMin + jSpread);
                            sMin = trunc(sMin);
                            procLines.add(new ProcLine(e.field, sMin, sMax == sMin ? null : sMax, null, src.get(chF)));
                            continue;
                        }
                        anyDrawn = true;
                        acc[0] += jMn;
                        acc[1] += jSpread;
                    }
                    if (!anyDrawn) break;
                    double fMin = Jitter.applyScale(acc[0], sp);
                    result.put(minF, trunc(fMin));
                    result.put(maxF, trunc(fMin + acc[1]));
                    break;
                }
                case SLOWFLAT: {
                    String minF = e.field + "Min", maxF = e.field + "Max", durF = e.field + "DurationMin", chF = e.field + "Chance";
                    if (has(values, minF) && !has(values, durF)) break;
                    if (!(has(values, minF) || has(values, maxF) || has(pValues, minF) || has(pValues, maxF)
                            || has(sValues, minF) || has(sValues, maxF) || has(mValues, minF)
                            || has(mValues, maxF))) break;
                    earlyDrawer.draw();
                    double[] acc = { 0.0, 0.0 };
                    boolean anyDrawn = false;
                    Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                    double[] pcts = { baseJitterPct, pfxPct, sfxPct, modPct };
                    boolean[] active = { true, hasPrefix, hasSuffix, hasModifier };
                    for (int i = 0; i < 4; i++) {
                        if (!active[i]) continue;
                        Map<String, Double> src = srcs[i];
                        if (!has(src, minF) && !has(src, maxF)) continue;
                        if (i == 0 && isOffhand) continue;
                        double mn = get(src, minF), mx = get(src, maxF);
                        double jMn = Jitter.charJitter(mn, pcts[i], rng);
                        double jSpread = Jitter.charJitter(Math.max(0.0, mx - mn), pcts[i], rng);
                        if ((hasPrefix || hasSuffix || hasModifier) && has(src, chF)) {
                            double sMin = Jitter.applyScale(jMn, sp);
                            double sMax = trunc(sMin + jSpread);
                            sMin = trunc(sMin);
                            Double srcDur = has(src, durF) ? src.get(durF) : null;
                            procLines.add(new ProcLine(e.field, sMin, sMax == sMin ? null : sMax, srcDur, src.get(chF)));
                            continue;
                        }
                        anyDrawn = true;
                        acc[0] += jMn;
                        acc[1] += jSpread;
                    }
                    if (!anyDrawn) break;
                    double fMin = Jitter.applyScale(acc[0], sp);
                    result.put(minF, trunc(fMin));
                    result.put(maxF, trunc(fMin + acc[1]));
                    break;
                }
                case RETALFLAT: {
                    String minF = e.field + "Min", maxF = e.field + "Max";
                    if (!(has(values, minF) || has(values, maxF) || has(pValues, minF) || has(pValues, maxF)
                            || has(sValues, minF) || has(sValues, maxF) || has(mValues, minF)
                            || has(mValues, maxF))) break;
                    earlyDrawer.draw();
                    double rMin = 0.0, rSpread = 0.0;
                    Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                    double[] pcts = { baseJitterPct, pfxPct, sfxPct, modPct };
                    boolean[] active = { true, hasPrefix, hasSuffix, hasModifier };
                    double[] mins = { Double.NaN, Double.NaN, Double.NaN, Double.NaN };
                    double[] spreads = new double[4];
                    for (int i = 0; i < 4; i++) {
                        if (!active[i]) continue;
                        Map<String, Double> src = srcs[i];
                        if (!has(src, minF) && !has(src, maxF)) continue;
                        double mn = get(src, minF), mx = get(src, maxF);
                        mins[i] = Jitter.charJitter(mn, pcts[i], rng);
                        spreads[i] = Jitter.charJitter(Math.max(0.0, mx - mn), pcts[i], rng);
                    }
                    // A "N% Chance of ... Retaliation" source beside a plain one is its own line.
                    boolean split = chanceSplits(e.field, mins, srcs);
                    boolean anyPlain = false;
                    for (int i = 0; i < 4; i++) {
                        if (Double.isNaN(mins[i])) continue;
                        if (split && get(srcs[i], e.field + "Chance") > 0) {
                            double pMin = trunc(mins[i]), pMax = trunc(mins[i] + spreads[i]);
                            procLines.add(new ProcLine(e.field, pMin, pMax == pMin ? null : pMax,
                                    has(srcs[i], e.field + "DurationMin") ? srcs[i].get(e.field + "DurationMin") : null,
                                    srcs[i].get(e.field + "Chance")));
                            continue;
                        }
                        anyPlain = true;
                        rMin += mins[i];
                        rSpread += spreads[i];
                    }
                    if (split) splitChance.add(e.field + "Chance");
                    if (!anyPlain) break;
                    result.put(minF, trunc(rMin));
                    result.put(maxF, trunc(rMin + rSpread));
                    break;
                }
                case RETALDUR:
                case RETALREFLEX:
                case OFFREFLEX: {
                    String minF = e.field + "Min";
                    // A base retaliation over time with no duration is not a stat: the game neither
                    // shows nor rolls it (two faction focuses carry retaliationSlowFireMin alone). The
                    // same rule the damage over time already follows.
                    if (e.kind == Kind.RETALDUR && has(values, minF) && !has(values, e.field + "DurationMin")) break;
                    if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
                    earlyDrawer.draw();
                    double tot = 0.0;
                    String maxF = e.field + "Max";
                    if (e.kind == Kind.OFFREFLEX && (has(values, maxF) || has(pValues, maxF) || has(sValues, maxF) || has(mValues, maxF))) {
                        // A Min/Max pair (e.g. Malkadarr's Dreadblade, freeze 1-2 s): each source rolls its min and then
                        // its spread, as for flat damage, so the upper end is rolled rather than copied from the record.
                        double spread = 0.0;
                        Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                        double[] pcts = { baseJitterPct, pfxPct, sfxPct, modPct };
                        boolean[] active = { true, hasPrefix, hasSuffix, hasModifier };
                        for (int i = 0; i < 4; i++) {
                            if (!active[i] || !has(srcs[i], minF)) continue;
                            double mn = get(srcs[i], minF);
                            tot += Jitter.charJitter(mn, pcts[i], rng);
                            spread += Jitter.charJitter(Math.max(0.0, get(srcs[i], maxF) - mn), pcts[i], rng);
                        }
                        result.put(maxF, roundAway(tot) + roundAway(spread));
                    } else {
                        double[] parts = drawParts(minF, values, pValues, sValues, mValues, hasPrefix, hasSuffix, hasModifier,
                                baseJitterPct, pfxPct, sfxPct, modPct, rng);
                        Double t = splitChance(e.field, parts, asArray(values, pValues, sValues, mValues),
                                e.kind == Kind.RETALDUR ? SHAPE_ROUND : SHAPE_NONE, sp, procLines, splitChance);
                        if (t == null) break;
                        tot = t;
                    }

                    // Only a retaliation over time rounds its rolled value. A target's stun, freeze and the
                    // like keep the fraction: Juggernaut's 0.7 s stun rolls to the 1.7 s the game shows
                    // (rounded, it read 2), and every other base of theirs is whole.
                    result.put(minF, e.kind == Kind.RETALDUR ? roundAway(tot) : tot);
                    String[] comps = e.kind == Kind.RETALDUR ? new String[] { "DurationMin", "Chance" } : new String[] { "Chance" };
                    for (String comp : comps) {
                        String cf = e.field + comp;
                        if (splitChance.contains(cf)) continue;
                        if (has(values, cf)) result.put(cf, get(values, cf));
                        else if (has(pValues, cf)) result.put(cf, get(pValues, cf));
                        else if (has(sValues, cf)) result.put(cf, get(sValues, cf));
                        else if (has(mValues, cf)) result.put(cf, get(mValues, cf));
                    }
                    break;
                }
                case CONV: {
                    // Both conversion slots are drawn together, record by record: the base's first
                    // and second, then the prefix's, the suffix's and the modifier's. Drawn slot by
                    // slot instead (every record's first, then every record's second), an affixed
                    // item with a second base conversion read the draws crossed: c205_gun1h with
                    // b_wpn009 (Physical to Fire 27 and Fire to Acid 37 in game, 26 and 38) and
                    // c022_axe with ao012c (Physical to Aether 32 and Cold to Vitality 51, both 37).
                    if (e.field.endsWith("2")) break;
                    Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                    Map<String, String>[] texts = asTextArray(text, pText, sText, mText);
                    double[] pcts = { baseJitterPct, pfxPct, sfxPct, modPct };
                    boolean[] active = { true, hasPrefix, hasSuffix, hasModifier };
                    List<Map<String, Double>> accs = new ArrayList<Map<String, Double>>();
                    List<Map<String, String[]>> pairOfs = new ArrayList<Map<String, String[]>>();
                    String[] firstKeys = new String[CONV.length];
                    for (int f = 0; f < CONV.length; f++) {
                        accs.add(new LinkedHashMap<String, Double>());
                        pairOfs.add(new HashMap<String, String[]>());
                    }
                    for (int i = 0; i < 4; i++) {
                        if (!active[i]) continue;
                        for (int f = 0; f < CONV.length; f++) {
                            String field = CONV[f];
                            String sfx = field.endsWith("2") ? "2" : "";
                            double v = get(srcs[i], field);
                            String inType = texts[i].get("conversionInType" + sfx);
                            String outType = texts[i].get("conversionOutType" + sfx);
                            if (inType == null || inType.isEmpty() || v == 0.0) continue;
                            earlyDrawer.draw();
                            String key = inType + " " + (outType == null ? "" : outType);
                            Map<String, Double> acc = accs.get(f);
                            if (!acc.containsKey(key)) {
                                if (firstKeys[f] == null) firstKeys[f] = key;
                                pairOfs.get(f).put(key, new String[] { inType, outType == null ? "" : outType });
                            }
                            acc.put(key, (acc.containsKey(key) ? acc.get(key) : 0.0) + Jitter.conversion(v, pcts[i], rng));
                        }
                    }
                    // Each field carries its first pair, as it always has; every pair, the first
                    // included, is also listed with its damage types so none is lost.
                    for (int f = 0; f < CONV.length; f++) {
                        if (firstKeys[f] == null) continue;
                        Map<String, Double> acc = accs.get(f);
                        result.put(CONV[f], acc.get(firstKeys[f]));
                        for (Map.Entry<String, Double> kv : acc.entrySet()) {
                            String[] pr = pairOfs.get(f).get(kv.getKey());
                            conversionLines.add(new ConversionLine(CONV[f], pr[0], pr[1], kv.getValue()));
                        }
                    }
                    break;
                }
                case LEECH: {
                    String minF = e.field + "Min";
                    if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
                    earlyDrawer.draw();
                    double[] parts = drawParts(minF, values, pValues, sValues, mValues, hasPrefix, hasSuffix, hasModifier,
                            baseJitterPct, pfxPct, sfxPct, modPct, rng);
                    Double tot = splitChance(e.field, parts, asArray(values, pValues, sValues, mValues), SHAPE_NONE, sp,
                            procLines, splitChance);
                    if (tot != null) result.put(minF, tot);
                    break;
                }
                case OFFSLOW: {
                    String minF = e.field + "Min";
                    if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
                    earlyDrawer.draw();
                    double[] parts = drawParts(minF, values, pValues, sValues, mValues, hasPrefix, hasSuffix, hasModifier,
                            baseJitterPct, pfxPct, sfxPct, modPct, rng);
                    int shape = e.scales ? SHAPE_SCALE : SHAPE_ROUND;
                    Double tot = splitChance(e.field, parts, asArray(values, pValues, sValues, mValues), shape, sp,
                            procLines, splitChance);
                    if (tot == null) break;
                    result.put(minF, shape(shape, tot, sp));
                    for (String comp : new String[] { "DurationMin", "Chance" }) {
                        String cf = e.field + comp;
                        if (splitChance.contains(cf)) continue;
                        if (has(values, cf)) result.put(cf, get(values, cf));
                        else if (has(pValues, cf)) result.put(cf, get(pValues, cf));
                        else if (has(sValues, cf)) result.put(cf, get(sValues, cf));
                        else if (has(mValues, cf)) result.put(cf, get(mValues, cf));
                    }
                    break;
                }
                case OFFREDUC: {
                    String minF = e.field + "Min", durF = e.field + "DurationMin";
                    if (!(has(values, minF) || has(pValues, minF) || has(sValues, minF) || has(mValues, minF))) break;
                    earlyDrawer.draw();
                    double[] parts = drawParts(minF, values, pValues, sValues, mValues, hasPrefix, hasSuffix, hasModifier,
                            baseJitterPct, pfxPct, sfxPct, modPct, rng);
                    Double tot = splitChance(e.field, parts, asArray(values, pValues, sValues, mValues), SHAPE_NONE, sp,
                            procLines, splitChance);
                    if (tot == null) break;
                    result.put(minF, tot);
                    if (has(values, durF)) result.put(durF, get(values, durF));
                    else if (has(pValues, durF)) result.put(durF, get(pValues, durF));
                    else if (has(sValues, durF)) result.put(durF, get(sValues, durF));
                    else if (has(mValues, durF)) result.put(durF, get(mValues, durF));
                    break;
                }
                default: {
                    String f = e.field;
                    if (e.kind == Kind.DEF && f.equals(AFFIX_ARMOR)) {
                        double armor = 0.0;
                        boolean anyArmor = false;
                        Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                        boolean[] active = { false, hasPrefix, hasSuffix, hasModifier };
                        // An affix's defensiveBonusProtection is the same armour: drawn in this slot at the same
                        // 20%, added to the same "+N Armor" line (82 game-built items with an a036a/a043a/a048a
                        // suffix; all 82 shown values, and the resistances after them, match only this way, not
                        // at the affix's own jitter). On a base record it stays fixed and takes no draw.
                        for (int i = 1; i < 4; i++) {
                            if (!active[i]) continue;
                            for (String af : new String[] { f, AFFIX_BONUS_ARMOR }) {
                                if (!has(srcs[i], af)) continue;
                                if (!anyArmor) earlyDrawer.draw();
                                anyArmor = true;
                                armor += Jitter.charJitter(get(srcs[i], af), AFFIX_ARMOR_JITTER, rng);
                            }
                        }
                        if (anyArmor) result.put(AFFIX_ARMOR_FIELD, armor);
                        break;
                    }
                    if (!(has(values, f) || has(pValues, f) || has(sValues, f) || has(mValues, f))) break;
                    if (e.kind != Kind.CHAR) earlyDrawer.draw();
                    double pv = get(pValues, f), sv = get(sValues, f), mv = get(mValues, f), bv = get(values, f);
                    if (e.kind == Kind.DMG && handledDur.contains(f)) break;
                    if (e.kind == Kind.DMG && f.startsWith("offensiveSlow") && f.endsWith("Modifier") && !f.endsWith("DurationModifier")) {
                        String durF = f.substring(0, f.length() - "Modifier".length()) + "DurationModifier";
                        if (has(values, durF) || has(pValues, durF) || has(sValues, durF)) {
                            double vTot = 0.0, dTot = 0.0;
                            Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                            double[] pcts = { baseJitterPct, pfxPct, sfxPct, modPct };
                            boolean[] active = { true, hasPrefix, hasSuffix, hasModifier };
                            for (int i = 0; i < 4; i++) {
                                if (!active[i]) continue;
                                vTot += Jitter.charJitter(get(srcs[i], f), pcts[i], rng);
                                dTot += Jitter.charJitter(get(srcs[i], durF), pcts[i], rng);
                            }
                            result.put(f, e.scales ? Jitter.applyScale(vTot, sp) : vTot);
                            result.put(durF, Jitter.applyScale(dTot, sp));
                            handledDur.add(durF);
                            break;
                        }
                    }
                    double pj, sj, mj, bj;
                    if (e.kind == Kind.SKILL) {
                        boolean early = SKILL_EARLY.contains(f) && (pfxHasSkill || sfxHasSkill || baseHasSkill);
                        if (early) {
                            mj = hasModifier ? Jitter.skillJitter(mv, modPct, rng) : 0.0;
                            bj = baseHasSkill ? (skillEarly.containsKey("B:" + f) ? skillEarly.get("B:" + f) : 0.0)
                                    : Jitter.skillJitter(bv, baseJitterPct, rng);
                            double[] parts = {
                                has(values, f) ? bj : Double.NaN,
                                skillEarly.containsKey("P:" + f) ? skillEarly.get("P:" + f) : Double.NaN,
                                skillEarly.containsKey("S:" + f) ? skillEarly.get("S:" + f) : Double.NaN,
                                hasModifier && has(mValues, f) ? mj : Double.NaN };
                            Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                            if (chanceSplits(f, parts, srcs)) {
                                Double t = splitChance(f, parts, srcs, SHAPE_NONE, sp, procLines, splitChance);
                                if (t != null) result.put(f, t);
                                break;
                            }
                            result.put(f, (skillEarly.containsKey(f) ? skillEarly.get(f) : 0.0) + mj + bj);
                            break;
                        }
                        pj = hasPrefix ? Jitter.skillJitter(pv, pfxPct, rng) : 0.0;
                        sj = hasSuffix ? Jitter.skillJitter(sv, sfxPct, rng) : 0.0;
                        mj = hasModifier ? Jitter.skillJitter(mv, modPct, rng) : 0.0;
                        bj = Jitter.skillJitter(bv, baseJitterPct, rng);
                    } else if (e.kind == Kind.DMG || e.kind == Kind.DEF || e.kind == Kind.RETALMOD) {
                        // DMG, DEF AND RETALMOD draw base FIRST, then prefix, then suffix (the
                        // retaliation store is base-first: base loaded/jittered before affixes, then
                        // merged by summing). Only matters when 2+ sources carry the same field.
                        bj = Jitter.charJitter(bv, baseJitterPct, rng);
                        pj = hasPrefix ? Jitter.charJitter(pv, pfxPct, rng) : 0.0;
                        sj = hasSuffix ? Jitter.charJitter(sv, sfxPct, rng) : 0.0;
                        mj = hasModifier ? Jitter.charJitter(mv, modPct, rng) : 0.0;
                    } else {
                        pj = hasPrefix ? Jitter.charJitter(pv, pfxPct, rng) : 0.0;
                        sj = hasSuffix ? Jitter.charJitter(sv, sfxPct, rng) : 0.0;
                        mj = hasModifier ? Jitter.charJitter(mv, modPct, rng) : 0.0;
                        bj = Jitter.charJitter(bv, baseJitterPct, rng);
                    }
                    if (!MODIFIER_CHANCE_SPLIT_FIELDS.contains(f)) {
                        // A "N% Chance of ..." source beside a plain one of the same stat is its own line.
                        double[] parts = {
                            has(values, f) ? bj : Double.NaN,
                            hasPrefix && has(pValues, f) ? pj : Double.NaN,
                            hasSuffix && has(sValues, f) ? sj : Double.NaN,
                            hasModifier && has(mValues, f) ? mj : Double.NaN };
                        Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                        if (chanceSplits(f, parts, srcs)) {
                            Double t = splitChance(f, parts, srcs, e.scales ? SHAPE_SCALE : SHAPE_NONE, sp,
                                    procLines, splitChance);
                            if (t != null) result.put(f, e.scales ? Jitter.applyScale(t, sp) : t);
                            break;
                        }
                    }
                    if (MODIFIER_CHANCE_SPLIT_FIELDS.contains(f) && (hasPrefix || hasSuffix || hasModifier)) {
                        String chF = f + "Chance";
                        double tot = 0.0;
                        boolean any = false;
                        Map<String, Double>[] srcs = asArray(values, pValues, sValues, mValues);
                        double[] js = { bj, pj, sj, mj };
                        for (int i = 0; i < 4; i++) {
                            Map<String, Double> src = srcs[i];
                            if (!has(src, f)) continue;
                            if (has(src, chF) && get(src, chF) > 0) {
                                procLines.add(new ProcLine(f, e.scales ? Jitter.applyScale(js[i], sp) : js[i], null, null, src.get(chF)));
                            } else {
                                any = true;
                                tot += js[i];
                            }
                        }
                        if (any) result.put(f, e.scales ? Jitter.applyScale(tot, sp) : tot);
                        break;
                    }
                    double total = pj + sj + mj + bj;
                    result.put(f, e.scales ? Jitter.applyScale(total, sp) : total);
                    break;
                }
            }
        }

        List<String> unmodeled = new ArrayList<String>();
        Set<String> allFields = new HashSet<String>(values.keySet());
        allFields.addAll(pValues.keySet());
        allFields.addAll(sValues.keySet());
        allFields.addAll(mValues.keySet());
        for (String field : allFields) {
            if (result.containsKey(field)) continue;
            if (splitChance.contains(field)) continue;
            if (isFixed(field) && startsWithAny(field, STAT_PREFIXES)) {
                // Energy Regenerated per second does not roll, but every source of it adds up: the
                // game shows a base's 3.8 and a prefix's 1.8 as 5.6 (32 items, every one a sum).
                // The other fixed fields keep the first source's value, as before.
                if (field.equals("characterManaRegen")) {
                    result.put(field, get(values, field) + get(pValues, field) + get(sValues, field) + get(mValues, field));
                } else if (has(values, field)) result.put(field, get(values, field));
                else if (has(pValues, field)) result.put(field, get(pValues, field));
                else if (has(sValues, field)) result.put(field, get(sValues, field));
                else if (has(mValues, field)) result.put(field, get(mValues, field));
            } else if (isConcerning(field)) {
                unmodeled.add(field);
            }
        }
        Collections.sort(unmodeled);

        return new Result(result, unmodeled, procLines, conversionLines);
    }

    private static final int SHAPE_NONE = 0, SHAPE_ROUND = 1, SHAPE_SCALE = 2;

    private static double shape(int shape, double v, double sp) {
        if (shape == SHAPE_SCALE) return Jitter.applyScale(v, sp);
        if (shape == SHAPE_ROUND) return roundAway(v);
        return v;
    }

    /**
     * Each source's jittered value for a single-value field, drawn base, prefix, suffix, modifier;
     * NaN for a source that does not carry it (and so draws nothing).
     */
    private static double[] drawParts(String key, Map<String, Double> values, Map<String, Double> pValues,
                                      Map<String, Double> sValues, Map<String, Double> mValues,
                                      boolean hasPrefix, boolean hasSuffix, boolean hasModifier,
                                      double baseJitterPct, double pfxPct, double sfxPct, double modPct,
                                      MinstdRandom rng) {
        double[] parts = { Double.NaN, Double.NaN, Double.NaN, Double.NaN };
        if (has(values, key)) parts[0] = Jitter.charJitter(get(values, key), baseJitterPct, rng);
        if (hasPrefix && has(pValues, key)) parts[1] = Jitter.charJitter(get(pValues, key), pfxPct, rng);
        if (hasSuffix && has(sValues, key)) parts[2] = Jitter.charJitter(get(sValues, key), sfxPct, rng);
        if (hasModifier && has(mValues, key)) parts[3] = Jitter.charJitter(get(mValues, key), modPct, rng);
        return parts;
    }

    /**
     * True when a "N% Chance of ..." source sits beside another source of the same stat. The game
     * shows the chance source on its own line then, never added into the other's figure: measured
     * in game on a Maleficus whose prefix gives 13 Reduced target's Resistances and whose suffix
     * gives an 8% Chance of 23 (two lines, not 36).
     */
    private static boolean chanceSplits(String field, double[] parts, Map<String, Double>[] srcs) {
        int n = 0, c = 0;
        for (int i = 0; i < 4; i++) {
            if (Double.isNaN(parts[i])) continue;
            n++;
            if (get(srcs[i], field + "Chance") > 0) c++;
        }
        return n >= 2 && c > 0;
    }

    /**
     * Sums the sources' parts, except that when {@link #chanceSplits} holds each chance-bearing
     * source becomes its own proc line (its value shaped as the total would be). Returns the total
     * of the parts left, or null when none is left.
     */
    private static Double splitChance(String field, double[] parts, Map<String, Double>[] srcs, int shape, double sp,
                                      List<ProcLine> procLines, Set<String> splitChance) {
        boolean split = chanceSplits(field, parts, srcs);
        double tot = 0.0;
        boolean any = false;
        for (int i = 0; i < 4; i++) {
            if (Double.isNaN(parts[i])) continue;
            if (split && get(srcs[i], field + "Chance") > 0) {
                String durF = field + "DurationMin";
                procLines.add(new ProcLine(field, shape(shape, parts[i], sp), null,
                        has(srcs[i], durF) ? srcs[i].get(durF) : null, srcs[i].get(field + "Chance")));
                continue;
            }
            any = true;
            tot += parts[i];
        }
        if (split) splitChance.add(field + "Chance");
        return any ? Double.valueOf(tot) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Double>[] asArray(Map<String, Double> a, Map<String, Double> b,
                                                 Map<String, Double> c, Map<String, Double> d) {
        return new Map[] { a, b, c, d };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String>[] asTextArray(Map<String, String> a, Map<String, String> b,
                                                     Map<String, String> c, Map<String, String> d) {
        return new Map[] { a, b, c, d };
    }

    /** Encapsulates the deferred "affix skill fields draw early" step so it can fire once, lazily. */
    private static final class SkillEarlyDrawer {
        private final boolean[] done;
        private final Map<String, Double> skillEarly;
        private final boolean pfxHasSkill, sfxHasSkill, baseHasSkill;
        private final Map<String, Double> values, pValues, sValues;
        private final double basePct, pfxPct, sfxPct;
        private final MinstdRandom rng;

        SkillEarlyDrawer(boolean[] done, Map<String, Double> skillEarly, boolean pfxHasSkill, boolean sfxHasSkill,
                         boolean baseHasSkill, Map<String, Double> values, Map<String, Double> pValues,
                         Map<String, Double> sValues, double basePct, double pfxPct, double sfxPct, MinstdRandom rng) {
            this.done = done;
            this.skillEarly = skillEarly;
            this.pfxHasSkill = pfxHasSkill;
            this.sfxHasSkill = sfxHasSkill;
            this.baseHasSkill = baseHasSkill;
            this.values = values;
            this.basePct = basePct;
            this.pValues = pValues;
            this.sValues = sValues;
            this.pfxPct = pfxPct;
            this.sfxPct = sfxPct;
            this.rng = rng;
        }

        void draw() {
            if (done[0]) return;
            done[0] = true;
            // A relic's own part (kept apart from the affix sum; a relic carries no affixes, so
            // where it falls against theirs has never been seen).
            if (baseHasSkill) {
                for (String f : SKILL_EARLY) {
                    if (values.containsKey(f)) skillEarly.put("B:" + f, Jitter.skillJitter(values.get(f), basePct, rng));
                }
            }
            if (pfxHasSkill) {
                for (String f : SKILL_EARLY) {
                    if (pValues.containsKey(f)) {
                        double j = Jitter.skillJitter(pValues.get(f), pfxPct, rng);
                        skillEarly.put(f, (skillEarly.containsKey(f) ? skillEarly.get(f) : 0.0) + j);
                        skillEarly.put("P:" + f, j);
                    }
                }
            }
            if (sfxHasSkill) {
                for (String f : SKILL_EARLY) {
                    if (sValues.containsKey(f)) {
                        double j = Jitter.skillJitter(sValues.get(f), sfxPct, rng);
                        skillEarly.put(f, (skillEarly.containsKey(f) ? skillEarly.get(f) : 0.0) + j);
                        skillEarly.put("S:" + f, j);
                    }
                }
            }
        }
    }
}
