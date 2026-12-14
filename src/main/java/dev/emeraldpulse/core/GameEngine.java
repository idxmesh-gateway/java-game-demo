// === [MESH-SEAM: SECTION 1 START — ENGINE LOOP SEAM: advance(frameDt), ACCUMULATOR DRAIN, SINGLE INPUT DRAIN, PAUSE AND FOCUS LOSS] ===
// PSEUDOCHEDULE BLUEPRINT:
//   advance(frameDt):
//     1. sanitize frameDt: NaN/negative -> 0; clamp to MAX_FRAME_DT (0.05s)
//     2. if paused or focusLost: drain input once (discard), clear accumulator, return 0 steps
//     3. drain InputBuffer EXACTLY ONCE -> immutable InputSnapshot for this advance
//     4. accumulator += frameDt
//     5. steps = 0; while accumulator >= FIXED_DT && steps < MAX_CATCHUP_STEPS:
//          stepSimulation(FIXED_DT, snapshot); accumulator -= FIXED_DT; steps++
//     6. if steps == MAX_CATCHUP_STEPS: accumulator = 0 (drop backlog, no spiral of death)
//     7. return steps
//   onFocusLost():
//     paused = true; inputBuffer.clear(); accumulator = 0
//   setPaused(boolean): toggles pause; on pause clears accumulator + input
//   requestRestart(): atomic flag consumed at top of next advance (before drain)
//
// Thread contract: advance() is called ONLY from the render/owner thread.
// InputBuffer is the sole cross-thread boundary; drain() is synchronized and
// returns a defensive immutable snapshot. Simulation state is single-owner.

package dev.emeraldpulse.core;

import java.util.Objects;

/**
 * Fixed-timestep game engine for Emerald Pulse.
 *
 * <p>Single-owner simulation: all mutable game state is touched only from the
 * thread that calls {@link #advance(double)}. The only cross-thread boundary is
 * {@link InputBuffer}, which is drained exactly once per {@code advance} call and
 * replayed as an immutable {@link InputSnapshot} across every fixed step of that
 * advance. This guarantees deterministic input handling regardless of how many
 * catch-up steps run.
 *
 * <p>Timing: a 1/60s fixed step with a clamped frame delta (max 0.05s) and at most
 * {@value #MAX_CATCHUP_STEPS} catch-up steps per advance. Excess backlog is dropped
 * rather than spiraling.
 */
public final class GameEngine {

    /** Fixed simulation step in seconds (1/60s). */
    public static final double FIXED_DT = 1.0 / 60.0;

    /** Maximum frame delta accepted per advance, in seconds. */
    public static final double MAX_FRAME_DT = 0.05;

    /** Maximum fixed steps executed in a single advance (spiral-of-death guard). */
    public static final int MAX_CATCHUP_STEPS = 5;

    /** Epsilon for accumulator comparisons to avoid float drift stalls. */
    private static final double ACCUMULATOR_EPSILON = 1.0e-9;

    private final InputBuffer inputBuffer;
    private final Simulation simulation;

    private double accumulator = 0.0;
    private boolean paused = false;
    private boolean focusLost = false;
    private boolean restartRequested = false;

    // Diagnostics (single-owner, read from owner thread only).
    private long totalSteps = 0L;
    private long totalAdvances = 0L;
    private int lastStepCount = 0;

    public GameEngine(final InputBuffer inputBuffer, final Simulation simulation) {
        this.inputBuffer = Objects.requireNonNull(inputBuffer, "inputBuffer");
        this.simulation = Objects.requireNonNull(simulation, "simulation");
    }

    /**
     * Advances the engine by {@code frameDt} seconds of wall-clock time.
     *
     * <p>Drains the input buffer exactly once, then runs zero or more fixed
     * simulation steps, replaying the same immutable snapshot for each step.
     *
     * @param frameDt elapsed wall-clock seconds since the previous advance
     * @return the number of fixed simulation steps executed
     */
    public int advance(final double frameDt) {
        totalAdvances++;

        // 1. Sanitize and clamp frame delta.
        final double clampedDt = sanitizeFrameDt(frameDt);

        // 2. Consume a pending restart atomically before any input drain so the
        //    restarted simulation starts from a clean slate.
        if (restartRequested) {
            restartRequested = false;
            accumulator = 0.0;
            simulation.restart();
        }

        // 3. While paused or unfocused, drain input once (discard) and hold state.
        if (paused || focusLost) {
            inputBuffer.drain(); // discard; prevents stale input accumulating
            accumulator = 0.0;
            lastStepCount = 0;
            return 0;
        }

        // 4. Drain input EXACTLY ONCE for this advance.
        final InputSnapshot snapshot = inputBuffer.drain();

        // 5. Accumulate clamped time.
        accumulator += clampedDt;

        // 6. Run fixed steps, replaying the same snapshot each step.
        int steps = 0;
        while (accumulator + ACCUMULATOR_EPSILON >= FIXED_DT && steps < MAX_CATCHUP_STEPS) {
            simulation.step(FIXED_DT, snapshot);
            accumulator -= FIXED_DT;
            steps++;
        }

        // 7. Drop excess backlog to prevent spiral of death.
        if (steps >= MAX_CATCHUP_STEPS && accumulator > FIXED_DT) {
            accumulator = 0.0;
        }

        // Guard against tiny negative drift.
        if (accumulator < 0.0) {
            accumulator = 0.0;
        }

        totalSteps += steps;
        lastStepCount = steps;
        return steps;
    }

    /**
     * Sanitizes a raw frame delta: NaN/negative/infinite become 0, and the result
     * is clamped to {@link #MAX_FRAME_DT}.
     */
    private static double sanitizeFrameDt(final double frameDt) {
        if (Double.isNaN(frameDt) || Double.isInfinite(frameDt) || frameDt <= 0.0) {
            return 0.0;
        }
        return Math.min(frameDt, MAX_FRAME_DT);
    }

    /**
     * Handles window focus loss: forces pause and clears any held input so no
     * direction key survives the focus change.
     */
    public void onFocusLost() {
        focusLost = true;
        paused = true;
        accumulator = 0.0;
        inputBuffer.clear();
    }

    /**
     * Handles window focus gain. Does not auto-unpause; the player must resume
     * explicitly so a focus bounce cannot silently resume play.
     */
    public void onFocusGained() {
        focusLost = false;
        inputBuffer.clear();
    }

    /** Sets the paused state. Pausing clears the accumulator and held input. */
    public void setPaused(final boolean paused) {
        this.paused = paused;
        if (paused) {
            accumulator = 0.0;
            inputBuffer.clear();
        }
    }

    /** Toggles pause. */
    public void togglePause() {
        setPaused(!paused);
    }

    /**
     * Requests an atomic restart. The restart is applied at the top of the next
     * {@link #advance(double)} call, before input is drained, so the new run
     * begins from a clean state.
     */
    public void requestRestart() {
        restartRequested = true;
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isFocusLost() {
        return focusLost;
    }

    public double getAccumulator() {
        return accumulator;
    }

    public long getTotalSteps() {
        return totalSteps;
    }

    public long getTotalAdvances() {
        return totalAdvances;
    }

    public int getLastStepCount() {
        return lastStepCount;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===