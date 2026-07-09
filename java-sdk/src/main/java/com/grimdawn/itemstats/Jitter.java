package com.grimdawn.itemstats;

/**
 * The value-rolling ("jitter") functions the game applies to a base stat value using the shared
 * {@link MinstdRandom} stream. These are integer-uniform rolls, NOT the multiplicative
 * base*(1+/-jitter) formula often quoted (that only approximates the endpoints).
 */
final class Jitter {
    private Jitter() {
    }

    // s % (2*spread + 1) using the game's unsigned semantics; a 0 modulus is treated as 1.
    private static int rangeMod(int s, int spread) {
        long modulus = (2L * spread + 1L) & 0xffffffffL;
        if (modulus == 0) {
            modulus = 1;
        }
        return (int) ((s & 0xffffffffL) % modulus);
    }

    /**
     * CharAttribute::Jitter — used by Char / Damage / Retaliation / Defense stores. Integer roll
     * with a minimum +/-1 spread. A draw is consumed unless value or percent is 0.
     */
    static double charJitter(double value, double jitterPercent, MinstdRandom rng) {
        if (value == 0.0 || jitterPercent == 0.0) {
            return value;
        }
        int spread = (int) (value * jitterPercent * 0.01);
        if (spread == 0) {
            spread = 1;
        }
        int s = rng.next();
        double rolled = (double) rangeMod(s, spread) - spread + value;
        if (Math.abs(rolled) < 1.0) {
            return value;
        }
        return rolled;
    }

    /**
     * SkillAttribute::Jitter — like {@link #charJitter} but without the min-1 clamp, and it still
     * consumes a draw when the percent is 0 (as long as the value is non-zero).
     */
    static double skillJitter(double value, double jitterPercent, MinstdRandom rng) {
        if (value == 0.0) {
            return value;
        }
        int spread = (int) (value * jitterPercent * 0.01);
        int s = rng.next(); // draw even when spread == 0
        double rolled = (double) rangeMod(s, spread) - spread + value;
        if (Math.abs(rolled) < 1.0) {
            return value;
        }
        return rolled;
    }

    /**
     * Applies an item's offensive scale (attributeScalePercent + affix lootRandomizerScale) to an
     * already-jittered value. The game computes (jittered * (100 + scale)) / 100 entirely in
     * float32 precision then truncates; the exact float form matters for exact-integer boundaries.
     */
    static double applyScale(double jittered, double scalePercent) {
        float num = (float) ((float) jittered * (float) (100.0 + scalePercent));
        return (int) (num / 100.0f);
    }

    /**
     * The multiplicative float jitter used for damage-conversion percentages. One draw per valid
     * conversion slot. factor = s*2^-31*2j + (1-j) where j = percent/100, computed in float32; the
     * result is clamped to [0, 100].
     */
    static double conversion(double value, double jitterPercent, MinstdRandom rng) {
        if (jitterPercent <= 0.0) {
            return value;
        }
        double j = jitterPercent * 0.01;
        int s = rng.next();
        float factor = (float) (s * Math.pow(2.0, -31) * (2.0 * j) + (1.0 - j));
        double rolled = value * factor;
        if (rolled < 0.0) {
            return 0.0;
        }
        if (rolled > 100.0) {
            return 100.0;
        }
        return rolled;
    }
}
