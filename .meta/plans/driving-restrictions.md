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

