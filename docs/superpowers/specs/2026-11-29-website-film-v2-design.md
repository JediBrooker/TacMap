# Website film v2: design

Status: approved by the owner · 29 November 2026
Supersedes the storyboard, motion and length of
`2026-11-28-website-film-design.md` (v1). Everything in v1 not changed here still
holds (real screens only, capture safety, hosting, site security policy, fonts,
licences).

## Why a v2

The owner watched draft 2 of v1 and rejected it:

- **Motion was hard on the eyes.** The phone drifted and tilted constantly, swung
  edge-on between shots and jumped left, right and centre every few seconds. It
  was also small (about a sixth of the frame), so the screen was unreadable while
  moving.
- **The demos didn't show what TacMap can do.** Most shots were app chrome (symbol
  lists, the Unit Sync settings form, a keyboard, a long-press menu) with the
  real map work as a small slice, and many strengths never appeared.

## What the owner asked for (their order)

1. Show some symbols on the map.
2. Create a Unit Sync room.
3. Show another phone: the team sees each other live. Add more symbols and show
   the live updates. Highlight end-to-end encryption.
4. Demo the other main features: the top panel (and changing its default readout
   from MGRS to lat/long or UTM), track recording, elevation **with the terrain
   heat map**, and range rings.
5. Demo some drawings.
6. Import a PDF map, adjust its control points (the owner's "fiduciaries") and
   calibrate it; then show how easy importing a GeoPDF is.

Format (owner's choice): **both** a short autoplay teaser under the home-page
hero and the full walkthrough, 2 to 2½ minutes, that visitors choose to play.

## Goals

- A viewer understands what TacMap does by watching it do it: the map work fills
  the screen and each feature reaches a visible result.
- Calm to watch. The phone is still whenever something is happening on it.
- The teaser works muted in 30-45 s; the full demo works muted too but is made to
  be watched with sound.
- One source: both cuts render from the same committed clips.

## Non-goals

- Store videos (still out of scope).
- A tutorial voiceover.
- Every feature: chat, sun and moon, KML export, symbol packs and offline tile
  baking are left out unless they fall naturally into a take.

## Anti-goals (a failure even if it technically works)

- Any constant phone motion: drift, wobble, tilt or rotation while a feature is
  on screen.
- Shots that are mostly menus, settings forms, lists or keyboards. Menus appear
  only as the brief step that leads to a result, sped up or cut short.
- Any invented app screen or simulated action (unchanged from v1).
- A teaser that makes the home page heavy or loops a long film at visitors.

## Constraints

Carried from v1: real TacMap screens only; speed-ups and trims allowed, nothing
the app didn't produce; dedicated capture devices only (iOS "TacMap Film"
simulator, Android `TacMap_Film_API_36` emulator running `com.tacmap.film`);
the owner's `com.tacmap` and simulators are never touched; no trial notice in any
frame; status bars show the real network state; site CSP and en/de parity;
Cloudflare 25 MiB per file; Remotion free tier; Inter font; CC0 music.

New or changed:

- Use the default online satellite imagery on both phones for chapters 1–5. Only the PDF and GeoPDF demonstrations show an imported sheet.
- **Online features show the phone online.** Unit Sync, live team updates, the
  terrain heat map (Open-Meteo, opt-in) and the elevation profile / line of sight
  all fetch over the network, so their takes show a connection in the status bar
  and nothing implies they work offline.
- **Bearings in degrees are not shown.** That setting is in PR #71 (compass
  units), unmerged and unreleased. The top-panel part shows the coordinate format
  (MGRS, Lat/Long, UTM), which ships today.
- **File sizes.** Teaser: 8 MB target, 12 MB hard limit per file (v1 budget).
  Full demo: under 20,000,000 bytes per file (hard limit 24,000,000, under the
  25 MiB hosting cap). Full demo loads only when played.
- **Join code.** Creating a room puts its join code on screen (see Open question).

## Approaches considered

1. **Keep the Remotion project, restyle it (chosen).** Capture tooling, trimming,
   honesty checks, music and site wiring carry over. Only motion, layout and the
   storyboard change, and the teaser and full demo are two storyboards rendering
   from the same clips.
2. **Plain full-screen recordings with captions** (the store-preview pipeline in
   `scripts/build_preview_video.py`). Simpler, but loses the designed look the
   owner originally wanted, and the teaser would be a separate edit.
3. **Hand edit in a video editor on the Mac.** Live preview, but every change and
   retake is redone by hand.

## The design

### Look and motion

- **One large, still phone.** Wide layout: phone about 92% of the frame height,
  fixed position left of centre, caption to its right. Tall layout: phone about
  78% of the frame height, centred, caption above. Same generic phone frame drawn
  in code, same background, same subtle static glow (colour follows the screen,
  no movement).
- **No drift, tilt or rotation, ever.** The phone has no idle motion.
- **Chapter changes only.** Between chapters the screen content changes with a
  short crossfade (about 8 frames) inside a still phone.
- **Two-phone chapters (3a-3c)** (builder's call, recorded here): at the chapter
  change the iPhone eases once (about 15 frames) to a smaller size and the Android
  phone slides in beside it; then both stay still for the whole of chapter 3 and
  ease back once at its end. Wide: both phones about 80% of the frame height,
  side by side, centred, caption centred below. Tall: both about 70% of the frame
  height, side by side, caption above. The push-in on the encryption line (3c)
  zooms the iPhone's screen only.
- **Cuts inside a chapter** (trims, skipped menus) are short crossfades inside the
  still phone, not phone moves. (v1's hidden-cut kicks go.)
- **Callout cards instead of push-ins (owner, 29 Nov).** Where text or a small
  result would be unreadable (the readout with its elevation and distance, the
  encryption statement, the member list, the calibration fit, the format chip,
  range-ring labels), an enlarged crop of the live screen video appears in a card
  beside the phone, with the caption, while the phone itself stays as it is. The
  crop is the real footage, magnified, never redrawn. Borrowed from the owner's
  parallel preview (`video/website-film/src/teaser-preview.tsx`). The phone screen
  is not zoomed.
- **Tap circles** stay (they mark real taps).
- **Captions:** one line at a time, Inter 600, same placement rules; a simple
  fade-and-rise in and out instead of v1's letter ripple (calmer at this length).

### Full demo storyboard (about 2 min 20 s)

Chapter, what happens on the phone, network state, proposed caption (owner may
reword). Times are targets.

| # | Chapter | On the phone | Net | Caption |
|---|---|---|---|---|
| 1 | Symbols | Map already carrying a small plan: a few APP-6 units and a Search & Rescue marker; a new unit is added at the crosshair | online | Your plan, on the map. |
| 2 | Create a room | Unit Sync: create a room, name it, the room is live ("Connected") | online | Start a team room in seconds. |
| 3a | Team, live | iPhone and Android side by side on the same map; each phone's location marker shows on the other and moves | online | See your team, live. |
| 3b | Live updates | A symbol added on one phone appears on the other; then one added on the other phone appears on the first | online | Add it once. Everyone sees it. |
| 3c | Encryption | Push-in on the app's own text in the Unit Sync sheet, the whole statement: "Mission payload content is end-to-end encrypted. The relay still sees connection, routing, session, timing, size, and traffic metadata." | online | End-to-end encrypted. |
| 4a | Top panel | On satellite imagery, pan away from a stationary location fix. Hold the header on the updated coordinates, terrain elevation (ELEV) and distance from the user to the crosshair (FROM ME); tap the format chip: MGRS → Lat/Long → UTM | online | MGRS, lat/long or UTM. |
| 4b | Track recording | Start a track; the simulated position walks a short route and the track draws behind it | online | Record where you've been. |
| 4c | Terrain heat map | Turn on the heat map; terrain shades by height over a hilly area | online | Read the terrain at a glance. |
| 4d | Elevation and sight | Measure across a ridge; elevation profile; line of sight blocked (red) | online | See what you can see. |
| 4e | Range rings | Range rings from a point at set distances | online | Range rings in a tap. |
| 5 | Drawings | Draw a phase line, an area and a freehand route | online | Draw the plan. |
| 6a | Paper map | Import a plain PDF; place control points on printed grid crossings; move one to fine-tune; calibrate (fit reads a few metres) | offline | Any paper map. Calibrated in a minute. |
| 6b | GeoPDF | Import a GeoPDF: it lands georeferenced straight away, readout live | offline | GeoPDFs just work. |
| End | End card | TacMap logo, tagline, App Store and Google Play badges | — | Offline field maps. Pay once. |

The opener uses the online satellite view. Keep that view for symbols, sync, scrolling, tracks, terrain, rings and drawings. Switch to the imported map when its import or calibration is the subject. Keep the full readout row in frame through the pan and hold for the elevation lookup to settle.

### Teaser storyboard (about 35-40 s, autoplay muted loop)

Cut from the same clips, best moment of each: symbols on the map (1) → two
phones, a symbol arriving live (3b) → encryption line (3c) → heat map (4c) →
line of sight (4d) → paper map calibrating (6a) → end card. One caption per
moment, from the table above. Starts and ends on near-black for the loop.

### Recording

- New harness tests in `FilmCaptureTests.swift` (iPhone, primary phone) and
  `FilmCaptureTest.kt` (Android, second phone in chapter 3), driven by
  `record.py` as in v1. Existing helpers (launch with debug hooks, menu, filmTap,
  marks) are reused.
- **Two real, simultaneous recordings** for chapter 3, as v1's team shot: the
  iPhone and the Android emulator record at the same time and are aligned by
  wall clock (`startWall`, Android `startLag`, `alignWith`). No compositing of
  separate takes: every arrival on one screen is the real arrival of the other
  phone's real action.
- **Live positions:** both devices get simulated locations a few hundred metres
  apart on the same map (`simctl location`, `adb emu geo fix`), with location
  sharing on, so each phone's marker shows on the other; one walks a short route
  so the movement is visible.
- **Track recording:** the iPhone walks a scripted route with
  `simctl location start` while recording.
- **Seeded plan for chapter 1:** symbols placed by the harness before recording
  starts (setup off camera is allowed), then one more added on camera.
- **PDF import (6a/6b):** shown through the app's real import flow, Files picker
  included, from fixtures seeded into the simulator's On My iPhone storage. The
  USGS San Francisco North sheet and its metadata-free copy stay the fixtures;
  the four control points are the verified UTM crossings already in
  `shots.json`.
- **Permissions:** OS location and notification prompts are granted before
  recording starts (setup off camera). The app's own "Enable location sharing?"
  step is shown only if it reads well; otherwise it is cut.
- **Online features use live services** (relay on the Mac, Open-Meteo for the heat
  map and elevation). Takes over a fixed, known-hilly area (Twin Peaks / Mount
  Sutro in the SF fixture) and are retaken if a fetch fails. The heat map and
  elevation features ship in the current build on both platforms.
- Menus are opened on camera only where the step itself is the point (creating
  the room, the format chip). Elsewhere setup happens before the recording starts
  or is cut.
- Trimming, the honesty check (no join code unless the owner allows it, no trial
  notice, no home screen, splash or banners) and the clip manifest work as in v1.

### Sound

Full demo: "One Cool Minute" (CC0), longer excerpt (the track is 3:13), cut on
phrase boundaries, fading out under the end card. Plays when the visitor presses
play, so it may start unmuted. Teaser: muted autoplay; keeps its audio track
for anyone who unmutes.

### Website

- `#film` section stays where it is. The teaser replaces the current autoplaying
  video there (same `.feature-video` pattern, same wide/tall sources).
- Directly under it, a "Watch the full demo (2:20)" video: `controls
  preload="none"` with a poster, wide and tall sources, no autoplay, no JS (CSP
  unchanged apart from any style-hash update the layout needs). German page gets
  the same with German labels.
- `aria-label`s list the teaser's lines and the full demo's chapter lines in
  order.

### Verification

Contact sheets and a **watch-through at full speed of every render before it goes
to the owner**, checking that nothing moves when it shouldn't, every chapter
reaches a visible result, and text is readable at 1x on a laptop screen and a
phone. Plus v1's probe checks, size limits, honesty checks and site tests.

## Left to the builder

Exact timings within the targets, crossfade lengths, caption size, glow
strength, push-in rects, which route and coordinates the simulated walks use,
encoding settings that meet the size limits, and component structure.

## Decided with the owner

- **Join code: never on screen.** Chapter 2 creates the room on camera and cuts
  from "Create" straight to the live room ("Connected"), so the code never
  appears in any frame of either cut.
- **Basemap: online default satellite view everywhere except the import
  chapters.** Every take that isn't about an imported map (chapters 1-5) runs on
  the app's online default satellite basemap, so the top readout shows live
  elevation and distance from the user's position as the map scrolls. Each take
  sets a simulated user location (`simctl location set` / `adb emu geo fix`) near
  the camera so "from me" distance reads. Only 6a (paper map) and 6b (GeoPDF)
  show imported maps. These chapters therefore show the phone online.
- **Unit Sync shows a whole team, not two phones (owner).** Chapters 3a-3c show
  four members on both phones' maps and in the room's member list: the two
  recorded phones (iPhone ALPHA, Android BRAVO) plus **two more real Android
  emulators** (CHARLIE, DELTA) running the same film app, joined to the same room,
  each at its own simulated position near the camera, one of them walking. They
  are not recorded; they are real members whose markers and roster entries the
  two recorded phones show. (Owner chose real emulators over scripted clients.)
- Format: both a teaser (autoplay, muted) and the full walkthrough (click to
  play), 2 to 2½ minutes.
- Order and content: the owner's list above, with the terrain heat map in the
  elevation chapter.
