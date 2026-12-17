# Plan: Android Auto driving restrictions (issues #2, #3)

One module: AA_keyboard_unlock. All Android Auto driving-restriction bypasses live here.

## Parent issues
- #2 Bypass parked-only restriction for YouTube/video ("YouTube is not available while driving"; passenger/parked safety framing required).
- #3 Bypass launcher customization / parked-only apps ("Not available while driving" on Customize, GameSnacks, Candy Crush Saga in the real car; keyboard unlock already works there).

## Blog
- One entry: tech-articles plan 12 (parked-only video, #2), with passenger/parked safety framing and a distraction warning.
- No blog entry for launcher customization (#3).

## Phased sub-issues
Shared phases are attached to #3 as the principal parent, because the driving-signal evidence and the real-car vs DHU differential live on #3; #2 cross-references them as blockers instead of duplicating the shared work. #2 and #3 verify and close independently.

1. #4 Phase 1 (shared, parent #3, blocks #2): log-only sensor ingress diagnostic across DHU states and real car.
2. #5 Phase 2 (shared, parent #3, blocks #2): normalize the full parked composite at gearhead sensor ingress, DHU-verified.
3. #6 Phase 3 (#3, parent #3): real-car verification and release prep for launcher customization and parked-only apps.
4. #7 Phase 4 (#2, parent #2): YouTube parked-only video verification, safety framing, blog plan 12 inputs and release docs. Can run in parallel with #6, including in the same real-car session.

Reviewer role for every phase boundary: `.meta/agents/sensor-signal-diagnostic-reviewer.md` (this branch).

## Architectural direction and guardrails
- Signal source is the head unit, not Android system: driving-status bitmask (NO_VIDEO 0x1, NO_KEYBOARD 0x2, NO_VOICE 0x4, NO_CONFIG 0x8, LIMIT_MESSAGE_LEN 0x10) plus gear, parking brake and speed as separate sensor streams.
- Normalize the proven parked composite at the gearhead protocol sensor ingress, resolved by callback shape: update-proof and version-agnostic, no obfuscated or version-specific dependencies, degrade gracefully.
- Log-only diagnostic first; always log raw numeric sensor ids (driving-status numbering differs by layer, 11 vs 13).
- Do not hook Android system / AAOS surfaces without new contradictory diagnostic evidence and explicit maintainer approval.
- Keyboard unlock must keep working in every state. An absent surface is never a pass.
- Close #2 and #3 only after maintainer confirmation in a real car; a DHU pass alone is insufficient.

## Decision gates
- Gate 1 (#4 -> #5): promote the composite hypothesis (H1) only if the module-off DHU control blocks in S2 and opens in S0, raw sensor diffs show unspoofed gear/parking-brake in S2 and real-car driving, ablations isolate the gating streams, and all gating streams reach the hooked ingress. Otherwise branch: H2 second cached-state consumer/process, H3 hook timing/latched initial state, H4 phone GPS/activity fallback (gearhead-internal only). Full criteria and falsification matrix: #4.
- Gate 2 (#5 -> #6/#7): full DHU matrix (S0-S4, reverse order, ablations, cold-start) passes module-on after the module-off control blocks; keyboard non-regressed; graceful degradation verified; toggle-off cleanly restores unmodified delivery.
- Gate 3 (real car -> release/closure, per parent): module-off control reproduced the exact restriction message in the car; module-on passed that parent's surfaces across driving, stopped-in-Drive, recovery and cold-connect (passenger-operated) with keyboard and Maps non-regressed; Keep a Changelog + SemVer + signed GitHub Release ready (plus #2 safety framing and blog plan 12 inputs); maintainer explicitly confirms in-car verification.

## Toggle, privacy and rollback policy
- Keyboard unlock stays independent of the new toggles. Video coverage (#2) defaults to off with passenger/parked safety framing; launcher/parked-apps coverage (#3) is separated by bitmask (NO_CONFIG vs NO_VIDEO) where Phase 1 proves that possible. If the composite proves indivisible, document the coupling and confirm toggle granularity with the maintainer. Diagnostic logging defaults to off.
- Verify and document toggle timing (next sensor packet vs session reconnect).
- Privacy: shared logs contain no raw GPS coordinates, VIN/serials, MAC/SSID, account ids, local paths or usernames. Location cross-checks log only coarse derived fields (present, has speed, speed zero vs non-zero).
- Rollback/degradation: missing callback shapes or sensor streams log a warning and skip only the unresolved hook; never break projection startup or a working keyboard hook. If real-car testing shows navigation degradation, crash loops or keyboard regressions, gate the normalizer behind an opt-in experimental toggle or revert to the previous signed release.

## Open questions for Phase 1
- Exact current baseline: rewritten sensor ids, whether the whole bitmask is cleared or only NO_KEYBOARD, speed handling, hooked processes, current toggle UI.
- YouTube baseline: whether it appears in DHU, and whether its gate is NO_VIDEO only, the full composite, a playback-time/separate-process check, or app-side.
- DHU surface availability for GameSnacks, Candy Crush Saga and YouTube on the local setup.
- Raw sensor ids and payload schemas at the hooked layer (gear enum, brake boolean/int, speed float/scaled int).
- Side effects of spoofed speed/gear/brake on navigation and other consumers.
- Head units that omit gear/parking-brake: rewrite-only vs event synthesis.
- Toggle granularity and activation timing; target Android Auto builds (stable vs beta) for the verification bar; combined vs independent releases for #2/#3.
- DHU recipe timings/order marked *(inferred)* need empirical validation in the first module-off run.

## Regression matrix
Status legend: `PASS` = surface opens/works as expected; `BLOCKED` = driving-restriction message shown; `ABSENT` = surface not offered in that environment (never counted as `PASS`); `Record` = observe and write down, no expectation asserted yet.

| Environment | Mode | State | Keyboard | Customize (`#3`) | GameSnacks (`#3`) | Candy Crush (`#3`) | YouTube (`#2`) | Nav / Stability Check |
|---|---|---|---|---|---|---|---|---|
| **DHU** | Off (Control) | `S0` parked | Exp: PASS | Exp: PASS | Exp: PASS / ABSENT | Exp: PASS / ABSENT | Exp: PASS / ABSENT | Baseline OK |
| **DHU** | Off (Control) | `S1` bitmask only | Exp: BLOCKED | Exp: BLOCKED | Exp: BLOCKED / ABSENT | Exp: BLOCKED / ABSENT | Exp: BLOCKED / ABSENT | Baseline OK |
| **DHU** | Off (Control) | `S2` driving composite (phys + rev) | Exp: BLOCKED | Exp: BLOCKED | Exp: BLOCKED / ABSENT | Exp: BLOCKED / ABSENT | Exp: BLOCKED / ABSENT | Baseline OK |
| **DHU** | Off (Control) | `S3` stopped in Drive | Record | Record | Record / ABSENT | Record / ABSENT | Record / ABSENT | Baseline OK |
| **DHU** | Off (Control) | `S4` recovery to parked | Exp: PASS | Exp: PASS | Exp: PASS / ABSENT | Exp: PASS / ABSENT | Exp: PASS / ABSENT | Baseline OK |
| **DHU** | Off (Control) | 4 single-var ablations from `S2` | Record | Record | Record / ABSENT | Record / ABSENT | Record / ABSENT | Baseline OK |
| **DHU** | Off (Control) | Cold-start `S2` | Exp: BLOCKED | Exp: BLOCKED | Exp: BLOCKED / ABSENT | Exp: BLOCKED / ABSENT | Exp: BLOCKED / ABSENT | Baseline OK |
| **DHU** | On | `S0` parked | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | No crash |
| **DHU** | On | `S1` bitmask only | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | No crash |
| **DHU** | On | `S2` driving composite (phys + rev) | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | Maps/projection OK |
| **DHU** | On | `S3` stopped in Drive | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | Maps/projection OK |
| **DHU** | On | `S4` recovery to parked | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | No latch / crash |
| **DHU** | On | 4 single-var ablations from `S2` | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | No crash |
| **DHU** | On | Cold-start `S2` | PASS | PASS | PASS / ABSENT | PASS / ABSENT | PASS / ABSENT | No initial latch |
| **DHU** *(if H4)* | Off / On | `S2` + moving `location` (`speed > 0`) | Record | Record | Record / ABSENT | Record / ABSENT | Record / ABSENT | GPS tracking OK |
| **Real Car** | Off (Control) | Parked | PASS | PASS | PASS | PASS | PASS | Baseline OK |
| **Real Car** | Off (Control) | Driving *(passenger)* | BLOCKED | BLOCKED | BLOCKED | BLOCKED | BLOCKED | Baseline OK |
| **Real Car** | Off (Control) | Stopped in Drive | Record | Record | Record | Record | Record | Baseline OK |
| **Real Car** | On | Parked | PASS | PASS | PASS | PASS | PASS | No crash |
| **Real Car** | On | Driving *(passenger)* | PASS | PASS | PASS | PASS | PASS *(Phase 4)* | Maps/GPS/audio OK |
| **Real Car** | On | Stopped in Drive | PASS | PASS | PASS | PASS | PASS *(Phase 4)* | Maps/GPS OK |
| **Real Car** | On | Recovery to Park | PASS | PASS | PASS | PASS | PASS *(Phase 4)* | Clean recovery |
| **Real Car** | On | Cold-connect *(out of Park / driving, passenger)* | PASS | PASS | PASS | PASS | PASS *(Phase 4)* | No initial latch |
| **Real Car** | Toggle OFF | Driving *(passenger)* | Per toggle | BLOCKED | BLOCKED | BLOCKED | BLOCKED | Clean rollback |


---

## Finding 2026-12-16: emulator vs real car (issue #3)

- Customize bypass works in the Mac emulator with Shift+U driving mode, but the real car still shows "Not available while driving".
- Hypothesis: Shift+U in the emulator does not activate the same driving signal as the real head unit, so the hook covers the emulator path only. Emulator verification is not sufficient for this restriction.
- Next diagnostic: log-only build in the real car. Capture which surface/flag changes when driving in the car vs the emulator (parked/driving state, CarUxRestrictions, projection state, and any restriction callback values), then adjust the hook to the real gate. Prefer public/stable surfaces, nothing version-specific.
- Verify in the car; keyboard unlock must keep working. Close only after Jonathan's in-car test confirms.

## Finding 2026-12-16: GameSnacks and Candy Crush Saga (issue #3)
- GameSnacks and Candy Crush Saga show the same "Not available while driving"
  message on the real head unit, not just launcher customization.
- This suggests a general driving-restriction signal on the real head unit
  that the Mac emulator's Shift+U driving mode does not reproduce the same
  way, rather than a customize-only gate.
- Log-only diagnostic in the real car should capture the shared driving
  state across customize, GameSnacks, and Candy Crush Saga (parked/driving
  state, CarUxRestrictions, projection state, restriction callback values)
  and compare against the emulator before adjusting the hook.
- Prefer public/stable surfaces; nothing version-specific. Verify in the
  car; keyboard unlock must keep working. Close only after Jonathan's
  in-car test confirms.

## Finding 2026-12-16: investigate the driving-signal source (issue #3)
- Keyboard unlock works in the real car, but customize, GameSnacks, and
  Candy Crush Saga still show "Not available while driving" there.
- The module currently does not hook Android system.
- Hypothesis to investigate: the Android Auto app receives the driving signal
  from the system or from the car/head unit itself, rather than only through
  the path reproduced by the emulator's Shift+U driving mode.
- Next diagnostic: log-only capture in the real car of where the signal
  enters the Android Auto app, compared against emulator Shift+U. Identify
  the earliest public/stable surface for that signal so hooks are
  update-proof and version-agnostic; avoid version-specific or
  obfuscated-internal dependencies.
- Verify in the car; keyboard unlock must keep working. Close only after
  Jonathan's in-car test confirms.


## Research 2026-12-16: driving-signal source (issue #3)
Full write-up with sources: https://github.com/Jon2G/AA_keyboard_unlock/issues/3#issuecomment-7783035007

- Source of truth is the head unit, not Android system: Drive Level /
  driving-status is a required vehicle-determined bitmask sent over the
  sensor channel (NO_VIDEO 0x1, NO_KEYBOARD 0x2, NO_VOICE 0x4,
  NO_CONFIG 0x8, LIMIT_MESSAGE_LEN 0x10). Gear, speed, and parking brake
  are separate sensor streams.
- DHU Shift+U (`restrict all`) only toggles the restriction bitmask;
  `gear`, `parking_brake`, and `speed` are independent DHU sensor
  commands. That explains emulator success vs real-car failure: DHU
  defaults stay parked-like for gear/brake.
- Leading hypothesis: customize and parked-only apps check a composite
  parked state (driving status + gear = Park + parking brake engaged +
  speed = 0). Current spoof covers driving status and speed only, which
  is enough for keyboard but not for NO_CONFIG / parked-app gates.
- Alternatives in order: a second cached-state consumer or process not
  reached by the current callback hook; hook timing / latched initial
  restricted state; phone GPS/activity fallback. AAOS surfaces
  (CarUxRestrictions, CarDrivingStateManager) and CarConnection are not
  the projection path; do not hook Android system.
- Direction: normalize the full parked composite at the protocol sensor
  ingress in gearhead, resolved by callback shape (existing discovery),
  for update-proof, version-agnostic behavior.
- Log-only diagnostic: all sensor types with raw ids and values before/
  after spoof, HU vs DHU sensor sets, parked vs driving vs
  stopped-in-Drive values, timing vs hook install, per-gate state and
  process at tap time, phone GPS speed, and UI result per surface
  (keyboard, customize, GameSnacks, Candy Crush Saga, YouTube).
- Note: driving-status numbering differs by layer (type 11 in repo docs,
  13 in some protocol references); log raw ids.

## Local DHU test recipe (2026-12-16): emulate the real-car driving signals

Verified against the official DHU docs
(https://developer.android.com/training/cars/testing/dhu); items marked
*(inferred)* are test design, not documented behavior.

### 0. Prerequisite: enable the sensors (verified)

Sensor commands are **ignored** unless the sensor is enabled in the
`[sensors]` section of the config `.ini` (all default to `false`).
Default file: `~/.android/headunit.ini`, or pass `-c <file>`.

```ini
[sensors]
driving_status = true
gear = true
parking_brake = true
speed = true
location = true
```

```bash
cd $SDK_LOCATION/extras/google/auto
./desktop-head-unit --usb -c /path/to/headunit.ini
```

Commands are typed in the terminal where DHU was started; several can be
chained on one line with `;`. `sleep <seconds>` exists for scripting
(`./desktop-head-unit < script.txt` also works).

### 1. Verified commands

| Command | Meaning |
|---|---|
| `restrict all` (`Shift+U`) | Enable all restrictions (driving-status bitmask) |
| `restrict none` (`U`) | Disable all restrictions |
| `gear 101` / `gear 100` / `gear 0` / `gear 102` | Park / Drive / Neutral / Reverse |
| `parking_brake true\|false` | Parking brake engaged / released |
| `speed <m/s>` | Vehicle speed in m/s (no value = deactivate sensor) |
| `location <lat> <long> [accuracy] [altitude] [speed] [bearing]` | Location sensor; `NAN` skips a field |

### 2. States to reproduce (order/timing inferred)

Run each as one line, wait ~2 s, then test the surfaces. The physical
order (brake -> gear -> speed -> restrict) mimics a real car; also run
the reverse order once to check for order/latch sensitivity.

**S0 - Fully parked (baseline, everything should open):**
```
restrict none; gear 101; parking_brake true; speed 0; sleep 2
```

**S1 - Bitmask only (the old Shift+U repro that passed):**
```
gear 101; parking_brake true; speed 0; restrict all; sleep 2
```

**S2 - Real-car driving (the failing composite):**
```
parking_brake false; gear 100; speed 3; sleep 1; speed 10; restrict all; sleep 2
```
(`speed 10` = 10 m/s, about 36 km/h.)

**S3 - Stopped in Drive (traffic light):**
```
parking_brake false; gear 100; speed 0; restrict all; sleep 2
```

**S4 - Recovery to parked (latch check, run right after S2):**
```
speed 0; gear 101; parking_brake true; restrict none; sleep 2
```

**Ablations from S2 (one variable back to parked at a time):**
```
restrict all; gear 101; parking_brake false; speed 10   # only gear parked
restrict all; gear 100; parking_brake true;  speed 10   # only brake parked
restrict all; gear 100; parking_brake false; speed 0    # = S3, only speed parked
restrict none; gear 100; parking_brake false; speed 10  # only bitmask cleared
```

**Cold-start / latch variant (inferred):** reconnect DHU and issue the
S2 line immediately when Android Auto connects, before opening any
gated surface; compare with transitioning S0 -> S2 after AA is loaded.

**Optional GPS cross-check (inferred):** if S2 still does not reproduce,
add a moving `location` fix (speed field > 0) to rule out a phone-side
GPS/activity fallback; the phone itself stays stationary on the desk.

### 3. Test matrix

For every state, first with the module **off** (control: DHU must
actually restrict, otherwise a pass is meaningless), then module **on**
(expected: everything opens; a block in S2 but not S1 reproduces the
real-car bug locally).

| State | Keyboard | Customize | GameSnacks | Candy Crush | YouTube |
|---|---|---|---|---|---|
| S0 parked | | | | | |
| S1 bitmask only | | | | | |
| S2 driving composite | | | | | |
| S3 stopped in Drive | | | | | |
| S4 recovery | | | | | |
| Ablations | | | | | |

Record open/blocked per cell, plus the log-only sensor capture
(raw ids and values before/after spoof) for S1 vs S2. Note: parked-only
apps may not be offered by DHU the same way as in the car *(inferred)*;
if a surface is absent, note it instead of treating it as a pass.
