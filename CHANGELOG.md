# Changelog

All notable changes to this project are documented here.

## [Unreleased]

### Fixed

- **Gearhead discovery crash on Android 16 with AA 18.2** (`NoClassDefFoundError: android.service.personalcontext.insight.ContextInsight`) — classes that reference platform APIs missing on the device are skipped, so hooks install, the discovery cache is written, and Gearhead processes no longer rescan on every start (`DiscoveryCache` schema v37)
- **Truncated Gearhead dex scans** — one such class no longer ends the scan of its whole dex file and hides later hook targets
- **False demand / IME targets** — AppCompat's `ActionMode` is no longer taken for `GH.DemandController`, and abstract IME cache methods, which cannot be hooked, are ignored
- **Gearhead processes blocked at startup** — discovery reads the dex files once instead of once per marker string, and targets a Gearhead version does not have are remembered instead of searched for again on every process start. Measured on a phone with AA 18.3: first start 13 s → 6 s, later starts 3 s → 0.03 s

## [2.7.0] - 2026-12-18

Real-car head-unit video-app eligibility hook for YouTube / parked-only video (`#2`).

### Added

- **Head-unit video-app eligibility hook (`videoAppsSupported`, `DiscoveryCache` schema v36)** — discovers Gearhead's `static boolean *(CarInfo, CarUiInfo, boolean)` capability gate purely by stable GMS FQCN parameter types (zero obfuscated names) and returns `true` when the **Parked-only video (YouTube)** toggle is active. Allows video apps like YouTube to appear in both the Android Auto launcher and Customize launcher on real head units that report AA protocol `< 6` (where stock Gearhead previously allowed video apps only on DHU via the `devHU` allowlist).

## [2.6.0] - 2026-12-17

Parked-composite normalization, `GH.BaseSpeedProvider` & `GH.FusedParkingLD` push hooks, independent per-category toggles with passenger/parked safety framing, and log-only sensor ingress diagnostic mode (`#4`, `#5`, `#3`, `#2`).

### Added

- **Version-agnostic parked-composite normalizer (`GearheadSensorNormalizer`)** — normalizes speed (`rawId=2`), parking brake (`rawId=6`), gear (`rawId=7`), and selective `rawId=11` driving-status bits (`NO_KEYBOARD_INPUT`/`LIMIT_MESSAGE_LEN`, `NO_CONFIG`, `NO_VIDEO`) while leaving `rawId=10` location untouched for Google Maps navigation
- **`GH.BaseSpeedProvider` speed-to-parking hook (`DiscoveryCache` schema v35)** — discovered via `LocationManager` field graph + stable DEX anchors (`void(Float, long)`), normalizing head-unit speed, head-unit location speed, and phone GPS fallback for Gearhead's parking state without modifying raw `Location` objects
- **`GH.FusedParkingLD` LiveData push hook** — normalizes `void(Object)` boolean emissions (`false -> true`) to prevent cold-start latch regressions
- **Independent Settings toggles & safety framing** — separate switches for **Launcher customization & parked-only apps** (`#3`) and **Parked-only video (YouTube)** (`#2`), with passenger/parked-only disclaimer, distraction warning, and local traffic-law notice in UI, `README.md`, and release notes
- **Log-only sensor ingress diagnostic (`GearheadSensorDiagnostic`, `#4`)** — default-off and strictly gated to `debug`/`logging` builds (`MODULE_DEBUG`), with `rawId=10` boolean coordinate redaction, rate-limiting, plus `scripts/dhu-driving-matrix.sh` and `scripts/redact-sensor-log.sh`
- **JVM unit tests** — `GearheadSensorDiagnosticTest` and `GearheadSensorNormalizerTest`

### Fixed

- **Cross-process toggle propagation on Android 17 / Vector** — `ModulePrefs` now checks `contains(key)` on `XSharedPreferences`/`packageContext` and `ModulePrefsProvider.readBooleanOrNull()` returns `null` on missing cursors so `enabled=0` and toggle-OFF rollbacks cleanly take effect via ContentProvider / lab mirror
- **Maps startup overhead** — gated `GearheadHooks.install` and `MapsHooks.install` on `processName.startsWith(pkg)` in `AaKeyboardUnlockModule` to prevent redundant Gearhead DEX discovery inside `com.google.android.apps.maps`

## [2.5.0] - 2026-12-14

AA **18.3** parked-state unlocks: Customize while driving (#3) and YouTube / video parked-only (#2), via stable string/shape discovery (no R8 version tables).

### Added

- **YouTube / video parked-only unlock** — force remaining LocationManager 0-arg bools (video bit), `GH.FusedParkingLD` LiveData → true, and no-op `GH.ParkedAppMgr` stop observer so parked-only native video apps can stay open while “moving”

### Fixed

- **App launcher Customize while driving** — LocationManager parking discovery no longer requires R8 method letters `q`/`s` (AA 18.3 renamed bools; missing boolean `q` dropped the whole bundle including parking). Customize/`GH.PhoneActivityLaunchr` aborts on `CAR_MOVING`; parking spoof restores launch.
- **`DiscoveryCache` schema v33** — video/fused/ParkedAppMgr discovery; FusedParkingLD must expose `e()`/`getValue` (not `clone`); parking must resolve `CAR_PARKED`; wider Constraints / fused needles + shape walk
- **CarApp.H.Constraints / parkedOnlyRestricted** — rediscover on AA 18.3 without seed `jve` (4KB window found no class descriptors)

## [2.4.0] - 2026-10-31

Upstream driving-signal harden for Android Auto **18.1** + Maps **26.44**: Maps `CarSensorEvent` ingress, Gearhead stable FQCN signal hooks, and LocationManager/phenotype discovery that survives R8 renames (GameSnacks / Car Apps).

### Added

- **Maps driving-signal ingress** — `MapsDrivingSignalHooks` clears GMS `CarSensorEvent` type 11 before Maps hint/UiState gates; log `MAPS-SENSOR-011` (independent of Maps behavioral preference)
- Ingress learns four-bool restriction setters from the first type-11 caller stack (no Maps R8 name tables); caches `maps-sensor-setter` / `maps-sensor-consumer`
- **Gearhead stable FQCN signal hooks** — `GearheadDrivingSignalHooks` hooks `CarSensorEvent` validate in projection (complements shape-discovered callbacks); always-on `GH-SENSOR-002` speed spoof logs

### Changed

- Settings copy clarifies Maps behavioral hooks are **on by default**; off is proof-only (signal ingress still runs)
- Maps ingress activates when the module is enabled (type 11 is car-projection-only); no longer waits on GhostActivity
- **`DiscoveryCache` schema v28** — preserves Maps `maps-sensor-*` tags across behavioral cache writes
- **`DiscoveryCache` schema v29** — Gearhead near-needle no longer drops non-seed R8 neighbors (restores LocationManager / phenotype on AA 18.1+ for Car Apps e.g. GameSnacks)

### Fixed

- AA 18.1 Gearhead LocationManager / `ContentBrowse__keyboard_force_disabled` discovery when R8 renamed `lib`/`acma` seeds (GameSnacks could stay locked while Maps worked)

## [2.3.0] - 2026-10-17

Upstream-first driving signal on Android Auto **18.0** + Maps **26.42**: harden Gearhead type 2/11 spoof and LocationManager gates; keep Maps behavioral hooks until gearhead-only proof PASSes.

### Added

- **`GH-SENSOR-011`** — always-on Gearhead type-11 (driving-status) orig/cleared/bit logging for lab correlation
- Gearhead discovery for phenotype **`ContentBrowse__keyboard_force_disabled`** (`kbd_force_disabled` / AppDecor re-lock)
- **`scripts/check-maps-version.sh`** — compare device Maps `versionCode` to `maps-manifest.json`
- **`scripts/capture-maps-tap-log.sh`** — DHU tap log capture + triage
- **`scripts/maps-dex-gate.sh`** — offline dex discovery gate via `MapsDiscoveryFixtureTest`
- **`scripts/maps-integration-matrix.sh`** — sideload archived Maps APKs + triage on test AVD
- **`scripts/bootstrap-test-avd.sh`** — rooted AVD preflight (rootAVD + Magisk)
- **`OfflineMapsDiscovery`** + **`MapsDiscoveryFixtureTest`** — dex regression on archived APK fixtures
- **`.github/workflows/maps-dex-gate.yml`** — optional CI dex gate (self-hosted / adb required)

### Changed

- **Upstream-first product strategy** — primary goal is HU→Gearhead sensors (types 2+11) + LocationManager; Maps behavioral hooks are temporary until gearhead-only proof PASS ([DESIGN_GOALS.md](docs/DESIGN_GOALS.md))
- **`DiscoveryCache` schema v27** — persists `kbd_force_disabled`; invalidates older Gearhead caches
- **Gearhead `lib.s()` polarity** — force **true** (unlimited/parked-allowed), not false
- **`DiscoveryCache` schema v17** — car-params patch matches upper/lower single-letter bool pairs on all safe car-param getters
- **`DiscoveryCache` schema v16** — car-params patch accepts renamed single-letter bool pair on `getCarParameters()` return types
- **`triage_log.sh`** — exits non-zero when critical checks fail (enables matrix chaining)
- **`dhu-common.sh`** — skip head unit server restart when already running (fixes DHU transport disconnect)

### Fixed

- AppDecor phenotype path that could OR type-11 keyboard-lock bit back on after sensor spoof
- Voice-only regression when R8 renames car-params bool fields away from `A`/`c` but keeps uppercase/lowercase single-letter pair on keyboard car-params type

## [2.2.0] - 2026-08-11

Maps **26.33** on Android Auto **17.4**: shape-first discovery without startup ANR, heap-corruption fixes, and deferred cold scan.

### Added

- **`MapsBindingDiscovery`** — shape-based rek/IME/car-params/reh bindings; hooks use discovered `Method`/`Field` refs only
- **`DiscoveryCache` schema v13–v15** — persists binding refs; v14 tightens tap/bind filters; **v15** invalidates caches after heap/ANR fixes
- **`MAPS-DRIVE-012`** — voice-only path install summary (debug/logging builds)
- **Maps APK archive scripts** — `pull-target-apk.sh`, `pull-maps-apk.sh`, `install-maps-apk.sh`, `maps-regression.sh`, `project-tmp.sh`
- **`scripts/launch-android-auto-dhu.command`** — DHU launcher under `scripts/` (logs to project tmp)
- **`StartupProfiler`** — debug/logging builds only; release uses no-op stub
- **`scripts/triage_log.sh`** — startup profiling summary and slow-phase flags (≥1000ms)
- Project rules/docs for version-independent discovery and ephemeral artifact paths (`.cursor/projects/AA_keyboard_unlock/`)

### Changed

- **Maps discovery/runtime** — letter-independent shape matchers for **26.31–26.33+**; no pinned obfuscated short names at hook time
- **Cold discovery** — dex scan runs on a **background thread** after cache miss; Maps startup no longer blocks on full scan (fixes startup ANR)
- **`DiscoveryCache` schema v12** — post-enrich payload; warm starts skip repeated gap-fill dex walks
- Cache-complete **`enrichGaps` fast path** — skips string-anchor and dex gap-fill when cached payload is complete
- **`MapsInstallProbe.probeDrivingStrings`** — debug/logging builds only
- Removed duplicate search-tap hook in `MapsVoiceOnlyPathHooks` (tap → rek bind owned by `MapsHooks` only)
- Car-params patch requires stable **`A`/`c`** bool fields — no first/second-bool heuristic on arbitrary types

### Fixed

- Maps startup **ANR** (`failed to complete startup`) when schema v15 cache miss ran full dex scan on the init thread
- Maps **heap corruption** / GC abort (`klass pointer … 0`) — duplicate tap hooks, unsafe car-params bool writes, invalid rek bind/show, and stale tap return singleton caching
- Maps multidex dex extract **`EACCES`** — use package `codeCacheDir` via `createPackageContext`
- Pixel **XR stub types** (`com.android.extensions.xr.*`) crash during car-graph / header scoring — guard `Field.type` resolution
- Redundant APK dex merge (~11× scan blowup) — skip merge when ClassLoader already has multidex
- Redundant full dex rescan at `Application.onCreate` when discovery succeeded but cache could not persist — persist-only retry
- Discovery cache unread during early `onPackageReady` when `Application` was null — `createPackageContext` fallback for warm cache HIT
- UiState rebuild uses ctor param type for embedded icon field (not first arbitrary reference field)

### Tested with

- Android Auto **17.4.663004-release** (`174663004`)
- Google Maps **26.31.00** (`1068538231`) and **26.33.00.961351034** (`1068728190`)
- LSPosed API 102 (libxposed)

## [2.1.5] - 2026-07-31

Fix shape-first discovery regressions on Android Auto **17.4** + Maps **26.31** (Maps car search QWERTY, Gearhead `:projection` stability).

### Fixed

- Gearhead dex scan returned after the first classloader dex (~6803 classes) and missed sensors/demand hooks in secondary APK dex — always merge `classes*.dex` from the host APK zip
- Maps gap-fill preloaded ~48k classes and blocked hook install for 15–90s (or aborted entirely) — shape-validated fallbacks now infer UiState from ranked header taps only
- Maps ranked wrong search headers (`bbms`, `aqfr`, …) after `qok`/`qoq` gap-fill was removed — restore header-field UiState linkage and boost `rlr` keyboard-opener scoring (26.31 `qoq.b`)
- `inferUiStateFromHeaderFields` crashed on XR stub types (`NoClassDefFoundError: com.android.extensions.xr.node.Node`) — guard constructor parameter inspection
- Gearhead `:projection` crash loop (`NoClassDefFoundError: kwv` / PhenotypeContext) — stop probing obfuscated parking enums during early dex scan
- APK dex extraction failed (`Writable dex file … is not allowed`; missing cache dir during `onPackageReady`) — mark extracted dex read-only and fall back to `/data/user/0/<pkg>/files`

### Changed

- **`DiscoveryCache` schema v10–v11** — invalidates stale shape-first caches with wrong Maps headers or empty Gearhead discovery

## [2.1.4] - 2026-07-31

Discovery is **shape-first** — no obfuscated short-name seeds on cache miss.

### Changed

- **Gearhead:** removed `resolveAnchors()` fast-path (`lic`, `qfx`, `qqe`, …); every cache miss runs full dex scan by API shape. Stable FQCNs only (`TouchInputMethodService`, `DemandClientService`, `VoiceSessionConfig`, `CarRegionId`)
- **Maps:** gap-fill fallbacks walk dex for UiState/header/hint shapes — dropped `qok`/`qoq`/`onl` probe lists
- **`DiscoveryCache` schema v8** — invalidates version-specific seed caches

### Fixed

- Shape-first Gearhead scan missed obfuscated targets in secondary dex — enumerate via ClassLoader multidex (same as Maps), not `DexFile(apk)` alone

- **`DiscoveryCache` schema v9** — invalidates empty v8 discovery caches

## [2.1.3] - 2026-07-31

Maps car-search keyboard on AA **17.4** / Maps **26.31**: fix Gearhead→Maps fallback and `rlr` opener discovery.

### Fixed

- Maps ignored `OPEN_MAPS_NATIVE_IME` / `PREPARE_MAPS_NATIVE_IME` broadcasts when GhostActivity lifecycle counters lagged — receiver no longer gated on `hooksActive()`
- Projected IME fallback no longer instantiates detached `xbk` fragments (`factory.d` InvocationTargetException) — uses live IME service fragment (`f()` / discovered factory)
- Maps rek discovery treats **`rlr`** keyboard opener fields (26.31 `qoq.b`) same as rek overlays; stock tap path prefers `qoq` header
- AA **17.4** virtual-device path: rek/header discovery scans all activities and services (not only GhostActivity); broadcast sets projected-keyboard flag for behavioral hooks

## [2.1.2] - 2026-07-31

Bugfix for Android Auto **17.4** + Maps **26.31**: keyboard unlock works again after R8 remaps broke Gearhead discovery and Maps UiState/header anchors.

### Fixed

- External AA apps showing **"Park to use keyboard"** — Gearhead discovery now targets `qqe` sensor callbacks (`lic`/`lhs`), `lib`/`lhi` location/parking, `qfx` demand open, `kxp` voice, and `xba` IME fragments (support-v4 Fragment)
- Maps car search **voice-only / no QWERTY** — UiState discovery via `qok` shape-validated fallback, full-dex string anchors (`UiState(searchQuery=`), and `qoq` header with `rlr` keyboard opener field
- Dex string-anchor scan returning zero UiState candidates when restriction strings live far from type descriptors in secondary dex

### Changed

- **`DiscoveryCache` schema v7** — forces fresh Gearhead/Maps discovery after 17.4/26.31 anchor updates

## [2.1.1] - 2026-07-25

Bugfix for Maps **26.30** on Android Auto **17.3**: starting navigation no longer crashes after unlocking the car keyboard.

### Fixed

- Maps crash when selecting a place to start navigation (`ExceptionInInitializerError` in `bofy`/`bofz`) — voice-bypass discovery no longer matches unrelated `l(int)` methods (e.g. `bofy.l`); only search-header/rek controllers in the car-search graph
- Car-params patching no longer mutates boolean `A`/`c` on navigation/ads/map parameter hubs (`getNavigationCameraParameters`, `getMapAdsParameters`, …)
- Search-header / UiState hooks no longer blanket-clear every `true` constructor/rebuilder bool — only mic/keyboard restriction flags on car-search UiState shapes

### Changed

- **`DiscoveryCache` schema v6** — forces a fresh Maps/Gearhead discovery resolve after the tighter matchers

## [2.1.0] - 2026-07-24

Android Auto **17.3** + Maps **26.30** keyboard unlock: signature/anchor discovery is the source of truth; short names are discovery probes only and rejected unless API shape matches. Hook layers consume **discovered targets only**.

### Added

- **`DiscoveryCache`** — versioned persistence of resolved Gearhead/Maps hook descriptors keyed by `package@longVersionCode` (schema v5)
- **`GearheadSignatureDiscovery`** — FQCN + shape anchors (`TouchInputMethodService`, `VoiceSessionConfig`, `DemandClientService`, `CAR_PARKED`) with short-name **seeds** validated by API shape; skips full dex walk when anchors complete
- **`MapsSignatureDiscovery`** — multidex ClassLoader scan, string anchors (`isMicRestricted=`), UiState ctor shape, header-tap scoring that prefers controllers holding car-search UiState; shape-validated fallbacks only when scan leaves a gap
- **`MapsCarUiStatePatches`** — clear mic/keyboard restrictions via UiState toString/ctor rebuild (no field-letter hardcoding)
- Maps voice-only path hooks consume **discovered targets only** (no short names in the hook layer)
- In-app updates from GitHub Releases — auto-check when opening settings, manual **Check for updates**, download and install via system package installer
- About section on settings screen — app version, author, GitHub link, MIT license

### Fixed

- Android Auto **17.3** `ClassNotFound` on legacy short names (`xdl`/`kcw`/`kxe`/…) — discovery replaces permanent remaps
- Discovery false positives (`aemn`/`ajjr`) and hung full-dex scan after anchors — anchor-first + early complete
- Maps dex scan missing car-search types in secondary dexes — enumerate ClassLoader `dexElements` (not `DexFile(apk)` primary dex only)
- Maps drive-mode search opening **voice dictation** instead of QWERTY — force rek keyboard open on shape-validated header taps; clear UiState restrictions; driving hint-gate bool forced false
- Maps car-search tap showing caret but **no keyboard** (including when parked) — bind-only `rek.d()` path; skip speculative `reh.b()` overlay show that broke IME
- Maps **"Can't use keyboard while driving"** / voice-only label — resource + hint-gate rewrite
- External AA apps **"Park to use the keyboard"** — parking/location/IME hooks install again after discovery completes
- Voice-only install aborting on missing XR classes (`NoClassDefFoundError`) — per-step isolation so one bad type cannot skip keyboard hooks

### Changed

- Release path stays **silent** (`MODULE_DEBUG=false`); use `-log` / debug APK for LSPosed traces
- Gearhead/Maps short names remain **discovery seed/probe only**; hook install no longer falls back to hardcoded obfuscated class names when discovery misses — log and skip instead
- Unit/`done` return values resolved from the hooked method's return type (singleton static field), not a fixed class name
- Demand voice interrupt / Gearhead context resolution use discovered types + stable Android APIs (`ActivityThread`), not short-name helpers

## [2.0.1] - 2026-06-19

Bugfix release: phone Google Maps no longer crashes when adding a place to a list while the module is enabled.

### Fixed

- **Phone Maps crash (add-to-list)** — `IllegalStateException` on `GmmComposeView` during RecyclerView layout when behavioral hooks ran on phone `MapsActivity` instead of projected car UI only
- Behavioral Maps hooks now gated by **`MapsCarContext`**: active only in the `:car` process or while `GhostActivity` is foreground — **not** merely when Android Auto is connected
- Auxiliary Maps processes (`:primes_lifeboat`, `:server_recovery_process`, etc.) skip hook install entirely
- Tighter dex signature discovery reduces false-positive hooks (car params, search header taps, keyboard-restricted getters)

### Changed

- `scripts/triage_log.sh` flags behavioral hook lines in the main Maps process without projected UI
- `docs/DESIGN_GOALS.md` documents the phone Maps safety invariant

## [2.0.0] - 2026-06-17

Major release: native Maps car keyboard path on Android Auto, with silent production builds.

### Added

- Signature-based dex discovery for obfuscated Maps builds (`MapsSignatureDiscovery`) — finds `rek` overlays, header taps, car IME, and restriction gates without hard-coded class names
- Voice-only / keyboard-denied path hooks (`MapsVoiceOnlyPathHooks`, `MapsCarUiStatePatches`) — `qjg`/`qjh`/`qjb` UiState restriction bypass at construction
- `CAR_CANT_USE_KEYBOARD_WHILE_DRIVING` resource tracing (`MAPS-DRIVE-008`) for keyboard-denial diagnosis
- **`scripts/build-release.sh`** — local signed `release` + `logging` APK build helper
- Surgical **`kcw.k(10)`** intercept with `PREPARE_MAPS_NATIVE_IME` / `OPEN_MAPS_NATIVE_IME` broadcasts; mic passthrough via `MAPS_MIC_VOICE` / `MicSignal`

### Changed

- **Release APK is fully silent** — all `ModuleLog` / `MAPS-DRIVE-*` output is compile-time gated (`MODULE_DEBUG=false`). Use the `-log` APK or `assembleDebug` for DHU traces.
- Driving-status sensor spoof sets the full byte to `0x00` (was `&= ~2` only)
- Maps car search targets driving detection at the source (not hint/label rewrites); native `rek` overlay cache and tap path replace overlay-based workarounds
- Design documented in `docs/DESIGN_GOALS.md` — fix detection, not strings

### Fixed

- Maps stuck on **"Voice only while driving"** when dex scanner found zero obfuscated classes (bare-name entries)
- Progression to keyboard UI with **"Can't use keyboard while driving"** when partial hooks applied — `isMicRestricted` / keyboard denial path now hooked
- Gearhead `:projection` process crash when opening keyboard (`xcu.c` NPE path)
- `PREPARE no rek` / missing signature hooks on current Maps builds

## [1.0.0] - 2026-06-14

First public release.

### Added

- LSPosed module scoped to Android Auto (`com.google.android.projection.gearhead`) and Google Maps (`com.google.android.apps.maps`)
- Sensor spoofing and keyboard-enabled flag overrides in gearhead
- Projection IME unlock (`xdb` / `xdl` / `xdu`) for external app text fields
- Maps search bar hint rewrite and keyboard tap routing (`kur`, `qha`, `qhf`, `rel`, `snp`)
- Car App SearchTemplate and Voice Plate placeholder rewriting
- Voice dictation blocking with QWERTY keyboard path preserved
- Settings UI with enable toggle and verbose logging
- GitHub Actions signed release workflow

### Fixed

- Gearhead `:projection` process crash when opening keyboard (`npz` invalid input config → `xdm.e()` null → `xcu.c` NPE)
- Maps "Voice only while driving" label and no-op search tap when restriction flags remained true
