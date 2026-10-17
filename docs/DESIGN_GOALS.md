# Design goals — AA Keyboard Unlock

## Phone Maps safety (invariant)

**Phone Maps (`MapsActivity`) must behave identically to stock — whether or not Android Auto / gearhead is connected.**

Behavioral hooks in the Maps process apply only when projected car UI is active:

- **`GhostActivity` is foreground** in the main Maps process (`MapsCarContext.ghostActivityCount > 0`), or
- The hook runs in the **`:car`** process.

Hooks must **not** run on phone UI (`MapsActivity`, lists, place details, add-to-list) even when AA remains connected in the background. Gating on gearhead connection alone is insufficient.

Implementation: [`MapsCarContext.kt`](../src/app/src/main/java/com/jon2g/aa_keyboard_unlock/hooks/MapsCarContext.kt) — `shouldApplyBehavioralHooks()`.

## Primary goal: defeat HU → Gearhead driving / keyboard signal

The product strategy is **upstream-first**: spoof the head-unit → Gearhead sensor path so Android Auto and Car Apps choose the stock keyboard path without Maps version-pinned dex patches.

| In scope | Out of scope |
|----------|--------------|
| Sensor types **2** (speed) and **11** (driving-status / keyboard lock) | **New** Maps obfuscated class-name tables / version-specific patches |
| `LocationManager` parked / keyboard gates (`q` / `r` / `s` / parking enum) | **Label / hint text rewrite** (see below) |
| Car App constraint gates (`jve`, host blocked, IME unlock) | Custom overlay keyboard for Maps search |
| Phenotype force-disable that re-sets type 11 bit 2 (AppDecor) | Opening gearhead IME shell without a real open path |
| Temporary Maps behavioral hooks **until** gearhead-only proof PASS | Claiming “fixed OS” without naming the Gearhead consumer |

Evidence: [.cursor/projects/AA_keyboard_unlock/docs/driving-signal-evidence.md](../../../.cursor/projects/AA_keyboard_unlock/docs/driving-signal-evidence.md).

## Temporary: Maps process behavioral hooks

Maps hooks remain **ON by default** (`maps_behavioral_hooks=true`) while Gearhead spoof alone is incomplete.

Maps still has a **residual** driving source: in-process `DrivingStatusHandler` (`qdi`) reads GMS `CarSensorEvent` type **11** (and optionally `CarUxRestrictions`) into `poj.j` → `kur` / `qha` / `qwt` / `trt` — independent of Gearhead `qqe` callbacks.

### Removal criteria (breaking change)

Delete Maps behavioral install (and prefer LSPosed scope = Gearhead only) only when **all** hold:

1. [`prove-gearhead-only.sh`](../scripts/prove-gearhead-only.sh) triage **PASS** on Maps **26.31** and **26.33**
2. Stock search hint (not voice-only) with behavioral OFF
3. QWERTY on search tap with behavioral OFF
4. GameSnacks / Waze remain unlocked via Gearhead

Until then: **no new Maps R8 name tables**; discovery stays temporary scaffolding. See [gearhead-only-proof.md](../../../.cursor/projects/AA_keyboard_unlock/docs/gearhead-only-proof.md).

### Maps hooks while temporary (shape-first, not name tables)

1. Hint resolvers (`kur.aJ`-shaped) — **beforeHook**: `driving=false`, clear restriction bools.
2. Header UiState ctors — `isMicRestricted` / `isKeyboardRestricted` false (do not rewrite `hintString`).
3. DistractionState ctors — unrestricted flags.
4. `trt`-shaped `i()` — keyboard not restricted.
5. Car parameters keyboard-allowed flags for tap routing.
6. Search tap → projected IME bind/show (`rek` / `snp` shapes).

## Out of scope: label rewrite (do not implement)

**Search bar hint / label rewrite is explicitly out of scope and must not be added or restored.**

This includes `Resources.getString` swaps, `VoicePlateHints` / `CarText` rewriting, and after-the-fact hint string substitution. “Voice only while driving” is a **diagnostic** that upstream or Maps detection hooks failed — do not hide it.

## Target behavior (Maps search on AA)

Native stock projected QWERTY:

```
search tap → header routing → projected IME bind/show → gearhead IME with keys
```

Hint text must be the normal search string because **detection was spoofed**, not because strings were patched.

## Hook layers (priority order)

### 1. Gearhead sensor + LocationManager (primary)

| Sensor type | Value | Module action |
|-------------|-------|---------------|
| **2** | Speed (m/s) in `float[0]` | Spoof to `0` |
| **11** | Driving-status byte; bit **2** = keyboard locked | Spoof to `0x00`; defeat phenotype re-lock |

Stable callback shape: `d(int, long, float[], byte[])`.

Also force LocationManager gates: keyboard / config allowed, unlimited/parked true, parking = `CAR_PARKED`, speed float `0`.

### 2. Gearhead Car App / IME

Constraint host blocked=false, IME lock field clear, Maps search voice demand blocked when appropriate.

### 3. Maps behavioral (temporary)

Only until removal criteria above. Prefer shrinking this layer; never grow version-pinned Maps dex surface as the product strategy.

## Success criteria

| Check | Pass |
|-------|------|
| Upstream | Type 2 + 11 spoof + LocationManager gates; `GH-SENSOR-011` visible in lab |
| Gearhead apps | GameSnacks / Waze keyboard unlocked under Shift+U / moving DHU |
| Maps (interim) | QWERTY with behavioral ON |
| Maps (end state) | Gearhead-only proof PASS → Maps hooks deleted |
| Logs | No hint-string substitution layers |

## References

- [driving-signal-evidence.md](../../../.cursor/projects/AA_keyboard_unlock/docs/driving-signal-evidence.md)
- [driving-signal-probe.md](../../../.cursor/projects/AA_keyboard_unlock/docs/driving-signal-probe.md)
- [maps_hook_targets.md](maps_hook_targets.md)
- [gearhead_hook_targets.md](gearhead_hook_targets.md)
- [KEYBOARD_DEBUG_POSTMORTEM.md](KEYBOARD_DEBUG_POSTMORTEM.md)
