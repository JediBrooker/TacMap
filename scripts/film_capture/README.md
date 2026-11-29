# Film capture runbook

Raw footage for the website film (`video/website-film/`) is recorded on the
owner's Mac: iOS takes on a dedicated `TacMap Film` simulator, Android takes on a
dedicated `TacMap_Film_API_36` emulator. Then `trim.py` cuts them into the committed clips.

| File | Role |
|---|---|
| `shots.json` | recordings (device, harness test), clip segments, paper points |
| `record.py` | records each take: recorder on, harness test, recorder off, `<rec>.rec.json` |
| `strip_georef.py` | makes the metadata-free copy of the GeoPDF for the paper shot |
| `trim.py` | cuts raw takes into `video/website-film/public/clips/` plus `manifest.json` |
| `ios/TacticalMapsUITests/FilmCaptureTests.swift` | iOS harness, one test per take |
| `android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt` | Android harness: `filmSignal`, `filmTeamAndroid`, `filmTeamV2Android` |

Everything in this runbook stays in the ignored `ios/build/film-captures/`:
raw takes, fixtures and the room code. Never commit any
of it. Run commands from the repository root. Add `--dry-run` to any
`record.py` command to see exactly what it would run.

Needs on the Mac: Xcode, `xcodegen`, `ffmpeg`/`ffprobe`, `rsync`, Python 3 with
`pypdf`, Node (for the relay), and the Android SDK (`adb`) for Android takes.

## 1. Devices

The owner's own simulators are never used for takes. iOS takes run on a
separate simulator named `TacMap Film`, erased at the start of every session;
Android takes run on a dedicated AVD, `TacMap_Film_API_36` (Pixel 7, 1080x2400, API 36 Play
Store image), booted on port 5560 so its serial is `emulator-5560`. Create it once:

```sh
avdmanager create avd -n TacMap_Film_API_36 -d pixel_7 \
  -k "system-images;android-36;google_apis_playstore;arm64-v8a"
emulator -avd TacMap_Film_API_36 -port 5560 -no-snapshot -dns-server 8.8.8.8,8.8.4.4 &
```

The team takes (`ios-room-arrivals`, and `android-v2-team`/`ios-v2-team`) need two more
film emulators for CHARLIE and DELTA, made the same way with 4 GB and 4 cores (2 GB
ones ANR'd in v1), on ports 5562 and 5564:

```sh
for n in TacMap_Film_API_36_B TacMap_Film_API_36_C; do
  avdmanager create avd -n $n -d pixel_7 -k "system-images;android-36;google_apis_playstore;arm64-v8a"
  sed -i '' -e 's/^hw.ramSize=.*/hw.ramSize=4096/' -e 's/^hw.cpu.ncore=.*/hw.cpu.ncore=4/' ~/.android/avd/$n.avd/config.ini
done
unsetopt BG_NICE  # see "v2 room and team takes": niced, App Napped emulators were far too slow
emulator -avd TacMap_Film_API_36_B -port 5562 -no-window -no-snapshot -no-boot-anim -dns-server 8.8.8.8,8.8.4.4 &
emulator -avd TacMap_Film_API_36_C -port 5564 -no-window -no-snapshot -no-boot-anim -dns-server 8.8.8.8,8.8.4.4 &
```

`record.py` checks each `--extra-serials` emulator's AVD name before it touches it.
Delete all the film devices once the film is done (`xcrun simctl delete <UDID>`,
`avdmanager delete avd -n TacMap_Film_API_36`, `_B`, `_C`).

`record.py` builds with Xcode's default DerivedData and asks
`xcodebuild -showBuildSettings` where the app is, so nothing is built inside the repo.
Export `DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer` first if
`xcode-select` points at the Command Line Tools.

1. Pick the largest current iPhone device type and an installed iOS runtime:

   ```sh
   xcrun simctl list devicetypes | grep iPhone
   xcrun simctl list runtimes
   ```

2. Create it once (prints its UDID; reuses it if it already exists). Try
   `--dry-run` first:

   ```sh
   python3 scripts/film_capture/record.py --setup-film-simulator \
     --device-type com.apple.CoreSimulator.SimDeviceType.<largest iPhone> \
     --runtime com.apple.CoreSimulator.SimRuntime.iOS-<version>
   ```

3. Language English, portrait.

```sh
UDID=<the UDID printed above>
SERIAL=emulator-5560
```

Every iOS session runs `simctl shutdown`, `erase`, `boot`, then installs the
app, so each starts from a genuinely fresh device and the app gets a real new
free trial. `record.py` refuses (non-zero exit, nothing erased) unless `$UDID`
is the simulator named `TacMap Film`, so erase can never reach another one.

## 2. Nothing to back up

There is no backup or restore step. The film simulator holds no owner data
(it is erased every session), and Android takes run a separate app,
`com.tacmap.film` (step 3), and never install over, uninstall or run the
owner's real app. `record.py` has no flag that touches the owner's data.

## 3. Fresh install for the real trial

Tools sit behind the one-time unlock. The takes use a fresh install's real free
trial: no faked purchase, no patched gate. Each iOS session erases the film
simulator and installs the app, so the trial and Keychain are new too.

Read this before the first fresh install:

- **iOS:** because the film simulator is erased (Keychain included), the trial
  always starts fresh. If a take still fails with "Tools are locked", stop and
  ask the owner. Don't patch the gate.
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
  in `shots.json` (the symbols, rescue and team takes open the menu; the sight take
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

Only the imported-map takes need map fixtures. On Android, `android-signal` uses the GeoPDF. Both team phones select Satellite (Esri). The recorder places the dedicated Android emulator at the team camera before joining.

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
   retake needs a new session, which erases the simulator (or delete the map in Layers and Labels).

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

**No join code in any log either.** XCUITest prints every query (predicate
included) and every `typeText` into the xcodebuild log, so the iOS harness
never puts the code in either: the code row is found by the start of its label
(`label BEGINSWITH "Unit room code"`), and the code goes into the join field
from the film sim's pasteboard. For the room takes `record.py` runs
`xcrun simctl pbcopy $UDID` with the code on stdin once the recorders are up
(shown as `< (room code)`), and empties it again after the tests; the harness
pastes (edit menu Paste, then a long press, then cmd-V) and checks the field
holds the code without printing either value. After every group `record.py`
scrubs anything shaped like a join code out of the take logs in `raw/` and fails
the run if it had to. To scrub older logs by hand, and to check:

```sh
python3 scripts/film_capture/record.py --scrub-logs
python3 -m unittest discover -s scripts/film_capture -p 'test_*.py' -k take_logs
```

Each `ios-team` take adds a symbol at the same point. Before a retake, delete
the last take's symbol on the iPhone (or start a new session: every run erases the simulator), or the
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

iOS taps are logged just before XCUITest synthesises them, and the touch lands
later, so `record.py` moves every iOS tap `IOS_TAP_LATENCY` (0.2 s) later when
the take finishes and notes it in `rec.json` as `tapLatency`. Marks aren't
moved: the harness logs them once the result is already on screen. How it was
measured (2026-11-29, the seven `ios-v2-*` takes): decode each raw take at
30 fps (`fps=30` *before* any seek or select), and for each tap made on a still
screen find the first frame that changes. 83 taps, reaction 0.13-0.41 s after the
logged time, median 0.22 s, the same in every take. After the shift the
median is 0.09 s, which is the app's own one or two frames. The video clock itself is right:
every take's last mark is followed by the test's final hold, then the home
screen, at the expected time. A "3-4 s offset" seen while checking those takes
was a contact-sheet bug, not the recording: `simctl` writes sparse VFR (no frames during a
still hold, e.g. a 7 s gap), and `-ss` after `-i` or `select` on raw
timestamps returns the *next* written frame, which can be seconds later.
Normalise to CFR first (`-vf fps=30,select=...`), as `trim.py` does.

`screenrecord` only starts writing frames a moment after it's launched, so an
Android video's t=0 is later than its `startWall`. `startLag` in `shots.json`
(seconds, default 0) says how much later; `trim.py` adds it to `startWall` for
the taps and for `alignWith`, so `team-android` lines up with `team-ios`. The
2026-11-28 takes use 0.6: in `android-team` every tap's first on-screen
reaction shows 0.36-0.58 s *before* its logged host time, which can only
happen if the video started at least that much after `startWall`.

`trim.py` reads raw takes with `-fflags +igndts`. `simctl` writes junk dts,
and a single duplicate pts is enough for ffmpeg to time a whole take by those
dts instead (the 2026-11-28 `ios-team` came out up to 16 s off its taps).

So every iOS take now gets swapped for a CFR 30 fps copy timed by those pts
right after it's recorded: simctl's file is kept as `<rec>.orig.mp4`, and
`rec.json` gets `dtsLag` (how far its dts trailed its pts) and `timebase`.
Video time doesn't move (pts was already the pipeline's clock, and it's the one
that matches the taps), but now plain ffmpeg, QuickTime and anything else read
the same times as `trim.py` and the marks. Measured 2026-11-29: `ios-v2-team`'s
dts trailed by 4.10 s, and read without `+igndts` the whole take showed 4.07 s
early (BRAVO's PLS at 126.10 instead of 130.17, the home screen at 163.00
instead of 167.07), which is the "marks 3-3.5 s behind the video" a review
saw. Read by pts its 12 taps react a median 0.08 s after their logged time.
Takes from before this need the copy made offline (no devices):

```sh
python3 scripts/film_capture/record.py --normalise-ios ios-v2-team ios-v2-rings
```

`ios-team` and `android-team` record at the same time. The Android test starts
first, 20 s ahead of the iOS test: it selects satellite imagery, joins as BRAVO and
closes the sheet, then waits up to 90 s for the iPhone's symbol to appear
mid-screen (both cameras centre on the iPhone's crosshair point) and holds
4 s. Android takes stay under the 180 s recorder limit. For `ios-account` the
Android team test runs unrecorded (`filmCompanion`), 20 s ahead of the iPhone:
it joins and stays 150 s, so the room lists a member. If it fails with
"Join / create" missing, the film app is still in an old room: rerun with
`--fresh-install`.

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
# iOS: erase the film simulator, install, then the iOS-only takes
python3 scripts/film_capture/record.py --ios-udid $UDID --dry-run \
  --only ios-offline ios-paper ios-symbols ios-rescue ios-night
python3 scripts/film_capture/record.py --ios-udid $UDID \
  --only ios-offline ios-paper ios-symbols ios-rescue ios-night
# Satellite footage: the normal layer picker also handles a previously selected PDF.
# The pan take starts with a fixed location and holds on changed ELEV and FROM ME readings.
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-satellite-pan ios-sight
# the takes that need both phones (record.py installs the separate com.tacmap.film app)
python3 scripts/film_capture/record.py --ios-udid $UDID --android-serial $SERIAL \
  --only android-signal ios-team android-team ios-account
# Android retakes from a clean film app (touches neither the iPhone nor com.tacmap)
python3 scripts/film_capture/record.py --android-serial $SERIAL --fresh-install --only android-signal
# retakes
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-night
```

### v2 map-feature takes (iOS)

`ios-v2-symbols`, `-readout`, `-track`, `-heatmap`, `-sight`, `-rings` and
`-drawings` all run on the online satellite basemap. Before each take
`record.py` grants location and sets the shots.json `location` with
`simctl location set`, so the header shows FROM ME and a live ELEV. A take with
a `route` (`ios-v2-track`) also gets `simctl location start --speed=<s> <lat,lon> …`
`after` seconds past startWall; the test waits for the walk to finish, so a late
start only means a longer wait that gets trimmed. Each take marks its result
(`plan-ready`/`symbol-added`, `readout-latlon`/`readout-utm`, `track-drawn`,
`heatmap-shown`, `profile-shown`, `rings-shown`, `drawings-done`); everything
before the first mark is setup.

What a session leaves behind carries into the next take (symbols, drawings,
rings, the heat map switch), so order matters. Each run erases the simulator, so
rings go first in a fresh session, before any drawings or symbols exist. The
1.5 km ring also reaches the symbols/drawings camera, so those two get their own
session:

```sh
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-v2-rings ios-v2-readout ios-v2-track
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-v2-symbols ios-v2-drawings
# live Open-Meteo results, own run; a take fails if its result isn't there in 40 s, retake once
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-v2-heatmap ios-v2-sight
```

Rings and track retakes (2026-11-29, second pass): the rings take is at zoom 14 now,
so the 1.5 km ring fills the width of the portrait frame and the blue dashed rings read
clearly on satellite (the first take at 13.5 was thin and pale, with earlier drawings at
the top of the frame). It still has to run first in a fresh session, before any drawings
or symbols exist. The range labels on the rings are small, so don't rely on them.

The app draws the recorded track as a live trail now (magenta with a white and black
halo, from PR #74). It shows while the Drawings layer is on, which is the default on a
fresh install, and stays on the map after Stop. `ios-v2-track` shows it growing along the
walk, with the REC pill counting points; the whole ~400 m route fits the zoom 16 frame.

The heat map has no accessibility element: the test compares
screenshots and waits for the map to get much more colourful.

### v2 import takes (iOS)

`ios-v2-paper` and `ios-v2-geopdf` are the only takes that show imported maps
(offline basemap, no simulated fix). Both import through the app's real "Add a
map" row and the system Files picker. After the erase and install, `record.py`
asks `simctl get_app_container $UDID com.apple.DocumentsApp groups` for Files'
`group.com.apple.FileProvider.LocalStorage` folder and copies both fixtures into
its `File Provider Storage`, which Files shows as On My iPhone. It refuses a
folder that isn't under the film simulator's own `Devices/<UDID>/`, and only
does this when one of these two takes is in the run. The first time on a fresh
simulator the picker opens on an empty Recent tab ("No Recent"); the test taps
Browse straight away (and On My iPhone if Browse isn't already showing it), so
Recent never has anything in it on camera. Later opens remember On My iPhone.
`record.py` also marks the keyboard's first-run tip ("Speed up your typing by
sliding your finger...") as seen with `simctl spawn defaults write`, right after
install in every iOS session, so it doesn't cover the paper take's first entry.
Marks:
`picker-open` (On My iPhone with the two fixtures), then `imported`,
`move-start`, `point-moved`, `calibrated` for the paper take and `geopdf-ready`,
`geopdf-panned` for the GeoPDF. The menu's top row is the trial notice: cut
everything before `picker-open`.

The paper take picks `USGS_SF_North_paper` and the calibration opens. The four
points then go in as in `ios-paper`, one `TACMAP_DEBUG_CALIBRATION_POINT`
relaunch each (cut them). A relaunch before the first point loses the
calibration (there's no draft until a point is in), so the first relaunch also
hands the same file to the debug import hook: it's a duplicate, so the app just
reopens the entry the picker made and the datum gets picked then. Point 4 goes
in about 30 m off its crossing (3 and 2.2 PDF points), so the fit reads
RMS 7.9 m. Then a relaunch centres on the real crossing at zoom 17 (18 is soft:
the sheet's raster is upscaled) and the test reads its MGRS off the header,
selects point 4 in Points (the map flies to it), taps Move, makes one slow drag
of the map onto the crossing and taps Set here. The drag is 12 pt longer than
the distance, which is what the pan recogniser eats before the map moves
(measured on the first take: 67 pt moved it 55 pt). Only if it still lands more
than 1.5 m off does one small straight touch-up follow, never an out-and-back
pair. The fit then reads a few tenths of a metre (RMS 0.3 m on 2026-11-29). It fails
unless the fit then reads RMS 8 m or better. Finish asks about the points'
spread (four points 4 km apart on a bigger sheet, as in `ios-paper`) and gets
"Finish anyway"; a poor-fit warning there fails the take.

Run the two in separate sessions, so the GeoPDF lands on an empty map rather than
on the paper copy that was just calibrated (same sheet, you couldn't tell):

```sh
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-v2-paper
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-v2-geopdf
```

Every iOS run erases the film simulator first, so a retake with `--only` also
starts from a fresh app (earlier takes' data is gone). `--fresh-install` now
only matters on Android (it reinstalls `com.tacmap.film`). Without `--only` it records every take for the devices
given. Raw files land in
`ios/build/film-captures/raw/`, with each test's log beside them
(`<rec>.xcodebuild.log`, `<rec>.instrument.log`). A failed test is reported at
the end; its files are kept for a look but it needs a retake.

Then choose segments and trim (see `trim.py`). After a single retake, cut just
that clip and keep the rest of `manifest.json` as it is:

```sh
python3 scripts/film_capture/trim.py --app-version "<iOS and Android versions>" --only rescue
```

### v2 room and team takes

Online satellite basemap, a simulated fix for every phone, the local relay up
and a fresh room (`--new-room`). Two runs, because every iOS run erases the
film simulator:

```sh
python3 scripts/film_capture/record.py --new-room
python3 scripts/film_capture/record.py --ios-udid $UDID --only ios-v2-room
python3 scripts/film_capture/record.py --ios-udid $UDID --android-serial emulator-5560 \
  --extra-serials emulator-5562 emulator-5564 --fresh-install --only android-v2-team ios-v2-team
```

`ios-v2-room` (ch 2): Unit Sync, the empty join form (`sheet-open`), the room
name, then the code is typed (`code-shown`), Join / create, Enable & Join (the
app's own sharing consent), Connected, callsign ALPHA (`joined`). It then
scrolls the sheet until the code row is off the top (`code-hidden`), closes
to the map and holds on the blue Unit Sync indicator (`room-live`). Nothing
between `code-shown` and `code-hidden` may be used: cut from the name being
typed straight to the scrolled sheet or the map.

The team pair (ch 3a-3c) runs four real app installs. `record.py` first puts
CHARLIE and DELTA (the `companions` of `android-v2-team` in shots.json) on the
two `--extra-serials` emulators: `adb emu geo fix` at each one's spot, then
`filmTeamAndroid` with `filmCompanion` and `filmCallsign`, unrecorded, which
joins and holds 10 min. Unrecorded, they skip the satellite imagery (the AVDs
draw it in software, so that's CPU back for the recorded phones). They get a 90 s
head start, then DELTA starts walking (a geo fix a second along its `walk`,
there and back), BRAVO's and CHARLIE's fixes get re-sent every 3 s so a late
listener still hears them, and the two recorders start; BRAVO's test gets the
usual 20 s head start on the iPhone's, and the iPhone walks its `route` from
`after` s. `android-v2-team` records for up to 420 s (`screenrecordLimit`:
API 36's `screenrecord` isn't capped at 180 s), and `filmTeamV2Android` keeps
itself under 410 s. When the pair is done the companions are force-stopped
(given up on after 30 s). `--fresh-install` reinstalls `com.tacmap.film` on all
three emulators, and every install is followed by
`cmd package compile -m speed -f com.tacmap.film` so a first launch isn't
JIT-only. With markers moving the map never really goes idle, so the team
tests cut UiAutomator's idle wait to 0.5 s. Those two went in while the
emulators were starved (below); they're cheap, so they stayed.

**Use a fresh room for every team retake** (`--new-room` first). The relay
keeps a room's symbols, so a retake in the same room starts with the last
take's symbols already on the map and the arrival can't be seen (or detected).
`ios-v2-room` doesn't care which room it gets.

**Start the emulators at normal priority, headless.** zsh runs `&` jobs at
nice 5 (`BG_NICE`), and a windowed emulator in the background gets App Napped
on top of that (it showed as PRI 4): MainActivity took 85-100 s to draw and
the takes timed out. `unsetopt BG_NICE` (or start them from a terminal tab)
and `-no-window` brought it down to under a second:

```sh
unsetopt BG_NICE
emulator -avd TacMap_Film_API_36 -port 5560 -no-window -no-snapshot -no-boot-anim \
  -dns-server 8.8.8.8,8.8.4.4 -crash-report-mode never -no-metrics &
```

Check with `ps -o pid,pri,ni -p $(pgrep -d, -f qemu-system)`: NI should be 0.
Run `record.py` the same way, and check `uptime` first: on 2026-11-29 another
project's parallel UI tests (load ~900) starved the emulators until one
crashed and the others stopped answering `adb shell`.

The two cameras differ on purpose: the iPhone's `teamV2Camera` and Android's
`TEAM_V2_CAMERA` are ~380 m apart at zoom 15 and each phone adds its symbol at
its own crosshair, so the two symbols don't land on top of each other. Marks:

- iPhone: `code-hidden` (joined, sheet closed), `peer-visible` (BRAVO's marker),
  `team-visible` `{count: 4, where: map}` (BRAVO, CHARLIE, DELTA markers plus
  its own dot), `symbol-sent` (a unit from the map's pin-plus button, no menu),
  `symbol-arrived` (BRAVO's Point Last Seen, found by a pixel change at
  `bravoSpot`, worked out from BRAVO's own marker), `code-shown` (logged just
  before the menu opens to reopen Unit Sync),
  `team-visible` `{count: 4, where: members}` (code scrolled away, three rows
  under "Relay-reported sessions (3)"), `e2e-visible` (the whole encryption
  statement on screen, code row gone), then a 4 s hold.
- Android: `code-hidden`, `peer-visible` (ALPHA), `team-visible` (map),
  `symbol-arrived` (ALPHA's unit), `symbol-sent` (a Search & Rescue Point Last
  Seen from the pin-plus button), and, if there's time left in its 410 s,
  `code-shown` (before the menu) then `team-visible` `{where: members}`. Then
  it stays in the room up to 30 s more, so the iPhone's list still reads (3)
  through its E2E hold. Nothing between a `code-shown` and the next
  `code-hidden`/`team-visible` may be used, and the menu frames before it carry
  the trial row anyway.

The Android symbol editor's last row (Cancel / Place) sits under the gesture
bar on the API 36 AVD, only its top ~20 px showing, so the harness presses that
strip when the Place node has no visible bounds.

## 10. Clean up

The film simulator's status bar was already cleared after the takes, and no
owner data was touched, so there is nothing to put back.
Stop the relay and delete `ios/build/film-captures/room.private`. On the
emulator, remove the film app and the relay forward (airplane mode is already
off):

```sh
adb -s $SERIAL uninstall com.tacmap.film.test
adb -s $SERIAL uninstall com.tacmap.film
adb -s $SERIAL reverse --remove tcp:8794
```

Do the same on `emulator-5562` and `emulator-5564` after the team takes, and
shut those two down (`adb -s emulator-5562 emu kill`).

### Film three teammates joining

ALPHA opens a fresh room on the film iPhone. Run the normal film app on three
dedicated AVDs, `TacMap_Film_API_36` (BRAVO), `TacMap_Film_API_36_B` (CHARLIE)
and `TacMap_Film_API_36_C` (DELTA), with the local relay running.

```sh
python3 scripts/film_capture/record.py --only ios-room-arrivals \
  --ios-udid "$FILM_UDID" --android-serial emulator-5560 --extra-serials emulator-5562 emulator-5564
```

Each guest joins after the previous callsigns appear on the iPhone. The last hold
shows three other sessions, with BRAVO, CHARLIE and DELTA visible together.
