// === [MESH-SEAM: SECTION 1 START — WORLD STATE CONTAINER] ===
// PSEUDO_BLUEPRINT:
//   WorldState is the single mutable simulation container owned exclusively by the
//   fixed-timestep simulation thread. No other thread reads or writes its fields.
//   - reset(seed): fully reinitializes every field to a fresh run (atomic restart foundation).
//   - Player, hazards, pickups are stored as plain mutable records/objects in fixed-capacity
//     arrays (no per-tick allocation) so the sim loop stays allocation-free.
//   - RNG is a deterministic java.util.Random seeded per run; only the sim thread touches it.
//   - runTimer accumulates fixed dt; waveIndex advances via wave scaling rules owned by the engine.
//   - combo tracker: comboCount + comboTimer (seconds remaining before combo decays).
//   - runStatus: enum RUNNING / PAUSED / GAME_OVER / VICTORY (engine drives transitions).
//   - All fields package-private or private with sim-thread-only accessors; no synchronization
//     needed because single-owner discipline is enforced by construction (only GameEngine mutates).

package dev.emeraldpulse.sim;

import java.util.Random;

/**
 * Single-owner mutable world container for Emerald Pulse.
 *
 * <p>Threading contract: exactly one thread (the fixed-timestep simulation thread) may read or
 * mutate any field of this object. Input is delivered as an immutable snapshot drained once per
 * tick by the engine; this class never touches input, clocks, or rendering state.
 *
 * <p>Allocation contract: {@link #reset(long)} is the only method that allocates. The per-tick
 * simulation path mutates pre-allocated arrays in place so the hot loop performs zero heap
 * allocation.
 */
public final class WorldState {

    /** Run lifecycle status. Transitions are driven exclusively by the simulation engine. */
    public enum RunStatus {
        RUNNING,
        PAUSED,
        GAME_OVER,
        VICTORY
    }

    // ---- Tunable world constants (fixed, no per-run allocation) ----
    public static final int MAX_HAZARDS = 256;
    public static final int MAX_PICKUPS = 128;

    public static final double WORLD_WIDTH = 960.0;
    public static final double WORLD_HEIGHT = 540.0;

    public static final double PLAYER_RADIUS = 14.0;
    public static final double HAZARD_RADIUS = 12.0;
    public static final double PICKUP_RADIUS = 9.0;

    public static final double PLAYER_BASE_SPEED = 260.0; // units/sec
    public static final double DASH_SPEED = 720.0;        // units/sec during dash
    public static final double DASH_DURATION = 0.16;      // seconds
    public static final double DASH_COOLDOWN = 0.90;      // seconds

    public static final double COMBO_WINDOW = 2.50;       // seconds to chain next pickup
    public static final int COMBO_MAX = 16;

    // ---- Player state (mutable, sim-thread only) ----
    public double playerX;
    public double playerY;
    public double playerVx;
    public double playerVy;
    public double playerRadius;

    /** Remaining dash time in seconds; > 0 means dash is active. */
    public double dashTimeRemaining;
    /** Remaining dash cooldown in seconds; 0 means dash is ready. */
    public double dashCooldownRemaining;
    /** Direction of the active dash (unit vector), latched at dash start. */
    public double dashDirX;
    public double dashDirY;

    // ---- Hazard pool (fixed capacity, active count tracked) ----
    public final double[] hazardX = new double[MAX_HAZARDS];
    public final double[] hazardY = new double[MAX_HAZARDS];
    public final double[] hazardVx = new double[MAX_HAZARDS];
    public final double[] hazardVy = new double[MAX_HAZARDS];
    public final double[] hazardRadius = new double[MAX_HAZARDS];
    public int hazardCount;

    // ---- Pickup pool (fixed capacity, active count tracked) ----
    public final double[] pickupX = new double[MAX_PICKUPS];
    public final double[] pickupY = new double[MAX_PICKUPS];
    public final double[] pickupRadius = new double[MAX_PICKUPS];
    public final int[] pickupValue = new int[MAX_PICKUPS];
    public int pickupCount;

    // ---- Wave / scoring / combo ----
    public int waveIndex;
    public int score;
    public int comboCount;
    public double comboTimer;
    public int pickupsCollected;

    // ---- Run timing ----
    public double runTimer;
    public double waveTimer;

    // ---- Deterministic RNG (sim-thread only) ----
    public Random rng;
    public long seed;

    // ---- Lifecycle ----
    public RunStatus status;

    /**
     * Constructs an uninitialized world. Call {@link #reset(long)} before use.
     * The engine always calls reset() on construction and on restart.
     */
    public WorldState() {
        this.rng = new Random(0L);
        this.status = RunStatus.PAUSED;
    }

    /**
     * Fully reinitializes the world to a fresh run for the given seed.
     *
     * <p>This is the foundation of the atomic restart: the engine calls reset(seed) on the
     * simulation thread, then swaps in the freshly reset state. Every mutable field is
     * overwritten so no stale state can leak across runs.
     *
     * @param seed deterministic seed for hazard/pickup placement and wave generation
     */
    public void reset(long seed) {
        this.seed = seed;
        this.rng = new Random(seed);

        // Player centered, at rest, dash ready.
        this.playerX = WORLD_WIDTH * 0.5;
        this.playerY = WORLD_HEIGHT * 0.5;
        this.playerVx = 0.0;
        this.playerVy = 0.0;
        this.playerRadius = PLAYER_RADIUS;
        this.dashTimeRemaining = 0.0;
        this.dashCooldownRemaining = 0.0;
        this.dashDirX = 0.0;
        this.dashDirY = 0.0;

        // Clear hazard pool.
        this.hazardCount = 0;
        for (int i = 0; i < MAX_HAZARDS; i++) {
            this.hazardX[i] = 0.0;
            this.hazardY[i] = 0.0;
            this.hazardVx[i] = 0.0;
            this.hazardVy[i] = 0.0;
            this.hazardRadius[i] = HAZARD_RADIUS;
        }

        // Clear pickup pool.
        this.pickupCount = 0;
        for (int i = 0; i < MAX_PICKUPS; i++) {
            this.pickupX[i] = 0.0;
            this.pickupY[i] = 0.0;
            this.pickupRadius[i] = PICKUP_RADIUS;
            this.pickupValue[i] = 0;
        }

        // Wave / scoring / combo reset.
        this.waveIndex = 0;
        this.score = 0;
        this.comboCount = 0;
        this.comboTimer = 0.0;
        this.pickupsCollected = 0;

        // Timing reset.
        this.runTimer = 0.0;
        this.waveTimer = 0.0;

        // Fresh run starts running.
        this.status = RunStatus.RUNNING;
    }

    /** Returns true if the run is actively simulating (not paused or ended). */
    public boolean isRunning() {
        return status == RunStatus.RUNNING;
    }

    /** Returns true if the run has ended (game over or victory). */
    public boolean isEnded() {
        return status == RunStatus.GAME_OVER || status == RunStatus.VICTORY;
    }

    /** Returns true if the dash is currently active. */
    public boolean isDashing() {
        return dashTimeRemaining > 0.0;
    }

    /** Returns true if the dash is off cooldown and not already active. */
    public boolean canDash() {
        return dashCooldownRemaining <= 0.0 && dashTimeRemaining <= 0.0;
    }

    /** Returns the current combo multiplier (1-based, capped at COMBO_MAX). */
    public int comboMultiplier() {
        int m = comboCount + 1;
        return m > COMBO_MAX ? COMBO_MAX : m;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===