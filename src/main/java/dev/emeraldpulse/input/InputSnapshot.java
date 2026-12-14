// === [MESH-SEAM: SECTION 1 START — IMMUTABLE PER-TICK INPUT SNAPSHOT RECORD] ===
// PSEUDO_BLUEPRINT:
//   - Package: dev.emeraldpulse.input
//   - Record InputSnapshot (immutable, final fields, zero mutable state):
//       * float moveX, moveY  -> analog movement axes, clamped to [-1, 1], NaN-safe (NaN -> 0)
//       * boolean dashPressed -> rising-edge dash request for this tick
//       * boolean pausePressed -> rising-edge pause toggle request for this tick
//       * boolean restartPressed -> rising-edge atomic restart request for this tick
//       * boolean focusLost -> true when window lost focus this tick (engine must pause + clear keys)
//   - Compact constructor: sanitize/clamp moveX/moveY (NaN -> 0f, clamp to [-1f, 1f]).
//   - Static factory: NONE (neutral/empty snapshot) -> all zeros/false.
//   - Static factory: of(...) convenience constructor.
//   - Helper: hasMovement() -> moveX != 0 || moveY != 0.
//   - Helper: isNeutral() -> no movement and no edges and not focusLost.
//   - No setters, no arrays, no collections -> trivially thread-safe & immutable.
//   - equals/hashCode/toString provided by record (float compare via Float.compare is fine for
//     snapshot identity; not used for gameplay logic).
// === [MESH-SEAM: SECTION 1 END] ===

package dev.emeraldpulse.input;

/**
 * Immutable per-tick input snapshot.
 *
 * <p>This record is the ONLY input contract the fixed-timestep simulation ever observes.
 * The input thread (AWT/Swing event dispatch) writes into a mutable staging buffer; the
 * simulation thread drains that buffer exactly once per fixed tick and constructs one
 * {@code InputSnapshot}. Because every field is {@code final} and primitive, the simulation
 * thread can never observe input mutating mid-tick, and no defensive copying is required.
 *
 * <p>Edge flags ({@code dashPressed}, {@code pausePressed}, {@code restartPressed}) are
 * rising-edge events: they are {@code true} for exactly one tick when the corresponding key
 * transitioned from up to down, and {@code false} otherwise. The engine is responsible for
 * consuming them once and never re-firing them.
 *
 * <p>{@code focusLost} is {@code true} for the tick in which the window lost focus. When set,
 * the engine must pause the simulation and clear all held keys so that no stale movement or
 * dash state leaks across the focus boundary.
 */
public record InputSnapshot(
        float moveX,
        float moveY,
        boolean dashPressed,
        boolean pausePressed,
        boolean restartPressed,
        boolean focusLost
) {

    /** Maximum magnitude of a single analog movement axis. */
    private static final float AXIS_LIMIT = 1.0f;

    /**
     * Compact constructor: sanitizes and clamps the analog movement axes.
     *
     * <p>NaN is coerced to {@code 0f} (neutral) so a misbehaving input source can never poison
     * the simulation with NaN positions. Values are clamped to {@code [-1, 1]} to guarantee the
     * simulation never receives out-of-range axis magnitudes.
     */
    public InputSnapshot {
        moveX = sanitizeAxis(moveX);
        moveY = sanitizeAxis(moveY);
    }

    /**
     * Coerces NaN to neutral and clamps the axis to {@code [-1, 1]}.
     *
     * @param value raw axis value
     * @return sanitized axis value in {@code [-1, 1]}
     */
    private static float sanitizeAxis(final float value) {
        if (Float.isNaN(value)) {
            return 0.0f;
        }
        if (value > AXIS_LIMIT) {
            return AXIS_LIMIT;
        }
        if (value < -AXIS_LIMIT) {
            return -AXIS_LIMIT;
        }
        return value;
    }

    /**
     * Returns the neutral snapshot: no movement, no edge events, no focus loss.
     *
     * @return a neutral {@code InputSnapshot}
     */
    public static InputSnapshot none() {
        return new InputSnapshot(0.0f, 0.0f, false, false, false, false);
    }

    /**
     * Convenience factory mirroring the canonical constructor.
     *
     * @param moveX          analog horizontal axis, clamped to {@code [-1, 1]}
     * @param moveY          analog vertical axis, clamped to {@code [-1, 1]}
     * @param dashPressed    rising-edge dash request
     * @param pausePressed   rising-edge pause toggle request
     * @param restartPressed rising-edge atomic restart request
     * @param focusLost      whether the window lost focus this tick
     * @return a new immutable snapshot
     */
    public static InputSnapshot of(
            final float moveX,
            final float moveY,
            final boolean dashPressed,
            final boolean pausePressed,
            final boolean restartPressed,
            final boolean focusLost
    ) {
        return new InputSnapshot(moveX, moveY, dashPressed, pausePressed, restartPressed, focusLost);
    }

    /**
     * Returns {@code true} if either movement axis is non-zero.
     *
     * @return whether the snapshot requests movement
     */
    public boolean hasMovement() {
        return moveX != 0.0f || moveY != 0.0f;
    }

    /**
     * Returns {@code true} if the snapshot carries no movement, no edge events, and no focus loss.
     *
     * @return whether the snapshot is completely neutral
     */
    public boolean isNeutral() {
        return moveX == 0.0f
                && moveY == 0.0f
                && !dashPressed
                && !pausePressed
                && !restartPressed
                && !focusLost;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===