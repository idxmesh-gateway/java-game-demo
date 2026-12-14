// === [MESH-SEAM: SECTION 1 START — HAZARD AND EMERALD PICKUP ENTITY TYPES] ===
// PSEUDOCODE BLUEPRINT:
//   package dev.emeraldpulse.sim;
//   final class Entities (non-instantiable namespace holder)
//     static final class Hazard:
//       mutable fields: double x, y, vx, vy, radius, ageSeconds
//       ctor(x, y, vx, vy, radius) -> ageSeconds = 0.0
//       advance(double dt): x += vx*dt; y += vy*dt; ageSeconds += dt
//       copyFrom(Hazard other): field-wise copy for pooling/restart reuse
//     static final class Emerald:
//       mutable fields: double x, y, radius, ageSeconds, lifetimeSeconds; int value
//       ctor(x, y, radius, value, lifetimeSeconds) -> ageSeconds = 0.0
//       advance(double dt): ageSeconds += dt
//       isExpired(): ageSeconds >= lifetimeSeconds
//       copyFrom(Emerald other): field-wise copy for pooling/restart reuse
//   All fields package-private mutable for single-owner sim thread; no synchronization here.
//   No external dependencies; strict Java 17+.

package dev.emeraldpulse.sim;

/**
 * Section 1 — Hazard and emerald pickup entity types.
 *
 * <p>Compact mutable records owned exclusively by the single simulation thread
 * ({@link GameEngine}). No synchronization is performed here: the engine guarantees
 * single-owner access, so these types stay allocation-light and cache-friendly.
 *
 * <p>Both types expose {@code advance(dt)} for fixed-timestep integration and
 * {@code copyFrom(other)} to support pooling / atomic restart without reallocation.
 */
final class Entities {

    private Entities() {
        // Non-instantiable namespace holder.
    }

    /**
     * A moving circular hazard. Position is integrated by the engine's fixed timestep;
     * collision is resolved by the engine using sub-stepped circle tests so fast hazards
     * cannot tunnel through the player.
     */
    static final class Hazard {
        double x;
        double y;
        double vx;
        double vy;
        double radius;
        double ageSeconds;

        Hazard(double x, double y, double vx, double vy, double radius) {
            this.x = x;
            this.y = y;
            this.vx = vx;
            this.vy = vy;
            this.radius = radius;
            this.ageSeconds = 0.0;
        }

        /** Integrate position and age forward by {@code dt} seconds. */
        void advance(double dt) {
            this.x += this.vx * dt;
            this.y += this.vy * dt;
            this.ageSeconds += dt;
        }

        /** Field-wise copy for pooling / restart reuse. */
        void copyFrom(Hazard other) {
            this.x = other.x;
            this.y = other.y;
            this.vx = other.vx;
            this.vy = other.vy;
            this.radius = other.radius;
            this.ageSeconds = other.ageSeconds;
        }
    }

    /**
     * A collectible emerald pickup. Carries its emerald value for combo scoring and a
     * finite lifetime after which it expires and is removed by the engine.
     */
    static final class Emerald {
        double x;
        double y;
        double radius;
        double ageSeconds;
        double lifetimeSeconds;
        int value;

        Emerald(double x, double y, double radius, int value, double lifetimeSeconds) {
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.value = value;
            this.lifetimeSeconds = lifetimeSeconds;
            this.ageSeconds = 0.0;
        }

        /** Advance pickup age by {@code dt} seconds. */
        void advance(double dt) {
            this.ageSeconds += dt;
        }

        /** True once the pickup has reached or exceeded its lifetime. */
        boolean isExpired() {
            return this.ageSeconds >= this.lifetimeSeconds;
        }

        /** Field-wise copy for pooling / restart reuse. */
        void copyFrom(Emerald other) {
            this.x = other.x;
            this.y = other.y;
            this.radius = other.radius;
            this.ageSeconds = other.ageSeconds;
            this.lifetimeSeconds = other.lifetimeSeconds;
            this.value = other.value;
        }
    }
}
// === [MESH-SEAM: SECTION 1 END] ===