# Film capture runbook

Raw footage for the website film (`video/website-film/`) is recorded on the
owner's Mac: iOS takes on the existing iPhone simulator, Android takes on the
existing emulator. Then `trim.py` cuts them into the committed clips.

| File | Role |
|---|---|
| `shots.json` | recordings (device, harness test), clip segments, paper points |
| `record.py` | records each take: recorder on, harness test, recorder off, `<rec>.rec.json` |
| `strip_georef.py` | makes the metadata-free copy of the GeoPDF for the paper shot |
| `trim.py` | cuts raw takes into `video/website-film/public/clips/` plus `manifest.json` |
| `ios/TacticalMapsUITests/FilmCaptureTests.swift` | iOS harness, one test per take |
| `android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt` | Android harness: `filmSignal`, `filmTeamAndroid` |

Everything in this runbook stays in the ignored `ios/build/film-captures/`:
raw takes, fixtures, the room code and the app-data backups. Never commit any
of it. Run commands from the repository root. Add `--dry-run` to any
`record.py` command to see exactly what it would run.

Needs on the Mac: Xcode, `xcodegen`, `ffmpeg`/`ffprobe`, `rsync`, Python 3 with
`pypdf`, Node (for the relay), and the Android SDK (`adb`) for Android takes.

## 1. Devices

Use the existing devices. Create, clone or erase none.

- iOS: the pinned simulator in `ios/.tacmap-simulator-udid` (see
  `ios/scripts/install_simulator.sh`). Language English, portrait.
- Android: `emulator-5560` (see `docs/DEBUG_HOOKS.md`).

```sh
UDID=$(cat ios/.tacmap-simulator-udid)
SERIAL=emulator-5560
```

## 2. Back up first

```sh
python3 scripts/film_capture/record.py --ios-udid $UDID --backup
```

- iOS: a copy of the app's data container in `ios/build/film-captures/backup/ios-data/`.
- Android needs no backup. The takes run a separate app, `com.tacmap.film`
  (step 3), and never install over, uninstall or run the owner's
  `com.tacmap`. To back it up anyway, add `--android-serial $SERIAL`:
  `run-as com.tacmap tar` of `files shared_prefs databases no_backup` in
  `ios/build/film-captures/backup/android-data.tar` (only works if that
  install is a debuggable build).

Each backup is written to a `.partial` name and moved into place only once it
checks out: rsync exited 0 and copied something; for Android, `adb shell -T`
exited 0 and the tar lists at least one entry on the Mac. (`-T` uses adb's
shell protocol, so device errors can't end up inside the tar.) A failed attempt
stops the run with nothing changed. An existing backup is never overwritten, so
a second run can't replace the owner's data with film data. An existing backup
that doesn't check out stops the run too. `--restore` renames it afterwards, so
the next session takes a new one.

## 3. Fresh install for the real trial

Tools sit behind the one-time unlock. The takes use a fresh install's real free
trial: no faked purchase, no patched gate. `--fresh-install` (step 9) builds,
backs up the iOS data if there is no backup yet, uninstalls and installs.

Read this before the first fresh install:

- **iOS keeps the trial start in the Keychain, which survives uninstall.** If
  TacMap was first launched on this simulator more than 3 days ago, a fresh
  install does **not** restart the trial (`ios/project.yml` notes the
  simulator's trial is usually lapsed). The harness checks: if the menu shows
  the free-viewer banner, the take fails with "Tools are locked". Then stop
  and ask the owner. Don't patch the gate. Resetting the simulator's Keychain
  would also delete TacMap's data key, so the backed-up data could no longer be
  read; that is the owner's call.
- **Android takes run their own app, `com.tacmap.film`.** `record.py` builds
  with `-PtacmapFilmCapture=true`, which gives the debug build the
  `applicationIdSuffix` `.film` (`android/app/build.gradle.kts`; default and
  CI builds are unchanged). Android deletes an app's Keystore key on
  uninstall, so uninstalling the owner's `com.tacmap` would lose its encrypted
  mission data for good; `--fresh-install` uninstalls only `com.tacmap.film`.
  The Android trial clock is local and restarts on reinstall, so when the
  film app's 3 days are up (the take fails with "Tools are locked"), record
  again with `--fresh-install`. The 3.0 store captures did the same with
  `com.tacmap.capture`.
- **The trial notice:** while the trial runs, the menu sheet shows the trial
  countdown at its top. No frame of it may reach a clip: cut every menu opening
  in `shots.json` (the symbols and team takes open the menu; the sight take
  uses the long-press menu instead).

## 4. Status bar

`record.py` sets the iOS status bar before the takes and clears it afterwards:

```sh
xcrun simctl status_bar $UDID override --time 9:41 --batteryState charged --batteryLevel 100
```

Only time and battery: the network icons stay real, so the online takes show a
connection. Android keeps its real status bar (no demo mode); the harness
turns night mode off before each take, since night mode hides the bars.
Nothing may cut the Mac's own network while it is attached over Remote Control.

### Airplane mode (`android-signal`)

The opener's loss of signal is real: `record.py` runs
`adb shell cmd connectivity airplane-mode enable` on the emulator at
`airplaneAt` seconds after the take's `startWall` (`shots.json`), and
`… disable` once the recorder has stopped, also when the take fails. Only the
emulator's radios change, never the Mac's network.

`filmSignal` marks `map-ready` (GeoPDF drawn and settled) and `hold-end` 12 s
later. Airplane mode should come on with at least 2 s of map before it and 4 s
after. `record.py` checks this after the take and prints a warning with a
better `airplaneAt` (map-ready + 4 s) if not; set it in `shots.json` and
retake. The default 20 s is a guess (map-ready about 16 s in); the first
take's check gives the real value. The time the switch went out is kept in
`android-signal.rec.json` as `airplaneWall`.

## 5. Fixtures

```sh
scripts/fetch_samples.sh
mkdir -p ios/build/film-captures/fixtures
cp samples/USGS_SF_North.pdf ios/build/film-captures/fixtures/USGS_SF_North.pdf
python3 scripts/film_capture/strip_georef.py samples/USGS_SF_North.pdf \
  ios/build/film-captures/fixtures/USGS_SF_North_paper.pdf
```

The paper copy has no `/VP`, `/LGIDict` or `/Measure`, so TacMap opens it in
manual calibration. Its layers and drawing are unchanged.

For Android takes `record.py` copies the GeoPDF into the film app's own files
(`run-as com.tacmap.film … cat > files/film-fixtures/USGS_SF_North.pdf`; the
app can't read `/data/local/tmp`). Both Android takes import it with the debug
hook. In the team take that keeps the camera put: with a sheet active, a GPS
fix off the sheet (the emulator's default location) doesn't recentre the map.
`ios-team` imports the same GeoPDF with the same camera, so both phones show
one map and the iPhone's symbol lands in the middle of the Android screen.
A re-import of the same file shows a short duplicate notice, so record the
opener after a `--fresh-install` when you can.

## 6. Paper points

The paper take adds four of the map's printed UTM grid intersections (US Topo
prints the 1000 m NAD83 UTM zone 10 grid) and their MGRS. Choose four spread
over the map body, roughly a rectangle a few km across.

1. Render the page at 72 dpi, so one pixel is one PDF point:
   `pdftoppm -r 72 -png -f 1 -l 1 ios/build/film-captures/fixtures/USGS_SF_North_paper.pdf /tmp/paper`.
2. For each intersection read the pixel `(px, py)` and the printed easting and
   northing labels. Page coordinates are PDF user space, origin bottom left:
   `x = px + cropLeft`, `y = cropTop - py` (CropBox, from `pypdf`; the page has
   no `/Rotate`).
3. MGRS for this quad is `10SEG eeeee nnnnn`: the last five digits of easting
   and northing (E 548000, N 4180000 is `10SEG 48000 80000`).
4. Put them in `shots.json`:
   ```json
   "fixtures": { "paperPoints": [ { "page": [676.742, 487.37], "mgrs": "10SEG 48000 80000" }, … ] }
   ```
   `record.py` refuses `ios-paper` until all four are filled in.
5. Confirm in the app: run the `ios-paper` take and check in the recording that
   the crosshair sits on each intersection before it is added, and that the fit
   panel's error is a few metres. A finished take calibrates the map, so a
   retake needs `--fresh-install` (or delete the map in Layers and Labels).

## 7. Relay and room

```sh
cd sync && npx wrangler dev --port 8794       # keep it running, in its own terminal
python3 scripts/film_capture/record.py --new-room
```

`--new-room` writes a fresh code to `ios/build/film-captures/room.private`
(mode 600). Never use a production room, print the code or commit the file.
The iOS app reaches the relay through `-opsec.relayURL ws://127.0.0.1:8794`;
the Android harness sets the same URL, and `record.py` runs
`adb -s $SERIAL reverse tcp:8794 tcp:8794` before the Android room takes.

**No join code may be readable in any clip.** The code is on screen while it is
typed and at the top of the Unit Sync sheet, on both phones. The takes log
wall-clock marks in `<rec>.taps.json` (`room-closed` in `ios-team` and
`android-team`, `members` in `ios-account`); choose segments after them. The
`team-android` clip is cut from the same wall-clock span as `team-ios`, so
that span must start after both phones' `room-closed`. `android-team` also
marks `symbol-arrived`.

Each `ios-team` take adds a symbol at the same point. Before a retake, delete
the last take's symbol on the iPhone (or start from `--fresh-install`), or the
new one lands on top of it and its arrival can't be seen.

## 8. What a take does

For each recording `record.py`:

1. starts the recorder (`simctl io recordVideo`; Android
   `screenrecord --time-limit 180`, the longest older Android accepts),
2. runs the harness test (`xcodebuild test-without-building` with
   `TEST_RUNNER_FILM_OUTPUT`, `TEST_RUNNER_FILM_RECORDING` and the fixture
   paths; Android `am instrument` with `filmOutput`, `filmRecording`,
   `filmGeoPdf` and, for the room, `teamCode`),
3. stops the recorder with SIGINT and waits for it to write the file (Android:
   `pkill -INT screenrecord` on the device, then pull),
4. writes `<rec>.rec.json` `{"startWall", "device", "size"}`.

`startWall` is host time: iOS when `simctl` prints "Recording started", Android
when `screenrecord` is launched. The iOS harness writes `<rec>.taps.json` with
host-clock taps. Android taps are logged on the device clock and moved to the
host clock with the delta from `adb shell date +%s%N` (kept in `rec.json` as
`clockDelta`). Use `tapOffset` in `shots.json` for any remaining lag.

`ios-team` and `android-team` record at the same time. The Android test starts
first, 20 s ahead of the iOS test: it imports the GeoPDF, joins as BRAVO and
closes the sheet, then waits up to 90 s for the iPhone's symbol to appear
mid-screen (both cameras centre on the iPhone's crosshair point) and holds
4 s. Android takes stay under the 180 s recorder limit. For `ios-account` the
Android team test runs unrecorded (`filmCompanion`): it joins and stays 45 s,
so the room lists a member.

The iOS takes skip unless `FILM_OUTPUT` is set, and the Android ones unless
`filmOutput` is set, so CI never runs them.

To run the Android harness through Gradle (for example, to check that it
skips), always add `-PtacmapFilmCapture=true`. `connectedDebugAndroidTest`
installs the debug app and uninstalls it after the run, and without the
property that app is the owner's `com.tacmap`. `android/app/build.gradle.kts`
refuses a run that names the `com.tacmap.film` package or passes `filmOutput`
without the property, and the harness fails unless it runs in `com.tacmap.film`.

```sh
cd android && ./gradlew :app:connectedDebugAndroidTest -PtacmapFilmCapture=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.tacmap.film.FilmCaptureTest
```

## 9. Record

```sh
# iOS: fresh install (backs up first if there is no backup), then the iOS-only takes
python3 scripts/film_capture/record.py --ios-udid $UDID --fresh-install --dry-run \
  --only ios-offline ios-paper ios-symbols ios-night ios-sight
python3 scripts/film_capture/record.py --ios-udid $UDID --fresh-install \
  --only ios-offline ios-paper ios-symbols ios-night ios-sight
# the takes that need both phones (record.py installs the separate com.tacmap.film app)
python3 scripts/film_capture/record.py --ios-udid $UDID --android-serial $SERIAL \
  --only android-signal ios-team android-team ios-account
# Android retakes from a clean film app (touches neither the iPhone nor com.tacmap)
python3 scripts/film_capture/record.py --android-serial $SERIAL --fresh-install --only android-signal
# retakes
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-night ios-sight
```

`--fresh-install` applies to every device given (on Android, only to
`com.tacmap.film`). Without `--only` it records every take for the devices
given. Raw files land in
`ios/build/film-captures/raw/`, with each test's log beside them
(`<rec>.xcodebuild.log`, `<rec>.instrument.log`). A failed test is reported at
the end; its files are kept for a look but it needs a retake.

Then choose segments and trim (see `trim.py`).

## 10. Restore

```sh
python3 scripts/film_capture/record.py --ios-udid $UDID --restore
```

It checks every backup first and refuses, touching nothing, if one doesn't
check out. Then it copies the backup back over the app's data and renames the
backup to `*.restored-<time>`. The iOS copy leaves out the container's own
`.com.apple.mobile_container_manager.metadata.plist`, which names the current
container. The iOS status bar was already cleared after the takes.
Add `--android-serial $SERIAL` only if you made an Android backup in step 2.
Stop the relay and delete `ios/build/film-captures/room.private`. On the
emulator, remove the film app and the relay forward (airplane mode is already
off):

```sh
adb -s $SERIAL uninstall com.tacmap.film.test
adb -s $SERIAL uninstall com.tacmap.film
adb -s $SERIAL reverse --remove tcp:8794
```
