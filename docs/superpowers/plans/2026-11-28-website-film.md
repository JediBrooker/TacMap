# Website Film Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A ~48 s promotional film of real TacMap screens in a floating, tilting
phone, rendered in code with Remotion, embedded in a new section under the top
of tacmap.app (English and German pages).

**Architecture:** A self-contained Remotion project in `video/website-film/`
turns committed screen clips plus a storyboard (JSON) into two compositions,
widescreen and tall. Pure functions (timeline, motion, captions, taps, layout)
carry all timing and geometry and are unit-tested; React components only draw
what they return. Footage comes from new capture harnesses run on the owner's
Mac, trimmed by a Python script that writes the clip manifest the film reads.
Until footage exists, generated placeholder clips stand in so the motion can be
built and reviewed first.

**Tech Stack:** Remotion 4.0.547, React 19, TypeScript 5.9.3, Vitest,
`@fontsource/inter` 5.3.0, ffmpeg (libx264, libvpx-vp9, aac, libopus; the WebP poster comes from Remotion, so no libwebp),
Python 3 (`unittest`, `pypdf`), XCUITest + `simctl`, Android instrumentation +
`adb screenrecord`, the existing static site in `site/`.

**Spec:** `docs/superpowers/specs/2026-11-28-website-film-design.md`

## Global Constraints

- **Real TacMap screens only.** Everything on a phone screen is a recording of the app. Motion graphics live around the phone, never on its screen (tap circles and push-ins are the exceptions: they overlay or zoom real footage).
- **Speed-ups and trims are allowed** within a shot. Cuts inside a shot are hidden by a phone move. Nothing may appear that the app didn't produce.
- **No join code readable** in any frame. **No trial notice** in any frame.
- **Status bars show the device's real network state.** iOS overrides only time and battery. Android uses its real status bar (no demo mode).
- Captions, exact text (`src/data/captions/en.json`):
  `signal` "Lose signal. Keep the map." · `offline` "Your field map. Ready offline." · `paper` "Bring any paper map." · `symbols` "Plan in real symbols." · `rescue` "Search and rescue markers too." · `night` "Red light after dark." · `team` "One map for the whole team." · `account` "No account. No server to set up." · `sight` "See what you can see." · `tagline` "Offline field maps. Pay once."
- Shot order: signal, offline, paper, symbols, rescue, night (offline half), then team, account, sight (online half), then end card.
- Colours: background `#0E1519`, text `#E7EDEC`, accent `#FF5A24` (sparingly: tap circles, at most one accent word).
- Font: Inter 600 (`@fontsource/inter`). No SF Pro. No Apple or Google device artwork; the phone frame is drawn in code.
- 30 fps. Widescreen 1920×1080, tall 1080×1350. Duration 45–55 s (storyboard default 104 beats at 120 bpm = 52 s; it was 96 beats = 48 s until the owner added the `rescue` shot, Task 11b).
- Web files: target 8,000,000 bytes, hard limit 12,000,000 bytes each. Film starts and ends on near-black (seamless loop).
- One line of text on screen at a time. No chapter labels, progress bars or corner logos.
- Remotion licence: free tier (individual or team ≤ 3 people).
- Remotion dependencies stay inside `video/website-film/`. The root `package.json` is untouched.
- Raw recordings, room codes and backups stay in the ignored `ios/build/film-captures/`. Trimmed clips and their manifest are committed.

## Review Focus

1. **Clips of different aspect ratios** (iPhone 1320×2868, Android 1080×2400, placeholders 1080×2340): the phone's screen must take the clip's aspect, never stretch it. Pinned by `screenRectFor` tests in Task 3.
2. **Variable-frame-rate simulator recordings**: the trim script must convert to 30 fps *before* trimming, or idle frames vanish and timing drifts (lesson in `scripts/store_capture/README.md`). Pinned by `ffmpeg_filter` tests in Task 8.
3. **Taps inside cut-out or sped-up spans**: a tap in a removed span must be dropped, and a tap in a sped-up span must move to its sped-up time. Pinned by `clip_taps` tests in Task 8.
4. **The German page's absolute paths**: `de.html` uses `/assets/…` while `index.html` uses `assets/…`. Both must resolve to the film files. Pinned by the site test in Task 14.
5. **Autoplay blocked (iOS Low Power Mode, data saver)**: visitors then see only the poster, so it must be a real, bright shot, not the black loop seam. Pinned by the poster luma check in Task 7.

---

## Part 1: Film engine with placeholder footage (cloud)

### Task 1: Remotion project and timeline

**Files:**
- Create: `video/website-film/package.json`, `tsconfig.json`, `remotion.config.ts`, `vitest.config.ts`, `.gitignore`, `README.md`
- Create: `video/website-film/src/lib/types.ts`, `src/lib/timeline.ts`, `src/lib/timeline.test.ts`
- Create: `video/website-film/src/data/storyboard.json`, `src/data/captions/en.json`, `src/data/captions.test.ts`

**Interfaces:**
- Produces (`src/lib/types.ts`):
  ```ts
  export type Device = 'ios' | 'android';
  export type Side = 'left' | 'right' | 'center';
  export interface Tap { t: number; x: number; y: number }            // clip seconds; x,y 0..1 of screen
  export interface ClipEntry { file: string; device: Device; size: [number, number]; duration: number;
    placeholder: boolean; cuts: number[]; taps: Tap[];
    source: { recordedAt: string; appVersion: string; commit: string } | null }
  export interface ClipManifest { version: 1; fps: 30; clips: Record<string, ClipEntry> }
  export interface PushIn { at: number; hold: number; rect: [number, number, number, number] } // shot seconds; rect 0..1 of screen
  export interface ShotSpec { id: string; kind: 'phone' | 'team' | 'end'; beats: number; clips: string[]; side: Side; pushIns: PushIn[] }
  export interface Music { file: string; licence: string; offsetSeconds: number }
  export interface Storyboard { fps: 30; bpm: number; posterShot: string; music: Music | null; shots: ShotSpec[] }
  export type Captions = Record<string, string>;
  export interface TimelineShot extends ShotSpec { from: number; durationInFrames: number; caption: string;
    clipEntries: ClipEntry[]; prevSide: Side | null; nextSide: Side | null }
  export interface Timeline { fps: number; totalFrames: number; posterFrame: number; shots: TimelineShot[] }
  ```
- Produces (`src/lib/timeline.ts`): `export class TimelineError extends Error {}` and
  `buildTimeline(sb: Storyboard, manifest: ClipManifest, captions: Captions): Timeline`

- [ ] **Step 1: Scaffold the project.** `package.json` pins exact versions: `remotion`, `@remotion/cli` 4.0.547; `react`, `react-dom` 19.3.1; `@fontsource/inter` 5.3.0; dev `typescript` 5.9.3, `vitest` (current), `@types/react`. Scripts: `test` (`vitest run`), `typecheck` (`tsc --noEmit`), `studio`, `still`, `placeholders`, `render`, `verify`. `remotion.config.ts` calls `Config.setBrowserExecutable(process.env.REMOTION_BROWSER ?? null)`. In the cloud, `REMOTION_BROWSER=/opt/pw-browsers/chromium_headless_shell-1243/chrome-headless-shell-linux64/chrome-headless-shell`. `.gitignore`: `node_modules/`, `out/`, `public/placeholder-clips/`. Run `npm install` and commit the lockfile.

- [ ] **Step 2: Write `storyboard.json` and `captions/en.json`.** bpm 120, posterShot `offline`, music `null`. Shots (id · kind · beats · clips · side):
  signal·phone·12·[signal]·left, offline·phone·10·[offline]·right, paper·phone·12·[paper]·left, symbols·phone·10·[symbols]·right, night·phone·8·[night]·left, team·team·12·[team-ios, team-android]·center, account·phone·8·[account]·right, sight·phone·10·[sight]·left, end·end·14·[]·center. All `pushIns: []` for now. Captions use the exact strings in Global Constraints.

- [ ] **Step 3: Write the failing tests** in `src/lib/timeline.test.ts`, with a fixture manifest whose clips are all 10 s long:
  ```ts
  test('default storyboard is 48 s at 30 fps', () => {
    const t = buildTimeline(sb, manifest10s, en);
    expect(t.totalFrames).toBe(1440);
    expect(t.shots.map(s => s.from)).toEqual([0,180,330,510,660,780,960,1080,1230]);
    expect(t.posterFrame).toBe(180 + 75);        // middle of 'offline'
  });
  test('non-integer frames per beat round cumulatively', () => {
    expect(buildTimeline({...sb, bpm: 118}, manifest10s, en).totalFrames).toBe(1464);
  });
  test('sides of neighbours are exposed', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect([s[0].prevSide, s[0].nextSide, s[8].nextSide]).toEqual([null, 'right', null]);
  });
  test('unknown clip', () => expect(() => buildTimeline(withClip('paper','nope'), manifest10s, en))
    .toThrow('unknown clip "nope" in shot "paper"'));
  test('clip too short', () => expect(() => buildTimeline(sb, withDuration('paper', 3.2), en))
    .toThrow('clip "paper" is 3.20 s; shot "paper" needs 6.00 s'));
  test('film too long', () => expect(() => buildTimeline(withBeats('end', 38), manifest10s, en))
    .toThrow('film is 60.0 s; must be 45–55 s'));
  test('missing caption', () => expect(() => buildTimeline(sb, manifest10s, omit(en,'night')))
    .toThrow('no caption for shot "night"'));
  test('team shot needs one ios and one android clip', () => expect(() =>
    buildTimeline(sb, withDevice('team-android','ios'), en)).toThrow('shot "team" needs one ios and one android clip'));
  ```
  In `src/data/captions.test.ts`, assert `en.json` equals the nine exact strings.

- [ ] **Step 4: Run.** `npm test`. Expected: FAIL, `buildTimeline` not defined.

- [ ] **Step 5: Implement `buildTimeline`.** `from_i = round(cumulativeBeats_i × fps × 60 / bpm)`. A shot's caption is `captions[id]`, or `captions.tagline` for `kind: 'end'`. Phone shots need exactly one clip and the end card none. Clip duration is compared against the shot's duration in seconds.

- [ ] **Step 6: Run.** `npm test && npm run typecheck`. Expected: PASS.

- [ ] **Step 7: Commit.** `git add video/website-film && git commit -m "Website film: Remotion project and timeline"`

### Task 2: Placeholder footage and compositions

**Files:**
- Create: `video/website-film/scripts/make-placeholders.mjs`
- Create: `video/website-film/src/index.ts`, `src/Root.tsx`, `src/Film.tsx` (draws a labelled box per shot for now)
- Create: `video/website-film/src/lib/manifest.test.ts`

**Interfaces:**
- Consumes: `buildTimeline`, types (Task 1).
- Produces: compositions `FilmWide` (1920×1080) and `FilmTall` (1080×1350), both with props `{ footage: 'placeholder' | 'real', layout: 'wide' | 'tall', timeline?: Timeline }`. `calculateMetadata` fetches `staticFile('placeholder-clips/manifest.json')` or `staticFile('clips/manifest.json')`, calls `buildTimeline`, and returns `durationInFrames = timeline.totalFrames` and the timeline as a prop. The default `footage` is `'placeholder'` until Task 11.
- Produces: `<Film timeline layout />`, the root component later tasks fill in.

- [ ] **Step 1: Write the failing test** `manifest.test.ts`: for each manifest file that exists on disk (`public/placeholder-clips/manifest.json`, `public/clips/manifest.json`), `buildTimeline` succeeds and every `clips[*].file` exists under `public/`.
- [ ] **Step 2: Run.** `npm test`. Expected: FAIL (no manifest yet).
- [ ] **Step 3: Write `make-placeholders.mjs`.** For every clip id in the storyboard, ffmpeg makes `public/placeholder-clips/<id>.mp4`: 30 fps, a duration of the shot's seconds + 0.5, from a real screen image in `site/public/assets/screens/` (`hud.jpg`, `layers.jpg`, `symbols.jpg`, `unit-sync.jpg`), slow 3% zoom, with `PLACEHOLDER · <id>` burned in. Sizes: 1080×2340 for iOS clips and 1080×2400 for Android clips (`signal`, `team-android`). The manifest gets `placeholder: true`, `source: null`, one tap at `t: 1.0, x: 0.5, y: 0.5`, and `cuts: [2.0, 3.5]` on `paper` only.
- [ ] **Step 4: Run.** `npm run placeholders && npm test && npx remotion compositions src/index.ts`. Expected: PASS. The list shows `FilmWide 1920x1080 1440` and `FilmTall 1080x1350 1440`.
- [ ] **Step 5: Commit** (script and source only; placeholder clips are ignored).

### Task 3: Stage, phone and glow

**Files:**
- Create: `video/website-film/src/lib/layout.ts`, `layout.test.ts`, `src/lib/motion.ts`, `motion.test.ts`
- Create: `video/website-film/src/components/Stage.tsx`, `Phone.tsx`, `Glow.tsx`, `Shot.tsx`
- Modify: `video/website-film/src/Film.tsx` (render a `<Shot>` per phone shot in a `<Sequence>`)

**Interfaces:**
- Produces (`layout.ts`):
  `layoutFor(kind: 'wide' | 'tall'): { width: number; height: number; phoneHeight: number; phoneX: Record<Side, number>; phoneY: number; caption: { x: number; y: number; width: number; align: 'left' | 'center'; fontSize: number } }`
  and `screenRectFor(clipSize: [number, number], phoneHeight: number): { width: number; height: number; bezel: number; radius: number }`.
  Wide: phoneHeight 900, caption fontSize 64 and width 1200, beside the phone. Tall: phoneHeight 980, caption fontSize 52 and width 960, centred above the phone.
- Produces (`motion.ts`):
  `phonePose(frame: number, durationInFrames: number, fromSide: Side | null, side: Side, toSide: Side | null, layout): { x: number; y: number; scale: number; rotateX: number; rotateY: number; rotateZ: number }`.
  Shot changes are an edge-on turn: the outgoing shot's last 8 frames turn rotateY 0→90° while moving toward `toSide`; the incoming shot's first 8 frames turn −90°→0 from `fromSide`. Between those, a slow deterministic drift.

- [ ] **Step 1: Write the failing tests.**
  ```ts
  test('screen keeps clip aspect', () => {
    for (const size of [[1320,2868],[1080,2400],[1080,2340]] as const) {
      const r = screenRectFor(size, 900);
      expect(Math.abs(r.width / r.height - size[0] / size[1])).toBeLessThan(0.005);
    }
  });
  test('rest pose mid-shot', () => {
    const p = phonePose(75, 150, 'left', 'right', 'left', layoutFor('wide'));
    expect(Math.abs(p.rotateY)).toBeLessThanOrEqual(8); expect(Math.abs(p.rotateX)).toBeLessThanOrEqual(6);
  });
  test('edge-on at boundaries', () => {
    expect(phonePose(0, 150, 'left', 'right', 'left', L).rotateY).toBeCloseTo(-90);
    expect(phonePose(149, 150, 'left', 'right', 'left', L).rotateY).toBeCloseTo(90, 0);
  });
  test('first shot fades in instead of turning', () =>
    expect(phonePose(0, 180, null, 'left', 'right', L).rotateY).toBeGreaterThan(-90));
  test('deterministic', () => expect(phonePose(40,150,'left','right','left',L)).toEqual(phonePose(40,150,'left','right','left',L)));
  ```
- [ ] **Step 2: Run.** `npm test`. Expected: FAIL.
- [ ] **Step 3: Implement** `layout.ts` and `motion.ts`, then the components. `Stage`: `#0E1519` with a radial vignette. `Phone`: a CSS 3D-transformed frame (near-black bezel, `radius` from `screenRectFor`, an edge highlight whose angle follows `rotateY`, a soft shadow) wrapping an `<OffthreadVideo>` of the clip. `Glow`: the same clip scaled 1.6×, `blur(80px)`, opacity 0.35, behind the phone.
- [ ] **Step 4: Run.** `npm test && npm run typecheck`. Expected: PASS.
- [ ] **Step 5: Look at stills.** `npx remotion still src/index.ts FilmWide out/stills/w-255.png --frame=255` and the same for `FilmTall`. Open both. Expected: a phone with an unstretched screen, a coloured glow, and a dark vignette background.
- [ ] **Step 6: Commit.**

### Task 4: Letter-by-letter captions

**Files:**
- Create: `video/website-film/src/lib/caption.ts`, `caption.test.ts`, `src/components/Caption.tsx`
- Modify: `video/website-film/src/components/Shot.tsx` (place the caption using `layoutFor(...).caption`)

**Interfaces:**
- Produces: `letterStyle(i: number, frame: number, inFrame: number, outFrame: number): { opacity: number; blurPx: number; translateY: number }`. Stagger is 1 frame per letter and each letter animates over 12 frames: opacity 0→1, blur 8→0 px, translateY 18→0 px. The exit runs the same in reverse from `outFrame`. Captions enter at shot frame 10 and leave at `durationInFrames − 14`.
- Produces: `fitsOneLine(text: string, fontSize: number, width: number): boolean`, estimating width as `chars × 0.56 × fontSize`.

- [ ] **Step 1: Write the failing tests.**
  ```ts
  test('before entry', () => expect(letterStyle(0, 9, 10, 100).opacity).toBe(0));
  test('stagger', () => { expect(letterStyle(5, 15, 10, 100).opacity).toBe(0);
                          expect(letterStyle(5, 15 + 12, 10, 100)).toEqual({ opacity: 1, blurPx: 0, translateY: 0 }); });
  test('exit mirrors entry', () => expect(letterStyle(0, 100 + 12, 10, 100).opacity).toBe(0));
  test('every caption fits one line in both layouts', () => {
    for (const k of ['wide','tall'] as const) for (const text of Object.values(en))
      expect(fitsOneLine(text, layoutFor(k).caption.fontSize, layoutFor(k).caption.width)).toBe(true);
  });
  ```
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement** `caption.ts` and `Caption.tsx` (Inter 600 via `import '@fontsource/inter/600.css'`, colour `#E7EDEC`, one `<span>` per letter).
- [ ] **Step 4: Run.** `npm test`. Expected: PASS. Render a still at a frame mid-entry, for example `--frame=190`, and check the letters are part-revealed.
- [ ] **Step 5: Commit.**

### Task 5: Push-ins, tap circles, hidden cuts

**Files:**
- Create: `video/website-film/src/lib/taps.ts`, `taps.test.ts`; add `pushIn` and `cutKick` to `src/lib/motion.ts` and `motion.test.ts`
- Create: `video/website-film/src/components/TapCircles.tsx`
- Modify: `video/website-film/src/components/Shot.tsx`, `Phone.tsx`

**Interfaces:**
- Produces: `pushIn(frame: number, fps: number, pushIns: PushIn[]): { scale: number; originX: number; originY: number }`. It eases over 18 frames to `scale = min(2.4, 0.8 / max(rect.w, rect.h))` about the rect's centre, holds for `hold` seconds, then eases back over 18 frames.
- Produces: `cutKick(frame: number, fps: number, cuts: number[]): { rotateY: number; scale: number }`. A ±6° rotateY flick and 0.97 scale over ±4 frames around each cut. It is 0 and 1 elsewhere.
- Produces: `tapStyles(frame: number, fps: number, taps: Tap[]): { x: number; y: number; opacity: number; scale: number }[]`. Each tap shows for 15 frames from its time (opacity 0.9→0, scale 0.6→1.4) as a ring in `#FF5A24` with a white centre.

- [ ] **Step 1: Write the failing tests.**
  ```ts
  test('push-in reaches target and returns', () => {
    const p = [{ at: 1, hold: 1, rect: [0.35, 0.05, 0.3, 0.1] as [number,number,number,number] }];
    expect(pushIn(29, 30, p).scale).toBe(1);
    expect(pushIn(30 + 18, 30, p)).toMatchObject({ scale: 2.4, originX: 0.5, originY: 0.1 });
    expect(pushIn(30 + 18 + 30 + 18, 30, p).scale).toBe(1);
  });
  test('kick only around cuts', () => {
    expect(cutKick(60, 30, [2])).not.toEqual({ rotateY: 0, scale: 1 });
    expect(cutKick(50, 30, [2])).toEqual({ rotateY: 0, scale: 1 });
  });
  test('tap lifetime', () => {
    expect(tapStyles(29, 30, [{ t: 1, x: .5, y: .5 }])).toEqual([]);
    expect(tapStyles(30, 30, [{ t: 1, x: .5, y: .5 }])[0].opacity).toBeCloseTo(0.9);
    expect(tapStyles(45, 30, [{ t: 1, x: .5, y: .5 }])).toEqual([]);
  });
  ```
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement**, applying the push-in as a transform on the screen video only (the phone frame stays the same size), the kick on the phone pose, and the tap rings inside the screen's coordinate space.
- [ ] **Step 4: Run.** `npm test`. Check a still at the placeholder tap (shot `offline`, frame 180 + 30). Expected: a ring at the screen centre.
- [ ] **Step 5: Commit.**

### Task 6: Team shot, end card, loop seam

**Files:**
- Create: `video/website-film/src/components/TeamShot.tsx`, `EndCard.tsx`
- Create: `video/website-film/public/brand/` (copies of `site/public/assets/brand/app-icon-512.png`, `site/public/assets/badges/app-store.svg`, `google-play.png`)
- Modify: `video/website-film/src/Film.tsx`

**Interfaces:**
- Consumes: `Phone`, `Glow`, `Caption`, `phonePose`, `layoutFor`.
- Produces: `TeamShot`: two phones, iOS left and Android right, each at 0.82 of `phoneHeight`, turning in together. Wide: the caption sits under the pair. Tall: above. `EndCard`: icon scales in (frames 0–20), "TacMap" in Inter 700 (frames 10–30), the tagline via `Caption` (from frame 24), badges fade in (frames 40–55). The film's first 12 frames fade from `#0E1519` and its last 20 frames fade to `#0E1519`.

- [ ] **Step 1: Implement** both components and wire them into `Film.tsx` by `kind`.
- [ ] **Step 2: Look at stills.** Render team (frame 870), end card (frame 1400), frame 0 and frame 1439 for both layouts. Expected: two unstretched phones of different aspect; an end card with icon, name, tagline and both badges; frames 0 and 1439 near-black.
- [ ] **Step 3: Run.** `npm test && npm run typecheck`. Expected: PASS.
- [ ] **Step 4: Commit.**

### Task 7: Render, encode, verify; first draft to the owner

**Files:**
- Create: `video/website-film/scripts/lib.mjs`, `scripts/lib.test.mjs`, `scripts/render.mjs`, `scripts/verify.mjs`

**Interfaces:**
- Produces (`lib.mjs`):
  `bitrateKbps(budgetBytes: number, seconds: number, audioKbps: number): number` = `floor(budgetBytes × 8 × 0.9 / seconds / 1000 − audioKbps)`;
  `checkProbe(probe: object, expected: { width: number; height: number; seconds: number; maxBytes: number; videoCodec: 'h264' | 'vp9'; audio: boolean }): string[]` (empty when good).
- Produces: `npm run render -- --footage=placeholder|real` writes to `out/`: `film-wide.mp4`, `film-wide.webm`, `film-tall.mp4`, `film-tall.webm`, and `film-{wide,tall}-poster.{jpg,webp}` taken at `timeline.posterFrame`.
- Produces: `npm run verify -- [--release]`. Exit 1 on any failure.

- [ ] **Step 1: Write the failing tests** in `lib.test.mjs`:
  ```js
  test('bitrate from budget', () => { expect(bitrateKbps(8_000_000, 48, 128)).toBe(1072);
                                      expect(bitrateKbps(8_000_000, 48, 0)).toBe(1200); });
  test('probe problems are named', () => expect(checkProbe(probeFixture({ width: 1280, size: 13_000_000 }), wideMp4))
    .toEqual(['width 1280, expected 1920', 'size 13000000 bytes, limit 12000000']));
  ```
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** `render.mjs` renders a master per layout (`remotion render … --codec=h264 --crf=12 --props=…`). It then makes two-pass ffmpeg encodes at `bitrateKbps(8_000_000, …)`: libx264 high profile, yuv420p, `+faststart`, AAC 128k; and libvpx-vp9 with libopus 96k (audio only when `storyboard.music`). `verify.mjs` runs `checkProbe` on all four files. It also checks that the first and last frames have mean luma ≤ 30, that each poster has mean luma ≥ 25 (Review Focus 5), and, with `--release`, that the real manifest is used, has no `placeholder: true` entries, and every entry has a non-null `source`.
- [ ] **Step 4: Run.** `npm test && npm run render -- --footage=placeholder && npm run verify`. Expected: PASS without `--release`. `npm run verify -- --release` must FAIL, naming the placeholder manifest.
- [ ] **Step 5: Commit the code, then send the owner `out/film-wide.mp4` and `out/film-tall.mp4`.** Ask for notes on motion, pacing and type only (the footage is placeholder). Fold the notes in before Part 2.

## Part 2: Footage (owner's Mac)

Runs on the owner's Mac: through Remote Control (`_host`) if the Mac's folder
can be attached, otherwise in a Claude Code session on the Mac on this branch.
Task 8 runs in the cloud.

### Task 8: Clip trimming and manifest writer

**Files:**
- Create: `scripts/film_capture/trim.py`, `scripts/film_capture/shots.json`, `scripts/film_capture/test_film_capture.py`

**Interfaces:**
- Consumes: the `ClipManifest` JSON shape (Task 1), written to `video/website-film/public/clips/manifest.json`.
- Produces: the `shots.json` shape:
  ```json
  { "recordings": { "<rec>": { "device": "ios|android", "test": "<test name>", "airplaneAt": 3.0, "tapOffset": 0.0 } },
    "clips": { "<clipId>": { "segments": [ { "recording": "<rec>", "from": 0.0, "to": 0.0, "speed": 1.0 } ],
                             "alignWith": "<clipId>|null" } },
    "fixtures": { "paperPoints": [ { "page": [0.0, 0.0], "mgrs": "" } ] } }
  ```
  Raw inputs per recording in `ios/build/film-captures/raw/`: `<rec>.mp4`, `<rec>.rec.json` (`{"startWall": epochSeconds, "device": …, "size": [w,h]}`) and `<rec>.taps.json` (`{"taps": [{"wall": epochSeconds, "x": 0..1, "y": 0..1}]}`).
- Produces (`trim.py`):
  `output_duration(segments) -> float`;
  `to_output_time(t_rec: float, recording: str, segments) -> float | None`;
  `cut_times(segments) -> list[float]`;
  `clip_taps(taps: list[dict], start_wall: float, tap_offset: float, recording: str, segments) -> list[dict]`;
  `aligned_segments(segments, primary_start_wall: float, secondary_start_wall: float, secondary_recording: str) -> list[dict]`;
  `ffmpeg_filter(segments, input_index: dict[str, int], width: int = 1080) -> str`;
  CLI: `python3 scripts/film_capture/trim.py --raw ios/build/film-captures/raw --out video/website-film/public/clips`.

- [ ] **Step 1: Write the failing tests** (`unittest`):
  ```python
  SEG = [{"recording": "r", "from": 10, "to": 14, "speed": 1}, {"recording": "r", "from": 20, "to": 28, "speed": 2}]
  def test_duration(self): self.assertEqual(output_duration(SEG), 8.0)
  def test_time_in_sped_segment(self): self.assertEqual(to_output_time(24, "r", SEG), 6.0)
  def test_time_in_removed_span(self): self.assertIsNone(to_output_time(16, "r", SEG))
  def test_cuts(self): self.assertEqual(cut_times(SEG), [4.0])
  def test_taps_dropped_and_rescaled(self):
      taps = [{"wall": 1000 + 12, "x": .5, "y": .5}, {"wall": 1000 + 16, "x": .1, "y": .1}, {"wall": 1000 + 26, "x": .2, "y": .3}]
      self.assertEqual(clip_taps(taps, 1000, 0, "r", SEG), [{"t": 2.0, "x": .5, "y": .5}, {"t": 7.0, "x": .2, "y": .3}])
  def test_alignment(self):
      self.assertEqual(aligned_segments([{"recording": "a", "from": 10, "to": 20, "speed": 1}], 1000.0, 1002.5, "b"),
                       [{"recording": "b", "from": 7.5, "to": 17.5, "speed": 1}])
  def test_fps_before_trim(self):
      f = ffmpeg_filter(SEG, {"r": 0})
      for chain in f.split(";")[:2]: self.assertLess(chain.index("fps=30"), chain.index("trim="))
  ```
- [ ] **Step 2: Run.** `python3 -m unittest discover -s scripts/film_capture -p 'test_*.py'`. Expected: FAIL.
- [ ] **Step 3: Implement.** The CLI encodes each clip with libx264 CRF 18, 30 fps CFR, width 1080, no audio, and writes manifest entries with `placeholder: false` and `source` (`recordedAt` from `startWall`, `appVersion` from the build, `commit` from `git rev-parse HEAD`). Commit `shots.json` with these recordings: `android-signal`, `ios-offline`, `ios-paper`, `ios-symbols`, `ios-night`, `ios-team`, `android-team`, `ios-account`, `ios-sight`. Map them to the storyboard's clip ids (`signal`, `offline`, `paper`, `symbols`, `night`, `team-ios`, `team-android`, `account`, `sight`). Times are filled in during Task 11.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit.**

### Task 9: iOS film harness and recording driver

**Files:**
- Create: `ios/TacticalMapsUITests/FilmCaptureTests.swift` (XcodeGen picks it up; CI's `-only-testing` list keeps it out of CI)
- Create: `scripts/film_capture/record.py`, `scripts/film_capture/strip_georef.py`, `scripts/film_capture/README.md` (the runbook)
- Modify: `scripts/film_capture/test_film_capture.py`

**Interfaces:**
- Consumes: `shots.json` (Task 8).
- Produces: each test skips (`XCTSkip`) unless `FILM_OUTPUT` is set (passed as `TEST_RUNNER_FILM_OUTPUT`). Helpers `filmTap(_ element: XCUIElement)` and `filmTap(at: CGVector)` log `{"wall": Date().timeIntervalSince1970, x, y}` (normalised to `app.frame`) and then tap. `tearDown` writes `$FILM_OUTPUT/$FILM_RECORDING.taps.json`. The paper-shot points come from `FILM_PAPER_POINTS` (`"x,y,MGRS;…"`).
- Produces: tests `testFilmOffline`, `testFilmPaper`, `testFilmSymbols`, `testFilmNight`, `testFilmTeamIOS`, `testFilmAccount`, `testFilmSight`. Reuse the launch, menu and join helpers from `scripts/store_capture/FeatureCaptureTests.swift`, paced with 1.5–2 s holds after each result:
  - **offline:** GeoPDF, camera `37.788,-122.445,15`, offline basemap, grid on; hold, small pan, hold 4 s.
  - **paper:** metadata-free PDF; datum NAD83; four points via relaunch with `TACMAP_DEBUG_CALIBRATION_POINT`; finish; hold 3 s on the calibrated map.
  - **symbols:** Symbology → Add at Crosshair → Save; Drawings → Line Tool → three taps → Finish; hold.
  - **night:** GeoPDF; hold 2 s; `map.nightMode`; hold 4 s.
  - **teamIOS:** online; join the room from `room.private` as ALPHA; add a symbol at the crosshair; hold 10 s.
  - **account:** the Unit Sync sheet after joining, scrolled to the members; hold 5 s.
  - **sight:** online; Measure across Twin Peaks (camera `37.752,-122.447,14`); `measure.profile`; wait for `profile.chart`; hold 5 s.
- Produces (`record.py`): `ios_record_cmd(udid, path) -> list[str]`, `xcodebuild_cmd(test, udid, film_output, recording, extra_env) -> list[str]`, `android_record_cmd(serial, remote) -> list[str]`, `adb_instrument_cmd(serial, test, args) -> list[str]`. The CLI is `--ios-udid --android-serial --only <recs>`. `startWall` is taken when `simctl io recordVideo` prints that recording has started. Android uses the moment `screenrecord` is launched plus a host/device clock delta from `adb shell date +%s%N`.
- Produces (`strip_georef.py`): `strip(src: Path, dst: Path) -> None`, which removes `/VP`, `/LGIDict` and `/Measure` from pages and `/LGIDict` from the catalog (pypdf).

- [ ] **Step 1: Write failing tests** for the command builders (exact argument lists, including `TEST_RUNNER_FILM_OUTPUT` and `-only-testing:TacticalMapsUITests/FilmCaptureTests/<test>`). For `strip`, use `testdata/geopdf/tacmap_grid_sf_iso.pdf`: after stripping, no page has `/VP` and the page count is unchanged.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement.** **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Write the runbook** (`README.md`). It covers:
  - **Back up first:** the existing app data (iOS data container copy; Android `run-as com.tacmap tar`). Use the existing simulator and emulator; create no new devices.
  - **Fresh install** for the real trial.
  - **Status bar:** `simctl status_bar override --time 9:41 --batteryState charged --batteryLevel 100` only.
  - **Fixtures:** `scripts/fetch_samples.sh` plus `strip_georef.py` into `ios/build/film-captures/fixtures/`.
  - **Paper points:** the four printed UTM intersections and their page coordinates. Find them by rendering the page and confirming the crosshair lands on each intersection, then record them in `shots.json`.
  - **Relay and room:** `cd sync && npx wrangler dev --port 8794`, with a fresh room code in `ios/build/film-captures/room.private`.
  - **Restore** the app data afterwards.
- [ ] **Step 6 (Mac): Verify.** `cd ios && xcodegen generate`. Run `testFilmNight` with `FILM_OUTPUT` and `FILM_RECORDING=ios-night` set: it passes and writes `ios-night.taps.json`. Run it without: it is skipped. **Confirm a fresh install has tools unlocked by the trial. If not, stop and ask the owner; don't patch the gate.**
- [ ] **Step 7: Commit.**

### Task 10: Android film harness

**Files:**
- Create: `android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt`
- Modify: `scripts/film_capture/record.py` (Android flow), `scripts/film_capture/test_film_capture.py`

**Interfaces:**
- Produces: `FilmCaptureTest` with `@Before assumeTrue(InstrumentationRegistry.getArguments().getString("filmOutput") != null)`, so CI's `connectedDebugAndroidTest` skips it. Tests:
  - `filmSignal`: launch with `TACMAP_DEBUG_IMPORT_PDF` (GeoPDF), `TACMAP_DEBUG_OPSEC_ALLOW_SCREENSHOTS=1` and grid on, as in `scripts/store_capture/FeatureCaptureTest.kt`; hold 12 s.
  - `filmTeamAndroid`: online; join with the `teamCode` argument as BRAVO; hold 40 s.
  - Taps are logged with `System.currentTimeMillis()` to `files/film-capture/<rec>.taps.json`.
- Produces (`record.py`): during `android-signal`, run `adb shell cmd connectivity airplane-mode enable` at `airplaneAt` s after `startWall`, and disable it afterwards. Stop `screenrecord` with SIGINT and wait before pulling.

- [ ] **Step 1: Write a failing test** for the airplane-mode command and its timing in `record.py` (`airplane_cmd(serial, on: bool) -> list[str]`). **Step 2: Run** (FAIL). **Step 3: Implement.** **Step 4: Run** (PASS).
- [ ] **Step 5 (Mac): Verify.** `./gradlew :app:connectedDebugAndroidTest -PtacmapFilmCapture=true -Pandroid.testInstrumentationRunnerArguments.class=com.tacmap.film.FilmCaptureTest` without `filmOutput`: tests are skipped. The run with `filmOutput` goes through record.py (`python3 scripts/film_capture/record.py --android-serial emulator-5560 --fresh-install --only android-signal`): `filmSignal` passes and its recording shows the airplane icon appear while the map stays sharp. Never point plain `connectedDebugAndroidTest` (without `-PtacmapFilmCapture=true`) at FilmCaptureTest: it would install the owner's `com.tacmap` and uninstall it afterwards, and the Gradle guard in `android/app/build.gradle.kts` now refuses it.
- [ ] **Step 6: Commit.** After pushing, confirm the PR's Android CI is green (the test skips).

### Task 11: Record, trim, commit the clips

**Files:**
- Modify: `scripts/film_capture/shots.json` (segment times, tap offsets, paper points)
- Create: `video/website-film/public/clips/*.mp4`, `video/website-film/public/clips/manifest.json`
- Modify: `video/website-film/src/Root.tsx` (default `footage: 'real'`)

- [ ] **Step 1 (Mac): Record.** Run `python3 scripts/film_capture/record.py --ios-udid … --android-serial …` for all recordings. `team-ios` and `team-android` are recorded at the same time.
- [ ] **Step 2: Choose segments.** Make a 1 fps contact sheet per raw recording and choose `from`/`to`/`speed` per clip in `shots.json`. Make each clip at least its shot length + 0.5 s. `team-android` uses `alignWith: "team-ios"`.
- [ ] **Step 3: Trim.** `python3 scripts/film_capture/trim.py --raw ios/build/film-captures/raw --out video/website-film/public/clips`.
- [ ] **Step 4: Honesty check, every frame of every clip** (1 fps contact sheets plus a scrub around each cut). Expected:
  - no readable join code;
  - no trial notice;
  - `signal` shows the real airplane icon appearing;
  - `team`, `account` and `sight` show a connection in the status bar;
  - `sight` shows a red blocked section;
  - no splash screens or relaunch frames left inside a clip.
  Fix by re-choosing segments, not by masking.
- [ ] **Step 5: Check tap alignment.** Render `offline` and `symbols` with tap circles. Expected: each ring lands on the control that reacts. Adjust `tapOffset` if not.
- [ ] **Step 6: Run.** `cd video/website-film && npm test && npm run render -- --footage=real && npm run verify -- --release`. Expected: PASS (the release check now accepts the real manifest).
- [ ] **Step 7: Commit** the clips, manifest, `shots.json` and the `Root.tsx` default.

## Part 3: Finish (cloud)

### Task 12: Tune on real footage; second draft to the owner

**Files:**
- Modify: `video/website-film/src/data/storyboard.json` (`pushIns`, `beats`, `side`)

- [ ] **Step 1: Set push-ins.** `offline` on the MGRS readout, `paper` on the residual or fit read-out, `sight` on the red section, `account` on the member list. Rects are normalised screen coordinates read off the clip's contact sheet.
- [ ] **Step 2: Run.** `npm test && npm run render -- --footage=real && npm run verify -- --release`. Expected: PASS.
- [ ] **Step 3: Commit, then send the owner both renders.** Fold in their notes, repeating Steps 2–3 until they're happy (expect two or three rounds).

### Task 13: Music

**Files:**
- Create: `video/website-film/public/music/<track file>`, `public/music/LICENCE.md` (track title, artist, source URL, licence text or link, date downloaded)
- Modify: `video/website-film/src/data/storyboard.json` (`bpm`, `music`), `src/Film.tsx` (an `<Audio>` starting at `music.offsetSeconds`, fading out over the last 45 frames)

- [ ] **Step 1: Get the track** from the owner. It must be free for commercial use. Measure its tempo and first downbeat, then set `bpm` and `offsetSeconds`.
- [ ] **Step 2: Run.** `npm test`. The timeline must still be 45–55 s at the new bpm; adjust `beats` if not. Then `npm run render -- --footage=real && npm run verify -- --release`. Expected: PASS, with audio streams present.
- [ ] **Step 3: Commit, then send the owner the render.**

### Task 14: Website section

**Files:**
- Modify: `site/public/index.html` (new section between the top section's closing `</div>` and `<!-- COMPARE -->`), `site/public/de.html` (same place)
- Create: `site/public/assets/video/film-wide.mp4`, `film-wide.webm`, `film-tall.mp4`, `film-tall.webm`, `film-wide-poster.jpg`, `film-wide-poster.webp`
- Create: `site/test/film.test.mjs`

**Interfaces:**
- Consumes: the files from `npm run render` (Task 7), and `video/website-film/src/data/captions/en.json`.
- Produces: the section below, reusing the existing `.feature-video` class so no inline style, and no CSP hash, changes. `de.html` uses `/assets/video/…` paths and a German `aria-label` in the same form of address as its hero text.
  ```html
  <!-- FILM -->
  <section class="blk flush-top" id="film">
    <div class="wrap rv">
      <figure class="feature-video">
        <video autoplay muted loop playsinline controls preload="metadata" width="1920" height="1080"
               poster="assets/video/film-wide-poster.jpg" aria-label="TacMap film, no sound needed. …all nine lines in order…">
          <source media="(max-width: 700px)" src="assets/video/film-tall.webm" type="video/webm">
          <source media="(max-width: 700px)" src="assets/video/film-tall.mp4" type="video/mp4">
          <source src="assets/video/film-wide.webm" type="video/webm">
          <source src="assets/video/film-wide.mp4" type="video/mp4">
        </video>
      </figure>
    </div>
  </section>
  ```

- [ ] **Step 1: Write the failing tests** in `site/test/film.test.mjs`:
  - Both pages have `id="film"` before `id="compare"`.
  - The video has `autoplay muted loop playsinline controls`.
  - The sources are in the order tall webm, tall mp4, wide webm, wide mp4, and only the tall ones have `media="(max-width: 700px)"`.
  - `index.html` uses `assets/video/film-` paths and `de.html` uses `/assets/video/film-` paths (Review Focus 4).
  - Every referenced file exists under `site/public` and is ≤ 12,000,000 bytes.
  - `index.html`'s `aria-label` contains every string in `captions/en.json`.
- [ ] **Step 2: Run.** `npm run test:site`. Expected: FAIL.
- [ ] **Step 3: Implement.** Add the sections, then copy the six files from `video/website-film/out/`.
- [ ] **Step 4: Run.** `npm run test:site`. Expected: PASS, including the existing en/de parity test. Take Playwright screenshots of the section at 1440×900 and 390×844 (iPhone) and check the right video file plays in each (`video.currentSrc`).
- [ ] **Step 5: Commit, push and update PR #70's description** to cover the whole build. Then confirm Site CI is green.
