// === [MESH-SEAM: SECTION 1 START — CENTRAL TUNING CONSTANTS] ===
// PSEUDOCODE BLUEPRINT:
//   - final class GameConfig with private constructor (no instantiation, no state).
//   - All fields public static final primitives; zero mutable statics.
//   - Grouped by concern: timestep, arena, player, dash, hazard, collision, wave, combo, input.
//   - Every numeric literal used by simulation seams lives here exactly once.
//   - Derived values (e.g. max catch-up time) expressed as static final expressions of base constants.
//   - Sanity invariants documented in comments; no runtime assertions (pure constants).
package dev.emeraldpulse.sim;

/**
 * Central tuning constants for the Emerald Pulse fixed-timestep simulation.
 *
 * <p>Single source of truth for every fixed number consumed by the simulation seams
 * (timestep accumulator, dash cooldown/impulse, player and hazard radii, sub-step
 * safety factor, wave scaling curves, combo decay window). Logic seams must never
 * embed numeric literals that belong here.
 *
 * <p>This class is stateless and non-instantiable. All members are compile-time
 * constants so the JIT can fold them into call sites.
 */
public final class GameConfig {

    private GameConfig() {
        throw new AssertionError("GameConfig is a constants holder and must not be instantiated");
    }

    // ------------------------------------------------------------------
    // Fixed timestep / accumulator
    // ------------------------------------------------------------------

    /** Simulation tick rate in hertz. Fixed at 60 ticks per second. */
    public static final int TICKS_PER_SECOND = 60;

    /** Fixed simulation step in seconds (1/60 s). */
    public static final double FIXED_DT = 1.0 / (double) TICKS_PER_SECOND;

    /**
     * Maximum frame delta accepted from the host loop, in seconds.
     * Deltas above this are clamped so a stalled frame cannot spiral the accumulator.
     */
    public static final double MAX_FRAME_DT = 0.05;

    /**
     * Maximum number of fixed steps executed per host frame (catch-up cap).
     * Prevents the "spiral of death" when the host runs slower than real time.
     */
    public static final int MAX_CATCH_UP_STEPS = 5;

    /**
     * Maximum simulated time consumed by catch-up in a single host frame, in seconds.
     * Derived: MAX_CATCH_UP_STEPS * FIXED_DT (≈ 0.0833 s).
     */
    public static final double MAX_CATCH_UP_TIME = MAX_CATCH_UP_STEPS * FIXED_DT;

    /** Accumulator epsilon to absorb floating-point drift when comparing against FIXED_DT. */
    public static final double ACCUMULATOR_EPSILON = 1.0e-9;

    // ------------------------------------------------------------------
    // Arena
    // ------------------------------------------------------------------

    /** Arena width in world units. */
    public static final double ARENA_WIDTH = 960.0;

    /** Arena height in world units. */
    public static final double ARENA_HEIGHT = 540.0;

    /** Arena origin X (top-left of playfield). */
    public static final double ARENA_MIN_X = 0.0;

    /** Arena origin Y (top-left of playfield). */
    public static final double ARENA_MIN_Y = 0.0;

    /** Arena right edge X. */
    public static final double ARENA_MAX_X = ARENA_MIN_X + ARENA_WIDTH;

    /** Arena bottom edge Y. */
    public static final double ARENA_MAX_Y = ARENA_MIN_Y + ARENA_HEIGHT;

    // ------------------------------------------------------------------
    // Player
    // ------------------------------------------------------------------

    /** Player collision radius in world units. */
    public static final double PLAYER_RADIUS = 14.0;

    /** Player base movement speed in world units per second. */
    public static final double PLAYER_MOVE_SPEED = 260.0;

    /** Player spawn X (arena center). */
    public static final double PLAYER_SPAWN_X = ARENA_MIN_X + ARENA_WIDTH * 0.5;

    /** Player spawn Y (arena center). */
    public static final double PLAYER_SPAWN_Y = ARENA_MIN_Y + ARENA_HEIGHT * 0.5;

    /** Player starting hit points. */
    public static final int PLAYER_START_HP = 3;

    /** Invulnerability window after taking a hit, in seconds. */
    public static final double PLAYER_HIT_INVULN_SECONDS = 1.0;

    // ------------------------------------------------------------------
    // Dash (Spacebar)
    // ------------------------------------------------------------------

    /** Dash impulse speed in world units per second (applied for DASH_DURATION). */
    public static final double DASH_SPEED = 720.0;

    /** Dash active duration in seconds. */
    public static final double DASH_DURATION = 0.14;

    /** Dash cooldown in seconds, measured from dash start. */
    public static final double DASH_COOLDOWN = 0.75;

    /** Dash distance in world units (derived: DASH_SPEED * DASH_DURATION). */
    public static final double DASH_DISTANCE = DASH_SPEED * DASH_DURATION;

    /** Minimum input magnitude to treat a movement vector as a dash direction. */
    public static final double DASH_DIRECTION_EPSILON = 1.0e-6;

    // ------------------------------------------------------------------
    // Hazards
    // ------------------------------------------------------------------

    /** Base hazard collision radius in world units. */
    public static final double HAZARD_RADIUS = 12.0;

    /** Base hazard speed in world units per second at wave 1. */
    public static final double HAZARD_BASE_SPEED = 90.0;

    /** Additional hazard speed per wave, in world units per second. */
    public static final double HAZARD_SPEED_PER_WAVE = 12.0;

    /** Hard cap on hazard speed so late waves stay playable. */
    public static final double HAZARD_MAX_SPEED = 320.0;

    /** Base hazard count spawned at wave 1. */
    public static final int HAZARD_BASE_COUNT = 3;

    /** Additional hazards per wave. */
    public static final int HAZARD_COUNT_PER_WAVE = 1;

    /** Hard cap on simultaneous hazards. */
    public static final int HAZARD_MAX_COUNT = 24;

    /** Minimum spawn distance from the player at spawn time, in world units. */
    public static final double HAZARD_MIN_SPAWN_DISTANCE = 140.0;

    // ------------------------------------------------------------------
    // Collision / sub-stepping
    // ------------------------------------------------------------------

    /**
     * Sub-step safety factor: maximum distance any moving body may travel per
     * sub-step, expressed as a fraction of the smallest collision radius.
     * Guarantees no tunneling: travel per sub-step < radius.
     */
    public static final double SUBSTEP_SAFETY_FACTOR = 0.5;

    /**
     * Smallest collision radius among all bodies (player vs hazard).
     * Derived from the smaller of PLAYER_RADIUS and HAZARD_RADIUS.
     */
    public static final double MIN_COLLISION_RADIUS =
            Math.min(PLAYER_RADIUS, HAZARD_RADIUS);

    /**
     * Maximum allowed travel distance per collision sub-step, in world units.
     * Derived: MIN_COLLISION_RADIUS * SUBSTEP_SAFETY_FACTOR.
     */
    public static final double MAX_SUBSTEP_TRAVEL =
            MIN_COLLISION_RADIUS * SUBSTEP_SAFETY_FACTOR;

    /** Hard cap on sub-steps per tick to bound worst-case CPU cost. */
    public static final int MAX_SUBSTEPS_PER_TICK = 16;

    // ------------------------------------------------------------------
    // Waves
    // ------------------------------------------------------------------

    /** Duration of a wave in seconds before the next wave begins. */
    public static final double WAVE_DURATION = 12.0;

    /** Wave index at game start. */
    public static final int STARTING_WAVE = 1;

    /** Score awarded per hazard cleared, scaled by wave. */
    public static final int SCORE_PER_HAZARD_BASE = 10;

    /** Additional score per hazard per wave. */
    public static final int SCORE_PER_HAZARD_PER_WAVE = 5;

    // ------------------------------------------------------------------
    // Emerald combo pickups
    // ------------------------------------------------------------------

    /** Emerald pickup collision radius in world units. */
    public static final double EMERALD_RADIUS = 9.0;

    /** Base emerald spawn interval in seconds at wave 1. */
    public static final double EMERALD_SPAWN_INTERVAL = 2.5;

    /** Minimum emerald spawn interval in seconds (late-wave floor). */
    public static final double EMERALD_MIN_SPAWN_INTERVAL = 0.9;

    /** Interval reduction per wave, in seconds. */
    public static final double EMERALD_INTERVAL_PER_WAVE = 0.15;

    /** Maximum simultaneous emeralds on the field. */
    public static final int EMERALD_MAX_ON_FIELD = 6;

    /** Combo decay window in seconds: combo resets if no pickup within this window. */
    public static final double COMBO_DECAY_WINDOW = 3.0;

    /** Maximum combo multiplier tier. */
    public static final int COMBO_MAX_MULTIPLIER = 8;

    /** Base score per emerald pickup. */
    public static final int EMERALD_BASE_SCORE = 25;

    /** Score multiplier increment per combo step. */
    public static final int EMERALD_COMBO_SCORE_STEP = 10;

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    /** Maximum buffered input events drained per tick (bounds snapshot size). */
    public static final int INPUT_QUEUE_CAPACITY = 64;

    /** Dead-zone for analog movement axes (normalized -1..1). */
    public static final double INPUT_AXIS_DEADZONE = 0.15;

    // ------------------------------------------------------------------
    // Restart / lifecycle
    // ------------------------------------------------------------------

    /** Key code (logical) that triggers atomic restart. Documented for seams. */
    public static final String RESTART_KEY = "R";

    /** Key code (logical) that triggers dash. Documented for seams. */
    public static final String DASH_KEY = "SPACE";

    /** Key code (logical) that toggles pause. Documented for seams. */
    public static final String PAUSE_KEY = "P";
}
// === [MESH-SEAM: SECTION 1 END] ===