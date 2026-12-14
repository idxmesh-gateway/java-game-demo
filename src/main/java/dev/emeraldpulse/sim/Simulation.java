// === [MESH-SEAM: SECTION 1 START — FIXED-TICK UPDATE ORDER: INPUT APPLY, DASH, PLAYER AND HAZARD INTEGRATION] ===
// PSEUDO-BLUEPRINT:
//   Simulation is the single owner of all mutable game state. No other class mutates it.
//   Input arrives as an immutable InputSnapshot, drained exactly once per tick via drainInput().
//   update(dt) is called only by the fixed-step accumulator with dt in (0, 0.05].
//   Deterministic per-tick order:
//     1. applyInput(snapshot)   — read the single drained snapshot; never re-read input mid-tick.
//     2. consumeDashEdge()      — edge-triggered Spacebar dash gated by cooldown; sets dash impulse.
//     3. integratePlayer(dt)    — move player by velocity + dash impulse; clamp to arena bounds.
//     4. tickCooldowns(dt)      — decrement dash cooldown and any timed effects.
//     5. advanceHazards(dt)     — sub-stepped circle collision so hazards cannot tunnel.
//   All fields are private; accessors are read-only views for rendering.

package dev.emeraldpulse.sim;

import java.util.ArrayList;
import java.util.List;

/**
 * Single-owner fixed-timestep simulation for Emerald Pulse.
 * Pure Java 17+, zero external dependencies.
 */
public final class Simulation {

    // ---- Tunables (deterministic constants) ----
    public static final double FIXED_DT = 1.0 / 60.0;
    public static final double MAX_DT = 0.05;
    public static final int MAX_CATCHUP_STEPS = 5;

    private static final double ARENA_W = 960.0;
    private static final double ARENA_H = 540.0;

    private static final double PLAYER_RADIUS = 14.0;
    private static final double PLAYER_SPEED = 260.0;      // px/s
    private static final double DASH_SPEED = 900.0;        // px/s impulse
    private static final double DASH_DURATION = 0.12;      // s
    private static final double DASH_COOLDOWN = 0.60;      // s

    private static final double HAZARD_RADIUS = 12.0;
    private static final double HAZARD_BASE_SPEED = 120.0; // px/s
    private static final double HAZARD_SPEED_PER_WAVE = 18.0;
    private static final double SUBSTEP_MAX_MOVE = 6.0;    // px per collision substep

    private static final double PICKUP_RADIUS = 10.0;
    private static final int PICKUP_BASE_COUNT = 3;
    private static final int PICKUP_PER_WAVE = 1;

    // ---- Immutable input snapshot ----
    public record InputSnapshot(
            double moveX,
            double moveY,
            boolean dashPressed,
            boolean pausePressed,
            boolean restartPressed
    ) {
        public static InputSnapshot idle() {
            return new InputSnapshot(0.0, 0.0, false, false, false);
        }
    }

    // ---- Mutable simulation state (single owner) ----
    private double playerX;
    private double playerY;
    private double playerVx;
    private double playerVy;

    private double dashTimer;        // remaining dash duration
    private double dashCooldown;     // remaining cooldown
    private double dashDirX;
    private double dashDirY;

    private boolean paused;
    private boolean gameOver;
    private int wave;
    private int score;
    private int combo;
    private double comboDecayTimer;

    private final List<Hazard> hazards = new ArrayList<>();
    private final List<Pickup> pickups = new ArrayList<>();

    // Single drained snapshot for the current tick; null until drained.
    private InputSnapshot pendingInput;
    private boolean inputDrainedThisTick;

    // ---- Nested mutable entities ----
    private static final class Hazard {
        double x, y, vx, vy;
        Hazard(double x, double y, double vx, double vy) {
            this.x = x; this.y = y; this.vx = vx; this.vy = vy;
        }
    }

    private static final class Pickup {
        double x, y;
        boolean collected;
        Pickup(double x, double y) { this.x = x; this.y = y; }
    }

    public Simulation() {
        reset();
    }

    // ---- Atomic restart (R) ----
    public void reset() {
        playerX = ARENA_W * 0.5;
        playerY = ARENA_H * 0.5;
        playerVx = 0.0;
        playerVy = 0.0;
        dashTimer = 0.0;
        dashCooldown = 0.0;
        dashDirX = 0.0;
        dashDirY = 0.0;
        paused = false;
        gameOver = false;
        wave = 1;
        score = 0;
        combo = 0;
        comboDecayTimer = 0.0;
        hazards.clear();
        pickups.clear();
        pendingInput = null;
        inputDrainedThisTick = false;
        spawnWave(wave);
    }

    // ---- Input intake: called by the engine once per tick, before update ----
    public void submitInput(InputSnapshot snapshot) {
        this.pendingInput = snapshot;
        this.inputDrainedThisTick = false;
    }

    // ---- Focus loss: pause and clear pending input ----
    public void onFocusLost() {
        paused = true;
        pendingInput = null;
        inputDrainedThisTick = false;
    }

    // ---- Fixed-tick update: single deterministic order ----
    public void update(double dt) {
        if (dt <= 0.0 || dt > MAX_DT) {
            dt = Math.min(Math.max(dt, 0.0), MAX_DT);
        }
        if (dt == 0.0) {
            return;
        }

        // 1. Apply the single drained InputSnapshot (never re-read mid-tick).
        InputSnapshot input = drainInput();
        applyInput(input);

        if (paused || gameOver) {
            return;
        }

        // 2. Consume dash edge against cooldown.
        consumeDashEdge(input);

        // 3. Integrate player with dash impulse.
        integratePlayer(dt);

        // 4. Tick cooldowns and timers.
        tickCooldowns(dt);

        // 5. Advance hazards through sub-stepped collision seam.
        advanceHazards(dt);

        // Pickup collection and combo decay.
        resolvePickups(dt);
    }

    // ---- Step 1: drain exactly once ----
    private InputSnapshot drainInput() {
        if (inputDrainedThisTick) {
            // Defensive: should never happen; return idle to preserve determinism.
            return InputSnapshot.idle();
        }
        InputSnapshot snap = (pendingInput != null) ? pendingInput : InputSnapshot.idle();
        pendingInput = null;
        inputDrainedThisTick = true;
        return snap;
    }

    private void applyInput(InputSnapshot input) {
        if (input.pausePressed()) {
            paused = !paused;
        }
        if (input.restartPressed()) {
            reset();
            return;
        }
        if (paused || gameOver) {
            playerVx = 0.0;
            playerVy = 0.0;
            return;
        }
        // Normalize movement vector to avoid diagonal speed boost.
        double mx = input.moveX();
        double my = input.moveY();
        double len = Math.hypot(mx, my);
        if (len > 1.0) {
            mx /= len;
            my /= len;
        }
        playerVx = mx * PLAYER_SPEED;
        playerVy = my * PLAYER_SPEED;
    }

    // ---- Step 2: edge-triggered dash gated by cooldown ----
    private void consumeDashEdge(InputSnapshot input) {
        if (!input.dashPressed()) {
            return;
        }
        if (dashCooldown > 0.0 || dashTimer > 0.0) {
            return;
        }
        double dx = playerVx;
        double dy = playerVy;
        double len = Math.hypot(dx, dy);
        if (len < 1e-6) {
            // Dash in facing direction; default to +X if idle.
            dx = 1.0;
            dy = 0.0;
            len = 1.0;
        }
        dashDirX = dx / len;
        dashDirY = dy / len;
        dashTimer = DASH_DURATION;
        dashCooldown = DASH_COOLDOWN;
    }

    // ---- Step 3: integrate player with dash impulse ----
    private void integratePlayer(double dt) {
        double vx = playerVx;
        double vy = playerVy;
        if (dashTimer > 0.0) {
            vx += dashDirX * DASH_SPEED;
            vy += dashDirY * DASH_SPEED;
        }
        playerX += vx * dt;
        playerY += vy * dt;

        // Clamp to arena bounds.
        double minX = PLAYER_RADIUS;
        double maxX = ARENA_W - PLAYER_RADIUS;
        double minY = PLAYER_RADIUS;
        double maxY = ARENA_H - PLAYER_RADIUS;
        if (playerX < minX) playerX = minX;
        if (playerX > maxX) playerX = maxX;
        if (playerY < minY) playerY = minY;
        if (playerY > maxY) playerY = maxY;
    }

    // ---- Step 4: tick cooldowns and timers ----
    private void tickCooldowns(double dt) {
        if (dashTimer > 0.0) {
            dashTimer = Math.max(0.0, dashTimer - dt);
        }
        if (dashCooldown > 0.0) {
            dashCooldown = Math.max(0.0, dashCooldown - dt);
        }
        if (comboDecayTimer > 0.0) {
            comboDecayTimer = Math.max(0.0, comboDecayTimer - dt);
            if (comboDecayTimer == 0.0) {
                combo = 0;
            }
        }
    }

    // ---- Step 5: advance hazards with sub-stepped circle collision ----
    private void advanceHazards(double dt) {
        for (Hazard h : hazards) {
            double moveX = h.vx * dt;
            double moveY = h.vy * dt;
            double dist = Math.hypot(moveX, moveY);
            int steps = Math.max(1, (int) Math.ceil(dist / SUBSTEP_MAX_MOVE));
            double stepDt = dt / steps;
            for (int s = 0; s < steps; s++) {
                h.x += h.vx * stepDt;
                h.y += h.vy * stepDt;
                bounceHazard(h);
                if (circleOverlap(h.x, h.y, HAZARD_RADIUS, playerX, playerY, PLAYER_RADIUS)) {
                    gameOver = true;
                    return;
                }
            }
        }
    }

    private void bounceHazard(Hazard h) {
        if (h.x < HAZARD_RADIUS) {
            h.x = HAZARD_RADIUS;
            h.vx = Math.abs(h.vx);
        } else if (h.x > ARENA_W - HAZARD_RADIUS) {
            h.x = ARENA_W - HAZARD_RADIUS;
            h.vx = -Math.abs(h.vx);
        }
        if (h.y < HAZARD_RADIUS) {
            h.y = HAZARD_RADIUS;
            h.vy = Math.abs(h.vy);
        } else if (h.y > ARENA_H - HAZARD_RADIUS) {
            h.y = ARENA_H - HAZARD_RADIUS;
            h.vy = -Math.abs(h.vy);
        }
    }

    private static boolean circleOverlap(
            double ax, double ay, double ar,
            double bx, double by, double br) {
        double dx = ax - bx;
        double dy = ay - by;
        double rr = ar + br;
        return (dx * dx + dy * dy) <= (rr * rr);
    }

    // ---- Pickups and combo ----
    private void resolvePickups(double dt) {
        for (Pickup p : pickups) {
            if (p.collected) continue;
            if (circleOverlap(p.x, p.y, PICKUP_RADIUS, playerX, playerY, PLAYER_RADIUS)) {
                p.collected = true;
                combo++;
                comboDecayTimer = 3.0;
                score += 10 * combo;
            }
        }
        boolean allCollected = true;
        for (Pickup p : pickups) {
            if (!p.collected) { allCollected = false; break; }
        }
        if (allCollected) {
            wave++;
            spawnWave(wave);
        }
    }

    // ---- Wave scaling ----
    private void spawnWave(int waveNumber) {
        hazards.clear();
        pickups.clear();

        int hazardCount = 2 + waveNumber;
        double speed = HAZARD_BASE_SPEED + HAZARD_SPEED_PER_WAVE * (waveNumber - 1);
        for (int i = 0; i < hazardCount; i++) {
            double angle = (2.0 * Math.PI * i) / hazardCount;
            double x = ARENA_W * 0.5 + Math.cos(angle) * (ARENA_W * 0.35);
            double y = ARENA_H * 0.5 + Math.sin(angle) * (ARENA_H * 0.35);
            double vx = Math.cos(angle) * speed;
            double vy = Math.sin(angle) * speed;
            hazards.add(new Hazard(x, y, vx, vy));
        }

        int pickupCount = PICKUP_BASE_COUNT + PICKUP_PER_WAVE * (waveNumber - 1);
        for (int i = 0; i < pickupCount; i++) {
            double angle = (2.0 * Math.PI * i) / pickupCount + 0.5;
            double x = ARENA_W * 0.5 + Math.cos(angle) * (ARENA_W * 0.25);
            double y = ARENA_H * 0.5 + Math.sin(angle) * (ARENA_H * 0.25);
            pickups.add(new Pickup(x, y));
        }
    }

    // ---- Read-only accessors for rendering ----
    public double playerX() { return playerX; }
    public double playerY() { return playerY; }
    public double playerRadius() { return PLAYER_RADIUS; }
    public boolean isPaused() { return paused; }
    public boolean isGameOver() { return gameOver; }
    public int wave() { return wave; }
    public int score() { return score; }
    public int combo() { return combo; }
    public double dashCooldownRemaining() { return dashCooldown; }
    public double dashTimerRemaining() { return dashTimer; }
    public double arenaWidth() { return ARENA_W; }
    public double arenaHeight() { return ARENA_H; }

    public List<double[]> hazardViews() {
        List<double[]> out = new ArrayList<>(hazards.size());
        for (Hazard h : hazards) {
            out.add(new double[]{h.x, h.y, HAZARD_RADIUS});
        }
        return out;
    }

    public List<double[]> pickupViews() {
        List<double[]> out = new ArrayList<>(pickups.size());
        for (Pickup p : pickups) {
            if (!p.collected) {
                out.add(new double[]{p.x, p.y, PICKUP_RADIUS});
            }
        }
        return out;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===