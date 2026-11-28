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

- **Recording needs a Mac.** iOS footage comes from the iOS simulator. The 3.0
  raw recordings are not in the repo (they lived in the ignored
  `ios/build/store-captures/` on the machine that made them). The cloud session
  cannot run the simulator. Either the owner runs the recording script on their
  Mac, or attaches the Mac to a session via Remote Control so it can be run
  there.
- **Debug hooks are Debug-build only** (`docs/DEBUG_HOOKS.md`): import a PDF,
  set the camera, grid on, online/offline basemap, night mode. Captures use a
  Debug build.
- **Tools are behind the one-time unlock since 3.1.0.** Capture builds must show
  the unlocked app through StoreKit testing (the repo already has
  `PaywallScreenshotTests`), not by patching the gate.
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
- **Storyboard** (proposed, not objected to): one short line per shot, built
  around the site's headline "Your field map. Ready offline. Synced when
  connected."

| # | Line | What happens on the phone |
|---|------|---------------------------|
| 1 | Lose signal. Keep the map. | Connectivity drops (see rule below); the offline map stays sharp. |
| 2 | Your field map. Ready offline. | Phone turns upright on a topo map; view pushes in on the live MGRS readout. |
| 3 | Bring any paper map. | Import a PDF, add control points, the map locks into place. |
| 4 | Plan in real symbols. | Build an APP-6 unit, drop it, draw a phase line. |
| 5 | See what you can see. | Line of sight; the blocked part turns red. |
| 6 | One map for the whole team. | Two phones side by side; a symbol placed on one appears on the other. |
| 7 | No account. No server. | Joining with a team code. |
| 8 | Red light after dark. | Night mode turns the screen red; the glow behind turns red with it. |
| 9 | (end card) | TacMap logo, "Offline field maps. Pay once.", App Store and Google Play badges. |

**Opener honesty rule.** The loss of connectivity shown must be real for the
device on screen, and the status bar must show that real state. Acceptable:
Android emulator in airplane mode (real radio state and status bar), or the iOS
simulator with the network actually cut (for example Network Link Conditioner
at 100% loss) and a status-bar override that matches that real state. The map
on screen must genuinely come from offline data (an imported GeoPDF or offline
tiles).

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

- A new XCUITest harness alongside the existing ones in
  `scripts/store_capture/` (the existing `FeatureCaptureTests.swift` is pinned
  to the 3.0 snapshot and used for stills). It records one continuous clip per
  shot with `simctl io recordVideo`, driven by a script. Actions are slower and
  deliberate, with pauses so each result reads on screen.
- Same fixtures as the store captures: the public-domain USGS San Francisco
  North PDF (`scripts/fetch_samples.sh`) and its metadata-free copy for manual
  calibration.
- Clean status bar via `simctl status_bar override` (time, battery), except
  where the opener rule above applies.
- The two-phone sync shot records two clients against the pinned local relay,
  as the existing Team test does. Using an iPhone and an Android phone makes
  the point that one team can mix platforms.
- **Tap log:** the harness writes each tap's position and time relative to the
  recording's start into a JSON file beside the clip, so the tap circles land
  exactly where real taps happened.
- **Hand-off:** a script trims each recording to its shot, encodes it at high
  quality (roughly 1–3 MB per clip) and writes a manifest. The trimmed clips
  and manifest are committed under `video/website-film/` so the film can be
  re-rendered anywhere. Raw recordings stay in the ignored `ios/build/`.

### Sound

Plays muted by default; visitors can unmute via the controls. The film must not
rely on sound. Soundtrack: to be confirmed with the owner (see open questions).

### Output and the website

- Four video files: widescreen and tall, each as H.264 MP4 and VP9 WebM, plus a
  poster frame (JPG and WebP) per shape. Size budget: aim for about 8 MB per
  file, hard limit 12 MB (well under Cloudflare's 25 MiB).
- New section in `site/public/index.html` and `site/public/de.html` between the
  top section and "REF 01 Compare", using the existing pattern:
  `<video autoplay muted loop playsinline controls preload="metadata" poster=…>`,
  with `<source media=…>` choosing the tall file on narrow screens and the
  widescreen one otherwise. An `aria-label` lists the film's lines in order, so
  screen-reader users get the same story.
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

## Open questions

(To be filled in after the reviewer's read.)
