# Plan: Android Auto driving restrictions (issues #2, #3)

One module: AA_keyboard_unlock. All Android Auto driving-restriction bypasses live here.

## Issues
- #2 Bypass parked-only restriction for YouTube/video
- #3 Bypass "App launcher customization not available while driving"

## Approach
1. Analyze gearhead with rea + jadx; find the real gates (parked/driving state, CarUxRestrictions, projection state).
2. Prefer public/stable surfaces; nothing version-specific or obfuscated-internal dependent — hooks broke on every AA release before. Degrade gracefully.
3. Log-only diagnostic build first if the gate is unclear.
4. Verify on device with current AA beta; keyboard unlock must keep working.
5. Release with changelog; close issues only after Jonathan's device test confirms.

## Blog
Two entries: tech-articles plans 12 (parked-only video) and 13 (launcher customization), with safety framing.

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
