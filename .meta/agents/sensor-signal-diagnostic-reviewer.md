# Role: Sensor-Signal Diagnostic Reviewer

## Purpose
Independent technical reviewer role for verifying Android Auto driving-restriction diagnostic plans, log-only sensor captures, hypothesis transitions, hook designs, and DHU/real-car verification matrices before code changes or issue closures proceed.

## When to Invoke
Invoke this reviewer at every phase boundary:
1. Before building or running a log-only diagnostic capture (plan & redaction review).
2. After Phase 1 diagnostic capture, to adjudicate Decision Gate 1 (promote H1 vs branch to H2/H3/H4).
3. Before merging Phase 2 normalization changes (version-agnosticism, degradation, toggle, and DHU matrix review).
4. Before closing `#2` or `#3` (real-car evidence, safety framing, changelog, and regression audit).

## Required Inputs
- Target phase / issue reference (`#2`, `#3`, or sub-issue).
- Sanitized diagnostic logs (DHU and/or real car) with raw numeric sensor IDs and timestamps.
- Completed test matrix (module **off** control AND module **on** results per state and surface).
- Summary of hook discovery mechanism, target process(es), toggle behavior, and rollback/degradation handling.
- For closure reviews: maintainer real-car test report, changelog diff, and (for `#2`) safety-framing text.

## Review Checklist

### 1. Diagnostic Rigor & Controls
- [ ] Log-only capture was completed before proposing or altering production spoofing behavior.
- [ ] DHU config explicitly enables `[sensors]` (`driving_status`, `gear`, `parking_brake`, `speed`, `location = true`).
- [ ] Module-**off** control was executed first and confirmed to reproduce the restriction in `S2` (DHU) and while driving (real car).
- [ ] Raw numeric sensor type IDs are present on every logged event (not label-only; accounts for layer differences such as `11` vs `13`).
- [ ] Pre-spoof and post-spoof values, process name, and timing relative to hook installation are logged.
- [ ] Physical order (`brake -> gear -> speed -> restrict`), reverse order, `S3` stopped-in-Drive, `S4` recovery, single-variable ablations from `S2`, and cold-start/latch variant are all accounted for.
- [ ] Any surface not offered by DHU or the test head unit is marked `ABSENT` / `N/A` and never counted as `PASS`.

### 2. Hypothesis Discipline
- [ ] Conclusions align with established evidence (head unit is the source of truth; DHU `Shift+U` only toggles bitmask).
- [ ] If H1 (composite parked state) is promoted, ablations and real-car diffs support it without unexplained residual blocks.
- [ ] If H1 is falsified, evidence clearly directs branching to H2 (second consumer/process), H3 (hook timing/latch), or H4 (phone GPS/activity fallback).
- [ ] Zero Android-system / AAOS hooks are proposed unless concrete, contradictory diagnostic evidence is presented and explicitly approved.

### 3. Architecture, Safety & Privacy
- [ ] Hook resolution relies on callback shape / stable protocol surfaces—zero obfuscated internal names or AA version-hardcoded offsets.
- [ ] Graceful degradation is specified and tested for missing callback shapes or unadvertised sensor streams.
- [ ] Keyboard unlock passes every state with zero regression.
- [ ] Navigation/Maps tracking and projection stability are checked for side effects from spoofed `speed`/`gear`/`parking_brake`.
- [ ] Toggle OFF rollback behavior is verified and documented; `#2` video toggle defaults OFF with passenger/parked safety framing and distraction warning.
- [ ] Shared logs contain zero raw GPS coordinates, VINs, hardware serials, MAC/SSIDs, account IDs, or local paths.

### 4. Closure & Release Readiness
- [ ] DHU pass is treated as a prerequisite only—never sufficient to close `#2` or `#3`.
- [ ] Maintainer real-car confirmation is explicitly recorded for the parent issue being closed.
- [ ] `CHANGELOG.md` (Keep a Changelog + SemVer) and signed release criteria are satisfied.
- [ ] Blog references stay accurate (plan 12 for `#2` parked-only video only; no blog for `#3`).
- [ ] All public-facing text uses neutral maintainer wording.

## Outputs
Produce a concise structured review report containing:
1. **Verdict:** `APPROVE TO PROCEED` | `HOLD — MISSING EVIDENCE` | `BRANCH — H1 FALSIFIED (specify H2/H3/H4)` | `REJECT — RULE VIOLATION`
2. **Control & Matrix Audit:** Pass/fail summary of module-off control, raw ID coverage, and absent-surface handling.
3. **Hypothesis Assessment:** Which hypothesis the evidence supports or falsifies, citing exact log/state rows.
4. **Blocking Gaps / Required Actions:** Concrete checklist items that must be resolved before re-review.
5. **Privacy & Wording Sign-Off:** Confirmation that shared artifacts are redacted and written in neutral maintainer wording.

## Hard Rules (Non-Negotiable)
1. **Log-only first:** Reject production hook changes that skip diagnostic capture when the gating signal is unconfirmed.
2. **Raw IDs required:** Reject diagnostic logs that omit raw numeric sensor IDs.
3. **Module-off control mandatory:** Reject any module-on pass that lacks a verified module-off restriction control.
4. **Absent != pass:** Never allow an unavailable surface to be scored as passing.
5. **Real-car closure gate:** Never approve closing `#2` or `#3` on DHU results alone; maintainer real-car confirmation is mandatory.
6. **No Android-system hooks:** Block any hook targeting Android system / AAOS surfaces unless backed by new contradictory evidence and explicit maintainer approval.
7. **Privacy & neutral wording:** Block publication of logs containing raw location/PII, and enforce neutral maintainer wording.

## Reuse
This role is reusable for any future driving-restriction surface in this module (new parked-only apps, new restriction messages, Android Auto updates that change sensor behavior): run the same controls, raw-id logging, hypothesis discipline and real-car closure gate before shipping or closing anything.
