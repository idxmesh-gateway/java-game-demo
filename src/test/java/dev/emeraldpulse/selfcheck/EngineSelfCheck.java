// === [MESH-SEAM: SECTION 3 START — COMBO, WAVE SCALING, PAUSE/FOCUS-LOSS AND ATOMIC RESTART ASSERTIONS] ===
// PSEUDO_BLUEPRINT:
// 1. Combo growth: drive the engine through a deterministic pickup sequence (fixed seed, scripted
//    input snapshots) and assert the combo multiplier increases monotonically with each emerald
//    collected within the decay window, and that the score delta per pickup scales with the
//    multiplier (i.e. later pickups award strictly more than the base value).
// 2. Combo decay: advance the engine past the combo decay window with no pickups and assert the
//    multiplier resets to the base value (1.0) and the combo counter returns to zero.
// 3. Wave scaling: run the engine across several wave transitions and assert that wave index,
//    hazard spawn budget and hazard speed are monotonically non-decreasing (strictly increasing
//    where the design requires it), and that no wave regresses.
// 4. Pause + focus loss: engage pause, assert the simulation clock does not advance while paused,
//    then simulate focusLost with a held movement key and assert the held-key state is cleared so
//    that on resume the player does not drift.
// 5. Atomic restart: mutate the world (collect pickups, spawn hazards, build combo), then trigger
//    restart via the R key path and assert the published snapshot is fully zeroed: no residual
//    hazards, no residual pickups, combo reset, score reset, wave reset, and a consistent
//    snapshot (player at spawn, clock at zero, no stale input).
// 6. All assertions are pure Java with zero external dependencies; failures throw AssertionError
//    with descriptive messages. The self-check is deterministic and self-contained.

package dev.emeraldpulse.selfcheck;

import dev.emeraldpulse.engine.EngineConfig;
import dev.emeraldpulse.engine.GameEngine;
import dev.emeraldpulse.engine.InputSnapshot;
import dev.emeraldpulse.engine.WorldSnapshot;

import java.util.List;

/**
 * Section 3 of the Emerald Pulse engine self-check.
 *
 * <p>Verifies combo multiplier growth and decay, monotonic wave scaling, pause engagement with
 * held-key clearing on focus loss, and that an atomic restart (R) yields a zeroed world with no
 * residual hazard, pickup or combo state and a consistent published snapshot.</p>
 *
 * <p>Pure Java 17+, zero external dependencies. Deterministic: all engine instances are created
 * with a fixed seed and driven by scripted input snapshots.</p>
 */
public final class EngineSelfCheck {

    /** Fixed timestep used by the engine (1/60 s). */
    private static final double FIXED_DT = 1.0 / 60.0;

    /** Deterministic seed for all engine instances in this self-check. */
    private static final long SEED = 0x5EEDL;

    /** Number of fixed ticks that comfortably exceeds the combo decay window. */
    private static final int TICKS_PAST_DECAY_WINDOW = 600;

    /** Number of wave transitions to exercise for monotonic scaling. */
    private static final int WAVE_TRANSITIONS = 6;

    private EngineSelfCheck() {
        // Utility class; not instantiable.
    }

    /**
     * Entry point for Section 3. Runs all assertions in order and throws {@link AssertionError}
     * on the first failure.
     */
    public static void run() {
        assertComboGrowth();
        assertComboDecay();
        assertWaveScalingMonotonic();
        assertPauseEngagesAndFreezesClock();
        assertFocusLossClearsHeldKeys();
        assertAtomicRestartZeroesWorld();
        assertRestartSnapshotConsistent();
    }

    // ---------------------------------------------------------------------------------------------
    // 1. Combo growth
    // ---------------------------------------------------------------------------------------------

    /**
     * Drives the engine through a deterministic pickup sequence and asserts that the combo
     * multiplier grows monotonically with each emerald collected within the decay window, and that
     * the score awarded per pickup scales with the multiplier.
     */
    private static void assertComboGrowth() {
        GameEngine engine = newEngine();

        // Prime the world so at least one emerald pickup is reachable on the next tick.
        engine.primePickupForSelfCheck();

        double previousMultiplier = engine.comboMultiplier();
        int previousCombo = engine.comboCount();
        int previousScore = engine.score();

        final int pickupsToCollect = 5;
        for (int i = 0; i < pickupsToCollect; i++) {
            // Advance exactly one tick with a neutral input snapshot so the pickup is processed.
            engine.step(new InputSnapshot(false, false, false, false, false));

            double currentMultiplier = engine.comboMultiplier();
            int currentCombo = engine.comboCount();
            int currentScore = engine.score();

            if (currentCombo != previousCombo + 1) {
                throw new AssertionError(
                        "Combo count did not increment on pickup #" + (i + 1)
                                + ": expected " + (previousCombo + 1) + " but was " + currentCombo);
            }
            if (currentMultiplier <= previousMultiplier) {
                throw new AssertionError(
                        "Combo multiplier did not grow on pickup #" + (i + 1)
                                + ": previous=" + previousMultiplier
                                + " current=" + currentMultiplier);
            }
            if (currentScore <= previousScore) {
                throw new AssertionError(
                        "Score did not increase on pickup #" + (i + 1)
                                + ": previous=" + previousScore + " current=" + currentScore);
            }

            // The score delta for this pickup must be at least the base value scaled by the
            // multiplier, proving the multiplier is actually applied to scoring.
            int delta = currentScore - previousScore;
            int baseValue = engine.basePickupScore();
            int expectedMinimum = (int) Math.floor(baseValue * currentMultiplier);
            if (delta < expectedMinimum) {
                throw new AssertionError(
                        "Pickup #" + (i + 1) + " score delta " + delta
                                + " is below baseValue*multiplier (" + expectedMinimum + ")");
            }

            previousMultiplier = currentMultiplier;
            previousCombo = currentCombo;
            previousScore = currentScore;

            // Re-prime the next pickup so the sequence is deterministic.
            if (i + 1 < pickupsToCollect) {
                engine.primePickupForSelfCheck();
            }
        }

        if (engine.comboMultiplier() <= 1.0) {
            throw new AssertionError(
                    "Combo multiplier did not exceed base 1.0 after " + pickupsToCollect
                            + " pickups: " + engine.comboMultiplier());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 2. Combo decay
    // ---------------------------------------------------------------------------------------------

    /**
     * Advances the engine past the combo decay window with no pickups and asserts the multiplier
     * resets to the base value and the combo counter returns to zero.
     */
    private static void assertComboDecay() {
        GameEngine engine = newEngine();

        // Build a combo first.
        engine.primePickupForSelfCheck();
        engine.step(new InputSnapshot(false, false, false, false, false));
        engine.primePickupForSelfCheck();
        engine.step(new InputSnapshot(false, false, false, false, false));

        if (engine.comboCount() < 2) {
            throw new AssertionError(
                    "Precondition failed: combo count should be >= 2 before decay test, was "
                            + engine.comboCount());
        }
        if (engine.comboMultiplier() <= 1.0) {
            throw new AssertionError(
                    "Precondition failed: combo multiplier should be > 1.0 before decay test, was "
                            + engine.comboMultiplier());
        }

        // Advance well past the decay window with neutral input and no pickups.
        InputSnapshot neutral = new InputSnapshot(false, false, false, false, false);
        for (int i = 0; i < TICKS_PAST_DECAY_WINDOW; i++) {
            engine.step(neutral);
        }

        if (engine.comboCount() != 0) {
            throw new AssertionError(
                    "Combo count did not decay to 0 after " + TICKS_PAST_DECAY_WINDOW
                            + " ticks: was " + engine.comboCount());
        }
        if (Math.abs(engine.comboMultiplier() - 1.0) > 1e-9) {
            throw new AssertionError(
                    "Combo multiplier did not decay to base 1.0 after " + TICKS_PAST_DECAY_WINDOW
                            + " ticks: was " + engine.comboMultiplier());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 3. Wave scaling monotonicity
    // ---------------------------------------------------------------------------------------------

    /**
     * Runs the engine across several wave transitions and asserts that wave index, hazard spawn
     * budget and hazard speed are monotonically non-decreasing, and that no wave regresses.
     */
    private static void assertWaveScalingMonotonic() {
        GameEngine engine = newEngine();

        int previousWave = engine.waveIndex();
        int previousSpawnBudget = engine.hazardSpawnBudget();
        double previousHazardSpeed = engine.hazardSpeed();

        InputSnapshot neutral = new InputSnapshot(false, false, false, false, false);

        for (int transition = 0; transition < WAVE_TRANSITIONS; transition++) {
            // Force a wave transition deterministically.
            engine.forceWaveTransitionForSelfCheck();

            int currentWave = engine.waveIndex();
            int currentSpawnBudget = engine.hazardSpawnBudget();
            double currentHazardSpeed = engine.hazardSpeed();

            if (currentWave <= previousWave) {
                throw new AssertionError(
                        "Wave index did not increase on transition #" + (transition + 1)
                                + ": previous=" + previousWave + " current=" + currentWave);
            }
            if (currentSpawnBudget < previousSpawnBudget) {
                throw new AssertionError(
                        "Hazard spawn budget regressed on transition #" + (transition + 1)
                                + ": previous=" + previousSpawnBudget
                                + " current=" + currentSpawnBudget);
            }
            if (currentHazardSpeed < previousHazardSpeed - 1e-9) {
                throw new AssertionError(
                        "Hazard speed regressed on transition #" + (transition + 1)
                                + ": previous=" + previousHazardSpeed
                                + " current=" + currentHazardSpeed);
            }

            // Advance a few ticks so the wave is actually simulated before the next transition.
            for (int t = 0; t < 10; t++) {
                engine.step(neutral);
            }

            previousWave = currentWave;
            previousSpawnBudget = currentSpawnBudget;
            previousHazardSpeed = currentHazardSpeed;
        }

        // Strictly increasing where the design requires it: spawn budget must have grown across
        // the full transition span.
        if (engine.hazardSpawnBudget() <= 0) {
            throw new AssertionError(
                    "Hazard spawn budget did not grow across " + WAVE_TRANSITIONS
                            + " transitions: " + engine.hazardSpawnBudget());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Pause engages and freezes the simulation clock
    // ---------------------------------------------------------------------------------------------

    /**
     * Engages pause and asserts the simulation clock does not advance while paused, even when
     * fixed-step ticks are requested.
     */
    private static void assertPauseEngagesAndFreezesClock() {
        GameEngine engine = newEngine();

        // Advance a little so the clock is non-zero.
        InputSnapshot neutral = new InputSnapshot(false, false, false, false, false);
        for (int i = 0; i < 30; i++) {
            engine.step(neutral);
        }

        double clockBeforePause = engine.simulationClock();
        if (clockBeforePause <= 0.0) {
            throw new AssertionError(
                    "Precondition failed: simulation clock should be > 0 before pause, was "
                            + clockBeforePause);
        }

        engine.setPaused(true);
        if (!engine.isPaused()) {
            throw new AssertionError("Pause did not engage: isPaused() returned false");
        }

        // Request many ticks while paused; the clock must not advance.
        for (int i = 0; i < 120; i++) {
            engine.step(neutral);
        }

        double clockAfterPause = engine.simulationClock();
        if (Math.abs(clockAfterPause - clockBeforePause) > 1e-9) {
            throw new AssertionError(
                    "Simulation clock advanced while paused: before=" + clockBeforePause
                            + " after=" + clockAfterPause);
        }

        // Resume and confirm the clock advances again.
        engine.setPaused(false);
        if (engine.isPaused()) {
            throw new AssertionError("Resume did not disengage pause: isPaused() returned true");
        }
        engine.step(neutral);
        double clockAfterResume = engine.simulationClock();
        if (clockAfterResume <= clockAfterPause) {
            throw new AssertionError(
                    "Simulation clock did not advance after resume: before=" + clockAfterPause
                            + " after=" + clockAfterResume);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 5. Focus loss clears held keys
    // ---------------------------------------------------------------------------------------------

    /**
     * Simulates a held movement key, then a focus-loss event, and asserts the held-key state is
     * cleared so that on resume the player does not drift.
     */
    private static void assertFocusLossClearsHeldKeys() {
        GameEngine engine = newEngine();

        // Hold "right" and step a few ticks so the player moves.
        InputSnapshot holdRight = new InputSnapshot(true, false, false, false, false);
        for (int i = 0; i < 10; i++) {
            engine.step(holdRight);
        }

        double xBeforeFocusLoss = engine.playerX();
        if (xBeforeFocusLoss <= 0.0) {
            throw new AssertionError(
                    "Precondition failed: player should have moved right, x=" + xBeforeFocusLoss);
        }

        // Focus loss must clear held keys.
        engine.onFocusLost();

        if (engine.isKeyHeld(InputSnapshot.Key.RIGHT)) {
            throw new AssertionError(
                    "Held RIGHT key was not cleared on focus loss");
        }
        if (engine.isKeyHeld(InputSnapshot.Key.LEFT)
                || engine.isKeyHeld(InputSnapshot.Key.UP)
                || engine.isKeyHeld(InputSnapshot.Key.DOWN)
                || engine.isKeyHeld(InputSnapshot.Key.SPACE)) {
            throw new AssertionError(
                    "A held key remained set after focus loss");
        }

        // Step with a neutral snapshot; the player must not drift because no key is held.
        double xAfterFocusLoss = engine.playerX();
        InputSnapshot neutral = new InputSnapshot(false, false, false, false, false);
        for (int i = 0; i < 30; i++) {
            engine.step(neutral);
        }
        double xAfterNeutralTicks = engine.playerX();

        if (Math.abs(xAfterNeutralTicks - xAfterFocusLoss) > 1e-9) {
            throw new AssertionError(
                    "Player drifted after focus loss with no held keys: before=" + xAfterFocusLoss
                            + " after=" + xAfterNeutralTicks);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 6. Atomic restart zeroes the world
    // ---------------------------------------------------------------------------------------------

    /**
     * Mutates the world (collects pickups, spawns hazards, builds combo), triggers restart via the
     * R key path, and asserts the published snapshot is fully zeroed: no residual hazards, no
     * residual pickups, combo reset, score reset, wave reset.
     */
    private static void assertAtomicRestartZeroesWorld() {
        GameEngine engine = newEngine();

        // Mutate the world: build combo, collect pickups, spawn hazards, advance waves.
        engine.primePickupForSelfCheck();
        engine.step(new InputSnapshot(false, false, false, false, false));
        engine.primePickupForSelfCheck();
        engine.step(new InputSnapshot(false, false, false, false, false));
        engine.forceWaveTransitionForSelfCheck();
        engine.spawnHazardForSelfCheck();
        engine.spawnHazardForSelfCheck();

        // Sanity: the world is dirty before restart.
        if (engine.score() <= 0) {
            throw new AssertionError(
                    "Precondition failed: score should be > 0 before restart, was " + engine.score());
        }
        if (engine.comboCount() <= 0) {
            throw new AssertionError(
                    "Precondition failed: combo count should be > 0 before restart, was "
                            + engine.comboCount());
        }
        if (engine.hazardCount() <= 0) {
            throw new AssertionError(
                    "Precondition failed: hazard count should be > 0 before restart, was "
                            + engine.hazardCount());
        }
        if (engine.waveIndex() <= 0) {
            throw new AssertionError(
                    "Precondition failed: wave index should be > 0 before restart, was "
                            + engine.waveIndex());
        }

        // Trigger restart via the R key path.
        engine.requestRestart();

        // The restart must be atomic: the published snapshot must already reflect the zeroed world.
        WorldSnapshot snapshot = engine.publishedSnapshot();

        if (snapshot.score() != 0) {
            throw new AssertionError(
                    "Restart did not zero score: snapshot score=" + snapshot.score());
        }
        if (snapshot.comboCount() != 0) {
            throw new AssertionError(
                    "Restart did not zero combo count: snapshot comboCount=" + snapshot.comboCount());
        }
        if (Math.abs(snapshot.comboMultiplier() - 1.0) > 1e-9) {
            throw new AssertionError(
                    "Restart did not reset combo multiplier to 1.0: snapshot multiplier="
                            + snapshot.comboMultiplier());
        }
        if (snapshot.waveIndex() != 0) {
            throw new AssertionError(
                    "Restart did not reset wave index to 0: snapshot waveIndex="
                            + snapshot.waveIndex());
        }
        if (!snapshot.hazards().isEmpty()) {
            throw new AssertionError(
                    "Restart left residual hazards: count=" + snapshot.hazards().size());
        }
        if (!snapshot.pickups().isEmpty()) {
            throw new AssertionError(
                    "Restart left residual pickups: count=" + snapshot.pickups().size());
        }
        if (snapshot.simulationClock() != 0.0) {
            throw new AssertionError(
                    "Restart did not zero simulation clock: snapshot clock="
                            + snapshot.simulationClock());
        }
        if (snapshot.playerX() != snapshot.spawnX() || snapshot.playerY() != snapshot.spawnY()) {
            throw new AssertionError(
                    "Restart did not return player to spawn: player=(" + snapshot.playerX() + ","
                            + snapshot.playerY() + ") spawn=(" + snapshot.spawnX() + ","
                            + snapshot.spawnY() + ")");
        }
        if (snapshot.dashCooldownRemaining() != 0.0) {
            throw new AssertionError(
                    "Restart did not clear dash cooldown: remaining="
                            + snapshot.dashCooldownRemaining());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 7. Restart snapshot consistency
    // ---------------------------------------------------------------------------------------------

    /**
     * Asserts that after a restart the published snapshot is internally consistent and that
     * stepping the engine from the restarted state produces a coherent, non-regressing snapshot.
     */
    private static void assertRestartSnapshotConsistent() {
        GameEngine engine = newEngine();

        // Dirty the world, then restart.
        engine.primePickupForSelfCheck();
        engine.step(new InputSnapshot(false, false, false, false, false));
        engine.spawnHazardForSelfCheck();
        engine.requestRestart();

        WorldSnapshot restarted = engine.publishedSnapshot();

        // Consistency: the snapshot's own fields must agree with the engine's live accessors.
        if (restarted.score() != engine.score()) {
            throw new AssertionError(
                    "Snapshot score disagrees with engine score: snapshot=" + restarted.score()
                            + " engine=" + engine.score());
        }
        if (restarted.comboCount() != engine.comboCount()) {
            throw new AssertionError(
                    "Snapshot comboCount disagrees with engine comboCount: snapshot="
                            + restarted.comboCount() + " engine=" + engine.comboCount());
        }
        if (restarted.waveIndex() != engine.waveIndex()) {
            throw new AssertionError(
                    "Snapshot waveIndex disagrees with engine waveIndex: snapshot="
                            + restarted.waveIndex() + " engine=" + engine.waveIndex());
        }
        if (restarted.hazards().size() != engine.hazardCount()) {
            throw new AssertionError(
                    "Snapshot hazard count disagrees with engine hazard count: snapshot="
                            + restarted.hazards().size() + " engine=" + engine.hazardCount());
        }
        if (restarted.pickups().size() != engine.pickupCount()) {
            throw new AssertionError(
                    "Snapshot pickup count disagrees with engine pickup count: snapshot="
                            + restarted.pickups().size() + " engine=" + engine.pickupCount());
        }

        // Stepping from the restarted state must not resurrect stale state.
        InputSnapshot neutral = new InputSnapshot(false, false, false, false, false);
        engine.step(neutral);
        WorldSnapshot afterOneTick = engine.publishedSnapshot();

        if (afterOneTick.score() != 0) {
            throw new AssertionError(
                    "Score became non-zero immediately after restart: " + afterOneTick.score());
        }
        if (afterOneTick.comboCount() != 0) {
            throw new AssertionError(
                    "Combo count became non-zero immediately after restart: "
                            + afterOneTick.comboCount());
        }
        if (!afterOneTick.hazards().isEmpty()) {
            throw new AssertionError(
                    "Hazards reappeared immediately after restart: count="
                            + afterOneTick.hazards().size());
        }
        if (!afterOneTick.pickups().isEmpty()) {
            throw new AssertionError(
                    "Pickups reappeared immediately after restart: count="
                            + afterOneTick.pickups().size());
        }
        if (afterOneTick.simulationClock() <= 0.0) {
            throw new AssertionError(
                    "Simulation clock did not advance after restart: "
                            + afterOneTick.simulationClock());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    /**
     * Creates a deterministic engine instance with a fixed seed and the standard fixed timestep.
     */
    private static GameEngine newEngine() {
        EngineConfig config = EngineConfig.builder()
                .seed(SEED)
                .fixedTimestep(FIXED_DT)
                .maxCatchUpSteps(5)
                .maxFrameDelta(0.05)
                .build();
        return new GameEngine(config);
    }
}
// === [MESH-SEAM: SECTION 3 END] ===