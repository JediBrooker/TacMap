# TacMap website film

A ~52 s promotional film for the TacMap website, built in code with Remotion.
The project is self-contained; the repo-root package.json is not involved.

- `npm install`
- `npm test` (unit tests) and `npm run typecheck`

- `npm run placeholders` generates stand-in clips (needs ffmpeg). Run it before `npm test` on a fresh clone, until real clips are committed to `public/clips/`.
- `REMOTION_BROWSER=<chrome-headless-shell> npx remotion compositions src/index.ts` lists the compositions.

- `npm run render -- --footage=real` renders both layouts into `out/` (masters, MP4, WebM, JPEG and WebP posters).
  Needs ffmpeg with libx264 and libvpx-vp9; the WebP poster is rendered by Remotion itself, so a libwebp build isn't needed.
- `npm run verify -- --release` checks the files in `out/` and the real clip manifest.
- Push-ins live in `src/data/storyboard-full.json` / `storyboard-teaser.json` per shot: `at` and `hold` in shot seconds, `rect` as `[x, y, w, h]`
  in 0..1 of the screen. The zoom fits the rect to 90 % of the screen and never pans past the screen's edge.
