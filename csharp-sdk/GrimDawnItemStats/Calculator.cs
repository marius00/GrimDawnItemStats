using System.Globalization;

namespace GrimDawnItemStats;

/// <summary>
/// High-level entry point for computing an item's real, seed-applied stats.
///
/// You supply the raw stat fields for the item's base record and (optionally) its prefix, suffix
/// and modifier (blacksmith bonus) records as plain <c>field → value</c> dictionaries — exactly the data you already
/// have from parsing the game database. Every value is passed as a string: numeric fields are
/// parsed internally, and the handful of text fields (e.g. the conversion in/out damage types)
/// are used as-is.
///
/// The result is the list of rolled stats in the game's draw order. It is a list rather than a
/// dictionary so the original sequence is preserved and so the rare "chance of" proc lines (which
/// can repeat a field name) are not lost.
/// </summary>
public static class Calculator
{
    /// <summary>One rolled stat: the DB field name and its final, seed-applied value.</summary>
    /// <remarks>
    /// Two kinds of line carry more than a value, and the extra properties are null on every other:
    /// a "N% Chance of ..." proc that stays on its own line (<see cref="Chance"/> set; <see cref="Field"/>
    /// is the stat's base name, e.g. <c>offensiveSlowPhysical</c>, <see cref="Value"/> its rolled
    /// minimum — per second for damage over time — <see cref="Max"/> its rolled maximum when it
    /// differs, <see cref="DurationMin"/> its duration in seconds when it has one); and a damage
    /// conversion (<see cref="InType"/> set). An item can convert more than one pair of damage types
    /// under the same field; each pair is its own entry, the first under the plain field as before.
    /// </remarks>
    public readonly record struct StatEntry(string Field, double Value)
    {
        public double? Chance { get; init; }
        public double? Max { get; init; }
        public double? DurationMin { get; init; }
        public string? InType { get; init; }
        public string? OutType { get; init; }
    }

    /// <summary>
    /// Rolls the item's stats from its raw stat dictionaries and seed.
    /// </summary>
    /// <param name="baseStats">The base item record's fields (<c>field → value</c>). Required.</param>
    /// <param name="prefix">The prefix affix record's fields, or <c>null</c> if the item has none.</param>
    /// <param name="suffix">The suffix affix record's fields, or <c>null</c> if the item has none.</param>
    /// <param name="seed">The item's seed.</param>
    /// <param name="modifier">The modifier record's fields (a crafted item's blacksmith bonus), or
    /// <c>null</c> if the item has none.</param>
    /// <returns>The rolled stats in draw order.</returns>
    public static IReadOnlyList<StatEntry> Calculate(
        IReadOnlyDictionary<string, string> baseStats,
        IReadOnlyDictionary<string, string>? prefix,
        IReadOnlyDictionary<string, string>? suffix,
        uint seed,
        IReadOnlyDictionary<string, string>? modifier = null)
    {
        if (baseStats is null) throw new ArgumentNullException(nameof(baseStats));

        var result = ItemStatEngine.Compute(
            ToInputStats(baseStats),
            seed,
            prefixStats: prefix is null ? null : ToInputStats(prefix),
            suffixStats: suffix is null ? null : ToInputStats(suffix),
            modifierStats: modifier is null ? null : ToInputStats(modifier));

        var entries = new List<StatEntry>();
        var emitted = new HashSet<string>(StringComparer.Ordinal);
        var conversions = new Dictionary<string, List<ItemStatEngine.ConversionLine>>(StringComparer.Ordinal);
        if (result.ConversionLines is { Count: > 0 })
            foreach (var c in result.ConversionLines)
            {
                if (!conversions.TryGetValue(c.Field, out var list)) conversions[c.Field] = list = new();
                list.Add(c);
            }

        // A plain stat, or for a conversion field one entry per damage-type pair, first pair first.
        void Add(string key, double value)
        {
            if (conversions.TryGetValue(key, out var pairs) && pairs.Count > 0)
                foreach (var c in pairs)
                    entries.Add(new StatEntry(key, c.Value) { InType = c.InType, OutType = c.OutType });
            else
                entries.Add(new StatEntry(key, value));
        }

        // Modeled fields first, in the exact order the game draws them.
        foreach (var key in ItemStatEngine.DrawOrderKeys)
            if (result.Stats.TryGetValue(key, out var v) && emitted.Add(key))
                Add(key, v);

        // Any remaining fields (fixed / zero-draw values echoed at base) after the ordered block.
        foreach (var kv in result.Stats)
            if (emitted.Add(kv.Key))
                Add(kv.Key, kv.Value);

        // Chance-bearing "N% Chance of ..." proc contributions are separate lines that are not
        // merged into the totals above; append them, with their chance, range and duration.
        if (result.ProcLines is { Count: > 0 })
            foreach (var p in result.ProcLines)
                if (p.Min is { } min)
                    entries.Add(new StatEntry(p.Field, min) { Chance = p.Chance, Max = p.Max, DurationMin = p.DurationMin });

        return entries;
    }

    /// <summary>
    /// Rolls the item's "Bonus to All Pets" block.
    /// </summary>
    /// <remarks>
    /// An item's base record, prefix and suffix can each carry a <c>petBonusName</c> field naming a
    /// pet bonus record; pass the stat dictionary of each record that has one. Every source rolls
    /// from its own stream primed with the ITEM seed, so the pet block is independent of the item's
    /// own stats, and contributions from several sources are summed per field.
    /// </remarks>
    /// <param name="basePetStats">Fields of the record named by the BASE record's
    /// <c>petBonusName</c>, or <c>null</c>.</param>
    /// <param name="prefixPetStats">Fields of the record named by the PREFIX's
    /// <c>petBonusName</c>, or <c>null</c>.</param>
    /// <param name="prefix">The prefix affix record's own fields — its
    /// <c>lootRandomizerJitter</c> is the jitter for <paramref name="prefixPetStats"/>.</param>
    /// <param name="suffixPetStats">Fields of the record named by the SUFFIX's
    /// <c>petBonusName</c>, or <c>null</c>.</param>
    /// <param name="suffix">The suffix affix record's own fields — its
    /// <c>lootRandomizerJitter</c> is the jitter for <paramref name="suffixPetStats"/>.</param>
    /// <param name="seed">The item's seed.</param>
    /// <returns>The rolled pet stats in draw order; empty when the item has no pet bonus.</returns>
    public static IReadOnlyList<StatEntry> CalculatePetBonus(
        IReadOnlyDictionary<string, string>? basePetStats,
        IReadOnlyDictionary<string, string>? prefixPetStats,
        IReadOnlyDictionary<string, string>? prefix,
        IReadOnlyDictionary<string, string>? suffixPetStats,
        IReadOnlyDictionary<string, string>? suffix,
        uint seed)
    {
        var sources = new List<ItemStatEngine.PetBonusSource>();
        if (basePetStats is not null)
            sources.Add(new ItemStatEngine.PetBonusSource(ToInputStats(basePetStats).ToList(), BaseRecordJitterPercent));
        if (prefixPetStats is not null)
            sources.Add(new ItemStatEngine.PetBonusSource(ToInputStats(prefixPetStats).ToList(), AffixJitter(prefix)));
        if (suffixPetStats is not null)
            sources.Add(new ItemStatEngine.PetBonusSource(ToInputStats(suffixPetStats).ToList(), AffixJitter(suffix)));

        if (sources.Count == 0) return Array.Empty<StatEntry>();

        var result = ItemStatEngine.ComputePetBonus(sources, seed);

        var entries = new List<StatEntry>();
        var emitted = new HashSet<string>(StringComparer.Ordinal);

        foreach (var key in ItemStatEngine.DrawOrderKeys)
            if (result.Stats.TryGetValue(key, out var v) && emitted.Add(key))
                entries.Add(new StatEntry(key, v));

        foreach (var kv in result.Stats)
            if (emitted.Add(kv.Key))
                entries.Add(new StatEntry(kv.Key, kv.Value));

        return entries;
    }

    /// <summary>The jitter percent an item's own base record rolls at.</summary>
    private const double BaseRecordJitterPercent = 20.0;

    /// <summary>An affix rolls its contributions at its own <c>lootRandomizerJitter</c>; a record
    /// without that field does not jitter at all (fixed value, no draw).</summary>
    private static double AffixJitter(IReadOnlyDictionary<string, string>? affix)
    {
        if (affix is not null
            && affix.TryGetValue("lootRandomizerJitter", out var raw)
            && double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out var pct))
            return pct;
        return 0.0;
    }

    private static IEnumerable<ItemStatEngine.InputStat> ToInputStats(IReadOnlyDictionary<string, string> stats)
    {
        foreach (var kv in stats)
        {
            if (double.TryParse(kv.Value, NumberStyles.Float, CultureInfo.InvariantCulture, out var num))
                yield return new ItemStatEngine.InputStat(kv.Key, "", num);
            else
                yield return new ItemStatEngine.InputStat(kv.Key, kv.Value ?? "", 0.0);
        }
    }
}
