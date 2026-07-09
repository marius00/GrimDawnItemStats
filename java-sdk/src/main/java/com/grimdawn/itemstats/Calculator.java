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
 * <p>Supply the raw stat fields for the item's base record and (optionally) its prefix and suffix
 * affix records as plain {@code field -> value} maps, exactly as parsed from the game database.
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

    /** One rolled stat: the field name and its final, seed-applied value. */
    public static final class StatEntry {
        public final String field;
        public final double value;

        StatEntry(String field, double value) {
            this.field = field;
            this.value = value;
        }

        @Override
        public String toString() {
            return field + "=" + value;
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
        if (baseStats == null) {
            throw new IllegalArgumentException("baseStats is required");
        }

        Parsed b = parse(baseStats);
        Parsed p = prefix == null ? null : parse(prefix);
        Parsed s = suffix == null ? null : parse(suffix);

        ItemStatEngine.Result r = ItemStatEngine.compute(
                b.values, b.text, seed,
                p == null ? null : p.values, p == null ? null : p.text,
                s == null ? null : s.values, s == null ? null : s.text);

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
        for (ItemStatEngine.ProcLine pl : r.procLines) {
            if (pl.min != null) {
                entries.add(new StatEntry(pl.field, pl.min));
            }
        }
        return entries;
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
