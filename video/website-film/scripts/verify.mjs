// npm run verify -- [--release]
// Checks every cut that render.json lists (a --cut=teaser render only has the teaser).
import {execFileSync} from 'node:child_process';
import {existsSync, readFileSync, statSync} from 'node:fs';
import {dirname, resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
import {BUDGETS, checkProbe, meanLuma709, releaseManifestProblems, staleFiles} from './lib.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const out = resolve(root, 'out');
const release = process.argv.includes('--release');
const failures = [];
const fail = m => { failures.push(m); console.log(`FAIL ${m}`); };
const ok = m => console.log(`ok   ${m}`);
// A broken or unreadable file is a FAIL line like any other problem, not a stack trace that hides the rest.
const checked = (label, fn) => {
  try { fn(); } catch (e) { fail(`${label}: could not read it (${String(e.stderr || e.message).trim().split('\n')[0]})`); }
};

const renderJsonPath = resolve(out, 'render.json');
if (!existsSync(renderJsonPath)) {
  console.log('FAIL out/render.json missing; run "npm run render" first');
  process.exit(1);
}
const info = JSON.parse(readFileSync(renderJsonPath, 'utf8'));
const cuts = Object.keys(info.cuts ?? {});
if (cuts.length === 0) {
  console.log('FAIL out/render.json lists no cuts; re-run "npm run render"');
  process.exit(1);
}
const storyboards = Object.fromEntries(cuts.map(c => [c, JSON.parse(readFileSync(resolve(root, `src/data/storyboard-${c}.json`), 'utf8'))]));
for (const c of cuts) {
  const {totalFrames, posterFrame} = info.cuts[c];
  console.log(`render.json: ${c}: footage=${info.footage}, ${totalFrames} frames (${totalFrames / storyboards[c].fps} s), poster frame ${posterFrame}, rendered ${info.renderedAt}`);
}

const names = cuts.flatMap(c => ['wide', 'tall'].map(n => `${c}-${n}`));
const outputs = names.flatMap(n => [`${n}.mp4`, `${n}.webm`, `${n}-poster.jpg`]);
if (info.startedAt) {
  const present = outputs.filter(f => existsSync(resolve(out, f))).map(f => ({name: f, mtimeMs: statSync(resolve(out, f)).mtimeMs}));
  for (const f of staleFiles(present, Date.parse(info.startedAt))) fail(`${f} is stale: older than the render that wrote render.json (${info.startedAt})`);
} else fail('render.json has no startedAt; re-run "npm run render"');

const shapes = {wide: [1920, 1080], tall: [1080, 1350]};
const codecs = {mp4: 'h264', webm: 'vp9'};

// Frames decoded to full-range RGB, so luma is on a 0-255 scale (background #0E1519 is about 20).
function rgbFrames(file, w, h, extra, frames = 1) {
  const buf = execFileSync('ffmpeg', ['-v', 'error', ...extra, '-i', file, '-frames:v', String(frames), '-vf', `scale=${w}:${h}:in_range=auto:out_range=full,format=rgb24`, '-f', 'rawvideo', '-'],
    {maxBuffer: 1 << 30});
  return {buf, size: w * h * 3};
}
function firstLastLuma(file, w, h) {
  const first = rgbFrames(file, w, h, []);
  const firstLuma = meanLuma709(first.buf.subarray(0, first.size));
  const tail = rgbFrames(file, w, h, ['-sseof', '-0.2'], 9999);
  const n = Math.floor(tail.buf.length / tail.size);
  const lastLuma = meanLuma709(tail.buf.subarray((n - 1) * tail.size, n * tail.size));
  return {firstLuma, lastLuma};
}
function stillLuma(file, w, h) {
  const {buf} = rgbFrames(file, w, h, []);
  return meanLuma709(buf);
}

for (const cut of cuts) {
  const storyboard = storyboards[cut];
  const seconds = info.cuts[cut].totalFrames / storyboard.fps;
  for (const [name, [w, h]] of Object.entries(shapes)) {
    for (const [ext, videoCodec] of Object.entries(codecs)) {
      const label = `${cut}-${name}.${ext}`;
      const file = resolve(out, label);
      if (!existsSync(file)) { fail(`${label} missing`); continue; }
      checked(label, () => {
        const probe = JSON.parse(execFileSync('ffprobe', ['-v', 'error', '-show_format', '-show_streams', '-of', 'json', file]).toString());
        const problems = checkProbe(probe, {width: w, height: h, seconds, maxBytes: BUDGETS[cut].limit, videoCodec, audio: Boolean(storyboard.music)});
        if (problems.length) problems.forEach(p => fail(`${label}: ${p}`));
        else ok(`${label}: ${w}x${h} ${videoCodec} ${Number(probe.format.duration).toFixed(2)} s ${probe.format.size} bytes`);
        // Only the teaser loops, so only it has to start and end on near-black.
        if (cut === 'teaser') {
          const {firstLuma, lastLuma} = firstLastLuma(file, w, h);
          (firstLuma <= 30 ? ok : fail)(`${label}: first frame luma ${firstLuma.toFixed(1)} (max 30)`);
          (lastLuma <= 30 ? ok : fail)(`${label}: last frame luma ${lastLuma.toFixed(1)} (max 30)`);
        }
      });
    }
    const label = `${cut}-${name}-poster.jpg`;
    const file = resolve(out, label);
    if (!existsSync(file)) { fail(`${label} missing`); continue; }
    checked(label, () => {
      const luma = stillLuma(file, w, h);
      (luma >= 25 ? ok : fail)(`${label}: luma ${luma.toFixed(1)} (min 25)`);
    });
  }
}

if (release) {
  if (info.footage !== 'real') fail(`release: out/render.json footage is "${info.footage}", not "real" (placeholder footage was rendered)`);
  const manifestPath = resolve(root, 'public/clips/manifest.json');
  if (!existsSync(manifestPath)) fail('release: real manifest public/clips/manifest.json is missing (only the placeholder manifest exists)');
  else {
    const manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
    const problems = Object.values(storyboards).flatMap(sb => releaseManifestProblems(manifest, sb));
    problems.forEach(p => fail(`release: ${p}`));
    if (!problems.length) ok(`release: real manifest has every storyboard clip, no placeholders, and a source on each`);
  }
}

console.log(failures.length ? `\nVERIFY FAILED (${failures.length} problem${failures.length > 1 ? 's' : ''})` : '\nVERIFY PASSED');
process.exit(failures.length ? 1 : 0);
