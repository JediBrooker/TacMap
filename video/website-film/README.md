# TacMap website film

The promotional film for the TacMap website, built in code with Remotion. The project is self-contained;
the repo-root package.json is not involved.

Two cuts, each rendered wide (1920x1080) and tall (1080x1350, 4:5):

| cut | length | how the site uses it | storyboard |
|---|---|---|---|
| `full` | about 2:04 (124.5 s) | click to play, nothing loads until then | `src/data/storyboard-full.json` |
| `teaser` | about 37 s | autoplay, muted, looping | `src/data/storyboard-teaser.json` |

Each cut has its own captions (`src/data/captions/`), its own music excerpt and its own size budget.
The teaser is cut from the same clips as the full cut, so a teaser shot can start part way into a clip.

## Commands

- `npm install`
- `npm test` (unit tests) and `npm run typecheck`
- `npm run placeholders` generates stand-in clips (needs ffmpeg). Only needed on a fresh clone if the real clips in `public/clips/` aren't there.
- `REMOTION_BROWSER=<chrome-headless-shell> npx remotion compositions src/index.ts` lists the compositions.
- `npm run render -- --footage=real` renders both cuts, both layouts, into `out/`. Add `--cut=full` or `--cut=teaser` for one.
  Per cut and layout you get a master, `<cut>-<wide|tall>.mp4` (h264), `.webm` (vp9) and a JPEG poster (`-poster.jpg`),
  plus `out/render.json`. Needs ffmpeg with libx264 and libvpx-vp9. There is no WebP poster any more.
- `npm run verify -- --release` checks the files in `out/` (sizes, codecs, audio track, length against the storyboard,
  the teaser's loop ends) and the real clip manifest. It only checks the cuts `render.json` lists.

Size budgets (`scripts/lib.mjs`, `BUDGETS`): teaser aim 8 MB and hard limit 12 MB per file, full aim 20 MB and limit 24 MB.
The render picks the bitrate from the aim, and verify fails a file over the limit.

## How a storyboard works

A storyboard is a list of shots. Each shot has a `kind` (`phone`, `team` for two phones side by side, or `end`),
a length in `beats` (at the storyboard's `bpm`), the `clips` it plays from `public/clips/manifest.json`, and `callouts`.

- **Callouts** are enlarged crops of the same clip, at the same frame, shown as a card beside the phone: `at` and
  `hold` in shot seconds, `rect` as `[x, y, w, h]` in 0..1 of the screen, optional `device` for team shots.
  It is the real footage, just bigger. The phone screen itself never zooms or pans.
- **`clipStart`** (seconds, default 0) is where in its clip a shot starts playing. A team shot's two clips are cut
  aligned, so it applies to both. The teaser uses it to land on the result of a full-cut clip.
- **Music** is per cut (`music` in the storyboard: file, licence, `offsetSeconds`, optional `fadeOutSeconds`).
  The teaser and the full cut each have their own excerpt of the track in `public/music/`; `public/music/LICENCE.md` has
  the licence and where each excerpt comes from. The master carries the soundtrack, the web encodes re-encode it.
- **Captions** are one line per shot id in `src/data/captions/en.json` (the end card's is `tagline`). The site's aria-labels
  have to carry them in order; `npm run test:site` from the repo root checks that.

The clips themselves come from `scripts/film_capture/` (runbook in its README): record on the film devices, then
`trim.py` cuts them into `public/clips/` and writes `manifest.json`.
