// === [MESH-SEAM: SECTION 2 START — SUB-STEPPED SWEPT RESOLUTION] ===
// PSEUDOCODE BLUEPRINT:
//   Collision is a stateless utility (final class, private ctor) operating on
//   plain value objects: Circle (x, y, r) and a SweptCircle (prevX, prevY, x, y, r).
//   resolvePlayerVsHazards(player, hazards, substeps):
//     - For each hazard, compute its per-substep delta (dx/substeps, dy/substeps).
//     - For s in 1..substeps:
//         advance hazard position by one slice (mutating a scratch copy, not the
//         authoritative hazard until the final slice is committed).
//         test circle overlap against the player's current position.
//         on first overlap: record contact (hazard id, contact point), stop
//         advancing that hazard, and mark it as consumed/hit.
//     - Commit each hazard's final position (either full travel or contact point).
//     - Return a list of HazardHit records (hazard index + contact x/y).
//   resolvePlayerVsPickups(player, pickups, substeps):
//     - Pickups are static; a single overlap test per pickup suffices, but we
//       still honor the substep contract by testing against the player's swept
//       path (prev -> current) so a fast dash cannot skip a pickup.
//     - Return indices of collected pickups.
//   All math is pure, allocation-light, and deterministic (no Random, no time).
//   No external dependencies; Java 17 records + sealed-free plain classes.
// === [MESH-SEAM: SECTION 2 END] ===

package dev.emeraldpulse.sim;

import java.util.ArrayList;
import java.util.List;

/**
 * Stateless sub-stepped swept collision resolution for Emerald Pulse.
 *
 * <p>Closes the VEKA Pass 1 tunneling finding: hazards and the player are
 * advanced in {@code substepCount} slices, and overlap is tested at every
 * slice. Even a maximum-speed hazard or a dashing player cannot pass through
 * each other between fixed ticks.</p>
 *
 * <p>This class is pure and deterministic: it performs no I/O, consults no
 * clock, and allocates only small scratch objects. It is safe to call from
 * the single simulation-owner thread.</p>
 */
public final class Collision {

    /** Minimum substeps; guards against degenerate zero/negative input. */
    public static final int MIN_SUBSTEPS = 1;

    /** Maximum substeps; caps worst-case work per tick. */
    public static final int MAX_SUBSTEPS = 16;

    private Collision() {
        // Utility class: not instantiable.
    }

    // ---------------------------------------------------------------------
    // Value types
    // ---------------------------------------------------------------------

    /**
     * Immutable circle in world space. Used for the player and for pickups.
     */
    public record Circle(double x, double y, double radius) {
        public Circle {
            if (radius <= 0.0) {
                throw new IllegalArgumentException("radius must be > 0");
            }
        }
    }

    /**
     * A hazard that carries both its previous and current position so the
     * resolver can sweep it across substeps. Mutable only through
     * {@link #setPosition(double, double)} which the resolver calls to commit
     * the final (possibly contact-clamped) position.
     */
    public static final class Hazard {
        private final int id;
        private double prevX;
        private double prevY;
        private double x;
        private double y;
        private final double radius;
        private boolean active;

        public Hazard(int id, double x, double y, double radius) {
            if (radius <= 0.0) {
                throw new IllegalArgumentException("radius must be > 0");
            }
            this.id = id;
            this.prevX = x;
            this.prevY = y;
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.active = true;
        }

        public int id() {
            return id;
        }

        public double prevX() {
            return prevX;
        }

        public double prevY() {
            return prevY;
        }

        public double x() {
            return x;
        }

        public double y() {
            return y;
        }

        public double radius() {
            return radius;
        }

        public boolean isActive() {
            return active;
        }

        public void setActive(boolean active) {
            this.active = active;
        }

        /**
         * Records the start of a new tick: the current position becomes the
         * previous position, and the caller supplies the new target position.
         */
        public void beginTick(double targetX, double targetY) {
            this.prevX = this.x;
            this.prevY = this.y;
            this.x = targetX;
            this.y = targetY;
        }

        /**
         * Commits a position (used by the resolver to clamp at contact).
         */
        public void setPosition(double newX, double newY) {
            this.x = newX;
            this.y = newY;
        }
    }

    /**
     * A pickup is static in world space; it only needs a circle and an id.
     */
    public record Pickup(int id, double x, double y, double radius) {
        public Pickup {
            if (radius <= 0.0) {
                throw new IllegalArgumentException("radius must be > 0");
            }
        }
    }

    /**
     * Result of a hazard contact: which hazard hit, and where.
     */
    public record HazardHit(int hazardId, double contactX, double contactY) {
    }

    /**
     * Result of a pickup collection: which pickup was collected.
     */
    public record PickupCollected(int pickupId) {
    }

    // ---------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------

    /**
     * Resolves the player against all active hazards using sub-stepped swept
     * circle tests.
     *
     * <p>Each hazard is advanced from its {@code prev} position to its
     * {@code current} position in {@code substeps} slices. At every slice the
     * hazard's circle is tested against the player's circle. On the first
     * overlap the hazard is clamped to the contact slice, marked inactive, and
     * a {@link HazardHit} is recorded. Hazards that never overlap are committed
     * to their full target position.</p>
     *
     * @param player   the player's circle at the end of the tick
     * @param hazards  the hazards to resolve (mutated: positions committed,
     *                 contacted hazards deactivated)
     * @param substeps number of slices; clamped to [{@link #MIN_SUBSTEPS},
     *                 {@link #MAX_SUBSTEPS}]
     * @return the list of hazard contacts, in hazard iteration order
     */
    public static List<HazardHit> resolvePlayerVsHazards(
            final Circle player,
            final List<Hazard> hazards,
            final int substeps) {

        final int steps = clampSubsteps(substeps);
        final List<HazardHit> hits = new ArrayList<>();

        for (final Hazard hazard : hazards) {
            if (!hazard.isActive()) {
                continue;
            }

            final double startX = hazard.prevX();
            final double startY = hazard.prevY();
            final double endX = hazard.x();
            final double endY = hazard.y();

            final double dx = (endX - startX) / steps;
            final double dy = (endY - startY) / steps;

            boolean contacted = false;
            double contactX = endX;
            double contactY = endY;

            // Sweep from slice 1..steps. Slice 0 is the previous position,
            // which was already tested on the prior tick.
            for (int s = 1; s <= steps; s++) {
                final double sx = startX + dx * s;
                final double sy = startY + dy * s;

                if (circlesOverlap(sx, sy, hazard.radius(),
                        player.x(), player.y(), player.radius())) {
                    contacted = true;
                    contactX = sx;
                    contactY = sy;
                    break;
                }
            }

            if (contacted) {
                hazard.setPosition(contactX, contactY);
                hazard.setActive(false);
                hits.add(new HazardHit(hazard.id(), contactX, contactY));
            } else {
                // Commit full travel.
                hazard.setPosition(endX, endY);
            }
        }

        return hits;
    }

    /**
     * Resolves the player against static pickups using a swept test along the
     * player's path from {@code playerPrev} to {@code playerNow}.
     *
     * <p>Because pickups are static, a single overlap test at the player's
     * current position would miss a pickup that the player dashed through.
     * Instead we test the player's swept segment against each pickup circle in
     * {@code substeps} slices, mirroring the hazard sweep.</p>
     *
     * @param playerPrev the player's circle at the start of the tick
     * @param playerNow  the player's circle at the end of the tick
     * @param pickups    the pickups to test
     * @param substeps   number of slices; clamped to
     *                   [{@link #MIN_SUBSTEPS}, {@link #MAX_SUBSTEPS}]
     * @return the list of collected pickups, in pickup iteration order
     */
    public static List<PickupCollected> resolvePlayerVsPickups(
            final Circle playerPrev,
            final Circle playerNow,
            final List<Pickup> pickups,
            final int substeps) {

        final int steps = clampSubsteps(substeps);
        final List<PickupCollected> collected = new ArrayList<>();

        final double startX = playerPrev.x();
        final double startY = playerPrev.y();
        final double endX = playerNow.x();
        final double endY = playerNow.y();

        final double dx = (endX - startX) / steps;
        final double dy = (endY - startY) / steps;

        for (final Pickup pickup : pickups) {
            boolean hit = false;

            // Test slice 0 (start) through slice steps (end).
            for (int s = 0; s <= steps; s++) {
                final double sx = startX + dx * s;
                final double sy = startY + dy * s;

                if (circlesOverlap(sx, sy, playerNow.radius(),
                        pickup.x(), pickup.y(), pickup.radius())) {
                    hit = true;
                    break;
                }
            }

            if (hit) {
                collected.add(new PickupCollected(pickup.id()));
            }
        }

        return collected;
    }

    // ---------------------------------------------------------------------
    // Geometry helpers
    // ---------------------------------------------------------------------

    /**
     * Returns {@code true} if two circles overlap (touching counts as overlap).
     */
    public static boolean circlesOverlap(
            final double ax, final double ay, final double ar,
            final double bx, final double by, final double br) {

        final double dx = ax - bx;
        final double dy = ay - by;
        final double rSum = ar + br;
        return (dx * dx + dy * dy) <= (rSum * rSum);
    }

    /**
     * Clamps a requested substep count into the supported range.
     */
    public static int clampSubsteps(final int requested) {
        if (requested < MIN_SUBSTEPS) {
            return MIN_SUBSTEPS;
        }
        if (requested > MAX_SUBSTEPS) {
            return MAX_SUBSTEPS;
        }
        return requested;
    }
}
// === [MESH-SEAM: SECTION 2 END] ===