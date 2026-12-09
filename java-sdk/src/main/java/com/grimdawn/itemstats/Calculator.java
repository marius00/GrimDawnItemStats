package com.grimdawn.itemstats;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * High-level entry point for computing an item's real, seed-applied stats.
 *
 * <p>Supply the raw stat fields for the item's base record and (optionally) its prefix, suffix and
 * modifier records as plain {@code field -> value} maps, exactly as parsed from the game database.
 * Every value is given as a string: numeric fields are parsed automatically and the few text
 * fields (e.g. the conversion in/out damage types) are used as-is.
 *
 * <p>The result is the list of rolled stats in the game's draw order. It is a list rather than a
 * map so the original sequence is preserved and the rare repeated "chance of" proc lines are not
 * lost.
 */
public final class Calculator {

    private Calculator() {
    }

    /**
     * One rolled stat: the field name and its final, seed-applied value.
     *
     * <p>Two kinds of line carry more than a value, and the extra fields are null on every other:
     * <ul>
     * <li>A "N% Chance of ..." proc that stays on its own line ({@code chance} set). {@code field} is
     * the stat's base name (e.g. {@code offensiveSlowPhysical}), {@code value} its rolled minimum
     * (per second for damage over time), {@code max} its rolled maximum when it differs, and
     * {@code durationMin} the duration in seconds when it has one.</li>
     * <li>A damage conversion ({@code inType} set). An item can convert more than one pair of damage
     * types under the same field; each pair is its own entry, the first under the plain field as
     * before.</li>
     * </ul>
     */
    public static final class StatEntry {
        public final String field;
        public final double value;
        public final Double chance;
        public final Double max;
        public final Double durationMin;
        public final String inType;
        public final String outType;

        StatEntry(String field, double value) {
            this(field, value, null, null, null, null, null);
        }

        StatEntry(String field, double value, Double chance, Double max, Double durationMin,
                  String inType, String outType) {
            this.field = field;
            this.value = value;
            this.chance = chance;
            this.max = max;
            this.durationMin = durationMin;
            this.inType = inType;
            this.outType = outType;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(field).append('=').append(value);
            if (max != null) sb.append('-').append(max);
            if (chance != null) sb.append(" (").append(chance).append("% chance");
            if (chance != null && durationMin != null) sb.append(", ").append(durationMin).append(" s");
            if (chance != null) sb.append(')');
            if (inType != null) sb.append(" (").append(inType).append(" to ").append(outType).append(')');
            return sb.toString();
        }
    }

    /**
     * Rolls the item's stats from its raw stat maps and seed.
     *
     * @param baseStats the base item record's fields ({@code field -> value}); required
     * @param prefix    the prefix affix record's fields, or {@code null} if the item has none
     * @param suffix    the suffix affix record's fields, or {@code null} if the item has none
     * @param seed      the item's seed (treated as an unsigned 32-bit value)
     * @return the rolled stats in draw order
     */
    public static List<StatEntry> calculate(Map<String, String> baseStats, Map<String, String> prefix,
                                            Map<String, String> suffix, long seed) {
        return calculate(baseStats, prefix, suffix, seed, null);
    }

    /**
     * As above, plus the modifier record: a crafted item's blacksmith bonus.
     *
     * @param modifier the modifier record's fields, or {@code null} if the item has none
     */
    public static List<StatEntry> calculate(Map<String, String> baseStats, Map<String, String> prefix,
                                            Map<String, String> suffix, long seed,
                                            Map<String, String> modifier) {
        if (baseStats == null) {
            throw new IllegalArgumentException("baseStats is required");
        }

        Parsed b = parse(baseStats);
        Parsed p = prefix == null ? null : parse(prefix);
        Parsed s = suffix == null ? null : parse(suffix);
        Parsed m = modifier == null ? null : parse(modifier);

        ItemStatEngine.Result r = ItemStatEngine.compute(
                b.values, b.text, seed,
                p == null ? null : p.values, p == null ? null : p.text,
                s == null ? null : s.values, s == null ? null : s.text,
                m == null ? null : m.values, m == null ? null : m.text);

        Map<String, List<ItemStatEngine.ConversionLine>> conversions =
                new HashMap<String, List<ItemStatEngine.ConversionLine>>();
        for (ItemStatEngine.ConversionLine c : r.conversionLines) {
            if (!conversions.containsKey(c.field)) conversions.put(c.field, new ArrayList<ItemStatEngine.ConversionLine>());
            conversions.get(c.field).add(c);
        }

        List<StatEntry> entries = new ArrayList<StatEntry>();
        Set<String> emitted = new HashSet<String>();

        for (String key : ItemStatEngine.DRAW_ORDER_KEYS) {
            if (r.stats.containsKey(key) && emitted.add(key)) {
                addEntry(entries, key, r.stats.get(key), conversions);
            }
        }
        for (Map.Entry<String, Double> kv : r.stats.entrySet()) {
            if (emitted.add(kv.getKey())) {
                addEntry(entries, kv.getKey(), kv.getValue(), conversions);
            }
        }
        for (ItemStatEngine.ProcLine pl : r.procLines) {
            if (pl.min != null) {
                entries.add(new StatEntry(pl.field, pl.min, pl.chance, pl.max, pl.durationMin, null, null));
            }
        }
        return entries;
    }

    /** A plain stat, or for a conversion field one entry per damage-type pair, first pair first. */
    private static void addEntry(List<StatEntry> entries, String key, double value,
                                 Map<String, List<ItemStatEngine.ConversionLine>> conversions) {
        List<ItemStatEngine.ConversionLine> pairs = conversions.get(key);
        if (pairs == null || pairs.isEmpty()) {
            entries.add(new StatEntry(key, value));
            return;
        }
        for (ItemStatEngine.ConversionLine c : pairs) {
            entries.add(new StatEntry(key, c.value, null, null, null, c.inType, c.outType));
        }
    }

    /**
     * Rolls the item's "Bonus to All Pets" block.
     *
     * <p>An item's base record, prefix and suffix can each carry a {@code petBonusName} field
     * naming a pet bonus record; pass the stat map of each record that has one. Every source rolls
     * from its own stream primed with the ITEM seed, so the pet block is independent of the item's
     * own stats, and contributions from several sources are summed per field.
     *
     * @param basePetStats   fields of the record named by the BASE record's {@code petBonusName},
     *                       or {@code null}
     * @param prefixPetStats fields of the record named by the PREFIX's {@code petBonusName}, or
     *                       {@code null}
     * @param prefix         the prefix affix record's own fields; its {@code lootRandomizerJitter}
     *                       is the jitter for {@code prefixPetStats}
     * @param suffixPetStats fields of the record named by the SUFFIX's {@code petBonusName}, or
     *                       {@code null}
     * @param suffix         the suffix affix record's own fields; its {@code lootRandomizerJitter}
     *                       is the jitter for {@code suffixPetStats}
     * @param seed           the item's seed
     * @return the rolled pet stats in draw order; empty when the item has no pet bonus
     */
    public static List<StatEntry> calculatePetBonus(Map<String, String> basePetStats,
                                                    Map<String, String> prefixPetStats, Map<String, String> prefix,
                                                    Map<String, String> suffixPetStats, Map<String, String> suffix,
                                                    long seed) {
        List<ItemStatEngine.PetBonusSource> sources = new ArrayList<ItemStatEngine.PetBonusSource>();
        if (basePetStats != null) {
            Parsed pet = parse(basePetStats);
            sources.add(new ItemStatEngine.PetBonusSource(pet.values, pet.text, BASE_RECORD_JITTER_PERCENT));
        }
        if (prefixPetStats != null) {
            Parsed pet = parse(prefixPetStats);
            sources.add(new ItemStatEngine.PetBonusSource(pet.values, pet.text, affixJitter(prefix)));
        }
        if (suffixPetStats != null) {
            Parsed pet = parse(suffixPetStats);
            sources.add(new ItemStatEngine.PetBonusSource(pet.values, pet.text, affixJitter(suffix)));
        }
        if (sources.isEmpty()) {
            return new ArrayList<StatEntry>();
        }

        ItemStatEngine.Result r = ItemStatEngine.computePetBonus(sources, seed);

        List<StatEntry> entries = new ArrayList<StatEntry>();
        Set<String> emitted = new HashSet<String>();
        for (String key : ItemStatEngine.DRAW_ORDER_KEYS) {
            if (r.stats.containsKey(key) && emitted.add(key)) {
                entries.add(new StatEntry(key, r.stats.get(key)));
            }
        }
        for (Map.Entry<String, Double> kv : r.stats.entrySet()) {
            if (emitted.add(kv.getKey())) {
                entries.add(new StatEntry(kv.getKey(), kv.getValue()));
            }
        }
        return entries;
    }

    /** The jitter percent an item's own base record rolls at. */
    private static final double BASE_RECORD_JITTER_PERCENT = 20.0;

    /**
     * An affix rolls its contributions at its own {@code lootRandomizerJitter}; a record without
     * that field does not jitter at all (fixed value, no draw).
     */
    private static double affixJitter(Map<String, String> affix) {
        if (affix == null) {
            return 0.0;
        }
        Double pct = tryParse(affix.get("lootRandomizerJitter"));
        return pct == null ? 0.0 : pct.doubleValue();
    }

    private static final class Parsed {
        final Map<String, Double> values = new HashMap<String, Double>();
        final Map<String, String> text = new HashMap<String, String>();
    }

    private static Parsed parse(Map<String, String> dict) {
        Parsed out = new Parsed();
        for (Map.Entry<String, String> kv : dict.entrySet()) {
            String raw = kv.getValue();
            Double num = tryParse(raw);
            if (num != null) {
                out.values.put(kv.getKey(), num);
            } else {
                out.values.put(kv.getKey(), 0.0);
                if (raw != null && !raw.isEmpty()) {
                    out.text.put(kv.getKey(), raw);
                }
            }
        }
        return out;
    }

    private static Double tryParse(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            return Double.valueOf(Double.parseDouble(raw.trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
