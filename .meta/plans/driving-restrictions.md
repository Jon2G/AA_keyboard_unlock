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
