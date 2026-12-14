// === [MESH-SEAM: SECTION 1 START — PLAYER ENTITY] ===
// PSEUDOCODE BLUEPRINT:
//   - Player is a pure simulation-thread-owned mutable entity (no synchronization, no I/O, no allocation in hot paths).
//   - Fields: position (x, y), velocity (vx, vy), radius, dash state (dashRemaining, dashCooldownRemaining, dashInvulnRemaining),
//     dash direction (dashDirX, dashDirY), facing (faceX, faceY), alive flag, and tuning constants.
//   - Constants: DASH_DURATION, DASH_COOLDOWN, DASH_INVULN, DASH_SPEED, MOVE_SPEED, RADIUS, ACCEL/DAMPING.
//   - Mutators: reset(x, y), setMoveInput(ix, iy), tryStartDash(ix, iy), step(dt), applyKnockback(vx, vy), kill(), isInvulnerable().
//   - step(dt): decrement timers (clamped at 0), integrate velocity with damping, clamp to arena bounds, advance position.
//   - All methods are package-private or public but documented as single-owner (simulation thread only).
//   - No external dependencies; strict Java 17+.

package dev.emeraldpulse.sim;

/**
 * Player entity for Emerald Pulse.
 *
 * <p>Single-owner: this object is mutated ONLY by the fixed-timestep simulation thread.
 * It performs no synchronization and no I/O. Input is supplied as plain numeric arguments
 * (already snapshotted and drained by the engine once per tick).</p>
 */
public final class Player {

    // ---- Tuning constants (pure simulation values) ----
    public static final double RADIUS = 14.0;
    public static final double MOVE_SPEED = 260.0;          // px/s target speed
    public static final double MOVE_ACCEL = 2400.0;         // px/s^2 approach rate
    public static final double MOVE_DAMPING = 12.0;         // per-second exponential damping when no input
    public static final double DASH_SPEED = 900.0;          // px/s during dash
    public static final double DASH_DURATION = 0.16;        // seconds of active dash
    public static final double DASH_COOLDOWN = 0.55;        // seconds before next dash allowed
    public static final double DASH_INVULN = 0.22;          // seconds of invulnerability granted on dash start
    public static final double KNOCKBACK_DECAY = 8.0;       // per-second decay of knockback impulse

    // ---- Position / velocity (simulation-owned) ----
    private double x;
    private double y;
    private double vx;
    private double vy;

    // ---- Facing (unit vector, defaults to +x) ----
    private double faceX = 1.0;
    private double faceY = 0.0;

    // ---- Dash state ----
    private double dashRemaining = 0.0;          // >0 while dashing
    private double dashCooldownRemaining = 0.0;  // >0 while on cooldown
    private double dashInvulnRemaining = 0.0;    // >0 while invulnerable
    private double dashDirX = 1.0;
    private double dashDirY = 0.0;

    // ---- Life state ----
    private boolean alive = true;

    // ---- Arena bounds (set by engine; used for clamping) ----
    private double arenaMinX = 0.0;
    private double arenaMinY = 0.0;
    private double arenaMaxX = 1280.0;
    private double arenaMaxY = 720.0;

    public Player() {
        this.x = 0.0;
        this.y = 0.0;
    }

    public Player(double startX, double startY) {
        this.x = startX;
        this.y = startY;
    }

    // ---- Accessors (read-only views for renderer / collision) ----
    public double x() { return x; }
    public double y() { return y; }
    public double vx() { return vx; }
    public double vy() { return vy; }
    public double radius() { return RADIUS; }
    public double faceX() { return faceX; }
    public double faceY() { return faceY; }
    public boolean isAlive() { return alive; }
    public boolean isDashing() { return dashRemaining > 0.0; }
    public boolean isInvulnerable() { return dashInvulnRemaining > 0.0; }
    public double dashRemaining() { return dashRemaining; }
    public double dashCooldownRemaining() { return dashCooldownRemaining; }
    public double dashInvulnRemaining() { return dashInvulnRemaining; }

    /** Fraction of dash cooldown remaining in [0,1], for HUD rendering. */
    public double dashCooldownFraction() {
        if (DASH_COOLDOWN <= 0.0) return 0.0;
        double f = dashCooldownRemaining / DASH_COOLDOWN;
        return f < 0.0 ? 0.0 : (f > 1.0 ? 1.0 : f);
    }

    // ---- Arena bounds ----
    public void setArenaBounds(double minX, double minY, double maxX, double maxY) {
        this.arenaMinX = minX;
        this.arenaMinY = minY;
        this.arenaMaxX = maxX;
        this.arenaMaxY = maxY;
    }

    // ---- Lifecycle ----
    /** Atomic reset for restart (R). Clears all transient state. */
    public void reset(double startX, double startY) {
        this.x = startX;
        this.y = startY;
        this.vx = 0.0;
        this.vy = 0.0;
        this.faceX = 1.0;
        this.faceY = 0.0;
        this.dashRemaining = 0.0;
        this.dashCooldownRemaining = 0.0;
        this.dashInvulnRemaining = 0.0;
        this.dashDirX = 1.0;
        this.dashDirY = 0.0;
        this.alive = true;
    }

    public void kill() {
        this.alive = false;
        this.dashRemaining = 0.0;
        this.dashInvulnRemaining = 0.0;
        this.vx = 0.0;
        this.vy = 0.0;
    }

    // ---- Input application (called once per tick with drained snapshot) ----
    /**
     * Apply movement input. ix, iy are raw axis values in [-1,1]; they are normalized
     * so diagonal movement is not faster. Ignored while dashing.
     */
    public void setMoveInput(double ix, double iy) {
        if (!alive) return;
        if (dashRemaining > 0.0) return; // dash overrides steering

        double len = Math.hypot(ix, iy);
        if (len > 1.0) {
            ix /= len;
            iy /= len;
        }
        if (len > 1e-6) {
            faceX = ix / len;
            faceY = iy / len;
        }

        double targetVx = ix * MOVE_SPEED;
        double targetVy = iy * MOVE_SPEED;

        // Approach target velocity at MOVE_ACCEL rate.
        double maxDelta = MOVE_ACCEL * (1.0 / 60.0); // nominal; step() refines below
        // We store desired velocity into vx/vy via approach in step(); here we just
        // record intent by directly steering toward target with a bounded delta.
        double dvx = targetVx - vx;
        double dvy = targetVy - vy;
        double dlen = Math.hypot(dvx, dvy);
        if (dlen > maxDelta && dlen > 1e-9) {
            double s = maxDelta / dlen;
            dvx *= s;
            dvy *= s;
        }
        vx += dvx;
        vy += dvy;
    }

    /**
     * Attempt to start a dash. Returns true if the dash began.
     * Direction uses input if non-zero, otherwise current facing.
     */
    public boolean tryStartDash(double ix, double iy) {
        if (!alive) return false;
        if (dashCooldownRemaining > 0.0) return false;
        if (dashRemaining > 0.0) return false;

        double len = Math.hypot(ix, iy);
        if (len > 1e-6) {
            dashDirX = ix / len;
            dashDirY = iy / len;
            faceX = dashDirX;
            faceY = dashDirY;
        } else {
            dashDirX = faceX;
            dashDirY = faceY;
        }

        dashRemaining = DASH_DURATION;
        dashCooldownRemaining = DASH_COOLDOWN;
        dashInvulnRemaining = DASH_INVULN;
        vx = dashDirX * DASH_SPEED;
        vy = dashDirY * DASH_SPEED;
        return true;
    }

    /** Apply an external impulse (e.g., hazard knockback). */
    public void applyKnockback(double impulseVx, double impulseVy) {
        if (!alive) return;
        vx += impulseVx;
        vy += impulseVy;
    }

    // ---- Fixed-step integration ----
    /**
     * Advance the player by dt seconds. dt is expected to be the fixed step (1/60s),
     * but the method is robust to any positive dt.
     */
    public void step(double dt) {
        if (dt <= 0.0) return;

        // Decrement timers (clamped at zero).
        if (dashRemaining > 0.0) {
            dashRemaining -= dt;
            if (dashRemaining < 0.0) dashRemaining = 0.0;
        }
        if (dashCooldownRemaining > 0.0) {
            dashCooldownRemaining -= dt;
            if (dashCooldownRemaining < 0.0) dashCooldownRemaining = 0.0;
        }
        if (dashInvulnRemaining > 0.0) {
            dashInvulnRemaining -= dt;
            if (dashInvulnRemaining < 0.0) dashInvulnRemaining = 0.0;
        }

        if (!alive) {
            vx = 0.0;
            vy = 0.0;
            return;
        }

        if (dashRemaining > 0.0) {
            // Locked dash velocity along dash direction.
            vx = dashDirX * DASH_SPEED;
            vy = dashDirY * DASH_SPEED;
        } else {
            // Exponential damping toward zero when no sustained input.
            double damp = Math.exp(-MOVE_DAMPING * dt);
            vx *= damp;
            vy *= damp;
            if (Math.abs(vx) < 1e-4) vx = 0.0;
            if (Math.abs(vy) < 1e-4) vy = 0.0;
        }

        // Integrate position.
        x += vx * dt;
        y += vy * dt;

        // Clamp to arena bounds (accounting for radius).
        double minX = arenaMinX + RADIUS;
        double maxX = arenaMaxX - RADIUS;
        double minY = arenaMinY + RADIUS;
        double maxY = arenaMaxY - RADIUS;
        if (x < minX) { x = minX; if (vx < 0.0) vx = 0.0; }
        if (x > maxX) { x = maxX; if (vx > 0.0) vx = 0.0; }
        if (y < minY) { y = minY; if (vy < 0.0) vy = 0.0; }
        if (y > maxY) { y = maxY; if (vy > 0.0) vy = 0.0; }
    }
}
// === [MESH-SEAM: SECTION 1 END] ===