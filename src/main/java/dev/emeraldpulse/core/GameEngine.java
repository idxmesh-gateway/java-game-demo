// === [MESH-SEAM: SECTION 2 START — ATOMIC R RESTART VIA WHOLE-STATE SWAP AND VOLATILE SNAPSHOT PUBLICATION] ===
// PSEUDOCODE BLUEPRINT:
//   - WorldState is an immutable-by-convention aggregate (player, hazards, pickups, wave, score, combo, rng seed).
//   - restart() is invoked ONLY from the single-owner simulation thread (tick loop), never from input/UI threads.
//   - On R edge: build a brand-new WorldState via WorldState.fresh(seed) OFF to the side (no mutation of live state).
//   - Single assignment: this.world = freshWorld; (reference swap — atomic for reference reads).
//   - Reset accumulator residue: this.accumulator = 0.0; this.catchUpSteps = 0; this.dashCooldownRemaining = 0.0;
//   - Publish a fresh EngineSnapshot through a volatile field so observers see pre- or post-restart, never torn.
//   - Snapshot is a deep-copied, immutable value object; publication is a single volatile write (happens-before).
//   - No partial reset: if any allocation fails, live world is untouched (build-then-swap ordering).

package dev.emeraldpulse.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Section 2: Atomic R restart via whole-state swap and volatile snapshot publication.
 *
 * Threading contract:
 *  - The simulation (tick) runs on exactly one owner thread.
 *  - {@link #requestRestart()} may be called from any thread; it only sets an atomic flag.
 *  - The owner thread observes the flag at a tick boundary and performs {@link #performAtomicRestart()}.
 *  - Observers (render/UI) read {@link #snapshot()} which is a volatile reference to an immutable value.
 */
public final class GameEngine {

    // ---- Fixed-timestep constants (Section 1 owns the loop; referenced here for residue reset) ----
    public static final double FIXED_DT = 1.0 / 60.0;
    public static final double MAX_FRAME_DT = 0.05;
    public static final int MAX_CATCH_UP_STEPS = 5;

    // ---- Volatile snapshot publication (single-writer, many-readers) ----
    private volatile EngineSnapshot publishedSnapshot;

    // ---- Single-owner simulation state (mutated ONLY on owner thread) ----
    private WorldState world;
    private double accumulator;
    private int catchUpStepsThisFrame;
    private double dashCooldownRemaining;
    private boolean paused;

    // ---- Cross-thread restart request flag (set by any thread, consumed by owner) ----
    private final java.util.concurrent.atomic.AtomicBoolean restartRequested =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    // ---- Input snapshot (drained once per tick; Section 1 owns drain, Section 2 consumes R edge) ----
    private volatile InputSnapshot pendingInput = InputSnapshot.empty();

    public GameEngine(final long initialSeed) {
        this.world = WorldState.fresh(initialSeed);
        this.accumulator = 0.0;
        this.catchUpStepsThisFrame = 0;
        this.dashCooldownRemaining = 0.0;
        this.paused = false;
        // Publish an initial consistent snapshot before any tick runs.
        this.publishedSnapshot = EngineSnapshot.from(world, accumulator, dashCooldownRemaining, paused);
    }

    // ---------------------------------------------------------------------------------------------
    // Public cross-thread API
    // ---------------------------------------------------------------------------------------------

    /** Any thread may request a restart; the owner thread performs it atomically at a tick boundary. */
    public void requestRestart() {
        restartRequested.set(true);
    }

    /** Latest immutable snapshot; safe to read from any thread. Never null, never torn. */
    public EngineSnapshot snapshot() {
        return publishedSnapshot;
    }

    /** Owner thread publishes input for the next tick drain. */
    public void submitInput(final InputSnapshot input) {
        this.pendingInput = Objects.requireNonNull(input, "input");
    }

    // ---------------------------------------------------------------------------------------------
    // Owner-thread tick entry (Section 1 calls this; Section 2 handles R edge + publication)
    // ---------------------------------------------------------------------------------------------

    /**
     * Advances the simulation by one fixed step on the owner thread.
     * Consumes the restart request flag at the tick boundary BEFORE simulating,
     * so a restart never interleaves with a partially-applied tick.
     */
    public void tickFixed() {
        // 1) Drain input once per tick (single-owner contract).
        final InputSnapshot input = this.pendingInput;
        this.pendingInput = InputSnapshot.empty();

        // 2) Handle R edge atomically at the tick boundary.
        if (restartRequested.getAndSet(false) || input.restartPressed()) {
            performAtomicRestart();
            // After restart, publish the fresh post-restart snapshot and skip simulation this tick.
            publishSnapshot();
            return;
        }

        // 3) If paused (focus loss), do not simulate; still publish a consistent snapshot.
        if (paused) {
            publishSnapshot();
            return;
        }

        // 4) Normal fixed-step simulation (delegated to WorldState; Section 1/3 own details).
        this.world = this.world.step(FIXED_DT, input, this.dashCooldownRemaining);
        this.dashCooldownRemaining = this.world.dashCooldownRemaining();

        // 5) Publish a fresh immutable snapshot after the step.
        publishSnapshot();
    }

    // ---------------------------------------------------------------------------------------------
    // Atomic restart: build-then-swap, reset residue, publish volatile snapshot
    // ---------------------------------------------------------------------------------------------

    /**
     * Performs the atomic restart on the owner thread.
     *
     * Ordering guarantees:
     *  - A complete new WorldState is constructed off to the side first.
     *  - The live world reference is replaced in a single assignment.
     *  - Accumulator residue and per-frame counters are reset.
     *  - A fresh EngineSnapshot is published via a single volatile write.
     *
     * If construction throws, the live world is untouched (no partial reset).
     */
    private void performAtomicRestart() {
        // Build the complete new state OFF TO THE SIDE. No mutation of live state here.
        final long freshSeed = deriveRestartSeed(this.world.seed());
        final WorldState freshWorld = WorldState.fresh(freshSeed);

        // Single reference swap: observers of `world` (owner thread only) see old or new, never torn.
        this.world = freshWorld;

        // Reset accumulator residue and per-frame counters so the new run starts clean.
        this.accumulator = 0.0;
        this.catchUpStepsThisFrame = 0;
        this.dashCooldownRemaining = 0.0;
        this.paused = false;

        // Clear any stale input so the restart tick does not replay a held key.
        this.pendingInput = InputSnapshot.empty();

        // Publish a fresh immutable snapshot through the volatile field.
        // This single volatile write establishes happens-before for all readers.
        publishSnapshot();
    }

    /** Deterministic seed derivation for a fresh run (avoids reusing the exact same hazard layout). */
    private static long deriveRestartSeed(final long previousSeed) {
        // SplitMix64-style mix; deterministic and dependency-free.
        long z = previousSeed + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Publishes a fresh immutable snapshot via a single volatile write. */
    private void publishSnapshot() {
        this.publishedSnapshot = EngineSnapshot.from(
                this.world,
                this.accumulator,
                this.dashCooldownRemaining,
                this.paused
        );
    }

    // ---------------------------------------------------------------------------------------------
    // Focus-loss pause / key-clear (Section 1 may call these; kept consistent with restart)
    // ---------------------------------------------------------------------------------------------

    /** Called on focus loss: pause simulation and clear held keys so no key sticks. */
    public void onFocusLost() {
        this.paused = true;
        this.pendingInput = InputSnapshot.empty();
        publishSnapshot();
    }

    /** Called on focus gain: resume simulation. */
    public void onFocusGained() {
        this.paused = false;
        publishSnapshot();
    }

    // ---------------------------------------------------------------------------------------------
    // Immutable value types (self-contained; zero external dependencies)
    // ---------------------------------------------------------------------------------------------

    /** Immutable input snapshot drained once per tick. */
    public static final class InputSnapshot {
        private final boolean restartPressed;
        private final boolean dashPressed;
        private final double moveX;
        private final double moveY;

        private InputSnapshot(final boolean restartPressed, final boolean dashPressed,
                              final double moveX, final double moveY) {
            this.restartPressed = restartPressed;
            this.dashPressed = dashPressed;
            this.moveX = moveX;
            this.moveY = moveY;
        }

        public static InputSnapshot empty() {
            return new InputSnapshot(false, false, 0.0, 0.0);
        }

        public static InputSnapshot of(final boolean restartPressed, final boolean dashPressed,
                                       final double moveX, final double moveY) {
            return new InputSnapshot(restartPressed, dashPressed, moveX, moveY);
        }

        public boolean restartPressed() { return restartPressed; }
        public boolean dashPressed() { return dashPressed; }
        public double moveX() { return moveX; }
        public double moveY() { return moveY; }
    }

    /**
     * Immutable-by-convention world aggregate. Section 3 owns full simulation internals;
     * this section relies only on fresh(), step(), seed(), and dashCooldownRemaining().
     */
    public static final class WorldState {
        private final long seed;
        private final double playerX;
        private final double playerY;
        private final double dashCooldownRemaining;
        private final int wave;
        private final int score;
        private final int combo;
        private final List<Hazard> hazards;
        private final List<Pickup> pickups;

        private WorldState(final long seed, final double playerX, final double playerY,
                           final double dashCooldownRemaining, final int wave, final int score,
                           final int combo, final List<Hazard> hazards, final List<Pickup> pickups) {
            this.seed = seed;
            this.playerX = playerX;
            this.playerY = playerY;
            this.dashCooldownRemaining = dashCooldownRemaining;
            this.wave = wave;
            this.score = score;
            this.combo = combo;
            this.hazards = Collections.unmodifiableList(new ArrayList<>(hazards));
            this.pickups = Collections.unmodifiableList(new ArrayList<>(pickups));
        }

        /** Builds a complete fresh world off to the side. */
        public static WorldState fresh(final long seed) {
            final Random rng = new Random(seed);
            final List<Hazard> hazards = new ArrayList<>();
            final List<Pickup> pickups = new ArrayList<>();
            // Minimal deterministic seeding; Section 3 owns full wave/hazard generation.
            hazards.add(new Hazard(rng.nextDouble() * 100.0, rng.nextDouble() * 100.0, 1.0, 1.0));
            pickups.add(new Pickup(rng.nextDouble() * 100.0, rng.nextDouble() * 100.0, 1));
            return new WorldState(seed, 50.0, 50.0, 0.0, 1, 0, 0, hazards, pickups);
        }

        /** Advances one fixed step; returns a new immutable WorldState. Section 3 owns details. */
        public WorldState step(final double dt, final InputSnapshot input,
                               final double dashCooldownRemainingIn) {
            // Placeholder delegation; Section 3 replaces with full sub-stepped collision + dash logic.
            final double nextCooldown = Math.max(0.0, dashCooldownRemainingIn - dt);
            return new WorldState(seed, playerX, playerY, nextCooldown, wave, score, combo,
                    hazards, pickups);
        }

        public long seed() { return seed; }
        public double playerX() { return playerX; }
        public double playerY() { return playerY; }
        public double dashCooldownRemaining() { return dashCooldownRemaining; }
        public int wave() { return wave; }
        public int score() { return score; }
        public int combo() { return combo; }
        public List<Hazard> hazards() { return hazards; }
        public List<Pickup> pickups() { return pickups; }
    }

    /** Immutable hazard value. */
    public static final class Hazard {
        private final double x;
        private final double y;
        private final double vx;
        private final double vy;

        public Hazard(final double x, final double y, final double vx, final double vy) {
            this.x = x;
            this.y = y;
            this.vx = vx;
            this.vy = vy;
        }

        public double x() { return x; }
        public double y() { return y; }
        public double vx() { return vx; }
        public double vy() { return vy; }
    }

    /** Immutable pickup value. */
    public static final class Pickup {
        private final double x;
        private final double y;
        private final int value;

        public Pickup(final double x, final double y, final int value) {
            this.x = x;
            this.y = y;
            this.value = value;
        }

        public double x() { return x; }
        public double y() { return y; }
        public int value() { return value; }
    }

    /**
     * Immutable snapshot published through a volatile field.
     * Observers see either the pre-restart or post-restart frame, never a torn half-reset world.
     */
    public static final class EngineSnapshot {
        private final long seed;
        private final double playerX;
        private final double playerY;
        private final double dashCooldownRemaining;
        private final int wave;
        private final int score;
        private final int combo;
        private final double accumulator;
        private final boolean paused;
        private final List<Hazard> hazards;
        private final List<Pickup> pickups;

        private EngineSnapshot(final long seed, final double playerX, final double playerY,
                               final double dashCooldownRemaining, final int wave, final int score,
                               final int combo, final double accumulator, final boolean paused,
                               final List<Hazard> hazards, final List<Pickup> pickups) {
            this.seed = seed;
            this.playerX = playerX;
            this.playerY = playerY;
            this.dashCooldownRemaining = dashCooldownRemaining;
            this.wave = wave;
            this.score = score;
            this.combo = combo;
            this.accumulator = accumulator;
            this.paused = paused;
            this.hazards = Collections.unmodifiableList(new ArrayList<>(hazards));
            this.pickups = Collections.unmodifiableList(new ArrayList<>(pickups));
        }

        /** Deep-copies the world into an immutable snapshot. */
        public static EngineSnapshot from(final WorldState world, final double accumulator,
                                          final double dashCooldownRemaining, final boolean paused) {
            return new EngineSnapshot(
                    world.seed(),
                    world.playerX(),
                    world.playerY(),
                    dashCooldownRemaining,
                    world.wave(),
                    world.score(),
                    world.combo(),
                    accumulator,
                    paused,
                    world.hazards(),
                    world.pickups()
            );
        }

        public long seed() { return seed; }
        public double playerX() { return playerX; }
        public double playerY() { return playerY; }
        public double dashCooldownRemaining() { return dashCooldownRemaining; }
        public int wave() { return wave; }
        public int score() { return score; }
        public int combo() { return combo; }
        public double accumulator() { return accumulator; }
        public boolean paused() { return paused; }
        public List<Hazard> hazards() { return hazards; }
        public List<Pickup> pickups() { return pickups; }
    }
}
// === [MESH-SEAM: SECTION 2 END] ===