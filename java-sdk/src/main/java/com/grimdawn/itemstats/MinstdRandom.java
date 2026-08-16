package com.grimdawn.itemstats;

/**
 * The Park-Miller "minimal standard" (MINSTD) linear congruential generator, implemented with
 * Schrage's method exactly as Grim Dawn does it (multiplier 16807, modulus 2147483647).
 *
 * <p>The item seed is advanced once when the generator is constructed, mirroring the single
 * priming iteration the game runs before any stat is rolled. Each {@link #next()} call advances
 * one more step.
 */
public final class MinstdRandom {
    private static final int A = 16807;
    private static final int Q = 127773;
    private static final int R = 2836;
    private static final int M = 2147483647;

    private int state;

    /** Seeds the stream and performs the single priming iteration the game does. */
    public MinstdRandom(long seed) {
        this.state = stepFromSeed(seed & 0xffffffffL);
    }

    /**
     * The priming iteration, done on the seed as an UNSIGNED 32-bit value -- seeds at or above
     * 2^31 do occur, and the game divides them unsigned. Below 2^31 this is identical to a plain
     * {@link #step}. Every intermediate still fits in an int: lo &lt; Q so A*lo &lt;= 2,147,272,004,
     * and hi &lt;= 33,614 so R*hi &lt;= 95,329,304.
     */
    private static int stepFromSeed(long seed) {
        int hi = (int) (seed / Q);
        int lo = (int) (seed % Q);
        int result = A * lo - R * hi;
        if (result < 0) {
            result += M;
        }
        return result;
    }

    public int getState() {
        return state;
    }

    /** Advances the stream one step and returns the new state (a positive draw). */
    public int next() {
        state = step(state);
        return state;
    }

    /** One MINSTD/Schrage iteration; every intermediate fits in a 32-bit integer. */
    public static int step(int s) {
        int hi = s / Q;
        int lo = s % Q;
        int result = A * lo - R * hi;
        if (result < 0) {
            result += M;
        }
        return result;
    }
}
