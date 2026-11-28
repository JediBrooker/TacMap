# Website film: design

Status: draft for approval · 28 November 2026

## Intent

TacMap's store videos are flat screen recordings with captions laid over the
UI. The owner wants a short promotional film for **tacmap.app** in the style of
a reference ad they admire (Yopla, an IPTV app, posted to r/appletv). The film
sits in its own section directly under the home page's top section. It should
make a visitor understand in under a minute what TacMap is and why it is good,
and look as polished as the reference.

The website was chosen deliberately: Apple's App Store preview rules (guideline
2.3.4: screen captures only) would forbid the floating 3D phone and designed
end card. The store videos are out of scope here.

## What makes the reference work

Studied frame by frame (58 s, 720×720, 30 fps, music, no voiceover, one hard
cut in the whole film):

1. **Very little on screen.** A near-black background, one phone and a single
   short line of text at a time ("Rewind live TV.", "Skip instantly. No
   reloading.").
2. **Letter-by-letter text.** Each line ripples in a letter at a time with a
   slight blur and vertical offset, and leaves the same way.
3. **The phone is always moving.** It floats, tilts in 3D and turns between
   landscape and portrait to get from one feature to the next. The transitions
   are moves, not cuts.
4. **The screen lights the room.** A soft glow behind the phone takes the
   colour of whatever is on screen.
5. **One feature per shot, shown working.** A soft circle marks the tap, the
   result follows, and the view pushes in on the control that matters.
6. **A before-and-after opener**, then a designed ending: the logo assembled
   from panels of app UI, then the wordmark, a tagline and a store badge.

TacMap's current videos do close to the opposite: 90–120 s, several text
elements at once (headline, sub-line, chapter label, progress bar), flat
full-screen footage. The gain comes mostly from subtraction and camera motion.

## Goals

- A ~50 s film (target 45–55 s) that reads completely **without sound**,
  because it autoplays muted.
- The six qualities above, adapted to TacMap's site palette and voice.
- Every screen shown is real TacMap UI recorded from the app.
- Reproducible: source footage plus code re-render the film. A later app
  version, caption change or language means re-running scripts, not hand
  editing.
- Two shapes from one source: widescreen for desktop, tall for phones.

## Non-goals

- App Store / Google Play store videos (a possible follow-up using the same
  project, within each store's rules).
- Replacing the Field tools clip further down the page.
- Voiceover.
- A full tutorial of every feature.

## Anti-goals (a failure even if it technically works)

- **Any invented app screen or simulated app action.** No mocked competitor
  phone, no painted UI, no faked results. This is the owner's explicit choice
  and matches the site's "Don't take our word for it" message and the existing
  capture scripts' rule. Motion graphics around the phone are fine; what is on
  the phone's screen must be a recording.
- Busy frames: more than one line of text on screen, chapter labels, progress
  bars, logos in corners.
- A heavy page: a film that makes the home page slow to load.
- Looking like a template: generic stock music bed, stock transitions.

## Constraints

- **Recording needs the owner's Mac.** iOS footage comes from the iOS
  simulator, Android footage from the Android emulator. The 3.0 raw recordings
  are not in the repo (they lived in the ignored `ios/build/store-captures/` on
  the machine that made them). The cloud session cannot run either. Decided:
  the owner attaches their Mac to the session via Remote Control, and the
  builder drives the simulator and emulator there and retakes as needed. Fallback
  if the Mac can't attach: a script the owner runs in one pass, with a runbook
  and self-checks.
- **Anything that cuts the Mac's own network also cuts Remote Control.** So no
  Mac-wide network cuts (Network Link Conditioner) while attached.
- **Debug hooks are Debug-build only** (`docs/DEBUG_HOOKS.md`): import a PDF,
  set the camera, grid on, online/offline basemap, night mode. Captures use a
  Debug build.
- **Tools are behind the one-time unlock since 3.1.0.** Captures use a fresh
  install's real free trial on both platforms (builder's call, see below), not a
  faked purchase and not a patched gate. The trial notice is kept out of frame.
- **Site security policy:** `media-src 'self'` (video must be served from the
  site), inline scripts and styles are allow-listed by hash in
  `site/src/security-policy.mjs`. Any inline script or style change means
  updating the hash and its test.
- **English/German parity test** (`site/test/security.test.mjs`): `de.html`
  must have the same section ids in the same order as `index.html`, so the new
  section goes on both pages.
- **Hosting:** Cloudflare Workers static assets, 25 MiB per file maximum.
- **Remotion licence:** free for individuals and teams of up to 3 people,
  commercial use included. A larger team would need a company licence.
- **No Apple or Google device artwork.** The phone frame is drawn in code as a
  generic modern phone, so it suits both iPhone and Android footage and carries
  no licence terms.
- **Fonts must be redistributable.** SF Pro's licence does not cover this use.

## Approaches considered

1. **Build it in code with Remotion (chosen).** Remotion renders React
   components to video. Everything except the recordings is code: phone frame,
   3D motion, glow, captions, zooms, end card. Re-renders on any change; the
   tall version and other languages come from the same source; matches how the
   repo already builds its store media with scripts. Trade-off: motion is tuned
   from stills and short test renders rather than live scrubbing, so expect two
   or three rounds of owner notes on draft renders.
2. **Rotato plus a video editor on the owner's Mac.** Fast, good-looking 3D
   phone with live preview. Trade-off: all hand work, redone by hand for each
   app version, language and shape.
3. **Hire a motion designer.** Potentially the most polished. Trade-off: money,
   back-and-forth, and every update goes back to them.

Ruled out: extending the existing ffmpeg/Python pipeline
(`scripts/store_capture/marketing_videos.py`). ffmpeg cannot do smooth 3D
perspective motion or per-letter text animation without fighting it. A full 3D
phone in Blender gives the best reflections but renders slowly on CPU and is
slow to iterate.

## Decisions made with the owner

- **Placement:** option A, a film section directly under the top section of the
  home page, before "REF 01 Compare". Autoplays muted and loops.
- **Real TacMap screens only**, including the opener.
- **Build with Remotion.**
- **Recording:** the builder records on the owner's Mac via Remote Control.
- **Android is in.** The team shot pairs an iPhone with an Android phone (the
  site's "one app on both platforms" point), and the opener is recorded on the
  Android emulator.
- **Speed-ups and trims are allowed** within a shot, and setup may happen before
  recording starts (for example loading the PDF through the debug import hook
  instead of showing the file picker). The line: every frame is a real
  recording, and nothing appears that the app didn't actually produce. Cuts
  inside a shot are hidden by the phone's movement.
- **Offline first, then connected**, mirroring the site's headline "Your field
  map. Ready offline. Synced when connected." Line of sight needs online
  lookups, so it sits in the connected half with the phone visibly online, and
  nothing in the film implies it works offline.
- **German page:** the same English film on both pages for now, with a German
  `aria-label` on `de.html`. Captions live in a strings file, so German captions
  are a later render.
- **Music:** the owner picks a track from a library that's free for commercial
  use (for example YouTube Audio Library or Pixabay Music). Shots are timed to
  its beat. Until it arrives, the builder times to a placeholder tempo and
  re-times once the track is in. The track's licence terms are recorded next to
  the file.
- **Storyboard:** one short line per shot.
- **Military and SAR symbols both** (owner, 28 November 2026: "Demonstrate both
  military and SAR symbols. It's okay if the video then goes longer."). Shot 4
  stays the APP-6 unit and phase line; shot 4b right after it places a Search &
  Rescue marker (Point Last Seen) at the crosshair. The film grows from 48 s to
  52 s, still inside 45–55 s.

| # | Line | What happens on the phone | Network |
|---|------|---------------------------|---------|
| 1 | Lose signal. Keep the map. | Android emulator goes into airplane mode; the offline map stays sharp. | offline |
| 2 | Your field map. Ready offline. | Phone turns upright on a topo map; view pushes in on the live MGRS readout. | offline |
| 3 | Bring any paper map. | Control points are added to a PDF map, which locks into place (sped up). | offline |
| 4 | Plan in real symbols. | Build an APP-6 unit, drop it, draw a phase line. | offline |
| 4b | Search and rescue markers too. | Markers > Search & Rescue > Point Last Seen; the marker lands at the crosshair. | offline |
| 5 | Red light after dark. | Night mode turns the screen red; the glow behind turns red with it. | offline |
| 6 | One map for the whole team. | iPhone and Android phone side by side; a symbol placed on one appears on the other. | online |
| 7 | No account. No server to set up. | The Unit Sync room after joining, with its members. No join code readable. | online |
| 8 | See what you can see. | Line of sight; the blocked part turns red. Status bar shows the phone online. | online |
| 9 | (end card) | TacMap logo, "Offline field maps. Pay once.", App Store and Google Play badges. | — |

**Opener honesty rule.** The loss of connectivity shown must be real for the
device on screen, and the status bar must show that real state. Decided: the
Android emulator in airplane mode, which changes the real radio state and
status bar without touching the Mac's network. The map on screen must genuinely
come from offline data (an imported GeoPDF or offline tiles).

## The design

### Look

- **Background:** the site's `--void` `#0E1519`, with a soft vignette. The
  video's edges match the page so the section reads as part of the site.
- **Ambient glow:** behind the phone, an enlarged, heavily blurred, low-opacity
  copy of the live screen footage, so the glow follows the screen's colour
  (satellite greens, topo creams, night-mode red).
- **Phone:** generic modern phone drawn in code: thin near-black bezel, large
  corner radius, a faint edge highlight that shifts with the tilt, a soft drop
  shadow. Same frame for iPhone and Android footage.
- **Captions:** Inter (SIL Open Font Licence, bundled with the project),
  semibold, in the site's ink colour `#E7EDEC`. One line at a time. Letters
  ripple in with blur, opacity and a small vertical offset, staggered, and
  leave the same way. The site's orange `#FF5A24` is used sparingly, for
  example on the tap circles or one accent word, never as a background block.
- **Tap circles:** a soft circle at the exact place and moment of each real tap
  in the recording (see "Tap log" below).
- **Push-ins:** the camera eases toward a region of the screen (for example the
  MGRS readout or the blocked section of the line of sight), defined per shot as
  a rectangle and timing.
- **Motion:** spring-eased. The phone always drifts slightly. Shot changes are
  moves (tilt, turn between landscape and portrait, slide) rather than cuts.
- **Loop:** the film starts and ends on near-black, so the loop on the site is
  seamless.

### Layouts

- **Widescreen** 1920×1080 for desktop: phone on one side, line of text beside
  it (like the reference's sports shot). Phone side may alternate between
  shots.
- **Tall** 1080×1350 (4:5) for phone visitors: phone centred, line of text above
  or below. A 9:16 video would be too tall to sit inline on a phone screen.

### Project layout

- A self-contained Remotion project in `video/website-film/` with its own
  `package.json` and lockfile, so Remotion's dependencies stay out of the root
  `package.json` that the site's CI installs.
- The storyboard is **data**: one file listing shots (clip, line of text, phone
  orientation, push-in rectangles, timing). The captions come from a strings
  file per language, so a German render is a new strings file plus a render.
- Rendering uses the Chromium already on the machine where possible.

### Recording

- New film harnesses alongside the existing ones in `scripts/store_capture/`:
  an XCUITest for iOS and an instrumentation test for Android (the existing
  `FeatureCaptureTests.swift` and `FeatureCaptureTest.kt` are pinned to the 3.0
  snapshot and used for stills). They record one continuous clip per shot with
  `simctl io recordVideo` and Android `screenrecord`, following the existing
  README's notes (signal the Android recorder with SIGINT and wait before
  pulling). Actions are slower and deliberate, with pauses so each result reads
  on screen. They run against the current app version on the owner's Mac,
  driven by the builder over Remote Control.
- Same fixtures as the store captures: the public-domain USGS San Francisco
  North PDF (`scripts/fetch_samples.sh`) and its metadata-free copy for manual
  calibration.
- Clean status bar via `simctl status_bar override` on iOS and demo mode on
  Android (time, battery), except where the opener rule above applies. In the
  online half, the status bar must show a connection.
- The two-phone sync shot records an iPhone and an Android phone at the same
  time against the pinned local relay, as the existing Team test does, using a
  fresh run-scoped room. The two clips are aligned by wall-clock timestamps.
- **No join code is ever readable on screen** (the capture README forbids it).
  Shot 7 is framed on the room after joining, not on the code.
- **Tap log:** both harnesses write each tap's position and time relative to
  the recording's start into a JSON file beside the clip, so the tap circles
  land exactly where real taps happened. Sped-up shots scale the tap times to
  match.
- **Hand-off:** a script trims each recording to its shot, encodes it at high
  quality (roughly 1–3 MB per clip) and writes a manifest. The trimmed clips
  and manifest are committed under `video/website-film/` so the film can be
  re-rendered anywhere. Raw recordings stay in the ignored `ios/build/`.

### Sound

Plays muted by default; visitors can unmute via the controls. The film must not
rely on sound. The soundtrack is a track the owner picks from a
free-for-commercial-use library (see decisions). AAC at about 128 kbit/s adds
under 1 MB to each file.

### Output and the website

- Four video files: widescreen and tall, each as H.264 MP4 and VP9 WebM, plus a
  poster frame (JPG and WebP) per shape. Size budget: aim for about 8 MB per
  file, hard limit 12 MB (well under Cloudflare's 25 MiB).
- New section in `site/public/index.html` and `site/public/de.html` between the
  top section and "REF 01 Compare", using the existing pattern:
  `<video autoplay muted loop playsinline controls preload="metadata" poster=…>`,
  with `<source media=…>` choosing the tall file on narrow screens and the
  widescreen one otherwise. An `aria-label` lists the film's lines in order, so
  screen-reader users get the same story. `de.html` uses the same English video
  files with a German `aria-label`.
- The site tests must still pass, and the en/de structure stays identical.

### Verification

- Render stills at each shot's key moments plus a contact sheet, and check them
  before every draft goes to the owner.
- Check duration, dimensions, codecs and file sizes against the budget.
- Check that every on-screen app frame traces to a committed clip (no generated
  UI).
- Run `npm run test:site` after the page change.
- The owner reviews draft renders; expect two or three rounds of notes on
  timing and feel.

## Left to the builder

Exact timings within the 45–55 s target, easing curves, font sizes, glow
strength, which side the phone sits on per shot, how the end-card logo is
assembled from footage, the encoding settings that meet the size budget, and
the structure of the Remotion components.

## Calls made without the owner (check these)

- **Shot 7's caption is "No account. No server to set up."** Unit Sync routes
  through a relay, so plain "No server" would be untrue. The wording matches the
  site's "without standing up a server."
- **No join code readable on screen.** Follows the capture README's rule.
- **Unlocked tools via a fresh install's real free trial** on both platforms,
  with the trial notice out of frame.
- **Inter** for captions, **generic phone frame drawn in code**, **4:5** for the
  tall version, **`video/website-film/`** as a self-contained project, and
  **trimmed clips committed** to the repo (about 1–3 MB each).

## Open questions

None. The reviewer's questions were answered by the owner on 28 November 2026
(recording via Remote Control, Android in, speed-ups allowed, offline-then-
connected order, English film on both pages, owner-picked music track).
