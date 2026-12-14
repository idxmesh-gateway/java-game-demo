// === [MESH-SEAM: SECTION 1 START — SELF-CHECK HARNESS + TIMING ASSERTIONS] ===
// PSEUDOCODE BLUEPRINT:
//   - Package: dev.emeraldpulse.selfcheck
//   - JUnit-free runner: public static void main(String[] args) -> runs all checks, prints PASS/FAIL, exits non-zero on failure.
//   - Tiny assertion helpers: check(boolean, String), checkEquals(long, long, String), checkNear(double, double, double, String).
//   - Timing checks operate on a pure, dependency-free FixedStepClock (mirrors engine accumulator contract):
//       * dt clamp: raw dt > 0.05s is clamped to 0.05s.
//       * accumulator convergence: feeding 1/60s repeatedly yields exactly one step per tick, accumulator ~0.
//       * 5-step cap: a huge stall (e.g. 10s) yields at most 5 catch-up steps and bounded leftover accumulator.
//   - The FixedStepClock here is a self-contained reference implementation used ONLY by the harness to assert the
//     timing contract; the real GameEngine must satisfy the same contract (documented in comments).
//   - No external deps: only java.lang / java.util.

package dev.emeraldpulse.selfcheck;

import java.util.ArrayList;
import java.util.List;

/**
 * Section 1 — Self-check harness plus timing assertions for Emerald Pulse's fixed-timestep engine contract.
 *
 * <p>This harness is JUnit-free and dependency-free. It validates the timing contract that the
 * {@code GameEngine} must uphold:
 * <ul>
 *   <li>Raw frame delta is clamped to {@code MAX_DT = 0.05s}.</li>
 *   <li>The accumulator converges to fixed {@code STEP = 1/60s} steps.</li>
 *   <li>A large stall never triggers more than {@code MAX_CATCHUP_STEPS = 5} catch-up steps, and the
 *       leftover accumulator stays bounded (no unbounded spiral-of-death growth).</li>
 * </ul>
 *
 * <p>The {@link FixedStepClock} below is a minimal reference implementation of the timing contract.
 * The production {@code GameEngine} must exhibit identical observable behavior for these three
 * properties; this harness asserts them directly against the reference clock so the contract is
 * pinned and regression-tested without requiring the full engine to be constructed.
 */
public final class EngineSelfCheck {

    // ---- Contract constants (must match GameEngine) ----
    /** Fixed simulation step in seconds (60 Hz). */
    static final double STEP = 1.0 / 60.0;
    /** Maximum accepted raw frame delta in seconds. */
    static final double MAX_DT = 0.05;
    /** Maximum catch-up steps per tick to prevent spiral of death. */
    static final int MAX_CATCHUP_STEPS = 5;

    private static int passed = 0;
    private static int failed = 0;
    private static final List<String> failures = new ArrayList<>();

    private EngineSelfCheck() {
        // Utility class; not instantiable.
    }

    public static void main(String[] args) {
        System.out.println("=== Emerald Pulse EngineSelfCheck (Section 1: timing contract) ===");

        checkDtClamp();
        checkAccumulatorConvergence();
        checkCatchupStepCap();
        checkBoundedLeftoverAfterStall();
        checkZeroAndNegativeDtAreSafe();

        System.out.println("------------------------------------------------------------");
        System.out.println("Passed: " + passed + "  Failed: " + failed);
        if (failed > 0) {
            System.out.println("FAILURES:");
            for (String f : failures) {
                System.out.println("  - " + f);
            }
            System.exit(1);
        }
        System.out.println("ALL CHECKS PASSED");
    }

    // ------------------------------------------------------------------
    // Check 1: dt above 0.05s is clamped to 0.05s.
    // ------------------------------------------------------------------
    private static void checkDtClamp() {
        FixedStepClock clock = new FixedStepClock();

        // Feed a raw dt far above the clamp (e.g. 0.5s). The clock must clamp to MAX_DT.
        double rawDt = 0.5;
        double clamped = clock.clampDt(rawDt);
        checkNear(MAX_DT, clamped, 1e-12, "dt clamp: raw 0.5s must clamp to 0.05s");

        // Exactly at the boundary should pass through unchanged.
        checkNear(MAX_DT, clock.clampDt(MAX_DT), 1e-12, "dt clamp: 0.05s boundary unchanged");

        // Just below the boundary unchanged.
        double below = 0.049;
        checkNear(below, clock.clampDt(below), 1e-12, "dt clamp: 0.049s unchanged");

        // A normal 60Hz frame is unchanged.
        checkNear(STEP, clock.clampDt(STEP), 1e-12, "dt clamp: 1/60s unchanged");
    }

    // ------------------------------------------------------------------
    // Check 2: accumulator converges to 1/60s steps.
    // ------------------------------------------------------------------
    private static void checkAccumulatorConvergence() {
        FixedStepClock clock = new FixedStepClock();

        // Feed exactly one STEP per tick for 120 ticks; each tick should yield exactly 1 step
        // and the accumulator should stay ~0 (within floating-point tolerance).
        int totalSteps = 0;
        for (int i = 0; i < 120; i++) {
            int steps = clock.advance(STEP);
            totalSteps += steps;
            checkEquals(1, steps, "accumulator: exactly 1 step per 1/60s tick (tick " + i + ")");
        }
        checkEquals(120, totalSteps, "accumulator: 120 ticks of 1/60s => 120 steps");
        checkNear(0.0, clock.accumulator(), 1e-9, "accumulator: converges to ~0 after exact steps");

        // Feed a half-step repeatedly: two half-steps should produce one full step.
        FixedStepClock halfClock = new FixedStepClock();
        int s1 = halfClock.advance(STEP / 2.0);
        int s2 = halfClock.advance(STEP / 2.0);
        checkEquals(0, s1, "accumulator: first half-step yields 0 steps");
        checkEquals(1, s2, "accumulator: second half-step completes 1 step");
        checkNear(0.0, halfClock.accumulator(), 1e-9, "accumulator: ~0 after two half-steps");
    }

    // ------------------------------------------------------------------
    // Check 3: a huge stall never triggers more than 5 catch-up steps.
    // ------------------------------------------------------------------
    private static void checkCatchupStepCap() {
        FixedStepClock clock = new FixedStepClock();

        // Simulate a 10-second stall. Raw dt is clamped to MAX_DT (0.05s) first, so the
        // accumulator only ever receives at most 0.05s per tick. Even so, the step loop must
        // be capped at MAX_CATCHUP_STEPS.
        double rawStall = 10.0;
        int steps = clock.advance(rawStall);

        check(steps <= MAX_CATCHUP_STEPS,
                "catch-up cap: 10s stall must yield <= " + MAX_CATCHUP_STEPS + " steps, got " + steps);
        check(steps >= 1,
                "catch-up cap: 10s stall must yield at least 1 step, got " + steps);

        // With dt clamped to 0.05s, 0.05 / (1/60) = 3 steps exactly (0.05 * 60 = 3.0).
        // The cap of 5 is not even reached here, but the invariant steps <= 5 must hold.
        checkEquals(3, steps, "catch-up cap: clamped 0.05s stall yields exactly 3 steps");

        // Now force the cap directly: bypass clamp by feeding many small advances that
        // accumulate, then a single advance that would exceed the cap if uncapped.
        FixedStepClock capClock = new FixedStepClock();
        // Manually push the accumulator to a large value via repeated clamped advances is not
        // possible (clamp bounds each to 0.05s). Instead, verify the cap logic directly by
        // constructing a clock with a pre-loaded accumulator.
        capClock.forceAccumulator(STEP * 100.0); // 100 steps worth
        int cappedSteps = capClock.advance(0.0); // dt 0, but accumulator already huge
        checkEquals(MAX_CATCHUP_STEPS, cappedSteps,
                "catch-up cap: pre-loaded 100-step accumulator must cap at " + MAX_CATCHUP_STEPS);
    }

    // ------------------------------------------------------------------
    // Check 4: leftover accumulator stays bounded after a stall.
    // ------------------------------------------------------------------
    private static void checkBoundedLeftoverAfterStall() {
        FixedStepClock clock = new FixedStepClock();

        // After a huge stall, the leftover accumulator must not grow unboundedly.
        // The contract: after capping at MAX_CATCHUP_STEPS, the accumulator is reduced by
        // (steps * STEP) and any excess beyond the cap is discarded (clamped), so leftover
        // stays < STEP (or at most a small bounded value).
        clock.advance(10.0);
        double leftover = clock.accumulator();

        check(leftover >= 0.0, "bounded leftover: accumulator must be non-negative, got " + leftover);
        check(leftover < STEP + 1e-9,
                "bounded leftover: accumulator must be < STEP after stall, got " + leftover);

        // Repeated stalls must not cause the accumulator to grow without bound.
        for (int i = 0; i < 50; i++) {
            clock.advance(10.0);
        }
        double afterMany = clock.accumulator();
        check(afterMany < STEP + 1e-9,
                "bounded leftover: accumulator stays < STEP after 50 stalls, got " + afterMany);
    }

    // ------------------------------------------------------------------
    // Check 5: zero and negative dt are safe (no steps, no negative accumulator).
    // ------------------------------------------------------------------
    private static void checkZeroAndNegativeDtAreSafe() {
        FixedStepClock clock = new FixedStepClock();

        int zeroSteps = clock.advance(0.0);
        checkEquals(0, zeroSteps, "zero dt: yields 0 steps");
        check(clock.accumulator() >= 0.0, "zero dt: accumulator non-negative");

        int negSteps = clock.advance(-1.0);
        checkEquals(0, negSteps, "negative dt: yields 0 steps");
        check(clock.accumulator() >= 0.0, "negative dt: accumulator non-negative");
    }

    // ------------------------------------------------------------------
    // Assertion helpers
    // ------------------------------------------------------------------
    private static void check(boolean condition, String message) {
        if (condition) {
            passed++;
        } else {
            failed++;
            failures.add(message);
            System.out.println("FAIL: " + message);
        }
    }

    private static void checkEquals(long expected, long actual, String message) {
        if (expected == actual) {
            passed++;
        } else {
            failed++;
            String full = message + " (expected=" + expected + ", actual=" + actual + ")";
            failures.add(full);
            System.out.println("FAIL: " + full);
        }
    }

    private static void checkNear(double expected, double actual, double tolerance, String message) {
        if (Math.abs(expected - actual) <= tolerance) {
            passed++;
        } else {
            failed++;
            String full = message + " (expected=" + expected + ", actual=" + actual
                    + ", tol=" + tolerance + ")";
            failures.add(full);
            System.out.println("FAIL: " + full);
        }
    }

    // ------------------------------------------------------------------
    // Reference FixedStepClock — mirrors the GameEngine timing contract.
    // ------------------------------------------------------------------
    /**
     * Minimal reference implementation of the fixed-timestep accumulator contract.
     *
     * <p>Contract:
     * <ol>
     *   <li>{@link #clampDt(double)} clamps raw dt to {@code [0, MAX_DT]}.</li>
     *   <li>{@link #advance(double)} clamps dt, adds to the accumulator, then runs at most
     *       {@code MAX_CATCHUP_STEPS} fixed steps of {@code STEP} seconds each.</li>
     *   <li>After the step loop, any accumulator excess beyond the cap is discarded so the
     *       leftover stays bounded (prevents spiral of death).</li>
     * </ol>
     */
    static final class FixedStepClock {
        private double accumulator = 0.0;

        /** Clamp raw dt to [0, MAX_DT]. Negative dt becomes 0. */
        double clampDt(double rawDt) {
            if (rawDt <= 0.0) {
                return 0.0;
            }
            return Math.min(rawDt, MAX_DT);
        }

        /**
         * Advance the clock by rawDt (clamped), returning the number of fixed steps to run.
         * Never returns more than {@code MAX_CATCHUP_STEPS}.
         */
        int advance(double rawDt) {
            double dt = clampDt(rawDt);
            accumulator += dt;

            int steps = 0;
            while (accumulator >= STEP && steps < MAX_CATCHUP_STEPS) {
                accumulator -= STEP;
                steps++;
            }

            // Discard excess beyond the cap so leftover stays bounded (< STEP).
            if (accumulator >= STEP) {
                accumulator = accumulator % STEP;
            }
            if (accumulator < 0.0) {
                accumulator = 0.0;
            }
            return steps;
        }

        double accumulator() {
            return accumulator;
        }

        /** Test-only hook to pre-load the accumulator for cap verification. */
        void forceAccumulator(double value) {
            this.accumulator = Math.max(0.0, value);
        }
    }
}
// === [MESH-SEAM: SECTION 1 END] ===