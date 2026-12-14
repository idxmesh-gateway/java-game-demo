// === [MESH-SEAM: SECTION 1 START — WAVE DIRECTOR: WAVE SCALING] ===
package dev.emeraldpulse.sim;

import java.util.Objects;

/**
 * WaveDirector — pure, deterministic wave-scaling policy for Emerald Pulse.
 *
 * <p>Owns no mutable simulation state beyond the current wave index and the
 * seeded RNG handed in by the single-owner {@code GameEngine}. All scaling
 * curves are monotonic and side-effect free so the engine can query them
 * during a fixed tick without perturbing determinism.</p>
 *
 * <p>Scaling dimensions (all strictly non-decreasing in wave index):</p>
 * <ul>
 *   <li>spawn budget (hazards per wave)</li>
 *   <li>hazard speed multiplier</li>
 *   <li>spawn interval (seconds between hazard spawns — shrinks, i.e. faster)</li>
 *   <li>pickup spawn bias (probability weight toward emerald combo pickups)</li>
 * </ul>
 */
public final class WaveDirector {

    // ---- Tunable base constants (wave 1 baseline) -------------------------

    /** Hazards spawned in wave 1. */
    private static final int BASE_SPAWN_BUDGET = 6;

    /** Additional hazards granted per wave beyond wave 1. */
    private static final int SPAWN_BUDGET_PER_WAVE = 3;

    /** Hard ceiling so late waves stay playable and bounded. */
    private static final int MAX_SPAWN_BUDGET = 96;

    /** Hazard speed multiplier at wave 1 (1.0 == baseline hazard speed). */
    private static final double BASE_SPEED_MULTIPLIER = 1.0d;

    /** Additive speed growth per wave, capped for fairness. */
    private static final double SPEED_MULTIPLIER_PER_WAVE = 0.08d;

    /** Absolute speed multiplier ceiling. */
    private static final double MAX_SPEED_MULTIPLIER = 2.6d;

    /** Seconds between hazard spawns at wave 1. */
    private static final double BASE_SPAWN_INTERVAL_SECONDS = 1.10d;

    /** Interval shrink factor applied per wave (multiplicative). */
    private static final double SPAWN_INTERVAL_DECAY_PER_WAVE = 0.94d;

    /** Floor on spawn interval so hazards never spawn faster than this. */
    private static final double MIN_SPAWN_INTERVAL_SECONDS = 0.22d;

    /** Base probability weight that a spawn slot yields an emerald pickup. */
    private static final double BASE_PICKUP_BIAS = 0.18d;

    /** Additive pickup-bias growth per wave. */
    private static final double PICKUP_BIAS_PER_WAVE = 0.03d;

    /** Ceiling on pickup bias so pickups never fully crowd out hazards. */
    private static final double MAX_PICKUP_BIAS = 0.55d;

    // ---- State ------------------------------------------------------------

    /** Current wave index, 1-based. Monotonically non-decreasing. */
    private int waveIndex;

    /** Seeded RNG owned by the engine; used only for deterministic jitter. */
    private final DeterministicRng rng;

    /**
     * Constructs a WaveDirector starting at wave 1.
     *
     * @param rng seeded deterministic RNG supplied by the engine (non-null)
     */
    public WaveDirector(final DeterministicRng rng) {
        this.rng = Objects.requireNonNull(rng, "rng");
        this.waveIndex = 1;
    }

    // ---- Wave lifecycle ---------------------------------------------------

    /** @return the current 1-based wave index. */
    public int currentWave() {
        return this.waveIndex;
    }

    /**
     * Advances to the next wave. Monotonic: never decreases.
     *
     * @return the new 1-based wave index
     */
    public int advanceWave() {
        this.waveIndex = this.waveIndex + 1;
        return this.waveIndex;
    }

    /**
     * Resets the director to wave 1 for an atomic restart. Does not reseed the
     * RNG (the engine owns seeding policy).
     */
    public void reset() {
        this.waveIndex = 1;
    }

    // ---- Pure scaling queries --------------------------------------------

    /**
     * Spawn budget for the current wave: number of hazards to spawn.
     *
     * @return monotonic non-decreasing hazard count, clamped to the ceiling
     */
    public int spawnBudget() {
        return spawnBudgetForWave(this.waveIndex);
    }

    /**
     * Pure query: spawn budget for an arbitrary wave index.
     *
     * @param wave 1-based wave index (values &lt; 1 are treated as wave 1)
     * @return monotonic non-decreasing hazard count, clamped to the ceiling
     */
    public static int spawnBudgetForWave(final int wave) {
        final int effectiveWave = Math.max(1, wave);
        final long raw = (long) BASE_SPAWN_BUDGET
                + (long) SPAWN_BUDGET_PER_WAVE * (effectiveWave - 1L);
        return (int) Math.min(MAX_SPAWN_BUDGET, raw);
    }

    /**
     * Hazard speed multiplier for the current wave.
     *
     * @return monotonic non-decreasing multiplier in [1.0, MAX_SPEED_MULTIPLIER]
     */
    public double hazardSpeedMultiplier() {
        return hazardSpeedMultiplierForWave(this.waveIndex);
    }

    /**
     * Pure query: hazard speed multiplier for an arbitrary wave index.
     *
     * @param wave 1-based wave index (values &lt; 1 are treated as wave 1)
     * @return monotonic non-decreasing multiplier in [1.0, MAX_SPEED_MULTIPLIER]
     */
    public static double hazardSpeedMultiplierForWave(final int wave) {
        final int effectiveWave = Math.max(1, wave);
        final double raw = BASE_SPEED_MULTIPLIER
                + SPEED_MULTIPLIER_PER_WAVE * (effectiveWave - 1);
        return Math.min(MAX_SPEED_MULTIPLIER, raw);
    }

    /**
     * Seconds between hazard spawns for the current wave.
     *
     * @return monotonic non-increasing interval in [MIN_SPAWN_INTERVAL_SECONDS, BASE]
     */
    public double spawnIntervalSeconds() {
        return spawnIntervalSecondsForWave(this.waveIndex);
    }

    /**
     * Pure query: spawn interval for an arbitrary wave index.
     *
     * @param wave 1-based wave index (values &lt; 1 are treated as wave 1)
     * @return monotonic non-increasing interval in [MIN_SPAWN_INTERVAL_SECONDS, BASE]
     */
    public static double spawnIntervalSecondsForWave(final int wave) {
        final int effectiveWave = Math.max(1, wave);
        final double decayed = BASE_SPAWN_INTERVAL_SECONDS
                * Math.pow(SPAWN_INTERVAL_DECAY_PER_WAVE, effectiveWave - 1);
        return Math.max(MIN_SPAWN_INTERVAL_SECONDS, decayed);
    }

    /**
     * Pickup spawn bias for the current wave: probability weight that a spawn
     * slot yields an emerald combo pickup rather than a hazard.
     *
     * @return monotonic non-decreasing bias in [BASE_PICKUP_BIAS, MAX_PICKUP_BIAS]
     */
    public double pickupSpawnBias() {
        return pickupSpawnBiasForWave(this.waveIndex);
    }

    /**
     * Pure query: pickup spawn bias for an arbitrary wave index.
     *
     * @param wave 1-based wave index (values &lt; 1 are treated as wave 1)
     * @return monotonic non-decreasing bias in [BASE_PICKUP_BIAS, MAX_PICKUP_BIAS]
     */
    public static double pickupSpawnBiasForWave(final int wave) {
        final int effectiveWave = Math.max(1, wave);
        final double raw = BASE_PICKUP_BIAS
                + PICKUP_BIAS_PER_WAVE * (effectiveWave - 1);
        return Math.min(MAX_PICKUP_BIAS, raw);
    }

    // ---- Seeded deterministic jitter -------------------------------------

    /**
     * Deterministic per-spawn interval jitter for the current wave. Applies a
     * bounded multiplicative wobble around {@link #spawnIntervalSeconds()}
     * using the seeded RNG so replays remain identical.
     *
     * @return jittered interval in seconds, never below the floor
     */
    public double nextJitteredSpawnIntervalSeconds() {
        final double base = spawnIntervalSeconds();
        // Bounded wobble in [-12%, +12%] of the base interval.
        final double wobble = (this.rng.nextDouble() * 2.0d - 1.0d) * 0.12d;
        final double jittered = base * (1.0d + wobble);
        return Math.max(MIN_SPAWN_INTERVAL_SECONDS, jittered);
    }

    /**
     * Deterministic decision for whether the next spawn slot should be an
     * emerald combo pickup, using the seeded RNG and the current wave's
     * pickup bias.
     *
     * @return {@code true} if the slot should spawn a pickup
     */
    public boolean nextSpawnIsPickup() {
        return this.rng.nextDouble() < pickupSpawnBias();
    }

    // ---- Deterministic RNG contract --------------------------------------

    /**
     * Minimal deterministic RNG contract consumed by the WaveDirector. The
     * engine supplies the concrete seeded implementation; the director never
     * constructs or reseeds it.
     */
    public interface DeterministicRng {
        /**
         * @return a deterministic double in [0.0, 1.0)
         */
        double nextDouble();
    }
}
// === [MESH-SEAM: SECTION 1 END] ===