// === [MESH-SEAM: SECTION 1 START — THREAD-SAFE INPUT BUFFER WITH EDGE LATCHING] ===
// PSEUDOCODE BLUEPRINT:
//   - Single ReentrantLock guards all mutable state (held keys, latched edges, focus flag).
//   - Writers (any thread): keyDown(code) -> add to held + latch pressed edge;
//                           keyUp(code)   -> remove from held + latch released edge;
//                           focusLost()   -> clear held, latch pause request, set focusLost flag.
//   - drain(): under lock, atomically swap out the latched edge sets and copy the held set
//              into an immutable Snapshot, then clear the latches. Held set is NOT cleared
//              (keys remain logically down across ticks until keyUp/focusLost).
//   - Snapshot is an immutable value object: heldKeys (unmodifiable Set<Integer>),
//     pressedKeys (unmodifiable Set<Integer>), releasedKeys (unmodifiable Set<Integer>),
//     pauseRequested (boolean), focusLost (boolean).
//   - All public methods are thread-safe; no external dependencies; Java 17+.

package dev.emeraldpulse.input;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe input buffer for Emerald Pulse.
 *
 * <p>Writers may call {@link #keyDown(int)}, {@link #keyUp(int)}, and {@link #focusLost()}
 * from any thread (e.g. AWT/Swing event dispatch thread). The fixed-timestep simulation
 * thread calls {@link #drain()} exactly once per tick to obtain an immutable
 * {@link Snapshot} containing the held keys, edge-latched presses/releases, and any
 * pause/focus-loss requests accumulated since the previous drain.
 *
 * <p>Edge latching guarantees that a press or release occurring between two ticks is
 * observed exactly once by the simulation, even if the key is pressed and released
 * within the same tick interval.
 */
public final class InputBuffer {

    private final ReentrantLock lock = new ReentrantLock();

    /** Keys currently held down (logical state, persists across ticks until keyUp/focusLost). */
    private final Set<Integer> heldKeys = new HashSet<>();

    /** Keys pressed since the last drain (edge latch). */
    private final Set<Integer> pressedEdges = new HashSet<>();

    /** Keys released since the last drain (edge latch). */
    private final Set<Integer> releasedEdges = new HashSet<>();

    /** Latched pause request (set by focusLost, cleared on drain). */
    private boolean pauseRequested = false;

    /** Latched focus-lost flag (set by focusLost, cleared on drain). */
    private boolean focusLostFlag = false;

    /**
     * Records a key-down event. Adds the key to the held set and latches a pressed edge.
     * Safe to call from any thread.
     *
     * @param keyCode platform key code (e.g. {@code KeyEvent.VK_SPACE})
     */
    public void keyDown(final int keyCode) {
        lock.lock();
        try {
            heldKeys.add(keyCode);
            pressedEdges.add(keyCode);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Records a key-up event. Removes the key from the held set and latches a released edge.
     * Safe to call from any thread.
     *
     * @param keyCode platform key code
     */
    public void keyUp(final int keyCode) {
        lock.lock();
        try {
            heldKeys.remove(keyCode);
            releasedEdges.add(keyCode);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Records a focus-loss event. Clears all held keys (so no key remains logically stuck),
     * latches a pause request, and sets the focus-lost flag. Safe to call from any thread.
     */
    public void focusLost() {
        lock.lock();
        try {
            heldKeys.clear();
            pauseRequested = true;
            focusLostFlag = true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically drains the buffer for one fixed simulation tick.
     *
     * <p>Swaps out the latched edge sets and copies the held set into an immutable
     * {@link Snapshot}, then clears the edge latches and pause/focus flags. The held set
     * is preserved (keys remain logically down until a keyUp or focusLost).
     *
     * @return an immutable snapshot of input state for this tick
     */
    public Snapshot drain() {
        lock.lock();
        try {
            final Set<Integer> heldCopy = Collections.unmodifiableSet(new HashSet<>(heldKeys));
            final Set<Integer> pressedCopy = Collections.unmodifiableSet(new HashSet<>(pressedEdges));
            final Set<Integer> releasedCopy = Collections.unmodifiableSet(new HashSet<>(releasedEdges));
            final boolean pause = pauseRequested;
            final boolean focusLost = focusLostFlag;

            pressedEdges.clear();
            releasedEdges.clear();
            pauseRequested = false;
            focusLostFlag = false;

            return new Snapshot(heldCopy, pressedCopy, releasedCopy, pause, focusLost);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Immutable snapshot of input state for a single simulation tick.
     */
    public static final class Snapshot {

        private final Set<Integer> heldKeys;
        private final Set<Integer> pressedKeys;
        private final Set<Integer> releasedKeys;
        private final boolean pauseRequested;
        private final boolean focusLost;

        private Snapshot(
                final Set<Integer> heldKeys,
                final Set<Integer> pressedKeys,
                final Set<Integer> releasedKeys,
                final boolean pauseRequested,
                final boolean focusLost) {
            this.heldKeys = heldKeys;
            this.pressedKeys = pressedKeys;
            this.releasedKeys = releasedKeys;
            this.pauseRequested = pauseRequested;
            this.focusLost = focusLost;
        }

        /** Keys currently held down at the time of this tick. */
        public Set<Integer> heldKeys() {
            return heldKeys;
        }

        /** Keys pressed since the previous tick (edge-latched). */
        public Set<Integer> pressedKeys() {
            return pressedKeys;
        }

        /** Keys released since the previous tick (edge-latched). */
        public Set<Integer> releasedKeys() {
            return releasedKeys;
        }

        /** True if a pause was requested (e.g. via focus loss) since the previous tick. */
        public boolean pauseRequested() {
            return pauseRequested;
        }

        /** True if focus was lost since the previous tick. */
        public boolean focusLost() {
            return focusLost;
        }

        /** Convenience: true if the given key is currently held. */
        public boolean isHeld(final int keyCode) {
            return heldKeys.contains(keyCode);
        }

        /** Convenience: true if the given key was pressed this tick. */
        public boolean wasPressed(final int keyCode) {
            return pressedKeys.contains(keyCode);
        }

        /** Convenience: true if the given key was released this tick. */
        public boolean wasReleased(final int keyCode) {
            return releasedKeys.contains(keyCode);
        }
    }
}
// === [MESH-SEAM: SECTION 1 END] ===