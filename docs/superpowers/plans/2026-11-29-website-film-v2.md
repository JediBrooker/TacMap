# Website Film v2 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the tacmap.app film as a calm walkthrough of real TacMap use, in two cuts from one set of clips: a 35-40 s autoplay teaser and a 2:00-2:30 click-to-play full demo.

**Architecture:** The existing Remotion project (`video/website-film/`) keeps its data-driven shape: storyboards (now two) + a clip manifest + captions go through pure, tested functions (timeline, layout, motion, captions) and thin React components. The phone becomes still: all idle motion, edge-on turns and cut kicks go; screen content crossfades. New harness takes on the dedicated capture devices supply the footage; `record.py`/`trim.py` gain location simulation, Files-picker fixture seeding and crossfaded joins. The site gets the teaser in `#film` and the full demo under it.

**Tech Stack:** Remotion 4.0.547, React 19, TypeScript 5.9.3, Vitest, Inter 600; Python 3 `unittest`; XCUITest + `simctl` (incl. `simctl location`); Android instrumentation + `adb emu geo fix`; ffmpeg; the static site in `site/`.

**Spec:** `docs/superpowers/specs/2026-11-29-website-film-v2-design.md` (builds on `docs/superpowers/specs/2026-11-28-website-film-design.md`; read both).

## Global Constraints

- **Real TacMap screens only.** Everything on a phone screen is a recording of the app; trims, speed-ups and crossfades between real frames are allowed; nothing the app didn't produce may appear.
- **No join code readable in any frame of either cut. No trial notice ("Free trial — N days left" menu row) in any frame.** Fix by re-choosing segments, never by masking.
- **No constant phone motion:** no drift, wobble, tilt or rotation while a feature is on screen. The phone moves only at the start/end of the two-phone chapter (one ~15-frame ease) and in the end card.
- Menus appear only as the brief step that leads to a result.
- **Basemap (owner, 2026-11-29): every take except the PDF/GeoPDF imports uses the online default satellite basemap** (not the GeoPDF), with a simulated user location set near the camera so the top readout shows live elevation and distance from the user as the map scrolls. Only `ios-v2-paper` and `ios-v2-geopdf` show imported maps.
- Online chapters (1-5) show a connection in the status bar; iOS status bar overrides only time and battery; Android real status bar.
- Bearings in degrees are not shown (PR #71 unmerged). The top-panel chapter shows MGRS → Lat/Long → UTM only.
- Capture only on the iOS simulator named `TacMap Film` (UDID `B6A5E839-9F27-40D4-905B-11AA0119054A`) and the Android emulator `TacMap_Film_API_36` (`emulator-5560`) running `com.tacmap.film` built with `-PtacmapFilmCapture=true`. Never the owner's simulators, never `com.tacmap`.
- 30 fps. Wide 1920×1080, tall 1080×1350. 120 bpm beat grid (0.5 s per beat).
- Teaser: 30-45 s total, autoplay muted loop, starts and ends on near-black; files target 8,000,000 bytes, hard limit 12,000,000.
- Full demo: 120-150 s total; files target 20,000,000 bytes, hard limit 24,000,000; loads only on play.
- Captions: one line at a time, Inter 600, `#E7EDEC`; accent `#FF5A24` only for tap circles. Proposed caption strings are in the spec's storyboard table; the end card tagline stays "Offline field maps. Pay once."
- Music: "One Cool Minute" by Loyalty Freak Music (CC0); only excerpts are committed; provenance in `public/music/LICENCE.md`.
- Raw takes, room codes and fixtures stay in the ignored `ios/build/film-captures/`; trimmed clips and manifest are committed.
- Remotion deps stay in `video/website-film/`; root `package.json` untouched. Site CSP: no inline script; inline style changes need their hash updated in `site/src/security-policy.mjs`.
- Code comments read like a human developer wrote them: casual, no em dashes, no emoji. Commits end with `Co-Authored-By: WOZCODE <contact@withwoz.com>`.

## Review Focus

1. **The connected Unit Sync sheet shows the join code at its top** (v1 raw takes prove it). Chapter 2 must cut from "Create" to a frame without the code (sheet scrolled past it or closed to the map). Pinned by the harness mark `code-hidden` (Task 6) and the frame check in Task 7.
2. **A phone that moves when it shouldn't.** Pinned by `phonePose` tests asserting an identical pose for every frame inside a chapter (Task 2).
3. **Open-Meteo or relay failure mid-take** leaves a spinner or error on screen. Pinned by the harness waiting for the result element with a timeout and failing the take (Tasks 4, 6), so `record.py` reports it as failed and it is retaken.
4. **Full demo over the hosting cap** (2.5 min at the v1 bitrate). Pinned by per-cut budgets in `checkProbe` and `verify` (Task 1).
5. **Files picker showing unrelated files or Recents.** The picker is real system UI; fixtures are seeded into On My iPhone only and the harness navigates there explicitly. Pinned by the Task 7 frame check.

---

### Task 1: Two cuts: storyboards, timeline bounds, compositions, render and verify

**Files:**
- Modify: `video/website-film/src/lib/types.ts`, `src/lib/timeline.ts`, `src/lib/timeline.test.ts`, `src/Root.tsx`, `src/data/captions/en.json`, `src/data/captions.test.ts`, `scripts/lib.mjs`, `scripts/lib.test.mjs`, `scripts/render.mjs`, `scripts/verify.mjs`, `scripts/make-placeholders.mjs`
- Create: `src/data/storyboard-full.json`, `src/data/storyboard-teaser.json`
- Delete: `src/data/storyboard.json`

**Interfaces:**
- Produces (`types.ts`): `Storyboard` gains `id: 'full' | 'teaser'` and `durationRange: [number, number]` (seconds). `ShotSpec.kind` becomes `'phone' | 'team' | 'end'` (unchanged) and `ShotSpec.side` is removed (the phone has one fixed place).
- Produces: `buildTimeline(sb, manifest, captions)` throws `film "<id>" is X.X s; must be A–B s` from `sb.durationRange`.
- Produces: compositions `FullWide`, `FullTall`, `TeaserWide`, `TeaserTall`; props `{footage: 'placeholder' | 'real', layout: 'wide' | 'tall', cut: 'full' | 'teaser', timeline?: Timeline}`.
- Produces (`render.mjs`): `npm run render -- --footage=real --cut=full|teaser|both` writes `out/<cut>-<wide|tall>.{mp4,webm}` and `out/<cut>-<wide|tall>-poster.jpg`.
- Produces (`lib.mjs`): `BUDGETS = {teaser: {target: 8_000_000, limit: 12_000_000}, full: {target: 20_000_000, limit: 24_000_000}}`; `checkProbe(probe, expected)` takes `maxBytes` from the cut's limit.

- [ ] **Step 1: Write the storyboards and captions.** Shot ids and beats (120 bpm). Full (`durationRange [120, 150]`): `symbols` 16, `room` 14, `team-live` 18, `team-updates` 22, `encryption` 14, `readout` 18, `track` 18, `heatmap` 16, `sight` 22, `rings` 14, `drawings` 22, `paper` 40, `geopdf` 16, `end` 14 (= 264 beats = 132 s; Task 8 retunes within the range). Teaser (`durationRange [30, 45]`): `t-symbols` 8, `t-team` 12, `t-encryption` 8, `t-heatmap` 8, `t-sight` 10, `t-paper` 10, `end` 10 (= 33 s). Teaser shots reuse full clip ids (`symbols`, `team-ios`/`team-android`, `room`, `heatmap`, `sight`, `paper`) via `clips`. Captions: the spec table's strings keyed by shot id; teaser ids map to the same strings. `team-live`, `team-updates` and `encryption` are `kind: 'team'` with clips `[team-ios, team-android]`.
- [ ] **Step 2: Write failing tests.** `timeline.test.ts`: `test('full storyboard builds within its range')`, `test('teaser storyboard builds within its range')`, `test('range comes from the storyboard', () => expect(() => buildTimeline({...teaser, durationRange: [60, 70]}, m, en)).toThrow('film "teaser" is 33.0 s; must be 60–70 s'))`. `captions.test.ts`: every shot id in both storyboards has a caption and every caption fits one line in both layouts (`fitsOneLine`). `lib.test.mjs`: `checkProbe` flags `size 21000000 bytes, limit 12000000` for a teaser and accepts it for a full cut.
- [ ] **Step 3: Run** `npm test`. Expected: FAIL.
- [ ] **Step 4: Implement** types, timeline bounds, `Root.tsx` (four compositions, storyboard chosen by `cut`), `make-placeholders.mjs` (placeholders for every clip id in both storyboards), `render.mjs` (`--cut`), `verify.mjs` (checks the files of the cut(s) present in `out/`, per-cut budgets, first/last-frame luma for the teaser only, poster luma ≥ 25 for both).
- [ ] **Step 5: Run** `npm run placeholders && npm test && npm run typecheck && npx remotion compositions src/index.ts`. Expected: PASS; four compositions listed.
- [ ] **Step 6: Commit** `"Film v2: teaser and full cuts from one set of clips"`.

### Task 2: The still phone

**Files:**
- Modify: `video/website-film/src/lib/layout.ts`, `layout.test.ts`, `src/lib/motion.ts`, `motion.test.ts`, `src/lib/caption.ts`, `caption.test.ts`, `src/components/Shot.tsx`, `Phone.tsx`, `TeamShot.tsx`, `Caption.tsx`, `Glow.tsx`, `src/Film.tsx`

**Interfaces:**
- Consumes: `Timeline`, `TimelineShot` (Task 1, no `side`).
- Produces (`layout.ts`): `layoutFor(kind)` → wide: `phoneHeight 994`, phone centre x `620`, caption box right of the phone (x `1060`, width `760`, left-aligned, fontSize `60`); tall: `phoneHeight 1053`, centred, caption above (fontSize `48`, width `960`). `teamLayoutFor(kind)` → wide: each phone `864` tall, side by side centred, caption centred below; tall: each `945` tall, side by side, caption above.
- Produces (`motion.ts`): `phonePose(frame, durationInFrames, layout): Pose` returns the same rest pose for every frame (rotations 0, scale 1). `teamBlend(frame, durationInFrames, fromTeam: boolean, toTeam: boolean): number` in 0..1, easing over `TEAM_EASE_FRAMES = 15` only at a boundary with a non-team shot. `screenCrossfade(frame, durationInFrames): number` (opacity of this shot's screen) ramping over `CROSSFADE_FRAMES = 8` at the start. `pushIn` keeps its clamped origin with `PUSH_FRAMES = 20`. `cutKick`, `kicked`, `edgeFade` and `TURN_FRAMES` are deleted.
- Produces (`caption.ts`): `captionStyle(frame, inFrame, outFrame): {opacity: number; translateY: number}`: fade and rise from 12 px over `CAPTION_FRAMES = 12`, reverse at the end. `letterStyle` is deleted.

- [ ] **Step 1: Write failing tests.** `motion.test.ts`: `test('phone never moves inside a shot', () => { const ps = range(0, 300).map(f => phonePose(f, 300, L)); expect(new Set(ps.map(p => JSON.stringify(p))).size).toBe(1); })`; `test('team blend eases only at a boundary with a non-team shot')` (`teamBlend(0, 300, false, true)` is 0, `teamBlend(15, 300, false, true)` is 1, `teamBlend(0, 300, true, true)` is 1); `test('screen crossfades in over 8 frames')` (0 at frame 0, 1 at frame 8). `layout.test.ts`: phone heights above; two team phones fit inside the frame width in both layouts with ≥ 40 px gap. `caption.test.ts`: `captionStyle(9, 10, 100).opacity === 0`, `captionStyle(22, 10, 100)` equals `{opacity: 1, translateY: 0}`.
- [ ] **Step 2: Run** `npm test`. Expected: FAIL.
- [ ] **Step 3: Implement** the functions, then the components: one fixed phone position; the screen video crossfades from the previous shot's last frame (render the previous clip's final frame under the incoming one for the first 8 frames when the previous shot is also a phone shot on the same device); team shots position two phones by `teamBlend` between the single-phone place and the pair layout; glow is static (colour from the clip, no pose-driven change); `Caption` uses `captionStyle` on the whole line.
- [ ] **Step 4: Run** `npm test && npm run typecheck`, then stills at three frames inside one shot (`npx remotion still … FullWide out/stills/a.png --frame=N`). Expected: PASS; the three stills show the phone at identical pixels.
- [ ] **Step 5: Commit** `"Film v2: a still phone, crossfades, calm captions"`.

### Task 3: Crossfaded joins in trim.py

**Files:**
- Modify: `scripts/film_capture/trim.py`, `scripts/film_capture/test_film_capture.py`

**Interfaces:**
- Produces: `ffmpeg_filter(segments, input_index, width=1080, xfade_frames=6) -> str` joins consecutive segments with `xfade=transition=fade:duration=0.2` instead of `concat`; `output_duration(segments, xfade_frames=6)` subtracts `(len(segments) - 1) × 0.2` s; `to_output_time` and `clip_taps` account for the overlap (a time inside segment k shifts back by `k × 0.2` s). `fps=30` still comes before `trim=` in every chain.

- [ ] **Step 1: Write failing tests** reusing `SEG` (4 s + 8 s/2 = two segments): `test_duration_with_xfade` → `7.8`; `test_time_in_second_segment_with_xfade` → `to_output_time(24, "r", SEG) == 5.8`; `test_filter_uses_xfade` → `"xfade=transition=fade:duration=0.2" in ffmpeg_filter(SEG, {"r": 0})` and `"concat" not in` it; the existing `test_fps_before_trim` still passes; the CLI colour test from v1 (`-fflags +igndts`) still passes.
- [ ] **Step 2: Run** `python3 -m unittest discover -s scripts/film_capture -p 'test_*.py'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Single-segment clips are unchanged.
- [ ] **Step 4: Run** the suite. Expected: PASS.
- [ ] **Step 5: Commit** `"Film capture: crossfade the joins inside a clip"`.

### Task 4: iOS map-feature takes

**Files:**
- Modify: `ios/TacticalMapsUITests/FilmCaptureTests.swift`, `scripts/film_capture/record.py`, `scripts/film_capture/shots.json`, `scripts/film_capture/test_film_capture.py`, `scripts/film_capture/README.md`

**Interfaces:**
- Produces (Swift): tests `testFilmV2Symbols`, `testFilmV2Readout`, `testFilmV2Track`, `testFilmV2Heatmap`, `testFilmV2Sight`, `testFilmV2Rings`, `testFilmV2Drawings`. Each launches online on the default satellite basemap with the debug camera (`launch(camera:online: true)`, no PDF), after `record.py` sets the simulated user location from `shots.json` `location` so the readout shows elevation and "from me" distance, every user action through `filmTap`, and logs `mark(...)` at each result: `symbol-added`, `readout-latlon`, `readout-utm`, `track-drawn`, `heatmap-shown`, `profile-shown`, `rings-shown`, `drawings-done`. Online-result takes (`Heatmap`, `Sight`) wait up to 40 s for their result element and fail the take if it doesn't appear.
- Produces (`record.py`): `ios_location_cmd(udid, lat, lon) -> list[str]` (`xcrun simctl location <udid> set <lat>,<lon>`); `ios_route_cmd(udid, points, speed_mps) -> list[str]` (`xcrun simctl location <udid> start --speed=<s> <lat,lon> …`); `shots.json` recordings may carry `"location": [lat, lon]` and `"route": {"points": [[lat, lon], …], "speed": 1.4, "after": <s>}`, applied before / `after` s into the take; recordings `ios-v2-symbols`, `ios-v2-readout`, `ios-v2-track`, `ios-v2-heatmap`, `ios-v2-sight`, `ios-v2-rings`, `ios-v2-drawings` (all `device: ios`).
- Consumes: v1 helpers in the same file (`launch`, `menu`, `tap`, `filmTap`, `mark`, `addSymbolAtCrosshair`, `waitForMap`, `hold`).

What each take shows (builder picks exact taps; holds 1.5-2 s after each result):
- **Symbols:** before recording-relevant actions, place three APP-6 units and one Search & Rescue PLS marker off the crosshair (setup; frames before `plan-ready` mark are trimmed), mark `plan-ready`, hold 3 s on the plan, add one more unit at the crosshair (menu steps are cut in trimming), hold 3 s.
- **Readout:** use a stationary simulated location on the film device. Follow the `testFilmSatellitePan` take: wait for numeric ELEV and FROM ME, slowly pan over a slope, then hold the entire header until both values update. Next tap the header's format chip twice: MGRS → Lat/Long → UTM, holding 2 s on each.
- **Track:** start track recording, route of about 400 m along streets near the camera (`route` in `shots.json`, speed 6 m/s so it reads in ~60 s of take time; trimmed with speed-up), stop, hold on the drawn track.
- **Heatmap:** online; camera over Twin Peaks / Mount Sutro (`37.754,-122.453,14`); Layers → terrain heat map on; wait for the overlay; hold 4 s; close Layers.
- **Sight:** online; same camera, heat map on; long-press measure across the ridge as v1 `testFilmSight`; profile; hold 5 s.
- **Rings:** long-press → Range Rings Here; default distances; hold 3 s.
- **Drawings:** Line Tool phase line (3 taps), New Area (4 taps), Free Draw route (a `press(forDuration:thenDragTo:)` path); hold 3 s.

- [ ] **Step 1: Write failing Python tests** for `ios_location_cmd`, `ios_route_cmd` (exact argument lists), and that `shots.json` names a real harness test for every new recording (extend `test_shots_name_real_harness_tests`).
- [ ] **Step 2: Run** the Python suite. Expected: FAIL.
- [ ] **Step 3: Implement** the command builders, the `location`/`route` application in the iOS take flow, the `shots.json` entries, and the Swift tests.
- [ ] **Step 4: Run** the Python suite (PASS), then `DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer xcodebuild build-for-testing -project ios/TacticalMaps.xcodeproj -scheme TacticalMaps -configuration Debug -destination 'platform=iOS Simulator,id=B6A5E839-9F27-40D4-905B-11AA0119054A'` (TEST BUILD SUCCEEDED), then each new test once without `FILM_OUTPUT` (skipped).
- [ ] **Step 5: Record each take once** with `python3 scripts/film_capture/record.py --ios-udid B6A5E839-9F27-40D4-905B-11AA0119054A --only <rec>` (online takes in their own run), make a 1 fps contact sheet, and confirm the result is on screen. Retake on failure. If tools are locked, stop and report.
- [ ] **Step 6: Commit** `"Film capture v2: iOS map-feature takes"`.

### Task 4b: Callout cards (owner: borrow the parallel preview's cards)

**Files:**
- Modify: `video/website-film/src/lib/types.ts` (`ShotSpec.callouts: Callout[]`, replacing `pushIns`), `src/lib/layout.ts` (+ test), `src/lib/motion.ts` (+ test; remove `pushIn`/`pushOrigin`/`pushView` if unused), `src/components/Shot.tsx`, `TeamShot.tsx`, `Phone.tsx`
- Create: `src/components/CalloutCard.tsx`, `src/lib/callout.ts`, `src/lib/callout.test.ts`
- Reference (read, don't import): the owner's untracked `src/teaser-preview.tsx` and `public/teaser-preview/*.json` for how its cards look and are timed

**Interfaces:**
- Produces: `interface Callout { at: number; hold: number; rect: [number, number, number, number]; device?: 'ios' | 'android' }` (shot seconds; rect 0..1 of the clip's screen). `calloutStyle(frame, fps, callouts): {visible: Callout; opacity: number; translateY: number} | null` fading in/out over 12 frames. `calloutBox(layout: LayoutKind, rect, clipSize, team: boolean): {x, y, width, height, scale}`: wide places the card in the caption column under the caption (≤ 900 px wide); tall places it between caption and phone or overlapping the phone's lower third, never covering the cropped region itself; the crop keeps its aspect and is magnified at most 2.5×.
- Consumes: storyboards (Task 1), still-phone layout (Task 2).

- [ ] **Step 1: Write failing tests** in `callout.test.ts`: hidden before `at`, fully visible 12 frames after, gone 12 frames after `at + hold`; `calloutBox` keeps the crop's aspect, stays inside the frame in both layouts, magnification ≤ 2.5, and in wide never overlaps the phone rect; a storyboard test that every callout lies inside its shot and rects are within 0..1.
- [ ] **Step 2: Run** `npm test`. Expected: FAIL.
- [ ] **Step 3: Implement** the lib functions and `CalloutCard` (a rounded dark card with the cropped `OffthreadVideo`/frame of the same clip at the same time, subtle border, no glow animation); migrate `pushIns` → `callouts` in both storyboards (empty arrays are fine until Task 8).
- [ ] **Step 4: Run** `npm test && npm run typecheck`; stills of one placeholder callout in each layout. Expected: PASS; the card is readable, beside the phone, phone unchanged.
- [ ] **Step 5: Commit** `"Film v2: callout cards instead of push-ins"`.

### Task 5: iOS import takes through the real Files picker

**Files:**
- Modify: `ios/TacticalMapsUITests/FilmCaptureTests.swift`, `scripts/film_capture/record.py`, `shots.json`, `test_film_capture.py`, `README.md`

**Interfaces:**
- Produces (`record.py`): `ios_files_dir_cmd(udid) -> list[str]` (`xcrun simctl get_app_container <udid> com.apple.DocumentsApp groups`) and a step that copies the two fixtures (`USGS_SF_North.pdf`, `USGS_SF_North_paper.pdf`) into the `group.com.apple.FileProvider.LocalStorage` "File Provider Storage" folder after install, only for the film simulator; recordings `ios-v2-paper`, `ios-v2-geopdf`.
- Produces (Swift): `testFilmV2Paper`, `testFilmV2GeoPdf`; marks `picker-open`, `imported`, `point-moved`, `calibrated`, `geopdf-ready`.

- **Paper:** Menu → Add a map → PDF → Files picker → On My iPhone → `USGS_SF_North_paper.pdf`; NAD83; add the four points from `fixtures.paperPoints` via `TACMAP_DEBUG_CALIBRATION_POINT` relaunches as v1 (relaunch frames are trimmed); then **move one point**: select it, Move, nudge the map, Set here; Finish; hold on the calibrated map (fit a few metres).
- **GeoPDF:** Menu → Add a map → PDF → picker → `USGS_SF_North.pdf`; it opens georeferenced; pan so the readout updates; hold 3 s.

- [ ] **Step 1: Write failing Python tests** for `ios_files_dir_cmd` and that the seed step targets only the film simulator (a dry run names the fixture copies after `simctl install` and never for another UDID).
- [ ] **Step 2: Run** (FAIL). **Step 3: Implement.** **Step 4: Run** (PASS), build-for-testing, skip check.
- [ ] **Step 5: Record each take once** on the film simulator; contact sheet shows only On My iPhone with the two fixtures in the picker, the moved point, the calibrated map, and the instant GeoPDF.
- [ ] **Step 6: Commit** `"Film capture v2: PDF and GeoPDF imports through Files"`.

### Task 6: Team takes: create a room, live team, encryption

**Files:**
- Modify: `ios/TacticalMapsUITests/FilmCaptureTests.swift`, `android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt`, `scripts/film_capture/record.py`, `shots.json`, `test_film_capture.py`, `README.md`

**Interfaces:**
- Produces (Swift): `testFilmV2Room` (create the room from `room.private` on camera; after "Join / create" mark `code-hidden` only once the code row is off screen: scroll the sheet past it or close to the map with the Unit Sync indicator showing; hold 3 s), `testFilmV2TeamIOS` (joined as ALPHA with location sharing on; waits for BRAVO's marker, mark `peer-visible`; adds a unit at the crosshair, mark `symbol-sent`; waits for BRAVO's symbol, mark `symbol-arrived`; opens Unit Sync and scrolls to the encryption statement, mark `e2e-visible`, code row off screen; hold 4 s).
- Produces (Kotlin): `filmTeamV2Android` (joins as BRAVO with location sharing on; marks `peer-visible`, `symbol-arrived` for ALPHA's unit, adds its own Search & Rescue or APP-6 symbol at the crosshair, mark `symbol-sent`; hold). Taps logged as v1.
- **Several team members (owner): two extra REAL Android emulators**, not scripts. Create two more dedicated AVDs like `TacMap_Film_API_36` (Pixel 7, API 36 Play Store image, 4 GB, 4 cores): `TacMap_Film_API_36_B` and `TacMap_Film_API_36_C`, booted on ports 5562 and 5564 (`emulator-5562`, `emulator-5564`), `-no-snapshot -dns-server 8.8.8.8,8.8.4.4`; delete them with the other film devices when the film is final. Each gets `com.tacmap.film` (same `-PtacmapFilmCapture=true` build), the GeoPDF/fixtures it needs, `adb reverse tcp:8794`, its own `adb emu geo fix` position near the camera (one walking via repeated geo fixes), and joins the room unrecorded as CHARLIE / DELTA using the existing companion path (`filmCompanion`, `filmCallsign`, held long enough to outlast the team takes). `record.py` gains `--extra-serials S1 S2` that installs, positions and starts these companions with a head start before the recorded pair. The owner's parallel session already added `--room-guest-serial` / `capture_arrivals` for one extra emulator: generalise it rather than adding a second mechanism. Both recorded phones' maps and the Unit Sync member list show all four members (mark `team-visible` with the count).
- Produces (`record.py`): `android_geo_cmd(serial, lat, lon) -> list[str]` (`adb -s <serial> emu geo fix <lon> <lat>`, note lon first); recordings `ios-v2-room`, `ios-v2-team`, `android-v2-team` with `location` for both; `TOGETHER` gains `("android-v2-team", "ios-v2-team")`; both phones on the default online satellite layer, positions a few hundred metres apart inside the camera view; the iPhone's position walks a short `route` so BRAVO sees it move.

- [ ] **Step 1: Write failing Python tests** for `android_geo_cmd` (lon before lat), the new `TOGETHER` pair (Android first with the head start), and that the Android flow still never names `com.tacmap` except `com.tacmap.film`.
- [ ] **Step 2: Run** (FAIL). **Step 3: Implement**; OS location/notification permissions granted before recording (setup); the app's own sharing consent may appear if it reads well.
- [ ] **Step 4: Run** the Python suite (PASS), iOS build-for-testing, `cd android && ./gradlew :app:connectedDebugAndroidTest -PtacmapFilmCapture=true -Pandroid.testInstrumentationRunnerArguments.class=com.tacmap.film.FilmCaptureTest` with `ANDROID_SERIAL=emulator-5560` (all skipped).
- [ ] **Step 5: Record** with the relay running (`cd sync && npx wrangler dev --port 8794`), a fresh `--new-room`, and `--fresh-install` for Android: `--only ios-v2-room`, then `--only android-v2-team ios-v2-team`. Contact sheets: no frame after `code-hidden` / in the team takes shows the code; both markers visible; both symbols arrive.
- [ ] **Step 6: Commit** `"Film capture v2: room, live team and encryption takes"`.

### Task 7: Trim, honesty check, commit the v2 clips

**Files:**
- Modify: `scripts/film_capture/shots.json` (segments for every v2 clip)
- Create/replace: `video/website-film/public/clips/*.mp4`, `public/clips/manifest.json` (clip ids used by Task 1's storyboards: `symbols`, `room`, `team-ios`, `team-android`, `readout`, `track`, `heatmap`, `sight`, `rings`, `drawings`, `paper`, `geopdf`)

- [ ] **Step 1: Choose segments** from 1 fps contact sheets: each clip starts at/after its setup mark, menus cut to the step that leads to the result, long waits sped up; team clips cut from one wall-clock span after both `peer-visible` marks with `team-android` `alignWith: "team-ios"`; `room` starts at `code-hidden` or ends before the code is typed (the code never appears).
- [ ] **Step 2: Trim** `python3 scripts/film_capture/trim.py --raw ios/build/film-captures/raw --out video/website-film/public/clips --app-version "<iOS ver (build)>, <Android ver (build)>"`.
- [ ] **Step 3: Honesty check every clip** (2 fps contact sheets + a scrub around each join): no join code, no trial row, no home screen/splash/relaunch/banner, online clips show a connection, the result of each chapter is visible, the picker shows only the fixtures. Fix by re-choosing segments.
- [ ] **Step 4: Run** `cd video/website-film && npm test` (manifest test passes with the real manifest). Expected: PASS.
- [ ] **Step 5: Commit** clips, manifest, `shots.json`: `"Film v2: real clips"`.

### Task 8: Timing, push-ins, music, render, watch-through; draft to the owner

**Files:**
- Modify: `video/website-film/src/data/storyboard-full.json`, `storyboard-teaser.json` (beats, push-ins), `public/music/LICENCE.md` and a new full-demo excerpt in `public/music/` (the teaser keeps its excerpt or a re-cut one), `src/Film.tsx` (music per cut)

- [ ] **Step 1: Set beats** so each chapter holds its result long enough to read (≥ 2 s on the result) and the full demo lands in 120-150 s, teaser in 30-45 s.
- [ ] **Step 2: Callout cards** (Task 4b) only where text or a small result is unreadable at 1x: the readout (elevation and distance from me), the format chip, the encryption statement (whole statement in the card), the member list, the calibration fit, the range-ring labels. No push-ins on the phone screen.
- [ ] **Step 3: Music.** Full demo: an excerpt of "One Cool Minute" covering the full length plus 2 s, cut on a phrase boundary (phrases start at 0, 16, 32, 48 s… of the original), fading out under the end card; record the excerpt range and command in `LICENCE.md`. Teaser: keeps a short excerpt.
- [ ] **Step 4: Render and verify** `npm test && npm run render -- --footage=real --cut=both && npm run verify -- --release`. Expected: PASS; full files ≤ 24,000,000 bytes, teaser ≤ 12,000,000.
- [ ] **Step 5: Watch-through.** Extract a 2 fps contact sheet of each render and check by eye that the phone is at identical pixels through every chapter (moves only at the team chapter's edges and the end card), every chapter reaches its result, every caption is fully readable, no frame breaks the honesty rules. Report what you checked.
- [ ] **Step 6: Commit** storyboard, music and code: `"Film v2: timing, push-ins, soundtrack"`. The controller sends the renders to the owner and folds in notes.

### Task 9: Website: teaser in `#film`, full demo under it

**Files:**
- Modify: `site/public/index.html`, `site/public/de.html`, `site/test/film.test.mjs`, `site/src/security-policy.mjs` (only if an inline style changes)
- Create: `site/public/assets/video/teaser-{wide,tall}.{mp4,webm}`, `teaser-wide-poster.jpg`, `demo-{wide,tall}.{mp4,webm}`, `demo-wide-poster.jpg`
- Delete: `site/public/assets/video/film-*`

**Interfaces:**
- Consumes: Task 8's `out/` files, `captions/en.json`, both storyboards (for aria-label order).

- [ ] **Step 1: Write failing tests** in `film.test.mjs`: both pages have `id="film"` before `id="compare"`; the teaser `<video>` has `autoplay muted loop playsinline controls preload="metadata"`; the demo `<video>` has `controls playsinline preload="none"` and no `autoplay`, `muted` or `loop`; sources in order tall webm, tall mp4, wide webm, wide mp4 with `media="(max-width: 700px)"` on the tall ones only, for both videos; `index.html` uses `assets/video/` and `de.html` `/assets/video/`; teaser files ≤ 12,000,000 bytes and demo files ≤ 24,000,000; the teaser `aria-label` contains every teaser caption and the demo `aria-label` every full-demo caption, in storyboard order; the 4:5 phone rule applies to both videos; no `film-` file remains referenced.
- [ ] **Step 2: Run** `npm run test:site`. Expected: FAIL.
- [ ] **Step 3: Implement.** Under the teaser, a short heading "Watch the full demo (m:ss)" / German "Die ganze Demo ansehen (m:ss)" (duration from the render) above the demo video; German `aria-label`s in the "du" form as v1. Copy the files from `video/website-film/out/`.
- [ ] **Step 4: Run** `npm run test:site` (PASS, including en/de parity and CSP); Playwright at 1440×900 and 390×844: teaser `currentSrc` is the wide/tall teaser, demo shows its poster and loads nothing until played (no demo request in the network log before play).
- [ ] **Step 5: Commit** `"Site: film v2 teaser and full demo"`.
