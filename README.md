# TacMap

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![iOS](https://img.shields.io/badge/iOS-16.3%2B-blue.svg)](#)
[![Swift](https://img.shields.io/badge/Swift-5.9-orange.svg)](#)
[![Android](https://img.shields.io/badge/Android-API%2026%2B-green.svg)](#)
[![iOS Build](https://github.com/JediBrooker/TacMap/actions/workflows/ios.yml/badge.svg)](https://github.com/JediBrooker/TacMap/actions/workflows/ios.yml)
[![Android Build](https://github.com/JediBrooker/TacMap/actions/workflows/android.yml/badge.svg)](https://github.com/JediBrooker/TacMap/actions/workflows/android.yml)

Offline-first field navigation with live MGRS, APP-6 symbology,
GeoPDF/calibrated-PDF basemaps, drawing overlays round-tripped as GeoJSON, and
fiduciary calibration for any PDF that lacks proper georeferencing. iOS (SwiftUI
+ custom raster renderer) and Android (Kotlin + Compose + custom raster renderer)
ship from one repository.

> The app's **display name is TacMap**. The Xcode project, Gradle modules,
> bundle id (`com.tacticalmaps.app`) and Android application id (`com.tacmap`) keep the
> original **TacticalMaps** name for continuity, so the build commands below
> still reference `TacticalMaps`.

<p align="center">
  <img src="docs/screenshots/01-main-symbols.png" width="260" alt="APP-6 unit symbols & tactical task graphics over satellite">
  &nbsp;
  <img src="docs/screenshots/02-pdf-basemap.png" width="260" alt="USGS US Topo PDF rendered as basemap">
  &nbsp;
  <img src="docs/screenshots/06-drawing-mode.png" width="260" alt="Drawing a multi-segment line, with undo / redo">
</p>

<details>
<summary>More screenshots</summary>

<p align="center">
  <img src="docs/screenshots/03-hamburger-menu.png" width="260" alt="Hamburger menu">
  &nbsp;
  <img src="docs/screenshots/05-drawings-panel.png" width="260" alt="Drawing tools — line / area / point">
  &nbsp;
  <img src="docs/screenshots/07-layers.png" width="260" alt="Layers &amp; Labels sheet">
</p>

<p align="center">
  <img src="docs/screenshots/08-search.png" width="260" alt="Search sheet">
  &nbsp;
  <img src="docs/screenshots/04-about-credits.png" width="260" alt="About & Credits">
</p>

</details>

The middle screenshot is the **USGS San Francisco North** 1:24,000 US Topo
quadrangle (public domain) rendered live over the satellite. Run
`scripts/fetch_samples.sh` to drop the same PDF into `samples/` for testing.

---

## What it does today

### Live navigation HUD

- **Live MGRS** in a tactical-green monospace at the top, spaced as
  `56HLH 13225 37516`. The header, copy action and pin always use the
  crosshair. **Centre on My Location** moves the map to a recent GPS fix.
  Moving afterwards leaves the crosshair in place and updates the distance.
- **WGS84 lat/lon** at the crosshair, plus **elevation** (metres above sea
  level) from Open-Meteo's Copernicus DEM (GLO-90, ≈90 m global resolution, so narrow peaks read low). Online
  lookups are off on a fresh install, can be enabled independently, and the
  request is debounced while panning.
- **North-reference compass** in degrees or NATO mils (6400 per circle), clearly
  labelled for true, magnetic, or grid north. The N marker stays clear of the
  readout while pointing to the selected reference. In **North Up**, one tap
  first resets a rotated map and a second tap enables **Heading Up**; tapping
  again returns to North Up.
- **Centre-pivot rotation** — the custom renderers spin the map in place around
  the screen centre on both platforms. Heading Up instead follows the phone's
  compass automatically as you turn.
- **Keep screen on** — an opt-in switch under **Settings, Privacy & OPSEC →
  Display** stops the screen dimming and the device locking automatically
  while TacMap is open, for a map on a mount or table. It is off by default;
  lock the device yourself before leaving it unattended.

### Symbology, drawing & waypoints

- **APP-6(C) military symbols** — compose a unit symbol from affiliation
  (Friend / Hostile / Neutral / Unknown), echelon (Team → Division) and
  function (Infantry, Armour, Artillery, Engineer, Recce, …), with an HQ flag.
  Frame shape, fill colour and echelon marks follow the standard.
- **Tactical task graphics** — the point-symbol mission-task / control-measure
  set (Block, Breach, Ambush, Attack-by-Fire, Axis of Advance, Screen, Seize,
  Form-Up Point, Landing Zone, …). Each supports **rotation**, independent
  **width / height** scaling, and a **colour** — Black (default), Blue
  (Friendly), Red (Hostile), Green (Neutral) or Yellow (Unknown).
- **Generic markers** with a name, notes and elevation.
- **Custom symbol packs** (2.0.2+) — import a TacMap JSON pack of PNG artwork,
  search pack/category/symbol names offline, and place previews on your own
  layers. Search ignores case and accents and supports multiple words. Packs
  persist in encrypted storage; placed markers retain their original colours
  and proportions and carry their artwork through GeoJSON and Unit Sync, so
  compatible recipients do not need the whole pack. See the
  [import guide](docs/SYMBOL_PACK_GUIDE.md),
  [German guide](docs/de/SYMBOL_PACK_GUIDE.md), and
  [pack format and converter](docs/CUSTOM_SYMBOL_PACKS.md). A ready-to-import
  [German emergency services pack](site/public/downloads/German-Emergency-Services.symbols.json)
  contains 894 symbols.
- **Draw polylines, polygons, points and free-hand** — tap successive points
  or drag to sketch, undo the last vertex, finish to commit. In-progress
  shapes render dashed; finished shapes carry an editable stroke colour,
  width and dash style.
- **Range rings** — the target button on a selected symbol adds up to 10
  concentric rings at a chosen spacing in metres or kilometres. Each ring is a
  true WGS84 geodesic circle, saved as a dashed line drawing on the symbol's
  layer in its affiliation colour, so rings sync, export, hide and undo (as one
  step) like any drawing. They stay centred on the symbol when it moves.
- **Long-press menu** — hold a finger still on an empty spot of the map for a
  second to place a symbol there, start a measurement from it, add range rings
  around it, see its sun and moon times, or copy its coordinate (cleared from
  the clipboard after two minutes). Dragging never opens it. Placing symbols
  and rings is hidden while graphics are locked.
- **Night mode** — the moon button on the map turns the whole display red,
  including menus, sheets and dialogs, and dims it to protect night vision.
  Brightness is adjustable in **Settings → Display**; the status bar is hidden
  while it is on. On iOS, system alerts and drop-down pickers are drawn by iOS
  outside the app and cannot be recoloured; they show white text instead of
  blue.
- **Guided tour** — on first launch a short tour dims the map and points at
  each control in turn (crosshair, grid reference, +, the long-press menu,
  the menu, labels, night mode, compass and lock), with Back, Next and Skip.
  **☰ → About & Credits → Replay Tour** (or Settings) runs it again.
- **Sortable symbol list** — **☰ → Symbology** sorts by newest first, name
  (numbers in numeric order), distance from the crosshair, or grouped by
  affiliation or layer. The choice is remembered.
- **Layers & labels** — drawings and symbols share one layer model, so toggling
  a layer hides both at once. Per-feature labels are off by default and toggled
  from **☰ → Layers and Labels**.
- **Lock graphics** prevents accidental on-map changes. You can still copy
  coordinates, browse symbols and fly to a point. Unlock to drop pins, add or
  edit graphics, or use the map's undo and redo buttons. Unit Sync stays live.
- **Undo / redo** for every placement, edit and delete — the system
  `UndoManager` on iOS (shake-to-undo + ⌘Z) and a snapshot stack on Android,
  both surfaced as on-map buttons.
- **Import & export GeoJSON** following the [Mapbox simplestyle-spec]
  (stroke / stroke-width / fill / fill-opacity / marker-color / marker-symbol
  with [Maki icon] names). Round-trips through **geojson.io, GitHub gists,
  Mapbox, Felt, Leaflet, QGIS, ArcGIS, Google Earth**.
  The GeoJSON preview starts with **Visible layers** and notes off. **All
  layers** includes hidden and unassigned objects. **Include notes** adds the
  note and description fields. The preview freezes the selection when you open
  it. Reopen it to include later edits.
- **Export KML or KMZ** for Google Earth, ATAK and GIS tools. Layers become
  folders (hidden layers export hidden), drawings keep their colours and
  widths, and each symbol carries its MGRS grid. **KMZ with Symbols** also
  bundles each symbol's map image, so APP-6 units, task graphics, markers and
  custom symbols appear as they do in TacMap.

[Mapbox simplestyle-spec]: https://github.com/mapbox/simplestyle-spec
[Maki icon]: https://github.com/mapbox/maki

### Measurement & route recording

- **Measure distance, bearing and area** — tap successive map points to see
  total distance, the latest segment's bearing in degrees or NATO mils, and
  enclosed area for three or more points. Measurements follow the short path
  across the date line. Undo vertices or close the tool to clear the measurement.
- **Elevation profile & line of sight** — the terrain button on the Measure bar
  or on a selected line plots the ground along it (lowest, highest, climb and
  descent), with a draggable height readout. For two points it checks line of
  sight from an observer height to a target height, allowing for earth
  curvature and refraction, marks where the view is blocked and greys out dead
  ground. Heights come from Open-Meteo's Copernicus DEM, so it needs online
  lookups.
- **Background route recording** saves accepted fixes to an encrypted local
  log. Stop recording and start another outing to keep both tracks. Open
  **☰ → Saved Tracks** to see the date, duration, distance, point count, and
  recording or recovery status. Choose a track to export it as GPX or confirm
  its removal. If recovery fails, retry before discarding anything. Treat
  exported GPX files as sensitive, since they contain locations and times.
- **Export All Mission Objects** includes hidden layers and notes for waypoints,
  symbols, and drawings, regardless of the separate GeoJSON preview settings.

### Weather, sun & moon

- **Weather & UAV safety** — with online lookups enabled, current wind, gusts,
  visibility and temperature for the map centre come from one timestamped
  Open-Meteo reading. The advisory checks weather limits and severe conditions.
  Missing readings and readings older than 30 minutes cannot give a positive rating.
- **Sun & moon times** in the same sheet, today or tomorrow, for the map
  centre: nautical and civil dawn (BMNT/BMCT), sunrise, sunset, civil and
  nautical dusk (EECT/EENT), moonrise, moonset and moon illumination. They are
  calculated entirely on the device, work offline, and use the device's time
  zone. Checked against PyEphem: within 30 seconds for the sun and a few
  minutes for the moon.

### Before going offline

- On a blank map, tap **Add offline map** to pick a local file or **Online map
  settings** to review network options. Dismiss the suggestion with the close
  button. The map menu still offers **Add a map**.
- Pan to your destination and open **☰ → Offline readiness** to check the
  crosshair against the selected offline map’s bounds, see the age and accuracy
  of the last GPS fix, review free space and recording status, and check online
  map, lookup, and Unit Sync settings. Tap a row to open its controls. This
  check uses local information. Maps can have gaps, so inspect the route and
  zoom levels you need with the network off.
- Tap the coordinate to copy it or hold it to drop a pin. The coordinate
  format and grid-magnetic angle buttons change the format and units separately.

### GeoPDF basemap

- Import any **GeoPDF** through the system document picker. The private app copy
  replaces the online basemap and stays anchored to its true geographic bounds
  when you pan / zoom / rotate.
- **LGIDict parser** handles the OGC GeoPDF format used by ADF, AUSLIG, USGS,
  and most government topo PDFs:
  - Multi-entry LGIDicts (picks the one with `/Description (Layers)`)
  - PDF-string-encoded reals (e.g. `(135.83)` instead of `135.83`)
  - Projections: **LL** (geographic), **UT** (UTM), **TC** (Transverse
    Mercator routed through UTM when the central meridian matches a zone)
- **Adobe Geospatial fallback** for newer PDFs that use `/VP/Measure` +
  `/GPTS` instead of LGIDict.
- **Fiduciary calibration UI** for any PDF without proper metadata — tap
  3 known features on the PDF, enter their MGRS, and `AffineFitter` solves
  a least-squares affine to re-derive bounds. Shows RMS residual in metres
  to help you judge whether the fit is suitable for the task. Select WGS84,
  GDA94 or GDA2020 as the sheet datum; calibration shifts fiduciaries to WGS84.

### Offline raster basemap (MBTiles)

- Sideload a **`.mbtiles`** raster pyramid (e.g. `gdal_translate` +
`gdal2tiles.py` of any GeoPDF / raster) and the app serves it through a tile
overlay with **no network** — the real offline-field path. Import via
**☰ → Import Offline Tiles**; the bounds metadata frames the camera, and the
Layers sheet lets you unload it. iOS + Android.

### Search

- **Waypoints and drawings** by name, notes, type, or layer, ranked locally and
  deterministically.
- **Place name / address** — enable Online lookups and tap **Search online places**
  to send a place query to Apple on iOS or the platform geocoder on Android.
  Typing alone stays local. Online lookups are off on a fresh install.
- **Copied coordinates** — paste the header's UTM or latitude/longitude text
  directly into Search to find the point offline.
- **Full MGRS** — type `56HLH 13225 37516`, jump straight there.
- **Partial grid** — type just **4 / 6 / 8 / 10 figures** (e.g. `1885`) and
  we resolve against your current GZD + 100km square prefix, then drop
  you at the centre of the implied square (1 km / 100 m / 10 m / 1 m
  precision respectively).
- Crash-safe: regex pre-validates MGRS shape before calling NGA's parser
  (which used to `fatalError` on partial input).
- Privacy-safe: coordinate-shaped input (including malformed or out-of-range
  text) is handled on-device and never forwarded to a place provider.

### Language & regional formatting

- **English, Deutsch or Device language** can be selected under
  **Settings, Privacy & OPSEC → Language** on both platforms. The saved choice
  updates app labels immediately without restarting the map or recording.
- App-owned controls, messages and measurement/date displays follow the selected
  language and regional formatting. User-created names, notes, pack labels,
  coordinates and shared data keep their original values. Device language falls
  back to English; no online translation service is used.
- Contributors can update the shared catalogue and generate both platforms'
  resources using the [localisation workflow](localization/README.md).

### Unit Sync & TacMap Chat

- **End-to-end encrypted Unit Sync** shares presence, symbols, drawings, and
  other mission objects between current iOS and Android devices in the same v3
  room. The relay routes ciphertext but still sees the metadata documented in
  the threat model.
- **TacMap Chat** sends encrypted text or reports either to the entire room or
  to one selected live unit, with a direct map shortcut and unread indicator.
  Chat v1 is live-only: **Routed** means relay-accepted, not delivered or read.
- **Stable presence** uses signed sessions, bounded reconnect backoff,
  implausible-GPS rejection, retained last-known markers, and explicit leave
  handling so transient relay loss does not make units teleport or vanish.
- **Optional screen-off presence** is separately off by default on both
  platforms and uses a visible system location indicator/foreground-service
  notification at the selected best-effort cadence.

---

## Release history

What's new in each store release, newest first. Add an entry here every time a
version ships. The full store notes for the release being prepared live in
`docs/store/localizations/*.json`, and shipped ones, English and German, in
[`docs/store/RELEASE_NOTES.md`](docs/store/RELEASE_NOTES.md).

### 3.3.0 (build 88), December 2026
- The MGRS grid has bolder lines and larger numbers, with eastings and northings on both sides and at the top and bottom of the map.
- A 100 m grid appears when you zoom in, on by default, with its own switch in Layers. The 1 km grid does not depend on it.
- When the nearest 1 km lines are off the screen, small markers on the crosshair lines give their number, direction and distance.
- Tapping the elevation in the header switches between metres and feet, and the choice is kept.
- The header is shorter, and the distance from you to the crosshair sits on its bottom line.

### 3.2.0 (build 87), December 2026
- Saved Tracks keeps every recording with its date, duration, distance and point count, exports each as GPX, and lists a recording that was cut short as Recovered. The route is drawn on the map as a live trail.
- Offline readiness in the map menu checks the crosshair against the offline map's bounds, the last GPS fix, free storage, recording status and online settings. A blank map offers Add offline map.
- Search keeps typing on the device: a place name is sent only on Search online places, coordinate-shaped text never is, and a UTM coordinate with an ambiguous S lists both readings.
- The GeoJSON preview starts with visible layers and no notes, with All layers and Include notes as choices.
- Unit Sync uses a separate signing key for each v3 room joined for the first time on a device and a random first session number for it; existing rooms keep their key.
- Android posts an alert when a recording could not start or stopped on its own while the app was off screen.
- Weather gives no positive rating from missing readings or readings older than 30 minutes, Lock graphics blocks pin drops, edits, undo and redo, and measuring follows the short path across the date line.

### 3.1.4 (build 85), November 2026
- A Compass units setting in Settings, Privacy & OPSEC shows bearings in mils (6400, the default) or degrees (360°). One setting drives the compass chip, the measure tool bearing and the grid-magnetic angle; tapping the angle in the header flips it, and an earlier degrees choice on that angle carries over.

### 3.1.3 (build 84, Android only), November 2026
- The first-run tour waits until the location prompt has been answered and closes on a tap outside its card, after a Galaxy S24 report of unresponsive Next and Skip buttons that no emulator (including Android 17) reproduces.

### 3.1.2 (build 83), November 2026
- Add a map is the first row of the menu and accepts GeoPDF, PDF or MBTiles in one picker; the Import / Export row for sheets now says GeoPDF or PDF map.
- A tappable format chip in the map header switches MGRS / USNG, latitude / longitude and UTM; the setting says Latitude / Longitude instead of WGS84.
- The quick add-symbol button is a map pin with a plus, so it no longer reads as add map.
- About & Credits carries the NSW Spatial Services attribution for the NSW topographic series.

### 3.1.1 (build 82, Android only), November 2026
- Fixes the launch crash in Android 3.1.0: R8's optimised MapScreen was rejected by ART's verifier on every device. MapScreen now reads the full-version flag through a State holder. iOS is unaffected.

### 3.1.0 (build 81), November 2026
- Free viewer: opening GeoPDF, PDF and MBTiles maps and seeing your position on them no longer needs the unlock and has no time limit. The app never hard-locks after the trial any more.
- The three-day trial still covers every tool. After it, the one-time unlock keeps symbols, drawings, measure, elevation and line of sight, weather, track recording, GPX/KML/GeoJSON import and export, TacMap Chat, Unit Sync and the Esri basemaps. OpenTopoMap and Search stay free.
- Locked tools show a lock glyph in the menu and open the unlock screen; anything made during the trial stays visible, read-only.
- Store listings, the website and the publisher page now say "free to view" instead of "pay once".

### 3.0.7 (build 80), November 2026
- Elevation text corrected: the terrain model behind elevation, profiles and line of sight is Copernicus GLO-90 at about 90 m, not 30 m, and narrow peaks can read low. No behaviour change.

### 3.0.6 (build 79), November 2026
- Asks once for a store rating after a couple of real wins (map import, offline bake, mission export) on three separate days; never asks again. Local state only, no analytics.
- Website: guides for GeoPDF on iPhone, MGRS on Android and offline maps for hunting, a TacticMap comparison and a page for map publishers.

### 3.0.5 (build 78), October 2026
- About now notes that TacMap is made in Australia, with the flag; the website footers say so too.

### 3.0.4 (build 77), October 2026
- Sturdier MBTiles reading: every index key is checked too, so more packs built to use too much memory are refused; a few valid packs that were refused over a table or index name now open.
- A saved map library that is missing (no recovery copy) is reported as missing instead of mentioning a copy that doesn't exist.
- Android: when the library goes missing while TacMap runs and maps from an earlier version are still there, the alert says Retry brings their names and calibrations back; choosing the saved pack in Layers while it is still loading no longer shows its notice twice.
- iOS: leftovers from an interrupted import are cleaned up instead of bringing up the recovered-library notice.

### 3.0.3 (build 76), October 2026 (iOS in App Review)
- MBTiles: TacMap tells you when a pack can't be opened and keeps the map blank instead of loading an online map in its place; more packs built to use too much memory are refused.
- Android: an MBTiles import interrupted by leaving the app carries on; the map library recovers in more cases; Unit Sync reconnects no longer delete an object a teammate has just edited.
- iOS: App Review turned 3.0.2 down (guideline 2.3.10, the description named Android), so iOS goes from 3.0.0 to 3.0.3 and gets the 3.0.1 and 3.0.2 iOS fixes with it. New for iOS: deleting a map in Layers before it opened no longer leaves the map blank, imports and offline tiles that finish while locked are saved after unlock, maps are no longer listed twice after an interrupted library recovery, and the keyboard and VoiceOver come back after the privacy screen.

### 3.0.2 (build 75), October 2026
- Sturdier MBTiles reading: a damaged or crafted pack can no longer make TacMap close at every launch (it is held back at the next start), and large packs open in the background.
- Android: Google Play's Open button no longer opens a second map screen; if storage runs out while updating from 2.x, map names and calibrations are kept.
- iOS: with mission data protected by Face ID or the passcode, work that finishes after you leave the app no longer asks for Face ID or stops Unit Sync. The iOS 3.0.2 build also carried the 3.0.1 iOS fixes (it never shipped, see 3.0.3): App Lock and the privacy screen over open panels, sturdier PDF reading, MBTiles packs that store their tiles as a view, and Undo no longer overwriting a teammate's newer change.
- Older-style Unit Sync rooms (2: codes): on Android, changes to objects you create reach teammates on TacMap 2 for Android again; on iOS, objects no longer disappear when a teammate on iPhone still uses TacMap 2; both explain mixed versions.

### 3.0.1 (build 74), October 2026 (Google Play only)
- Opening TacMap from the Unit Sync notification could remove a recently imported map. Fixed.
- Fixed rare cases where updating from 2.x could hide or remove imported maps.
- MBTiles packs made with MapTiler or TileMill open again.
- Unit Sync no longer stops on a malformed record; relay hardening.

### 3.0.0 (build 73), October 2026
- GeoPDFs placed in the sheet's own projection and datum, so the MGRS grid sits on the printed grid; USGS US Topo sheets import again.
- Calibrate a plain PDF (including a scan or photo of a paper map saved as PDF) from grid references (MGRS, UTM or lat/long) with per-point accuracy; move, edit, undo and resume points.
- Imported maps stay sharp at every zoom, can be saved as offline tiles, and you can keep several maps to switch between.
- MGRS grid labels match their lines, 10/100 km lines follow the projection curve, tidy at zone edges.
- Elevation profile and line of sight (dead ground greyed out), red night mode, KML/KMZ export with symbol images.
- Long-press point menu, guided tour, range rings that follow their symbol.
- Unit Sync steadier on poor connections, faster reconnects, lighter on battery; undo no longer reverts a teammate's edits.
- Unlock price raised to US$9.99.

### 2.1.0, September 2026
- Range rings (up to 10) around any symbol; they sync, export and undo like drawings.
- Offline sun and moon: twilight (BMNT/EENT, BMCT/EECT), rise/set times and moon illumination.
- Sort the symbol list by newest, name, distance, affiliation or layer.
- Optional Keep screen on.

### 2.0.2, September 2026
- Import custom symbol packs; better German translations.

### 2.0.1, September 2026
- German translation.

### 2.0.0, August 2026
- TacMap Chat: E2E encrypted text and reports to the room or one live unit.
- Heading Up map rotation, clearer north reference and mils.
- More reliable Unit Sync: faster reconnects, implausible-GPS rejection, optional screen-off presence.
- Safer offline maps: stronger PDF/GeoPDF/MBTiles validation and fail-atomic imports.
- Lots of Android lifecycle, recording and persistence fixes plus iOS hardening.

### 1.2.4, August 2026
- Enter MGRS manually to move a unit; callsign, parent unit and reinforced/reduced labels on units.

### 1.2.3, August 2026
- Better first-time setup and location permission guidance; online lookups on by default with OPSEC toggles.
- Redesigned symbol editor, Move to Crosshair, better drawing styles and layers.
- Offline search for MGRS, lat/long and mission objects; more reliable imports, exports, recording and Unit Sync.

### 1.2.2, July 2026
- Bug fixes and small updates.

### 1.2.1, July 2026
- Big security hardening: encrypted local data, optional device-auth key protection, replay/tamper defences for Unit Sync, safer file imports, stricter network defaults.

### 1.2.0, July 2026
- Live presence: see your team on the map with callsign, affiliation and heading, E2E encrypted.
- Export All to a single GeoJSON; sync conflict alerts; authenticated sync relay; better data durability.

### 1.1.0, June 2026
- Unit Sync (E2E encrypted shared map), GPX recording with REC indicator.
- Weather and UAV flight-safety, basemap selector with terrain heatmap.
- UTM alongside MGRS, live elevation, KML/KMZ import, GeoPDF to offline tiles, optional PIN lock.

### 1.0.4, June 2026
- Fixed a trial-reset bug; promo codes redeemable from the unlock screen.

### 1.0, May 2026
- First release.

## Repository layout

```
.
├── ios/                            SwiftUI app, XcodeGen-driven
│   ├── project.yml                 → .xcodeproj generation
│   ├── TacticalMaps/               app source
│   └── Vendor/mgrs-ios/            vendored fork with a 4-line Snyder UTM patch
├── android/                        Kotlin + Compose, Gradle
├── sync/                           encrypted Unit Sync / Chat relay and tests
├── localization/                   shared English/German catalogue and generators
├── site/                           bilingual website, downloads and site tests
├── docs/                           architecture, security, user and release guides
│   ├── CUSTOM_SYMBOL_PACKS.md      symbol-pack format and conversion instructions
│   ├── SYMBOL_PACK_GUIDE.md        user-facing import guide (German in de/)
│   ├── THREAT_MODEL.md             security boundaries and accepted limitations
│   └── screenshots/               README hero images
├── scripts/                        localisation, symbol-pack and store-asset tools
├── testdata/                       shared cross-platform golden vectors
└── samples/                        development sample instructions and downloads
```

---

## iOS — build & run

```bash
# 1. Tools (one-off)
brew install xcodegen
sudo xcode-select -s /Applications/Xcode.app/Contents/Developer
xcodebuild -runFirstLaunch

# 2. Prepare local configuration and generate the Xcode project
./scripts/bootstrap_ios_secrets.sh
cd ios
xcodegen generate

# 3. Open
open TacticalMaps.xcodeproj
```

The MGRS Swift package is vendored locally. Pick an iPhone simulator running
**iOS 16.3 or later** and press ▶. The bootstrap script creates
`ios/Secrets.xcconfig` if missing and preserves an existing file. Its default
empty Esri key supports offline use; add `ESRI_API_KEY` there to enable Esri
styles when online basemaps are allowed.

For repeatable command-line installs, pin one existing standard iPhone once and
reuse it for every update:

```bash
cd ios
./scripts/install_simulator.sh --device <EXISTING_IPHONE_SIMULATOR_UDID>

# Every later build/install uses that same simulator.
./scripts/install_simulator.sh
```

The installer never creates, clones, erases, or deletes simulators, and it
installs over the existing app so local data is preserved. It also rejects
linker-only builds. Do not pass `CODE_SIGNING_ALLOWED=NO` when building the app
for Simulator: that produces an incompletely signed bundle and causes TacMap's
Keychain-backed entitlement, app-lock, and sync identity writes to fail.

**Generate the App Store icon** (if you tweak the design in
`scripts/generate_icon.swift`):

```bash
swift scripts/generate_icon.swift
```

---

## Android — build & run

```bash
# 1. Tools (one-off)
brew install --cask android-studio android-commandlinetools
open -a "Android Studio"   # Run the first-launch SDK wizard + create an AVD

# 2. Optional: configure an Esri key for the Esri raster styles
#    Add it to android/local.properties (gitignored):
#       ESRI_API_KEY=...
#    (Falls back to the ESRI_API_KEY Gradle property or environment variable.)

# 3. Open in Studio
open -a "Android Studio" android
```

No key is required for offline PDF/GeoPDF and MBTiles use. Online basemaps are
off on a fresh install and can be enabled in Privacy & OPSEC settings. An empty
Esri key disables the Esri styles; the OpenTopoMap style remains subject to its
provider availability.

---

## Testing

Native test suites run on both platforms and gate CI. After the iOS setup above:

```bash
# iOS — XCTest (affine fit, MGRS, GeoJSON geometry, MBTiles, map geometry, …)
export IOS_SIMULATOR_UDID='<existing-iPhone-simulator-UDID>'
(
  cd ios
  xcodegen generate
  xcodebuild test -scheme TacticalMaps \
    -destination "platform=iOS Simulator,id=$IOS_SIMULATOR_UDID"
)

# Android — JVM unit tests (no emulator needed)
./android/gradlew -p android testDebugUnitTest
```

Select the iOS UDID from `xcrun simctl list devices available` and keep reusing
that simulator. These commands do not create, clone, erase, or delete one.

Cross-platform invariants (the affine solve, MGRS formatting, GeoJSON geometry)
are pinned by shared golden vectors in [`testdata/`](testdata/) that **both**
suites load, so the Swift and Kotlin ports can't silently drift.

Additional checks from the repository root:

```bash
# Shared localisation generation, coverage and regression checks
python3 scripts/check_localizations.py
python3 -m unittest discover -s scripts -p 'test_localization*.py'

# Website generation and tests
npm ci
npm run test:site

# Sync relay protocol tests and type checking
(cd sync && npm ci && npm test && npm run typecheck)
```

See [localisation](localization/README.md) for translation and device checks,
[the relay README](sync/README.md) for backend development, and
[website deployment notes](site/DEPLOY.md) for site configuration.

---

## Architecture overview

The single most important architectural choice: **all overlays (waypoints,
drawings, fiduciaries) are stored in WGS84**. MGRS is presentation-only,
computed on the fly via NGA's `mgrs-ios`. This means swapping basemaps
(satellite ↔ GeoPDF ↔ calibrated PDF) never requires re-projecting overlays.

Full design + math in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

---

## Roadmap

- **Wave 2 projections** — Lambert Conformal Conic (French IGN, Canadian
  NRCan, US state plane), arbitrary-central-meridian TM (UK OSGB36, NZ NZTM),
  non-WGS84 datum shifts.
- **Saved basemap library** — calibration can be recovered for an imported map;
  a richer multi-map library and management UI remain planned.
- **iCloud sync** for waypoints + drawings.
- **Encrypted mission packages** for transferring mission objects and related
  assets as one authenticated bundle.

---

## App Store status

The iOS build is App-Store-ready in terms of assets:

- 1024×1024 icon, launch screen, acknowledgements view all in place
- Public privacy policy at <https://tacmap.app/privacy>, generated from
  [`docs/PRIVACY_POLICY.md`](docs/PRIVACY_POLICY.md)
- Step-by-step submission checklist at
  [`docs/APPSTORE_CHECKLIST.md`](docs/APPSTORE_CHECKLIST.md)

Store availability, agreements, declarations, and review state are controlled
in App Store Connect and Google Play Console rather than this repository. Use
the checklists before every submission; their unchecked items are deliberately
human-owned release gates.

---

## Privacy

No TacMap accounts, ads, behavioural analytics, advertising IDs, or
developer-operated telemetry. Both platforms use the same custom raster map
engine. Online tiles (Esri/OpenTopoMap), online lookups (Open-Meteo and the
platform place provider), and Unit Sync are separate opt-in paths; all are off
by default. Coordinate/grid search remains on-device. StoreKit or Play Billing
can still reconcile the one-time unlock at launch/foreground and handles normal
store metadata without mission or location payloads.

Mission objects, calibration metadata, and track logs are encrypted in
app-private storage. Imported PDF/MBTiles bytes remain in their original format
inside app-private, OS-protected storage. Unit Sync content is end-to-end
encrypted, but its relay can see routing/session/IP/timing/size metadata and
also handles the room-admission token plus clear envelope, actor/session,
acknowledgement, and control fields. It reports — rather than independently
proves — session liveness. See the full
[`privacy policy`](https://tacmap.app/privacy) and
[`threat model`](docs/THREAT_MODEL.md).

On iOS and Android, a separate default-off OPSEC control can continue v3
location presence with the screen locked at a best-effort one, five, fifteen,
thirty, or sixty-minute cadence. iOS uses the foreground-started Core Location
session and system indicator; Android uses a location foreground service and
ongoing notification without requesting `ACCESS_BACKGROUND_LOCATION`. Joining a
v3 room while either location control is off pauses for explicit consent;
**Enable & Join** turns on both controls, while Cancel does not join.
The system background-location indicator remains visible; foreground return
reconnects and verifies a fresh Sync snapshot. Android-originated screen-off
presence runs only inside TacMap's dedicated, user-visible location foreground
service; it stops when the room or either location-sharing control is disabled.

---

## License

MIT — see [LICENSE](LICENSE). Includes vendored NGA `mgrs-ios` (MIT) with a
small Snyder UTM patch for Xcode 26 compatibility. Android's additional bundled
notices, including Java-WebSocket and SLF4J, are in
`android/app/src/main/assets/THIRD_PARTY_NOTICES.txt`.
