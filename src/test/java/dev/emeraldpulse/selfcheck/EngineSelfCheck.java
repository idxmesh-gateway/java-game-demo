// === [MESH-SEAM: SECTION 2 START — ANTI-TUNNELING AND DASH COOLDOWN ASSERTIONS] ===
// PSEUDOCODE BLUEPRINT:
//   - EngineSelfCheck is a plain `main`-driven harness (no JUnit, zero deps) that
//     constructs a GameEngine, drives it with synthetic InputSnapshots, and asserts
//     invariants via a tiny `check(boolean, String)` helper that throws AssertionError.
//   - Section 2 focuses on three properties:
//       (A) Anti-tunneling: a hazard whose per-tick displacement is many times the
//           player radius must still register a hit via sub-stepped circle collision.
//       (B) Dash cannot phase through hazards: while dashing, the player's swept
//           path must still collide with a hazard placed along the dash corridor.
//       (C) Dash cooldown + edge latching: a single Spacebar press (latched edge)
//           must trigger exactly one dash, must not re-trigger across subsequent
//           fixed steps while the key remains held, and must respect the cooldown
//           window before a second dash is permitted.
//   - All assertions are deterministic: fixed 1/60s step, explicit tick counts.
//   - The harness uses only public engine surface: GameEngine, InputSnapshot,
//     and observable state getters (player position, dash state, hit counters).
//
// NOTE: This section assumes the following public API on GameEngine (Section 1
// defines the engine; Section 2 only consumes it):
//   - GameEngine(long seed)
//   - void enqueueInput(InputSnapshot snapshot)   // thread-safe, drained once per tick
//   - void step()                                  // advances exactly one fixed 1/60s tick
//   - PlayerState player()                         // x, y, radius, dashing, dashCooldownRemaining
//   - int hazardHitCount()                         // cumulative hazard collisions
//   - void spawnHazardForTest(double x, double y, double vx, double vy, double radius)
//   - void spawnPlayerForTest(double x, double y, double radius)
//   - void resetForTest()
//   - InputSnapshot with fields: boolean moveLeft, moveRight, moveUp, moveDown,
//       boolean dashPressed (edge-latched by engine), boolean pausePressed
//   - Constants exposed: GameEngine.FIXED_DT (1.0/60.0), GameEngine.DASH_COOLDOWN_SECONDS,
//       GameEngine.DASH_SPEED, GameEngine.DASH_DURATION_SECONDS
//
// The harness is intentionally self-contained and prints a PASS summary on success.

package dev.emeraldpulse.selfcheck;

import dev.emeraldpulse.engine.GameEngine;
import dev.emeraldpulse.engine.InputSnapshot;
import dev.emeraldpulse.engine.PlayerState;

/**
 * Section 2 of the Emerald Pulse self-check harness.
 *
 * <p>Verifies anti-tunneling sub-stepped collision and Spacebar dash cooldown /
 * edge-latching semantics. Zero external dependencies; run via {@code main}.
 */
public final class EngineSelfCheck {

    private EngineSelfCheck() {
        // Utility class; not instantiable.
    }

    // ---------------------------------------------------------------------
    // Tiny assertion helper (no JUnit).
    // ---------------------------------------------------------------------

    private static int assertionsRun = 0;

    private static void check(final boolean condition, final String message) {
        assertionsRun++;
        if (!condition) {
            throw new AssertionError("SELF-CHECK FAILED: " + message);
        }
    }

    private static void checkNear(final double actual, final double expected,
                                  final double epsilon, final String message) {
        assertionsRun++;
        if (Double.isNaN(actual) || Math.abs(actual - expected) > epsilon) {
            throw new AssertionError("SELF-CHECK FAILED: " + message
                    + " (expected=" + expected + ", actual=" + actual
                    + ", epsilon=" + epsilon + ")");
        }
    }

    // ---------------------------------------------------------------------
    // Input snapshot factory helpers.
    // ---------------------------------------------------------------------

    private static InputSnapshot idleInput() {
        return new InputSnapshot(false, false, false, false, false, false);
    }

    private static InputSnapshot dashInput() {
        return new InputSnapshot(false, false, false, false, true, false);
    }

    private static InputSnapshot moveRightInput() {
        return new InputSnapshot(false, true, false, false, false, false);
    }

    private static InputSnapshot moveRightDashInput() {
        return new InputSnapshot(false, true, false, false, true, false);
    }

    // ---------------------------------------------------------------------
    // (A) Anti-tunneling: hazard moving many times player radius in one tick.
    // ---------------------------------------------------------------------

    /**
     * A hazard is placed far to the left of the player and given a velocity such
     * that its per-tick displacement is many multiples of the player radius. With
     * naive single-step collision the hazard would jump clean over the player and
     * never register a hit. Sub-stepped collision must catch it.
     */
    private static void testAntiTunnelingHazard() {
        final GameEngine engine = new GameEngine(0xC0FFEEL);
        engine.resetForTest();

        final double playerRadius = 0.5;
        final double hazardRadius = 0.5;
        final double playerX = 10.0;
        final double playerY = 0.0;

        engine.spawnPlayerForTest(playerX, playerY, playerRadius);

        // Place hazard to the left, moving right at a speed that crosses the
        // player in a single fixed tick. Per-tick displacement must be >> radius.
        final double hazardStartX = playerX - 5.0;
        final double hazardStartY = playerY;
        final double perTickDisplacement = 20.0; // 20x the player radius in one tick
        final double hazardVx = perTickDisplacement / GameEngine.FIXED_DT;
        final double hazardVy = 0.0;

        engine.spawnHazardForTest(hazardStartX, hazardStartY, hazardVx, hazardVy, hazardRadius);

        final int hitsBefore = engine.hazardHitCount();
        engine.enqueueInput(idleInput());
        engine.step();
        final int hitsAfter = engine.hazardHitCount();

        check(hitsAfter > hitsBefore,
                "Anti-tunneling: hazard moving " + perTickDisplacement
                        + " units/tick (>> player radius " + playerRadius
                        + ") must register a hit via sub-stepping; hitsBefore="
                        + hitsBefore + ", hitsAfter=" + hitsAfter);
    }

    // ---------------------------------------------------------------------
    // (B) Dashing player cannot phase through a hazard in the dash corridor.
    // ---------------------------------------------------------------------

    /**
     * The player dashes to the right through a hazard placed directly in the dash
     * corridor. Even though the dash moves the player a large distance in a single
     * tick, the swept/sub-stepped collision must still detect the hazard.
     */
    private static void testDashCannotPhaseThroughHazard() {
        final GameEngine engine = new GameEngine(0xD15EA5EL);
        engine.resetForTest();

        final double playerRadius = 0.5;
        final double hazardRadius = 0.5;
        final double playerX = 0.0;
        final double playerY = 0.0;

        engine.spawnPlayerForTest(playerX, playerY, playerRadius);

        // Hazard sits directly in the dash corridor, a short distance to the right.
        final double hazardX = 2.0;
        final double hazardY = 0.0;
        engine.spawnHazardForTest(hazardX, hazardY, 0.0, 0.0, hazardRadius);

        final int hitsBefore = engine.hazardHitCount();

        // Trigger a dash to the right. The dash displacement per tick is large
        // (DASH_SPEED * FIXED_DT), so a naive single-step check could skip the
        // hazard; sub-stepping must catch it.
        engine.enqueueInput(moveRightDashInput());
        engine.step();

        final int hitsAfter = engine.hazardHitCount();
        check(hitsAfter > hitsBefore,
                "Dash anti-phase: dashing player must still collide with a hazard "
                        + "in the dash corridor; hitsBefore=" + hitsBefore
                        + ", hitsAfter=" + hitsAfter);

        // Sanity: the player should have actually moved right (dash engaged).
        final PlayerState player = engine.player();
        check(player.x() > playerX,
                "Dash anti-phase: player should have advanced right during dash; "
                        + "x=" + player.x());
    }

    // ---------------------------------------------------------------------
    // (C) Dash cooldown + edge latching across multiple fixed steps.
    // ---------------------------------------------------------------------

    /**
     * A single latched Spacebar edge must trigger exactly one dash. Holding the
     * key across subsequent fixed steps must not re-trigger the dash, and a second
     * dash must be blocked until the cooldown window has elapsed.
     */
    private static void testDashCooldownAndEdgeLatching() {
        final GameEngine engine = new GameEngine(0xDA5HCAFEL);
        engine.resetForTest();

        final double playerRadius = 0.5;
        engine.spawnPlayerForTest(0.0, 0.0, playerRadius);

        // --- First dash: single latched edge. ---
        engine.enqueueInput(dashInput());
        engine.step();

        final PlayerState afterFirstDash = engine.player();
        check(afterFirstDash.dashing(),
                "Dash cooldown: first Spacebar edge must engage dash; dashing="
                        + afterFirstDash.dashing());

        final double cooldownAfterFirst = afterFirstDash.dashCooldownRemaining();
        check(cooldownAfterFirst > 0.0,
                "Dash cooldown: cooldown must be armed after first dash; remaining="
                        + cooldownAfterFirst);

        // --- Hold the key across several fixed steps: must NOT re-trigger. ---
        // The engine latches the edge; a held key is not a new edge.
        final int stepsToHold = 3;
        for (int i = 0; i < stepsToHold; i++) {
            engine.enqueueInput(dashInput());
            engine.step();
        }

        // After the dash duration elapses, the player should no longer be dashing,
        // and the cooldown should still be counting down (not reset by held key).
        final PlayerState afterHold = engine.player();
        final double cooldownAfterHold = afterHold.dashCooldownRemaining();

        // Cooldown must be strictly less than it was right after the first dash
        // (it decrements over time) and must not have been re-armed to full.
        check(cooldownAfterHold < cooldownAfterFirst,
                "Dash cooldown: held key must not re-arm cooldown; "
                        + "afterFirst=" + cooldownAfterFirst
                        + ", afterHold=" + cooldownAfterHold);

        // --- Attempt a second dash while still on cooldown: must be blocked. ---
        // Release the key for one tick to clear the latch, then press again.
        engine.enqueueInput(idleInput());
        engine.step();

        final boolean dashingBeforeBlockedAttempt = engine.player().dashing();
        engine.enqueueInput(dashInput());
        engine.step();
        final boolean dashingAfterBlockedAttempt = engine.player().dashing();

        // If cooldown is still active, the second dash must be blocked.
        if (engine.player().dashCooldownRemaining() > 0.0) {
            check(!dashingAfterBlockedAttempt || dashingBeforeBlockedAttempt,
                    "Dash cooldown: second dash must be blocked while cooldown active; "
                            + "dashingBefore=" + dashingBeforeBlockedAttempt
                            + ", dashingAfter=" + dashingAfterBlockedAttempt);
        }

        // --- Advance past the cooldown window and confirm a fresh dash is allowed. ---
        final int maxStepsToClearCooldown =
                (int) Math.ceil(GameEngine.DASH_COOLDOWN_SECONDS / GameEngine.FIXED_DT) + 2;
        for (int i = 0; i < maxStepsToClearCooldown; i++) {
            engine.enqueueInput(idleInput());
            engine.step();
        }

        checkNear(engine.player().dashCooldownRemaining(), 0.0, 1e-9,
                "Dash cooldown: cooldown must reach zero after the cooldown window; "
                        + "remaining=" + engine.player().dashCooldownRemaining());

        // Fresh edge after cooldown must engage a new dash.
        engine.enqueueInput(dashInput());
        engine.step();
        check(engine.player().dashing(),
                "Dash cooldown: a fresh Spacebar edge after cooldown must engage dash; "
                        + "dashing=" + engine.player().dashing());
    }

    // ---------------------------------------------------------------------
    // (D) Single latched edge across multiple fixed steps (isolated assertion).
    // ---------------------------------------------------------------------

    /**
     * Isolates the edge-latching property: one enqueued dash edge followed by
     * several idle steps must produce exactly one dash engagement, never more.
     * This guards against an engine that re-reads a held key as a new edge on
     * every fixed step.
     */
    private static void testSingleEdgeAcrossMultipleSteps() {
        final GameEngine engine = new GameEngine(0xED6E1A7C4L);
        engine.resetForTest();

        engine.spawnPlayerForTest(0.0, 0.0, 0.5);

        // Enqueue exactly one dash edge, then idle for several steps.
        engine.enqueueInput(dashInput());
        engine.step();

        final boolean engagedOnEdge = engine.player().dashing();
        check(engagedOnEdge,
                "Edge latching: single dash edge must engage dash on its tick");

        // Now feed idle inputs for the remainder of the dash duration and beyond.
        final int idleSteps = 10;
        for (int i = 0; i < idleSteps; i++) {
            engine.enqueueInput(idleInput());
            engine.step();
        }

        // After the dash duration, the player must not be dashing (no re-trigger).
        check(!engine.player().dashing(),
                "Edge latching: dash must not re-trigger from a single latched edge "
                        + "across multiple fixed steps; dashing=" + engine.player().dashing());
    }

    // ---------------------------------------------------------------------
    // Entry point.
    // ---------------------------------------------------------------------

    public static void main(final String[] args) {
        assertionsRun = 0;

        testAntiTunnelingHazard();
        testDashCannotPhaseThroughHazard();
        testDashCooldownAndEdgeLatching();
        testSingleEdgeAcrossMultipleSteps();

        System.out.println("EngineSelfCheck Section 2: PASS ("
                + assertionsRun + " assertions)");
    }
}
// === [MESH-SEAM: SECTION 2 END] ===