// === [MESH-SEAM: SECTION 1 START — IMMUTABLE ENGINE SNAPSHOT] ===
// PSEUDO-BLUEPRINT:
//   - EngineSnapshot is a final, immutable value object published once per fixed tick.
//   - All fields are private final; no setters, no mutable references escape.
//   - Primitive scalars: score, combo, wave, runStatus (enum), paused, tickIndex, playerX, playerY, playerRadius.
//   - Array fields (hazards, pickups) are stored as private final copies and returned via defensive copies.
//   - Nested immutable value types: HazardView, PickupView (final classes, final fields).
//   - Constructor performs null checks and defensive array copies; getters return clones.
//   - equals/hashCode/toString provided for test determinism (arrays compared via Arrays.equals).
//   - Zero external dependencies; pure Java 17+.

package dev.emeraldpulse.core;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable outward-facing snapshot of the Emerald Pulse simulation state.
 *
 * <p>Published once per fixed timestep by the single-owner {@code GameEngine}. Any renderer,
 * test, or observer thread may read a snapshot without locking the simulation, because the
 * snapshot is a frozen value: all scalars are {@code final} primitives, and all array fields
 * are private copies returned defensively.</p>
 *
 * <p>Instances are constructed only by {@link GameEngine} via {@link #Builder}. The builder
 * itself is not thread-safe and is intended for single-owner use during tick publication.</p>
 */
public final class EngineSnapshot {

    /** Run lifecycle status. */
    public enum RunStatus {
        /** Run is active and advancing. */
        RUNNING,
        /** Run has ended (player died or wave cleared terminal condition). */
        GAME_OVER,
        /** Run has not yet started (pre-first-tick). */
        NOT_STARTED
    }

    /** Immutable view of a single hazard. */
    public static final class HazardView {
        private final double x;
        private final double y;
        private final double radius;
        private final double vx;
        private final double vy;

        public HazardView(final double x, final double y, final double radius,
                          final double vx, final double vy) {
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.vx = vx;
            this.vy = vy;
        }

        public double x() { return x; }
        public double y() { return y; }
        public double radius() { return radius; }
        public double vx() { return vx; }
        public double vy() { return vy; }

        @Override
        public boolean equals(final Object o) {
            if (this == o) return true;
            if (!(o instanceof HazardView that)) return false;
            return Double.compare(that.x, x) == 0
                    && Double.compare(that.y, y) == 0
                    && Double.compare(that.radius, radius) == 0
                    && Double.compare(that.vx, vx) == 0
                    && Double.compare(that.vy, vy) == 0;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y, radius, vx, vy);
        }

        @Override
        public String toString() {
            return "HazardView{x=" + x + ", y=" + y + ", r=" + radius
                    + ", vx=" + vx + ", vy=" + vy + '}';
        }
    }

    /** Immutable view of a single emerald pickup. */
    public static final class PickupView {
        private final double x;
        private final double y;
        private final double radius;
        private final int value;

        public PickupView(final double x, final double y, final double radius, final int value) {
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.value = value;
        }

        public double x() { return x; }
        public double y() { return y; }
        public double radius() { return radius; }
        public int value() { return value; }

        @Override
        public boolean equals(final Object o) {
            if (this == o) return true;
            if (!(o instanceof PickupView that)) return false;
            return Double.compare(that.x, x) == 0
                    && Double.compare(that.y, y) == 0
                    && Double.compare(that.radius, radius) == 0
                    && that.value == value;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y, radius, value);
        }

        @Override
        public String toString() {
            return "PickupView{x=" + x + ", y=" + y + ", r=" + radius + ", value=" + value + '}';
        }
    }

    // --- Scalars (all final primitives / immutable references) ---
    private final int score;
    private final int combo;
    private final int wave;
    private final RunStatus runStatus;
    private final boolean paused;
    private final long tickIndex;
    private final double playerX;
    private final double playerY;
    private final double playerRadius;
    private final double dashCooldownRemaining;

    // --- Defensively copied arrays ---
    private final HazardView[] hazards;
    private final PickupView[] pickups;

    private EngineSnapshot(final Builder b) {
        this.score = b.score;
        this.combo = b.combo;
        this.wave = b.wave;
        this.runStatus = Objects.requireNonNull(b.runStatus, "runStatus");
        this.paused = b.paused;
        this.tickIndex = b.tickIndex;
        this.playerX = b.playerX;
        this.playerY = b.playerY;
        this.playerRadius = b.playerRadius;
        this.dashCooldownRemaining = b.dashCooldownRemaining;
        // Defensive copy on construction: builder arrays cannot mutate this snapshot.
        this.hazards = b.hazards == null ? new HazardView[0] : b.hazards.clone();
        this.pickups = b.pickups == null ? new PickupView[0] : b.pickups.clone();
    }

    // --- Scalar accessors ---
    public int score() { return score; }
    public int combo() { return combo; }
    public int wave() { return wave; }
    public RunStatus runStatus() { return runStatus; }
    public boolean paused() { return paused; }
    public long tickIndex() { return tickIndex; }
    public double playerX() { return playerX; }
    public double playerY() { return playerY; }
    public double playerRadius() { return playerRadius; }
    public double dashCooldownRemaining() { return dashCooldownRemaining; }

    // --- Defensive array accessors ---
    public int hazardCount() { return hazards.length; }
    public int pickupCount() { return pickups.length; }

    /** Returns a defensive copy of the hazard array. */
    public HazardView[] hazards() { return hazards.clone(); }

    /** Returns a defensive copy of the pickup array. */
    public PickupView[] pickups() { return pickups.clone(); }

    /** Convenience: returns the hazard at index after bounds check. */
    public HazardView hazardAt(final int index) {
        return hazards[index];
    }

    /** Convenience: returns the pickup at index after bounds check. */
    public PickupView pickupAt(final int index) {
        return pickups[index];
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) return true;
        if (!(o instanceof EngineSnapshot that)) return false;
        return score == that.score
                && combo == that.combo
                && wave == that.wave
                && paused == that.paused
                && tickIndex == that.tickIndex
                && Double.compare(that.playerX, playerX) == 0
                && Double.compare(that.playerY, playerY) == 0
                && Double.compare(that.playerRadius, playerRadius) == 0
                && Double.compare(that.dashCooldownRemaining, dashCooldownRemaining) == 0
                && runStatus == that.runStatus
                && Arrays.equals(hazards, that.hazards)
                && Arrays.equals(pickups, that.pickups);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(score, combo, wave, runStatus, paused, tickIndex,
                playerX, playerY, playerRadius, dashCooldownRemaining);
        result = 31 * result + Arrays.hashCode(hazards);
        result = 31 * result + Arrays.hashCode(pickups);
        return result;
    }

    @Override
    public String toString() {
        return "EngineSnapshot{score=" + score
                + ", combo=" + combo
                + ", wave=" + wave
                + ", runStatus=" + runStatus
                + ", paused=" + paused
                + ", tickIndex=" + tickIndex
                + ", player=(" + playerX + "," + playerY + ",r=" + playerRadius + ")"
                + ", dashCd=" + dashCooldownRemaining
                + ", hazards=" + hazards.length
                + ", pickups=" + pickups.length
                + '}';
    }

    /** Returns a new builder for constructing a snapshot. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Single-owner builder used by {@link GameEngine} during tick publication.
     * Not thread-safe; intended for use on the simulation thread only.
     */
    public static final class Builder {
        private int score;
        private int combo;
        private int wave;
        private RunStatus runStatus = RunStatus.NOT_STARTED;
        private boolean paused;
        private long tickIndex;
        private double playerX;
        private double playerY;
        private double playerRadius;
        private double dashCooldownRemaining;
        private HazardView[] hazards = new HazardView[0];
        private PickupView[] pickups = new PickupView[0];

        private Builder() {}

        public Builder score(final int score) { this.score = score; return this; }
        public Builder combo(final int combo) { this.combo = combo; return this; }
        public Builder wave(final int wave) { this.wave = wave; return this; }
        public Builder runStatus(final RunStatus runStatus) {
            this.runStatus = Objects.requireNonNull(runStatus, "runStatus");
            return this;
        }
        public Builder paused(final boolean paused) { this.paused = paused; return this; }
        public Builder tickIndex(final long tickIndex) { this.tickIndex = tickIndex; return this; }
        public Builder playerX(final double playerX) { this.playerX = playerX; return this; }
        public Builder playerY(final double playerY) { this.playerY = playerY; return this; }
        public Builder playerRadius(final double playerRadius) {
            this.playerRadius = playerRadius;
            return this;
        }
        public Builder dashCooldownRemaining(final double dashCooldownRemaining) {
            this.dashCooldownRemaining = dashCooldownRemaining;
            return this;
        }
        public Builder hazards(final HazardView[] hazards) {
            this.hazards = hazards == null ? new HazardView[0] : hazards.clone();
            return this;
        }
        public Builder pickups(final PickupView[] pickups) {
            this.pickups = pickups == null ? new PickupView[0] : pickups.clone();
            return this;
        }

        /** Builds the immutable snapshot. */
        public EngineSnapshot build() {
            return new EngineSnapshot(this);
        }
    }
}
// === [MESH-SEAM: SECTION 1 END] ===