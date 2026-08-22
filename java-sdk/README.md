# Grim Dawn Item Stats — Java SDK

Computes the real, seed-applied stats for a Grim Dawn item by replaying the game's MINSTD random
stream over the item's rollable fields in the exact order the game engine draws them.

No stat/database files are bundled. You supply the raw fields you already parse from the game
database; the SDK does the rolling. Zero dependencies, compiles with Java 8+.

## Install

Copy the `src/main/java/com/grimdawn/itemstats/` package into your project.

## Usage

```java
import com.grimdawn.itemstats.Calculator;
import java.util.*;

// field -> value, exactly as read from the item's base/prefix/suffix records.
// Every value is a string; numeric fields are parsed for you, text fields (e.g. conversion
// damage types) are used as-is. Prefix and suffix are optional (pass null).
Map<String, String> baseStats = new HashMap<>();
baseStats.put("attributeScalePercent", "30");
baseStats.put("characterAttackSpeedModifier", "14");
baseStats.put("offensiveColdModifier", "70");
baseStats.put("offensiveColdMin", "10");
baseStats.put("conversionInType", "Physical");
baseStats.put("conversionOutType", "Cold");
baseStats.put("conversionPercentage", "15");

List<Calculator.StatEntry> stats =
    Calculator.calculate(baseStats, /* prefix */ null, /* suffix */ null, /* seed */ 63768175L, /* modifier */ null);

for (Calculator.StatEntry s : stats) {
    System.out.println(s.field + " = " + s.value);
}
```

`calculate` returns the rolled stats as an **ordered `List<StatEntry>`** (`field`, `value`) in the
game's draw order. It is a list, not a map, so the sequence is preserved and the occasional
repeated "chance of" proc line is not lost.

## Pet bonuses

An item's base record, prefix and suffix can each carry a `petBonusName` field naming a pet bonus
record. Those roll the "Bonus to All Pets" block, on their **own** stream primed with the same item
seed — independent of the item's own stats — and several sources are summed per field.

```java
List<Calculator.StatEntry> petStats = Calculator.calculatePetBonus(
    basePetStats,     // fields of the record named by baseStats.get("petBonusName"), or null
    prefixPetStats,   // ... by prefix.get("petBonusName"), or null
    prefix,           // the affix record itself: its lootRandomizerJitter is the jitter used
    /* suffixPetStats */ null,
    /* suffix */ null,
    63768175L);
```

Field names may keep the `pet` prefix the game database stores them under
(`petoffensiveTotalDamageModifier`); they are normalized for you.

## Notes

- `seed` is the item's unsigned 32-bit seed (pass it as a `long`). Seeds at or above 2^31 are valid
  and handled.
- Only prefix/suffix affixes are modeled (no components, augments, or set bonuses).
