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
