# Handover: website film (continue on the Mac)

Written 28 November 2026 by the cloud session that built Tasks 1–10. Pick up
from here in a local Claude Code session on the Mac.

## Where things are

- **Branch:** `claude/vibrant-ritchie-9mwfqp`. **PR:** #70 (open). Pull before starting.
- **Spec (binding):** `docs/superpowers/specs/2026-11-28-website-film-design.md`
- **Plan:** `docs/superpowers/plans/2026-11-28-website-film.md`
- **Film project:** `video/website-film/` (Remotion 4.0.547). `npm install`, then
  `npm run placeholders && npm test` (47 tests pass).
- **Capture tooling:** `scripts/film_capture/`. Runbook: `scripts/film_capture/README.md`.
  Tests: `python3 -m unittest discover -s scripts/film_capture -p 'test_*.py'` (96 pass).
- **iOS harness:** `ios/TacticalMapsUITests/FilmCaptureTests.swift`.
  **Android harness:** `android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt`.
- The cloud session's progress ledger lived in the git-ignored `.superpowers/`, so it won't
  be on the Mac. Everything from it that matters is in this file.

## Done (each task reviewed, then pushed)

| Task | What | Commits |
|---|---|---|
| 1 | Remotion project, types, `buildTimeline` | `d3d8d80..5086553` |
| 2 | Placeholder clips, FilmWide/FilmTall compositions | `..5895ead` |
| 3 | Stage, phone frame drawn in code, glow, `phonePose` | `..32cf76d` |
| 4 | Letter-by-letter captions (exit finishes before the cut) | `..9438739` |
| 5 | Push-ins, tap circles, hidden-cut kicks | `..a33a1e5` |
| 6 | Team shot (iPhone + Android), end card, loop seam | `..f0c1a87` |
| 7 | Render, encode, verify (release gate, luma checks) | `..bc3bad1` |
| 8 | `trim.py` + `shots.json` (bounds and probed-duration checks) | `..c5cb13d` |
| 9 | iOS harness, `record.py`, `strip_georef.py`, runbook (cloud part) | `..1bb2cc6` |
| 10 | Android harness, airplane mode, `com.tacmap.film` app id (cloud part) | `..8584cd6` |
| 9b | Dedicated **TacMap Film** simulator (owner's decision) | `..3d8aa96` |

Draft 1 (placeholder footage, both shapes, 48 s, ~7 MB each) was sent to the owner
for notes on motion, pacing and type. **No notes received yet.**

## Decisions already made (don't reopen)

- **Real TacMap screens only.** Speed-ups and trims inside a shot are allowed; nothing the
  app didn't produce may appear. No join code readable in any frame; no trial notice in any
  frame (cut menu openings in trimming).
- **Opener:** real airplane mode on the Android emulator. Online half (team, account,
  line of sight) shows a connection in the status bar.
- **iOS takes run only on a dedicated simulator named `TacMap Film`,** erased at the start
  of every session, which gives a genuine fresh trial. The owner's own simulator is never
  used. `record.py` refuses any other simulator and only ever erases `TacMap Film`.
- **Android takes run only as `com.tacmap.film`** (`-PtacmapFilmCapture=true`). The owner's
  `com.tacmap` is never installed over or uninstalled. The Gradle build refuses film-harness
  runs without the property, and the test checks its own package.
  **Never point plain `connectedDebugAndroidTest` at FilmCaptureTest.**
- **Same map on both phones in the team shot** (both import the GeoPDF at the same camera).
- **German page:** same English film, German `aria-label`.
- **Music:** the owner picks a track that's free for commercial use. Record its licence in
  `video/website-film/public/music/LICENCE.md`.
- Shot 7 caption is "No account. No server to set up." (Unit Sync uses a relay).

## Remaining work, in order

### 1. Verify the iOS harness (plan Task 9, Step 6; adjusted for the TacMap Film simulator)

1. `cd ios && xcodegen generate` and build the UI test target. iOS CI has already
   compiled `FilmCaptureTests.swift` successfully.
2. Create the film simulator once:
   `python3 scripts/film_capture/record.py --setup-film-simulator --device-type <largest iPhone id> --runtime <installed iOS runtime id> --dry-run`,
   then without `--dry-run`. Note the UDID it prints.
3. Skip check: run `-only-testing:TacticalMapsUITests/FilmCaptureTests/testFilmNight`
   without `TEST_RUNNER_FILM_OUTPUT`. It should report as skipped.
4. Fixtures go in `ios/build/film-captures/fixtures/` (README §5: `scripts/fetch_samples.sh`
   plus `strip_georef.py`). The paper shot's four printed UTM intersections need their page
   coordinates and MGRS values found and written into `shots.json` `fixtures.paperPoints`.
5. `python3 scripts/film_capture/record.py --ios-udid <film UDID> --only ios-night` should
   pass, with `ios-night.mp4`, `.rec.json` and `.taps.json` (one tap on the night button)
   in `ios/build/film-captures/raw/`.
6. Confirm record.py sees `simctl io recordVideo`'s "Recording started" line (or it exits
   after 30 s and prints what it saw). Confirm `--codec=h264` is accepted and
   `TEST_RUNNER_FILM_*` reaches the runner.
7. Trial: on the freshly erased simulator, the menu should show a trial countdown, not the
   free-viewer banner. `--only ios-symbols` checks this. If tools are still locked,
   **stop and ask the owner. Never patch the gate.**
8. Watch each take once. Check:
   - the line-tool taps land on the map;
   - the Twin Peaks line shows a red blocked section;
   - the account take ends on the members list with the code row scrolled away;
   - the calibration crosshair sits on each printed intersection.

### 2. Verify the Android harness (plan Task 10, Step 5)

1. `adb -s <serial> shell cmd connectivity airplane-mode` prints a state (the command exists).
2. Safety check: run plain `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.tacmap.film.FilmCaptureTest`
   **without** the property once. It must be refused before any install, and
   `adb shell pm list packages com.tacmap` must still list the owner's app.
3. Skip check: the same command **with** `-PtacmapFilmCapture=true` gives BUILD SUCCESSFUL
   with both tests skipped, and `com.tacmap` is untouched.
4. `record.py --android-serial <serial> --fresh-install --only android-signal` (dry-run first).
   Expected results:
   - `OK (1 test)`, and `android-signal.rec.json` has `airplaneWall` and `clockDelta`;
   - the airplane icon appears mid-hold while the GeoPDF stays sharp;
   - if record.py suggests a different `airplaneAt`, set it and retake;
   - afterwards, `settings get global airplane_mode_on` prints 0.
5. If the GeoPDF doesn't render on Android, the 3.0 store captures needed a
   renderer-compatible copy (`scripts/store_capture/README.md` step 2).
6. Team smoke test: start the relay (`cd sync && npx wrangler dev --port 8794`), then run
   `record.py --new-room`, then
   `record.py --ios-udid <film UDID> --android-serial <serial> --only ios-team android-team ios-account`.
   Expected results:
   - `android-team.taps.json` has `room-closed` then `symbol-arrived`;
   - the symbol arrives mid-screen on the same map;
   - the account take lists BRAVO.

### 3. Plan Task 11: record, trim, commit the clips

Follow the plan's Task 11. Then:
- Run the honesty check on every clip (Task 11 Step 4).
- Check that tap circles line up (`tapOffset`).
- `cd video/website-film && npm test && npm run render -- --footage=real && npm run verify -- --release`.
- Commit the clips, `manifest.json`, `shots.json`, and the `Root.tsx` default footage switched to `'real'`.

### 4. Plan Tasks 12–14

- **12:** set push-ins on the real footage, render draft 2, and send it to the owner. Expect
  2–3 rounds of notes.
- **13:** the owner's music track, its tempo and `offsetSeconds`, and `LICENCE.md`.
- **14:** the new `#film` section on `index.html` and `de.html` (reusing `.feature-video`, so
  no CSP hash change), plus `site/test/film.test.mjs` and the six output files.

### 5. Finish

- Run a whole-branch review on the most capable model, covering the deferred notes below.
- Update the PR #70 description to cover the whole build.
- Make sure CI is green on Android, iOS and Site.

## Things to know

- **Flaky iOS unit test:** `MBTilesOffMainOpenTests.testACalibrationReturnToAPackWhoseFileWentShowsTheUnavailablePlaceholder`
  failed once and passed on re-run. Its `waitFor` doesn't check for a timeout. This is unrelated
  to this PR and worth a separate fix.
- **Render time** is about 1 s per frame per layout (about 27 min for both on a 4-core box).
  It will be faster on the Mac.
- **Deferred minor review notes worth a look in the final review:**
  - **record.py:** recorder cleanup on failure paths; it doesn't remove `adb reverse`;
    `AirplaneCue.off()` ignores disable failures; an iOS skip is counted as a pass (a missing
    taps.json should fail); `screenrecord` has a 180 s limit; it's about 800 lines.
  - **Android harness:** `ARRIVAL_HOLD_MS` of 4 s is tight (consider 8–10 s).
  - **Failure messages** include `app.debugDescription`, which can print the join code into
    ignored logs.
  - **Film code:**
    - `TeamShot` ignores `pushIns`;
    - `fps` is hard-coded in `Shot.tsx`;
    - the glow is faint on dark UI, and its colour steps at turns (tune in Task 12);
    - zooming about the rect centre clips rects near the screen edge (the MGRS readout is near the top);
    - `verify` passes an empty clips map, and its ffprobe errors throw instead of printing a FAIL line.
