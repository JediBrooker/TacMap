# TacMap website film

A ~52 s promotional film for the TacMap website, built in code with Remotion.
The project is self-contained; the repo-root package.json is not involved.

- `npm install`
- `npm test` (unit tests) and `npm run typecheck`

- `npm run placeholders` generates stand-in clips (needs ffmpeg). Run it before `npm test` on a fresh clone, until real clips are committed to `public/clips/`.
- `REMOTION_BROWSER=<chrome-headless-shell> npx remotion compositions src/index.ts` lists the compositions.

Remaining footage, compositions and rendering arrive in later tasks.
