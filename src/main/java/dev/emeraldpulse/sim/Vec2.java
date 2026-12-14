// === [MESH-SEAM: SECTION 1 START — Vec2 VALUE-TYPE VECTOR MATH] ===
// PSEUDOCODE BLUEPRINT:
//   - Immutable final class Vec2 with public final double x, y (value semantics; no setters).
//   - Static factories: ZERO, of(x, y), fromAngle(radians, length).
//   - Instance ops returning NEW Vec2 (allocation-free hot path relies on callers reusing
//     squared-distance / in-place accumulator helpers below rather than chaining temporaries):
//       add, sub, scale, negate, withLength, normalized (safe: zero-length -> ZERO).
//   - Scalar queries: lengthSquared, length, dot, cross, distanceSquared, distance.
//   - Predicates: isZero (epsilon), withinRadiusSquared(center, r2) for allocation-free
//     circle tests used by sub-stepped collision.
//   - Clamp helper: clampLength(maxLen) returns this if within, else scaled to maxLen.
//   - equals/hashCode/toString for debugging; no external math library (java.lang.Math only).
//   - All methods pure & side-effect free; safe to share across threads (immutable).

package dev.emeraldpulse.sim;

import java.util.Objects;

/**
 * Immutable 2D vector value type for Emerald Pulse simulation.
 *
 * <p>All operations are pure and return new instances; the class is immutable and therefore
 * safe to publish across threads. Hot-path collision code should prefer the squared-distance
 * and {@link #withinRadiusSquared} helpers to avoid {@code sqrt} and temporary allocations.
 */
public final class Vec2 {

    /** Shared zero vector. */
    public static final Vec2 ZERO = new Vec2(0.0, 0.0);

    /** Shared unit vector along +X. */
    public static final Vec2 UNIT_X = new Vec2(1.0, 0.0);

    /** Shared unit vector along +Y. */
    public static final Vec2 UNIT_Y = new Vec2(0.0, 1.0);

    /** Squared-length epsilon used for zero tests. */
    private static final double EPSILON_SQ = 1.0e-12;

    /** X component. */
    public final double x;

    /** Y component. */
    public final double y;

    private Vec2(final double x, final double y) {
        this.x = x;
        this.y = y;
    }

    /** Creates a vector from raw components. */
    public static Vec2 of(final double x, final double y) {
        return new Vec2(x, y);
    }

    /**
     * Creates a vector from a polar angle and length.
     *
     * @param radians angle in radians
     * @param length  non-negative magnitude
     * @return vector of the given length pointing along {@code radians}
     */
    public static Vec2 fromAngle(final double radians, final double length) {
        return new Vec2(Math.cos(radians) * length, Math.sin(radians) * length);
    }

    /** Returns {@code this + other}. */
    public Vec2 add(final Vec2 other) {
        return new Vec2(this.x + other.x, this.y + other.y);
    }

    /** Returns {@code this + (dx, dy)}. */
    public Vec2 add(final double dx, final double dy) {
        return new Vec2(this.x + dx, this.y + dy);
    }

    /** Returns {@code this - other}. */
    public Vec2 sub(final Vec2 other) {
        return new Vec2(this.x - other.x, this.y - other.y);
    }

    /** Returns {@code this - (dx, dy)}. */
    public Vec2 sub(final double dx, final double dy) {
        return new Vec2(this.x - dx, this.y - dy);
    }

    /** Returns {@code this * scalar}. */
    public Vec2 scale(final double scalar) {
        return new Vec2(this.x * scalar, this.y * scalar);
    }

    /** Returns {@code -this}. */
    public Vec2 negate() {
        return new Vec2(-this.x, -this.y);
    }

    /** Returns a vector with the same direction and the given length (zero stays zero). */
    public Vec2 withLength(final double length) {
        final double lenSq = lengthSquared();
        if (lenSq <= EPSILON_SQ) {
            return ZERO;
        }
        final double scale = length / Math.sqrt(lenSq);
        return new Vec2(this.x * scale, this.y * scale);
    }

    /** Returns a unit vector in the same direction, or {@link #ZERO} if this is zero. */
    public Vec2 normalized() {
        final double lenSq = lengthSquared();
        if (lenSq <= EPSILON_SQ) {
            return ZERO;
        }
        final double inv = 1.0 / Math.sqrt(lenSq);
        return new Vec2(this.x * inv, this.y * inv);
    }

    /**
     * Clamps the magnitude to at most {@code maxLength}.
     *
     * @param maxLength non-negative maximum magnitude
     * @return this if within bounds, otherwise a vector scaled down to {@code maxLength}
     */
    public Vec2 clampLength(final double maxLength) {
        final double lenSq = lengthSquared();
        final double maxSq = maxLength * maxLength;
        if (lenSq <= maxSq || lenSq <= EPSILON_SQ) {
            return this;
        }
        final double scale = maxLength / Math.sqrt(lenSq);
        return new Vec2(this.x * scale, this.y * scale);
    }

    /** Squared Euclidean length (allocation-free, no sqrt). */
    public double lengthSquared() {
        return this.x * this.x + this.y * this.y;
    }

    /** Euclidean length. */
    public double length() {
        return Math.sqrt(lengthSquared());
    }

    /** Dot product {@code this · other}. */
    public double dot(final Vec2 other) {
        return this.x * other.x + this.y * other.y;
    }

    /** 2D scalar cross product {@code this × other}. */
    public double cross(final Vec2 other) {
        return this.x * other.y - this.y * other.x;
    }

    /** Squared distance to {@code other} (allocation-free, no sqrt). */
    public double distanceSquared(final Vec2 other) {
        final double dx = this.x - other.x;
        final double dy = this.y - other.y;
        return dx * dx + dy * dy;
    }

    /** Euclidean distance to {@code other}. */
    public double distance(final Vec2 other) {
        return Math.sqrt(distanceSquared(other));
    }

    /** True if both components are within epsilon of zero. */
    public boolean isZero() {
        return lengthSquared() <= EPSILON_SQ;
    }

    /**
     * Allocation-free circle containment test: true if this point lies within radius
     * {@code radius} of {@code center}. Uses squared comparison to avoid {@code sqrt}.
     */
    public boolean withinRadiusSquared(final Vec2 center, final double radiusSquared) {
        return distanceSquared(center) <= radiusSquared;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Vec2)) {
            return false;
        }
        final Vec2 other = (Vec2) o;
        return Double.compare(this.x, other.x) == 0 && Double.compare(this.y, other.y) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.y);
    }

    @Override
    public String toString() {
        return "Vec2(" + this.x + ", " + this.y + ")";
    }
}
// === [MESH-SEAM: SECTION 1 END] ===