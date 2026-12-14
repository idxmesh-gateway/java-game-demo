// === [MESH-SEAM: SECTION 1 START — HEADLESS DEMO MAIN WIRING] ===
// PSEUDO_BLUEPRINT:
// 1. Package: dev.emeraldpulse.app. Imports: java.util.concurrent.atomic.AtomicBoolean,
//    java.util.concurrent.atomic.AtomicLong, dev.emeraldpulse.engine.* (GameEngine, InputBuffer,
//    InputSnapshot, EngineSnapshot, GameConfig, Vec2, Hazard, Pickup, Player).
// 2. HeadlessDemo is a final class with a private constructor (no instantiation) and a
//    public static void main(String[] args) that:
//    a. Builds a GameConfig via GameConfig.defaults() (fixed dt 1/60, max catch-up 5, dt clamp 0.05).
//    b. Constructs InputBuffer and GameEngine(config, inputBuffer).
//    c. Starts a daemon producer thread that, for a bounded number of iterations, writes synthetic
//       input into InputBuffer (movement vector, dash press, restart press, pause toggle) using
//       thread-safe setters, sleeping ~16ms between writes to simulate a real input device.
//    d. Main loop runs a fixed number of simulated frames (~600 frames = 10s at 60fps), each frame
//       computing a realistic frame delta (16.666ms nominal with occasional jitter up to 50ms),
//       calling engine.advance(frameDeltaSeconds), and printing a compact EngineSnapshot line.
//    e. Uses an AtomicBoolean running flag to stop the producer thread cleanly, joins it with a
//       timeout, and prints a final summary (total ticks, total frames, final score, final wave).
// 3. All numeric literals are explicit doubles/ints; no implicit any; strict typing throughout.
// 4. Zero external dependencies: only java.* and the engine package.
// === [MESH-SEAM: SECTION 1 END] ===

package dev.emeraldpulse.app;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import dev.emeraldpulse.engine.EngineSnapshot;
import dev.emeraldpulse.engine.GameConfig;
import dev.emeraldpulse.engine.GameEngine;
import dev.emeraldpulse.engine.InputBuffer;
import dev.emeraldpulse.engine.InputSnapshot;

/**
 * Zero-dependency headless entry point for Emerald Pulse.
 *
 * <p>Wires an {@link InputBuffer} fed by a synthetic producer thread into a single-owner
 * {@link GameEngine}, advances the engine with realistic frame deltas, and prints compact
 * {@link EngineSnapshot} lines. This exercises the thread-safe input snapshot, drain-once-per-tick
 * semantics, fixed-timestep accumulator, sub-stepped collision, dash cooldown, combo pickups,
 * wave scaling, pause-on-focus-loss, and atomic restart paths outside the test harness.</p>
 */
public final class HeadlessDemo {

    /** Nominal 60 Hz frame delta in seconds. */
    private static final double NOMINAL_FRAME_DT = 1.0 / 60.0;

    /** Maximum jittered frame delta in seconds (stays under the engine's 0.05s clamp). */
    private static final double MAX_JITTER_FRAME_DT = 0.05;

    /** Number of simulated frames to run (600 frames ~= 10 seconds at 60 Hz). */
    private static final int TOTAL_FRAMES = 600;

    /** Producer thread sleep interval in milliseconds (~60 Hz input polling). */
    private static final long PRODUCER_SLEEP_MS = 16L;

    /** Join timeout for the producer thread in milliseconds. */
    private static final long PRODUCER_JOIN_TIMEOUT_MS = 2000L;

    /** Deterministic pseudo-random seed for jitter so runs are reproducible. */
    private static final long JITTER_SEED = 0x5EEDL;

    private HeadlessDemo() {
        // Utility class: no instantiation.
    }

    public static void main(final String[] args) throws InterruptedException {
        final GameConfig config = GameConfig.defaults();
        final InputBuffer inputBuffer = new InputBuffer();
        final GameEngine engine = new GameEngine(config, inputBuffer);

        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicLong producerWrites = new AtomicLong(0L);

        final Thread producer = new Thread(
                () -> runProducer(inputBuffer, running, producerWrites),
                "emeraldpulse-input-producer");
        producer.setDaemon(true);
        producer.start();

        long totalTicks = 0L;
        long totalFrames = 0L;
        long jitterState = JITTER_SEED;

        for (int frame = 0; frame < TOTAL_FRAMES; frame++) {
            // Deterministic xorshift jitter: mostly nominal, occasionally up to MAX_JITTER_FRAME_DT.
            jitterState ^= (jitterState << 13);
            jitterState ^= (jitterState >>> 7);
            jitterState ^= (jitterState << 17);
            final double jitterRoll = ((jitterState & 0xFFFFL) / 65535.0);
            final double frameDt;
            if (jitterRoll < 0.90) {
                frameDt = NOMINAL_FRAME_DT;
            } else {
                frameDt = NOMINAL_FRAME_DT + (MAX_JITTER_FRAME_DT - NOMINAL_FRAME_DT) * jitterRoll;
            }

            final EngineSnapshot snapshot = engine.advance(frameDt);
            totalFrames++;
            totalTicks += snapshot.ticksAdvanced();

            if (frame % 30 == 0 || snapshot.ticksAdvanced() > 1) {
                printSnapshot(frame, frameDt, snapshot);
            }
        }

        running.set(false);
        producer.join(PRODUCER_JOIN_TIMEOUT_MS);

        final EngineSnapshot finalSnapshot = engine.snapshot();
        System.out.println("=== HEADLESS DEMO SUMMARY ===");
        System.out.println("frames=" + totalFrames
                + " ticks=" + totalTicks
                + " producerWrites=" + producerWrites.get()
                + " score=" + finalSnapshot.score()
                + " wave=" + finalSnapshot.wave()
                + " combo=" + finalSnapshot.combo()
                + " paused=" + finalSnapshot.paused()
                + " gameOver=" + finalSnapshot.gameOver());
    }

    /**
     * Synthetic input producer. Writes movement, dash, pause, and restart intents into the
     * thread-safe {@link InputBuffer} at roughly 60 Hz until {@code running} is cleared.
     */
    private static void runProducer(
            final InputBuffer inputBuffer,
            final AtomicBoolean running,
            final AtomicLong producerWrites) {
        int step = 0;
        while (running.get()) {
            final double phase = (step % 120) / 120.0;
            final double moveX = Math.cos(phase * Math.PI * 2.0);
            final double moveY = Math.sin(phase * Math.PI * 2.0);

            inputBuffer.setMove(moveX, moveY);

            // Dash every ~2 seconds.
            if (step % 120 == 0) {
                inputBuffer.requestDash();
            }

            // Toggle pause briefly around the 5-second mark to exercise pause/resume.
            if (step == 300) {
                inputBuffer.togglePause();
            } else if (step == 330) {
                inputBuffer.togglePause();
            }

            // Request an atomic restart near the end to exercise the R path.
            if (step == 540) {
                inputBuffer.requestRestart();
            }

            producerWrites.incrementAndGet();
            step++;

            try {
                Thread.sleep(PRODUCER_SLEEP_MS);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Prints a compact, single-line snapshot of engine state for the given frame.
     */
    private static void printSnapshot(
            final int frame,
            final double frameDt,
            final EngineSnapshot snapshot) {
        final InputSnapshot lastInput = snapshot.lastInput();
        System.out.println("frame=" + frame
                + " dt=" + String.format("%.4f", frameDt)
                + " ticks=" + snapshot.ticksAdvanced()
                + " score=" + snapshot.score()
                + " wave=" + snapshot.wave()
                + " combo=" + snapshot.combo()
                + " hp=" + snapshot.playerHp()
                + " dashCd=" + String.format("%.3f", snapshot.dashCooldownRemaining())
                + " hazards=" + snapshot.hazardCount()
                + " pickups=" + snapshot.pickupCount()
                + " paused=" + snapshot.paused()
                + " gameOver=" + snapshot.gameOver()
                + " input(mx=" + String.format("%.2f", lastInput.moveX())
                + ",my=" + String.format("%.2f", lastInput.moveY())
                + ",dash=" + lastInput.dashPressed()
                + ",restart=" + lastInput.restartPressed()
                + ",pause=" + lastInput.pauseToggled()
                + ")");
    }
}
// === [MESH-SEAM: SECTION 1 END] ===