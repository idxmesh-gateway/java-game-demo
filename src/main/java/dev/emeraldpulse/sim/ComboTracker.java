// === [MESH-SEAM: SECTION 1 START — EMERALD COMBO COUNTER, DECAY WINDOW AND SCORE MULTIPLIER] ===
// PSEUDOCODE BLUEPRINT:
//   class ComboTracker (pure, single-owner, no threads, no external deps)
//     fields:
//       - decayWindowSeconds: double (constant, > 0)
//       - chain: int (>= 0)
//       - timeSinceLastPickup: double (>= 0)
//       - active: boolean (chain > 0 && timeSinceLastPickup < decayWindowSeconds)
//     ctor(decayWindowSeconds): validate > 0, init chain=0, timeSinceLastPickup=0
//     onEmeraldCollected():
//       - if active: chain++ else chain = 1
//       - timeSinceLastPickup = 0
//       - return currentMultiplier()
//     advance(dt):
//       - validate dt >= 0
//       - if chain == 0: return
//       - timeSinceLastPickup += dt
//       - if timeSinceLastPickup >= decayWindowSeconds: reset chain=0, timeSinceLastPickup=0
//     currentMultiplier(): chain <= 0 ? 1 : chain  (1x, 2x, 3x, ... capped by caller if desired)
//     isActive(): chain > 0 && timeSinceLastPickup < decayWindowSeconds
//     remainingWindowSeconds(): active ? decayWindowSeconds - timeSinceLastPickup : 0
//     reset(): chain=0, timeSinceLastPickup=0
//     getters: getChain(), getTimeSinceLastPickup(), getDecayWindowSeconds()
//   Invariants:
//     - chain >= 0
//     - 0 <= timeSinceLastPickup < decayWindowSeconds when chain > 0
//     - timeSinceLastPickup == 0 when chain == 0
//     - multiplier == max(1, chain)
//   Determinism: all arithmetic in double, no wall-clock, no randomness.

package dev.emeraldpulse.sim;

/**
 * Tracks the emerald pickup combo chain, its decay window, and the resulting
 * score multiplier. Pure simulation state: single-owner, deterministic, and
 * free of any wall-clock or threading concerns. The owning GameEngine drives
 * {@link #advance(double)} once per fixed simulation tick and calls
 * {@link #onEmeraldCollected()} when a pickup is registered.
 *
 * <p>Semantics:
 * <ul>
 *   <li>Collecting an emerald while the combo is active increments the chain.</li>
 *   <li>Collecting an emerald after the window has elapsed starts a fresh chain at 1.</li>
 *   <li>If {@code decayWindowSeconds} elapses with no pickup, the chain resets to 0.</li>
 *   <li>The score multiplier is {@code max(1, chain)} so a broken combo still scores 1x.</li>
 * </ul>
 */
public final class ComboTracker {

    /** Default decay window in seconds: 2.5s feels responsive without being punishing. */
    public static final double DEFAULT_DECAY_WINDOW_SECONDS = 2.5d;

    /** Hard cap on the chain to keep multipliers bounded and HUD-friendly. */
    public static final int MAX_CHAIN = 99;

    private final double decayWindowSeconds;

    private int chain;
    private double timeSinceLastPickup;

    /**
     * Creates a tracker with the default decay window.
     */
    public ComboTracker() {
        this(DEFAULT_DECAY_WINDOW_SECONDS);
    }

    /**
     * Creates a tracker with an explicit decay window.
     *
     * @param decayWindowSeconds seconds a combo remains alive after the last pickup; must be &gt; 0
     * @throws IllegalArgumentException if {@code decayWindowSeconds} is not finite or not positive
     */
    public ComboTracker(final double decayWindowSeconds) {
        if (!Double.isFinite(decayWindowSeconds) || decayWindowSeconds <= 0.0d) {
            throw new IllegalArgumentException(
                    "decayWindowSeconds must be finite and > 0, got: " + decayWindowSeconds);
        }
        this.decayWindowSeconds = decayWindowSeconds;
        this.chain = 0;
        this.timeSinceLastPickup = 0.0d;
    }

    /**
     * Registers an emerald pickup. If the combo is currently active the chain is
     * incremented; otherwise a new chain begins at 1. The decay timer is reset.
     *
     * @return the score multiplier in effect immediately after this pickup
     */
    public int onEmeraldCollected() {
        if (isActive()) {
            if (chain < MAX_CHAIN) {
                chain++;
            }
        } else {
            chain = 1;
        }
        timeSinceLastPickup = 0.0d;
        return currentMultiplier();
    }

    /**
     * Advances the decay timer by {@code dt} seconds. Called once per fixed
     * simulation tick by the owning engine. If the decay window elapses, the
     * chain resets to zero.
     *
     * @param dt elapsed simulation time in seconds; must be finite and &gt;= 0
     * @throws IllegalArgumentException if {@code dt} is not finite or negative
     */
    public void advance(final double dt) {
        if (!Double.isFinite(dt) || dt < 0.0d) {
            throw new IllegalArgumentException("dt must be finite and >= 0, got: " + dt);
        }
        if (chain == 0) {
            // Nothing to decay; keep the timer pinned at zero for invariant clarity.
            timeSinceLastPickup = 0.0d;
            return;
        }
        timeSinceLastPickup += dt;
        if (timeSinceLastPickup >= decayWindowSeconds) {
            chain = 0;
            timeSinceLastPickup = 0.0d;
        }
    }

    /**
     * @return true if a combo is currently alive (chain &gt; 0 and window not elapsed)
     */
    public boolean isActive() {
        return chain > 0 && timeSinceLastPickup < decayWindowSeconds;
    }

    /**
     * @return the current score multiplier, always at least 1
     */
    public int currentMultiplier() {
        return chain <= 0 ? 1 : chain;
    }

    /**
     * @return seconds remaining before the current combo decays; 0 when inactive
     */
    public double remainingWindowSeconds() {
        if (!isActive()) {
            return 0.0d;
        }
        final double remaining = decayWindowSeconds - timeSinceLastPickup;
        return remaining > 0.0d ? remaining : 0.0d;
    }

    /**
     * Resets the combo to its initial state. Used by atomic restart (R).
     */
    public void reset() {
        chain = 0;
        timeSinceLastPickup = 0.0d;
    }

    /**
     * @return the current chain length (0 when no combo is active)
     */
    public int getChain() {
        return chain;
    }

    /**
     * @return seconds elapsed since the last pickup (0 when no combo is active)
     */
    public double getTimeSinceLastPickup() {
        return timeSinceLastPickup;
    }

    /**
     * @return the configured decay window in seconds
     */
    public double getDecayWindowSeconds() {
        return decayWindowSeconds;
    }
}
// === [MESH-SEAM: SECTION 1 END] ===