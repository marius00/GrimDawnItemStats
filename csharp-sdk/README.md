# Grim Dawn Item Stats — C# SDK

Computes the real, seed-applied stats for a Grim Dawn item by replaying the game's MINSTD random
stream over the item's rollable fields in the exact order the game engine draws them.

No stat/database files are bundled. You supply the raw fields you already parse from the game
database; the SDK does the rolling.

## Install

Copy the `GrimDawnItemStats/` folder into your solution and reference the project, or drop the
`.cs` files straight into an existing project. Target framework: `net8.0` (no dependencies).

## Usage

```csharp
using GrimDawnItemStats;

// field -> value, exactly as read from the item's base/prefix/suffix records.
// Every value is a string; numeric fields are parsed for you, text fields (e.g. conversion
// damage types) are used as-is. Prefix and suffix are optional (pass null).
var baseStats = new Dictionary<string, string>
{
    ["attributeScalePercent"] = "30",
    ["characterAttackSpeedModifier"] = "14",
    ["offensiveColdModifier"] = "70",
    ["offensiveColdMin"] = "10",
    ["conversionInType"] = "Physical",
    ["conversionOutType"] = "Cold",
    ["conversionPercentage"] = "15",
};

IReadOnlyList<Calculator.StatEntry> stats =
    Calculator.Calculate(baseStats, prefix: null, suffix: null, seed: 63768175, modifier: null);

foreach (var s in stats)
    Console.WriteLine($"{s.Field} = {s.Value}");
```

`Calculate` returns the rolled stats as an **ordered list** of `(Field, Value)` in the game's draw
order. It is a list, not a dictionary, so the sequence is preserved and the occasional repeated
"chance of" proc line is not lost.

## Pet bonuses

An item's base record, prefix and suffix can each carry a `petBonusName` field naming a pet bonus
record. Those roll the "Bonus to All Pets" block, on their **own** stream primed with the same item
seed — independent of the item's own stats — and several sources are summed per field.

```csharp
IReadOnlyList<Calculator.StatEntry> petStats = Calculator.CalculatePetBonus(
    basePetStats,    // fields of the record named by baseStats["petBonusName"], or null
    prefixPetStats,  // ... by prefix["petBonusName"], or null
    prefix,          // the affix record itself: its lootRandomizerJitter is the jitter used
    suffixPetStats: null,
    suffix: null,
    seed: 63768175);
```

Field names may keep the `pet` prefix the game database stores them under
(`petoffensiveTotalDamageModifier`); they are normalized for you.

## Notes

- `seed` is the item's unsigned 32-bit seed. Seeds at or above 2^31 are valid and handled.
- Only prefix/suffix affixes are modeled (no components, augments, or set bonuses).
