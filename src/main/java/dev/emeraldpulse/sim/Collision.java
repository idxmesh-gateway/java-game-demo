// === [MESH-SEAM: SECTION 1 START — COLLISION PRIMITIVES & SUB-STEP CLOSURE] ===
// PSEUDOCODE BLUEPRINT:
//   package dev.emeraldpulse.sim
//   final class Collision (private ctor, static-only utility)
//   - overlap(ax, ay, ar, bx, by, br): pure squared-distance predicate
//       dx = ax - bx; dy = ay - by; r = ar + br
//       return dx*dx + dy*dy <= r*r
//   - substepCount(displacement, minRadius): anti-tunneling slice count
//       guard: displacement <= 0 or minRadius <= 0 -> 1
//       maxAdvancePerSlice = minRadius * SUBSTEP_SAFETY_FRACTION (0.5)
//       raw = ceil(displacement / maxAdvancePerSlice)
//       clamp to [1, MAX_SUBSTEPS]
//   - clampSubstepCount(raw): pure clamp helper
//   - distanceSq(ax, ay, bx, by): squared distance helper
//   - Constants: SUBSTEP_SAFETY_FRACTION = 0.5, MAX_SUBSTEPS = 32
//   Zero external deps; strict Java 17+; no mutable static state.

package dev.emeraldpulse.sim;

/**
 * Pure, stateless circle-collision primitives and anti-tunneling sub-step
 * closure computation for the Emerald Pulse fixed-timestep simulation.
 *
 * <p>Contract: {@link #substepCount(double, double)} guarantees that no
 * entity advances more than {@link #SUBSTEP_SAFETY_FRACTION} of the smallest
 * interacting radius per slice, so fast-moving hazards cannot tunnel through
 * the player circle between fixed ticks.</p>
 */
public final class Collision {

    /**
     * Fraction of the smallest interacting radius that any entity may advance
     * per sub-step slice. 0.5 means each slice moves at most half the smallest
     * radius, guaranteeing overlap detection cannot be skipped.
     */
    public static final double SUBSTEP_SAFETY_FRACTION = 0.5d;

    /**
     * Hard upper bound on sub-step slices per tick. Prevents pathological
     * displacement values from exploding the per-tick collision budget.
     */
    public static final int MAX_SUBSTEPS = 32;

    private Collision() {
        // Static-only utility; not instantiable.
    }

    /**
     * Pure squared-distance circle overlap predicate.
     *
     * @param ax center x of circle A
     * @param ay center y of circle A
     * @param ar radius of circle A (must be &gt;= 0)
     * @param bx center x of circle B
     * @param by center y of circle B
     * @param br radius of circle B (must be &gt;= 0)
     * @return {@code true} iff the two circles overlap or touch
     */
    public static boolean overlap(
            final double ax,
            final double ay,
            final double ar,
            final double bx,
            final double by,
            final double br) {
        final double dx = ax - bx;
        final double dy = ay - by;
        final double radiusSum = ar + br;
        return dx * dx + dy * dy <= radiusSum * radiusSum;
    }

    /**
     * Squared Euclidean distance between two points. Pure helper used by
     * overlap and by callers that need distance without a sqrt.
     *
     * @param ax point A x
     * @param ay point A y
     * @param bx point B x
     * @param by point B y
     * @return squared distance
     */
    public static double distanceSq(
            final double ax,
            final double ay,
            final double bx,
            final double by) {
        final double dx = ax - bx;
        final double dy = ay - by;
        return dx * dx + dy * dy;
    }

    /**
     * Derives the number of sub-step slices required so that an entity moving
     * by {@code displacement} advances at most
     * {@link #SUBSTEP_SAFETY_FRACTION} of {@code minRadius} per slice.
     *
     * <p>This is the anti-tunneling closure: the returned count is always in
     * {@code [1, MAX_SUBSTEPS]}. Non-positive displacement or radius yields a
     * single slice (no sub-stepping needed / degenerate input).</p>
     *
     * @param displacement total movement magnitude for the tick (must be finite)
     * @param minRadius smallest interacting circle radius in the scene
     * @return sub-step slice count in {@code [1, MAX_SUBSTEPS]}
     */
    public static int substepCount(final double displacement, final double minRadius) {
        if (!(displacement > 0.0d) || !(minRadius > 0.0d)) {
            return 1;
        }
        final double maxAdvancePerSlice = minRadius * SUBSTEP_SAFETY_FRACTION;
        final double rawSlices = Math.ceil(displacement / maxAdvancePerSlice);
        if (!Double.isFinite(rawSlices)) {
            return MAX_SUBSTEPS;
        }
        return clampSubstepCount(rawSlices);
    }

    /**
     * Pure clamp of a raw slice count into {@code [1, MAX_SUBSTEPS]}.
     *
     * @param rawSlices raw (possibly fractional or out-of-range) slice count
     * @return clamped integer slice count in {@code [1, MAX_SUBSTEPS]}
     */
    public static int clampSubstepCount(final double rawSlices) {
        if (!(rawSlices > 1.0d)) {
            return 1;
        }
        if (rawSlices >= (double) MAX_SUBSTEPS) {
            return MAX_SUBSTEPS;
        }
        return (int) rawSlices;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===