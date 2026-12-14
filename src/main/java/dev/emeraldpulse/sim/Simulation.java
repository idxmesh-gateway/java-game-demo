// === [MESH-SEAM: SECTION 2 START — PICKUP RESOLUTION, COMBO SCORING, WAVE PROGRESSION AND PAUSE GATING] ===
// PSEUDO_BLUEPRINT:
//   - Simulation owns all mutable state; no other thread touches it.
//   - Input is drained once per tick via InputSnapshot (immutable, thread-safe).
//   - Fixed timestep: accumulator += dt; while (accumulator >= STEP && steps < MAX_STEPS) { step(); }
//   - step() short-circuits immediately when paused (focus loss) — zero mutation.
//   - Sub-stepped collision: hazards and pickups tested at N sub-steps per tick so no tunneling.
//   - Pickup resolution: circle-circle overlap against player; on hit, remove pickup, feed combo tracker.
//   - Combo tracker: consecutive pickups within COMBO_WINDOW seconds multiply score; resets on timeout.
//   - Wave director: advances when score >= waveThreshold; scales hazard count/speed per wave.
//   - Dash: Spacebar triggers dash if cooldown elapsed; sets velocity impulse + cooldown timer.
//   - Restart (R): atomic reset of all state to wave 1, score 0, player at origin.
//   - Pause gating: setPaused(boolean) from focus listener; step() returns early if paused.
//   - All fields private; only Simulation mutates them. InputSnapshot is the sole cross-thread channel.

package dev.emeraldpulse.sim;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * Pure fixed-timestep simulation for Emerald Pulse.
 * Single-owner: all mutation happens on the engine thread inside {@link #advance(double)}.
 * Thread-safe input is delivered via an immutable {@link InputSnapshot} drained once per tick.
 */
public final class Simulation {

    // ---- Fixed timestep constants ----
    public static final double FIXED_STEP = 1.0 / 60.0;
    public static final double MAX_FRAME_DT = 0.05;
    public static final int MAX_CATCHUP_STEPS = 5;

    // ---- World bounds ----
    public static final double WORLD_WIDTH = 960.0;
    public static final double WORLD_HEIGHT = 540.0;

    // ---- Player constants ----
    public static final double PLAYER_RADIUS = 14.0;
    public static final double PLAYER_ACCEL = 1800.0;
    public static final double PLAYER_MAX_SPEED = 320.0;
    public static final double PLAYER_FRICTION = 6.0;
    public static final double DASH_SPEED = 900.0;
    public static final double DASH_DURATION = 0.12;
    public static final double DASH_COOLDOWN = 0.9;

    // ---- Pickup / combo constants ----
    public static final double PICKUP_RADIUS = 10.0;
    public static final int PICKUP_BASE_SCORE = 10;
    public static final double COMBO_WINDOW = 2.5;
    public static final int COMBO_MAX_MULTIPLIER = 8;

    // ---- Hazard constants ----
    public static final double HAZARD_RADIUS = 16.0;
    public static final double HAZARD_BASE_SPEED = 90.0;
    public static final double HAZARD_SPEED_PER_WAVE = 12.0;
    public static final int HAZARD_BASE_COUNT = 3;
    public static final int HAZARD_COUNT_PER_WAVE = 1;
    public static final int HAZARD_MAX_COUNT = 24;

    // ---- Wave constants ----
    public static final int WAVE_BASE_THRESHOLD = 100;
    public static final int WAVE_THRESHOLD_GROWTH = 60;

    // ---- Sub-step count for collision ----
    private static final int COLLISION_SUBSTEPS = 4;

    // ---- Mutable simulation state (single-owner) ----
    private double accumulator = 0.0;
    private boolean paused = false;
    private boolean gameOver = false;

    private double playerX = WORLD_WIDTH * 0.5;
    private double playerY = WORLD_HEIGHT * 0.5;
    private double playerVx = 0.0;
    private double playerVy = 0.0;
    private double dashTimer = 0.0;
    private double dashCooldownTimer = 0.0;
    private double dashDirX = 0.0;
    private double dashDirY = 0.0;

    private int score = 0;
    private int wave = 1;
    private int waveThreshold = WAVE_BASE_THRESHOLD;
    private int comboCount = 0;
    private double comboTimer = 0.0;

    private final List<Pickup> pickups = new ArrayList<>();
    private final List<Hazard> hazards = new ArrayList<>();

    private long tickCount = 0L;

    // ---- Input snapshot (immutable, drained once per tick) ----
    private InputSnapshot pendingInput = InputSnapshot.empty();

    /**
     * Immutable input snapshot delivered from the input thread.
     * Drained exactly once per simulation tick.
     */
    public static final class InputSnapshot {
        public final double moveX;
        public final double moveY;
        public final boolean dashPressed;
        public final boolean restartPressed;

        private InputSnapshot(double moveX, double moveY, boolean dashPressed, boolean restartPressed) {
            this.moveX = moveX;
            this.moveY = moveY;
            this.dashPressed = dashPressed;
            this.restartPressed = restartPressed;
        }

        public static InputSnapshot empty() {
            return new InputSnapshot(0.0, 0.0, false, false);
        }

        public static InputSnapshot of(double moveX, double moveY, boolean dashPressed, boolean restartPressed) {
            return new InputSnapshot(moveX, moveY, dashPressed, restartPressed);
        }
    }

    /** Pickup entity — emerald collectible. */
    private static final class Pickup {
        double x;
        double y;
        boolean alive = true;

        Pickup(double x, double y) {
            this.x = x;
            this.y = y;
        }
    }

    /** Hazard entity — moving circle that kills on contact. */
    private static final class Hazard {
        double x;
        double y;
        double vx;
        double vy;

        Hazard(double x, double y, double vx, double vy) {
            this.x = x;
            this.y = y;
            this.vx = vx;
            this.vy = vy;
        }
    }

    // ---- Public API ----

    /** Delivers a fresh input snapshot. Called from input thread; volatile handoff. */
    public synchronized void submitInput(InputSnapshot snapshot) {
        this.pendingInput = Objects.requireNonNull(snapshot, "snapshot");
    }

    /** Sets pause state (e.g. from window focus listener). */
    public synchronized void setPaused(boolean paused) {
        this.paused = paused;
    }

    public synchronized boolean isPaused() {
        return paused;
    }

    public synchronized boolean isGameOver() {
        return gameOver;
    }

    public synchronized int getScore() {
        return score;
    }

    public synchronized int getWave() {
        return wave;
    }

    public synchronized int getComboCount() {
        return comboCount;
    }

    public synchronized double getPlayerX() {
        return playerX;
    }

    public synchronized double getPlayerY() {
        return playerY;
    }

    public synchronized long getTickCount() {
        return tickCount;
    }

    /**
     * Advances the simulation by wall-clock delta seconds.
     * Clamps dt, runs fixed-step accumulator with catch-up cap.
     * Short-circuits all mutation while paused.
     */
    public synchronized void advance(double deltaSeconds) {
        if (paused) {
            return;
        }
        double dt = Math.max(0.0, Math.min(deltaSeconds, MAX_FRAME_DT));
        accumulator += dt;

        int steps = 0;
        while (accumulator >= FIXED_STEP && steps < MAX_CATCHUP_STEPS) {
            step(FIXED_STEP);
            accumulator -= FIXED_STEP;
            steps++;
        }
        // Drop excess accumulator to prevent spiral of death.
        if (accumulator > FIXED_STEP * MAX_CATCHUP_STEPS) {
            accumulator = 0.0;
        }
    }

    // ---- Core fixed step ----

    private void step(double dt) {
        if (paused || gameOver) {
            return;
        }
        tickCount++;

        // Drain input exactly once per tick.
        InputSnapshot input = pendingInput;
        pendingInput = InputSnapshot.empty();

        // Restart is atomic and short-circuits the rest of the tick.
        if (input.restartPressed) {
            resetAll();
            return;
        }

        // Update timers.
        if (dashCooldownTimer > 0.0) {
            dashCooldownTimer = Math.max(0.0, dashCooldownTimer - dt);
        }
        if (dashTimer > 0.0) {
            dashTimer = Math.max(0.0, dashTimer - dt);
        }
        if (comboTimer > 0.0) {
            comboTimer = Math.max(0.0, comboTimer - dt);
            if (comboTimer == 0.0) {
                comboCount = 0;
            }
        }

        // Player movement.
        updatePlayer(input, dt);

        // Sub-stepped collision: hazards and pickups tested at N sub-steps.
        double subDt = dt / COLLISION_SUBSTEPS;
        for (int s = 0; s < COLLISION_SUBSTEPS; s++) {
            updateHazards(subDt);
            resolvePickups();
            if (checkHazardCollision()) {
                gameOver = true;
                return;
            }
        }

        // Wave progression.
        advanceWaveIfNeeded();
    }

    private void updatePlayer(InputSnapshot input, double dt) {
        // Dash trigger.
        if (input.dashPressed && dashCooldownTimer <= 0.0 && dashTimer <= 0.0) {
            double len = Math.hypot(input.moveX, input.moveY);
            if (len > 1e-6) {
                dashDirX = input.moveX / len;
                dashDirY = input.moveY / len;
            } else {
                // Dash in facing direction (default right) if no input.
                dashDirX = 1.0;
                dashDirY = 0.0;
            }
            dashTimer = DASH_DURATION;
            dashCooldownTimer = DASH_COOLDOWN;
        }

        if (dashTimer > 0.0) {
            // Dash overrides normal movement.
            playerVx = dashDirX * DASH_SPEED;
            playerVy = dashDirY * DASH_SPEED;
        } else {
            // Normal acceleration.
            double ax = input.moveX * PLAYER_ACCEL;
            double ay = input.moveY * PLAYER_ACCEL;
            playerVx += ax * dt;
            playerVy += ay * dt;

            // Friction.
            double frictionFactor = Math.max(0.0, 1.0 - PLAYER_FRICTION * dt);
            playerVx *= frictionFactor;
            playerVy *= frictionFactor;

            // Clamp speed.
            double speed = Math.hypot(playerVx, playerVy);
            if (speed > PLAYER_MAX_SPEED) {
                double scale = PLAYER_MAX_SPEED / speed;
                playerVx *= scale;
                playerVy *= scale;
            }
        }

        // Integrate position.
        playerX += playerVx * dt;
        playerY += playerVy * dt;

        // Clamp to world bounds.
        playerX = clamp(playerX, PLAYER_RADIUS, WORLD_WIDTH - PLAYER_RADIUS);
        playerY = clamp(playerY, PLAYER_RADIUS, WORLD_HEIGHT - PLAYER_RADIUS);
    }

    private void updateHazards(double dt) {
        for (Hazard h : hazards) {
            h.x += h.vx * dt;
            h.y += h.vy * dt;

            // Bounce off world bounds.
            if (h.x < HAZARD_RADIUS) {
                h.x = HAZARD_RADIUS;
                h.vx = Math.abs(h.vx);
            } else if (h.x > WORLD_WIDTH - HAZARD_RADIUS) {
                h.x = WORLD_WIDTH - HAZARD_RADIUS;
                h.vx = -Math.abs(h.vx);
            }
            if (h.y < HAZARD_RADIUS) {
                h.y = HAZARD_RADIUS;
                h.vy = Math.abs(h.vy);
            } else if (h.y > WORLD_HEIGHT - HAZARD_RADIUS) {
                h.y = WORLD_HEIGHT - HAZARD_RADIUS;
                h.vy = -Math.abs(h.vy);
            }
        }
    }

    private void resolvePickups() {
        Iterator<Pickup> it = pickups.iterator();
        while (it.hasNext()) {
            Pickup p = it.next();
            if (!p.alive) {
                it.remove();
                continue;
            }
            double dx = p.x - playerX;
            double dy = p.y - playerY;
            double distSq = dx * dx + dy * dy;
            double radiusSum = PLAYER_RADIUS + PICKUP_RADIUS;
            if (distSq <= radiusSum * radiusSum) {
                p.alive = false;
                it.remove();
                onPickupCollected();
            }
        }
    }

    private void onPickupCollected() {
        // Combo tracker: consecutive pickups within window multiply score.
        if (comboTimer > 0.0) {
            comboCount = Math.min(comboCount + 1, COMBO_MAX_MULTIPLIER);
        } else {
            comboCount = 1;
        }
        comboTimer = COMBO_WINDOW;

        int multiplier = Math.max(1, comboCount);
        score += PICKUP_BASE_SCORE * multiplier;
    }

    private boolean checkHazardCollision() {
        double radiusSum = PLAYER_RADIUS + HAZARD_RADIUS;
        double radiusSumSq = radiusSum * radiusSum;
        for (Hazard h : hazards) {
            double dx = h.x - playerX;
            double dy = h.y - playerY;
            if (dx * dx + dy * dy <= radiusSumSq) {
                return true;
            }
        }
        return false;
    }

    private void advanceWaveIfNeeded() {
        if (score >= waveThreshold) {
            wave++;
            waveThreshold += WAVE_THRESHOLD_GROWTH;
            spawnWaveEntities();
        }
    }

    private void spawnWaveEntities() {
        // Spawn pickups.
        int pickupCount = 3 + wave;
        for (int i = 0; i < pickupCount; i++) {
            pickups.add(new Pickup(
                randomInRange(PICKUP_RADIUS, WORLD_WIDTH - PICKUP_RADIUS),
                randomInRange(PICKUP_RADIUS, WORLD_HEIGHT - PICKUP_RADIUS)
            ));
        }

        // Spawn hazards scaled by wave.
        int targetHazards = Math.min(
            HAZARD_BASE_COUNT + (wave - 1) * HAZARD_COUNT_PER_WAVE,
            HAZARD_MAX_COUNT
        );
        double speed = HAZARD_BASE_SPEED + (wave - 1) * HAZARD_SPEED_PER_WAVE;
        while (hazards.size() < targetHazards) {
            double angle = Math.random() * Math.PI * 2.0;
            double hx = randomInRange(HAZARD_RADIUS, WORLD_WIDTH - HAZARD_RADIUS);
            double hy = randomInRange(HAZARD_RADIUS, WORLD_HEIGHT - HAZARD_RADIUS);
            hazards.add(new Hazard(hx, hy, Math.cos(angle) * speed, Math.sin(angle) * speed));
        }
    }

    private void resetAll() {
        accumulator = 0.0;
        gameOver = false;
        playerX = WORLD_WIDTH * 0.5;
        playerY = WORLD_HEIGHT * 0.5;
        playerVx = 0.0;
        playerVy = 0.0;
        dashTimer = 0.0;
        dashCooldownTimer = 0.0;
        dashDirX = 0.0;
        dashDirY = 0.0;
        score = 0;
        wave = 1;
        waveThreshold = WAVE_BASE_THRESHOLD;
        comboCount = 0;
        comboTimer = 0.0;
        pickups.clear();
        hazards.clear();
        tickCount = 0L;
        spawnWaveEntities();
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double randomInRange(double min, double max) {
        return min + Math.random() * (max - min);
    }
}
// === [MESH-SEAM: SECTION 2 END] ===