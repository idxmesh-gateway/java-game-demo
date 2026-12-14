// === [MESH-SEAM: SECTION 1 START — DETERMINISTIC RNG] ===
// PSEUDOCODE BLUEPRINT:
//   - final class DeterministicRng: single-owner, non-thread-safe by design (engine owns it on the sim thread).
//   - State: one 64-bit xorshift64* word; must never be zero (zero is an absorbing state).
//   - Constructor: seed via SplitMix64 mixing so small/sequential seeds (0, 1, 2...) produce well-separated streams.
//   - nextLong(): xorshift64* step, returns the scrambled state.
//   - nextInt(bound): unbiased rejection sampling (no modulo bias), bound > 0 enforced.
//   - nextDouble(): 53-bit mantissa in [0,1).
//   - nextRange(min,max): inclusive-exclusive double range for spawn coordinates.
//   - fork(): derive an independent child stream (for per-wave sub-streams) without disturbing parent state ordering.
//   - reseed(long): atomic restart support — resets state from a fresh seed.
//   - No java.util.Random, no Math.random, zero external deps.

package dev.emeraldpulse.core;

/**
 * Deterministic xorshift64* pseudo-random generator for reproducible wave spawning.
 *
 * <p>Single-owner: the simulation thread is the only caller. Not thread-safe by contract;
 * the engine's single-owner simulation model guarantees this. All methods are pure with
 * respect to the internal state word and produce identical sequences for identical seeds
 * across JVMs and platforms.
 */
public final class DeterministicRng {

    /** Golden-ratio 64-bit constant used by SplitMix64 seed mixing. */
    private static final long SPLITMIX_GAMMA = 0x9E3779B97F4A7C15L;
    private static final long SPLITMIX_MUL1 = 0xBF58476D1CE4E5B9L;
    private static final long SPLITMIX_MUL2 = 0x94D049BB133111EBL;

    /** xorshift64* multiplier (from Vigna's paper). */
    private static final long XORSHIFT_MUL = 0x2545F4914F6CDD1DL;

    /** Non-zero fallback state if a caller supplies a seed that mixes down to zero. */
    private static final long ZERO_FALLBACK = 0x9E3779B97F4A7C15L;

    /** 53-bit mask for double construction. */
    private static final long DOUBLE_MANTISSA_MASK = (1L << 53) - 1L;

    /** Internal state word. Invariant: never zero. */
    private long state;

    /**
     * Creates a generator from the given seed. The seed is mixed through SplitMix64 so that
     * small or sequential seeds (0, 1, 2, ...) yield well-separated streams.
     *
     * @param seed any 64-bit seed
     */
    public DeterministicRng(final long seed) {
        this.state = mixSeed(seed);
    }

    /**
     * Reseeds this generator in place. Used by atomic restart (R) so the engine can reset
     * wave spawning deterministically without reallocating the RNG object.
     *
     * @param seed any 64-bit seed
     */
    public void reseed(final long seed) {
        this.state = mixSeed(seed);
    }

    /**
     * Returns the next 64-bit pseudo-random value (xorshift64* step).
     *
     * @return scrambled 64-bit value
     */
    public long nextLong() {
        long x = this.state;
        x ^= x >>> 12;
        x ^= x << 25;
        x ^= x >>> 27;
        this.state = x;
        return x * XORSHIFT_MUL;
    }

    /**
     * Returns an unbiased pseudo-random int in {@code [0, bound)}.
     *
     * <p>Uses rejection sampling to avoid modulo bias. The rejection loop is bounded in
     * expectation (at most a few iterations) and deterministic for a given stream.
     *
     * @param bound exclusive upper bound, must be positive
     * @return value in {@code [0, bound)}
     * @throws IllegalArgumentException if {@code bound <= 0}
     */
    public int nextInt(final int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("bound must be positive: " + bound);
        }
        // Power-of-two fast path: mask off high bits (no bias).
        if ((bound & (bound - 1)) == 0) {
            return (int) (nextLong() & (bound - 1L));
        }
        // Rejection sampling: discard values in the incomplete top bucket.
        final long limit = Long.MAX_VALUE - (Long.MAX_VALUE % bound);
        long candidate;
        do {
            candidate = nextLong() >>> 1; // non-negative 63-bit value
        } while (candidate >= limit);
        return (int) (candidate % bound);
    }

    /**
     * Returns a pseudo-random double in {@code [0.0, 1.0)} with 53 bits of mantissa.
     *
     * @return value in {@code [0.0, 1.0)}
     */
    public double nextDouble() {
        final long bits = (nextLong() >>> 11) & DOUBLE_MANTISSA_MASK;
        return bits * 0x1.0p-53;
    }

    /**
     * Returns a pseudo-random double in {@code [min, max)}.
     *
     * @param min inclusive lower bound
     * @param max exclusive upper bound
     * @return value in {@code [min, max)}
     * @throws IllegalArgumentException if {@code max <= min}
     */
    public double nextRange(final double min, final double max) {
        if (max <= min) {
            throw new IllegalArgumentException("max must exceed min: min=" + min + " max=" + max);
        }
        return min + nextDouble() * (max - min);
    }

    /**
     * Returns a pseudo-random int in {@code [min, max]} inclusive.
     *
     * @param min inclusive lower bound
     * @param max inclusive upper bound
     * @return value in {@code [min, max]}
     * @throws IllegalArgumentException if {@code max < min}
     */
    public int nextIntInclusive(final int min, final int max) {
        if (max < min) {
            throw new IllegalArgumentException("max must be >= min: min=" + min + " max=" + max);
        }
        final long span = (long) max - (long) min + 1L;
        if (span <= 0L || span > Integer.MAX_VALUE) {
            // Full-range fallback: draw a 32-bit value and clamp.
            return min + (int) (nextLong() & 0x7FFFFFFFL) % (max - min + 1);
        }
        return min + nextInt((int) span);
    }

    /**
     * Derives an independent child generator without disturbing this generator's stream
     * ordering beyond a single draw. Useful for per-wave sub-streams so that wave N's
     * composition does not depend on how many draws wave N-1 consumed.
     *
     * @return a new generator seeded from one draw of this stream
     */
    public DeterministicRng fork() {
        return new DeterministicRng(nextLong());
    }

    /**
     * Returns a copy of the current internal state. Intended for deterministic replay
     * checkpoints and CI self-checks; not for general use.
     *
     * @return current 64-bit state word (never zero)
     */
    public long snapshotState() {
        return this.state;
    }

    /**
     * Restores a previously snapshotted state. Intended for deterministic replay
     * checkpoints; a zero state is rejected because it would freeze the generator.
     *
     * @param stateWord a non-zero state word from {@link #snapshotState()}
     * @throws IllegalArgumentException if {@code stateWord == 0}
     */
    public void restoreState(final long stateWord) {
        if (stateWord == 0L) {
            throw new IllegalArgumentException("state word must be non-zero");
        }
        this.state = stateWord;
    }

    /**
     * Mixes an arbitrary seed through SplitMix64 so that adjacent seeds produce
     * uncorrelated streams, and guarantees a non-zero state.
     *
     * @param seed raw seed
     * @return non-zero mixed state
     */
    private static long mixSeed(final long seed) {
        long z = seed + SPLITMIX_GAMMA;
        z = (z ^ (z >>> 30)) * SPLITMIX_MUL1;
        z = (z ^ (z >>> 27)) * SPLITMIX_MUL2;
        z = z ^ (z >>> 31);
        return z == 0L ? ZERO_FALLBACK : z;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===