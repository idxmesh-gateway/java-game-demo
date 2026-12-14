// === [MESH-SEAM: SECTION 1 START — FIXED-TIMESTEP ACCUMULATOR (GameClock)] ===
// PSEUDO-BLUEPRINT:
//   - FIXED_DT = 1.0 / 60.0 (seconds per simulation step)
//   - MAX_FRAME_DT = 0.05 (raw frame delta clamp; prevents spiral-of-death on stalls)
//   - MAX_STEPS_PER_FRAME = 5 (catch-up cap; excess time is discarded, never accumulated)
//   - advance(rawDt): clamp rawDt -> [0, MAX_FRAME_DT]; add to accumulator;
//       while accumulator >= FIXED_DT && steps < MAX_STEPS_PER_FRAME: accumulator -= FIXED_DT; steps++
//       if accumulator still >= FIXED_DT after cap: discard remainder (record discardedSeconds), reset accumulator to 0
//       return steps executed this frame
//   - alpha(): interpolation factor in [0,1) = accumulator / FIXED_DT (for render interpolation)
//   - reset(): zero accumulator + metrics (used by atomic restart)
//   - Pure, single-owner, no threads, no external deps. All fields private; no implicit any (Java is typed).

package dev.emeraldpulse.core;

/**
 * Fixed-timestep accumulator for Emerald Pulse.
 *
 * <p>Single-owner, non-thread-safe by design: the simulation loop owns exactly one instance and
 * drives it from a single thread. Input is snapshotted elsewhere and drained once per fixed step.
 *
 * <p>Timing contract (VEKA Pass 1):
 * <ul>
 *   <li>Simulation advances in fixed {@link #FIXED_DT} increments (1/60 s).</li>
 *   <li>Raw frame delta is clamped to {@link #MAX_FRAME_DT} (0.05 s) before accumulation.</li>
 *   <li>At most {@link #MAX_STEPS_PER_FRAME} (5) fixed steps run per frame; any remaining
 *       backlog beyond the cap is discarded and reported via {@link #getDiscardedSeconds()},
 *       guaranteeing the accumulator can never spiral or go negative.</li>
 * </ul>
 */
public final class GameClock {

    /** Fixed simulation step in seconds (1/60 s). */
    public static final double FIXED_DT = 1.0 / 60.0;

    /** Maximum raw frame delta accepted, in seconds (0.05 s). */
    public static final double MAX_FRAME_DT = 0.05;

    /** Maximum fixed steps executed in a single frame (catch-up cap). */
    public static final int MAX_STEPS_PER_FRAME = 5;

    /** Leftover simulation time not yet consumed by a fixed step, in seconds. Always in [0, FIXED_DT). */
    private double accumulatorSeconds;

    /** Total time discarded because the catch-up cap was exceeded, in seconds. Monotonic. */
    private double discardedSeconds;

    /** Total fixed steps executed since construction or last {@link #reset()}. */
    private long totalSteps;

    /** Number of fixed steps executed during the most recent {@link #advance(double)} call. */
    private int lastStepCount;

    /** Raw (unclamped) delta supplied to the most recent {@link #advance(double)} call, in seconds. */
    private double lastRawDt;

    /** Clamped delta actually accumulated during the most recent {@link #advance(double)} call, in seconds. */
    private double lastClampedDt;

    /** Creates a clock with a zeroed accumulator and metrics. */
    public GameClock() {
        this.accumulatorSeconds = 0.0;
        this.discardedSeconds = 0.0;
        this.totalSteps = 0L;
        this.lastStepCount = 0;
        this.lastRawDt = 0.0;
        this.lastClampedDt = 0.0;
    }

    /**
     * Advances the clock by a raw frame delta and returns the number of fixed steps to execute.
     *
     * <p>The raw delta is sanitized: non-finite or negative values are treated as zero, and values
     * above {@link #MAX_FRAME_DT} are clamped. The clamped delta is added to the accumulator, then
     * drained in {@link #FIXED_DT} increments up to {@link #MAX_STEPS_PER_FRAME} steps. If backlog
     * remains after the cap, it is discarded (never carried forward) and added to the discarded
     * metric.
     *
     * @param rawDt raw elapsed time for this frame, in seconds
     * @return number of fixed steps the caller must simulate this frame (0..MAX_STEPS_PER_FRAME)
     */
    public int advance(final double rawDt) {
        this.lastRawDt = rawDt;

        // Sanitize: NaN, +/-Infinity, and negative deltas collapse to zero.
        final double sanitized;
        if (Double.isNaN(rawDt) || Double.isInfinite(rawDt) || rawDt <= 0.0) {
            sanitized = 0.0;
        } else {
            sanitized = rawDt;
        }

        // Clamp to the maximum accepted frame delta.
        final double clamped = Math.min(sanitized, MAX_FRAME_DT);
        this.lastClampedDt = clamped;

        // Accumulate. Guard against any floating-point drift below zero.
        this.accumulatorSeconds += clamped;
        if (this.accumulatorSeconds < 0.0) {
            this.accumulatorSeconds = 0.0;
        }

        // Drain into fixed steps, capped at MAX_STEPS_PER_FRAME.
        int steps = 0;
        while (steps < MAX_STEPS_PER_FRAME && this.accumulatorSeconds >= FIXED_DT) {
            this.accumulatorSeconds -= FIXED_DT;
            steps++;
        }

        // If backlog remains after the cap, discard it entirely (no spiral, no negative carry).
        if (this.accumulatorSeconds >= FIXED_DT) {
            this.discardedSeconds += this.accumulatorSeconds;
            this.accumulatorSeconds = 0.0;
        }

        // Final non-negative guard.
        if (this.accumulatorSeconds < 0.0) {
            this.accumulatorSeconds = 0.0;
        }

        this.lastStepCount = steps;
        this.totalSteps += steps;
        return steps;
    }

    /**
     * Returns the interpolation factor in {@code [0, 1)} for render interpolation between the
     * previous and current simulation states.
     *
     * @return accumulator remainder divided by {@link #FIXED_DT}
     */
    public double alpha() {
        final double a = this.accumulatorSeconds / FIXED_DT;
        if (a < 0.0) {
            return 0.0;
        }
        if (a >= 1.0) {
            // Should be unreachable given the drain loop, but clamp defensively.
            return 0.9999999999999999;
        }
        return a;
    }

    /**
     * Resets the accumulator and all metrics to zero. Intended for atomic restart (R).
     */
    public void reset() {
        this.accumulatorSeconds = 0.0;
        this.discardedSeconds = 0.0;
        this.totalSteps = 0L;
        this.lastStepCount = 0;
        this.lastRawDt = 0.0;
        this.lastClampedDt = 0.0;
    }

    /** @return leftover simulation time not yet consumed, in seconds; always in [0, FIXED_DT). */
    public double getAccumulatorSeconds() {
        return this.accumulatorSeconds;
    }

    /** @return total time discarded due to the catch-up cap, in seconds; monotonic since reset. */
    public double getDiscardedSeconds() {
        return this.discardedSeconds;
    }

    /** @return total fixed steps executed since construction or last reset. */
    public long getTotalSteps() {
        return this.totalSteps;
    }

    /** @return fixed steps executed during the most recent {@link #advance(double)} call. */
    public int getLastStepCount() {
        return this.lastStepCount;
    }

    /** @return raw delta supplied to the most recent {@link #advance(double)} call, in seconds. */
    public double getLastRawDt() {
        return this.lastRawDt;
    }

    /** @return clamped delta accumulated during the most recent {@link #advance(double)} call, in seconds. */
    public double getLastClampedDt() {
        return this.lastClampedDt;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===