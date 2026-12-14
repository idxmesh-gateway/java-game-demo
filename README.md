// === [MESH-SEAM: SECTION 1 START — BUILD AND ENGINE CONTRACT] ===
// PSEUDOCODE BLUEPRINT:
//   1. Title + one-line pitch for Emerald Pulse.
//   2. "Build & Run" — exact Maven commands (compile, test, exec/run, package).
//   3. "Engine Contract" — fixed-timestep accumulator (1/60s, dt clamp <= 0.05s, max 5 catch-up steps).
//   4. "Collision Sub-stepping" — hazards cannot tunnel; sub-step count derived from max speed.
//   5. "Input Model" — single-owner simulation, thread-safe snapshot drained exactly once per tick.
//   6. "Pause & Focus Loss" — auto-pause + key-clear on window focus loss.
//   7. "Restart Semantics" — atomic restart on R, no partial state.
//   8. "VEKA Pass 1 Findings" — traceability table mapping each finding to its guarantee.
//   9. "Zero Dependencies" — pure Java 17+, no external runtime libs.

# Emerald Pulse

A pure Java 17+ fixed-timestep arcade game: dodge hazards, dash with Spacebar, chain emerald pickups, and survive escalating waves.

## Build & Run

Requires **JDK 17+** and **Maven 3.8+**. Zero external runtime dependencies.

```bash
# Compile
mvn -q clean compile

# Run the test suite
mvn -q test

# Package the runnable jar
mvn -q clean package

# Launch the game (adjust main class / jar name to match the build)
java -jar target/emerald-pulse.jar
```

If the project is wired through an exec plugin, the equivalent launch command is:

```bash
mvn -q exec:java -Dexec.mainClass=com.emeraldpulse.Main
```

## Engine Contract

The simulation is **deterministic and single-owner**. All game state mutation happens on the simulation thread inside `GameEngine.tick(...)`; rendering and input threads never mutate simulation state directly.

### Fixed Timestep

- **Step size:** `1/60 s` (`FIXED_DT = 1.0 / 60.0`).
- **Frame delta clamp:** incoming frame delta is clamped to `dt <= 0.05 s` before accumulation, so a long stall (GC pause, window drag) cannot inject a huge step.
- **Accumulator:** `accumulator += clampedDt`, then the engine runs `while (accumulator >= FIXED_DT && steps < MAX_CATCH_UP_STEPS)`.
- **Max catch-up steps:** `MAX_CATCH_UP_STEPS = 5`. Any leftover accumulator beyond 5 steps is **discarded** (not carried forward), preventing a spiral of death after a stall.
- **Guarantee:** simulation advances in uniform `1/60 s` increments regardless of render frame rate.

### Collision Sub-stepping

Hazards and the player are circles. To prevent tunneling at high speed:

- Each fixed step computes the maximum per-step travel distance of any moving body.
- The step is subdivided into `subSteps = ceil(maxTravel / (minRadius * 0.5))`, clamped to a sane upper bound.
- Collision resolution runs **per sub-step**, so a fast hazard cannot skip over the player between two discrete positions.
- **Guarantee:** no hazard can tunnel through the player within a single fixed step.

### Input Model (Single-Drain)

- Input events are captured on the input thread into a **thread-safe snapshot** (e.g. `AtomicReference` / concurrent queue of immutable input state).
- At the **start of each fixed tick**, the engine **drains the snapshot exactly once** into the simulation-owned input state.
- The snapshot is then cleared; no input is read twice, and no input is read mid-tick.
- **Guarantee:** exactly-once, per-tick input consumption; no torn reads, no double-processing.

### Dash (Spacebar)

- Pressing **Spacebar** triggers a dash with a fixed **cooldown**.
- Dash state (active timer, cooldown timer) lives in simulation state and is advanced only inside `tick(...)`.
- **Guarantee:** dash cannot be spammed; cooldown is enforced in simulation time, not wall-clock time.

### Emerald Combo Pickups

- Collecting emeralds increments a **combo counter** with a decay window.
- Combo multiplier scales score; the combo resets when the decay window elapses without a pickup.
- **Guarantee:** combo state is deterministic and advanced only in fixed steps.

### Wave Scaling

- Waves escalate hazard count / speed / spawn rate via a deterministic scaling function of wave index.
- **Guarantee:** wave difficulty is a pure function of wave number, reproducible across runs.

### Pause & Focus Loss

- When the window **loses focus**, the engine **auto-pauses** and **clears all held keys** from the input snapshot.
- On regaining focus, the game remains paused until the player explicitly resumes.
- **Guarantee:** no "stuck key" state after alt-tab; no simulation advance while unfocused.

### Atomic Restart (R)

- Pressing **R** performs an **atomic restart**: the entire simulation state is replaced with a freshly constructed initial state in a single assignment.
- No partial reset: timers, combo, wave index, entity lists, and input state are all reinitialized together.
- **Guarantee:** restart is all-or-nothing; no half-reset state can be observed by the next tick.

## VEKA Pass 1 Findings — Traceability

| Finding | Guarantee in this engine |
|---|---|
| Single-owner simulation | All mutation inside `GameEngine.tick(...)` on the simulation thread. |
| Thread-safe input snapshot, drained once per tick | Immutable snapshot drained exactly once at tick start, then cleared. |
| 1/60s fixed-step accumulator | `FIXED_DT = 1/60`, `dt <= 0.05s` clamp, `MAX_CATCH_UP_STEPS = 5`. |
| Sub-stepped circle collision (no tunneling) | Per-step sub-stepping derived from max travel distance. |
| Spacebar dash with cooldown | Dash + cooldown timers advanced in simulation time. |
| Emerald combo pickups | Deterministic combo counter with decay window. |
| Wave scaling | Pure function of wave index. |
| Pause / key-clear on focus loss | Auto-pause + input snapshot clear on focus loss. |
| Atomic restart (R) | Single-assignment full state replacement. |
| Zero external dependencies | Pure Java 17+ standard library only. |

## Project Layout (expected)

```
src/main/java/com/emeraldpulse/
  Main.java            # entry point, window + loop wiring
  GameEngine.java      # single-owner simulation, fixed-step accumulator
  InputSnapshot.java   # thread-safe immutable input snapshot
  Entity.java          # player, hazard, emerald models
  Collision.java       # sub-stepped circle collision
  WaveScaler.java      # deterministic wave scaling
src/test/java/com/emeraldpulse/
  GameEngineTest.java  # fixed-step, sub-step, restart, input-drain tests
```

> Note: adjust package and class names above to match the actual source tree; the contract guarantees are independent of naming.
// === [MESH-SEAM: SECTION 1 END] ===