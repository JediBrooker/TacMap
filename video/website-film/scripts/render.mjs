// npm run render -- --footage=placeholder|real --cut=full|teaser|both
// Renders a master per cut and layout with Remotion, then makes web encodes and posters in out/.
import {execFileSync} from 'node:child_process';
import {existsSync, mkdirSync, readFileSync, rmSync, writeFileSync} from 'node:fs';
import {dirname, resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
import {bundle} from '@remotion/bundler';
import {renderMedia, selectComposition} from '@remotion/renderer';
import {BUDGETS, bitrateKbps} from './lib.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const out = resolve(root, 'out');
const arg = process.argv.find(a => a.startsWith('--footage='));
const footage = arg ? arg.slice('--footage='.length) : 'placeholder';
if (!['placeholder', 'real'].includes(footage)) throw new Error(`--footage must be placeholder or real, got "${footage}"`);

const cutArg = process.argv.find(a => a.startsWith('--cut='));
const cutOpt = cutArg ? cutArg.slice('--cut='.length) : 'both';
if (!['full', 'teaser', 'both'].includes(cutOpt)) throw new Error(`--cut must be full, teaser or both, got "${cutOpt}"`);
const cuts = cutOpt === 'both' ? ['teaser', 'full'] : [cutOpt];

const storyboards = Object.fromEntries(cuts.map(c => [c, JSON.parse(readFileSync(resolve(root, `src/data/storyboard-${c}.json`), 'utf8'))]));
// The master already carries the soundtrack (offset and fades come from Film.tsx); the encodes just re-encode that audio.
for (const sb of Object.values(storyboards)) {
  if (sb.music && !existsSync(resolve(root, 'public', sb.music.file))) throw new Error(`storyboard.music not found: ${sb.music.file}`);
}
const ffmpeg = (...args) => execFileSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', ...args], {stdio: 'inherit', cwd: out});

mkdirSync(out, {recursive: true});
// A stale render.json must never vouch for half-written output: remove it before anything else.
rmSync(resolve(out, 'render.json'), {force: true});
const t0 = Date.now();
const serveUrl = await bundle({entryPoint: resolve(root, 'src/index.ts')});
const browserExecutable = process.env.REMOTION_BROWSER || null;

const meta = {};
for (const cut of cuts) {
  const music = storyboards[cut].music;
  const cap = cut[0].toUpperCase() + cut.slice(1);
  for (const [name, id] of [['wide', `${cap}Wide`], ['tall', `${cap}Tall`]]) {
    const inputProps = {footage, layout: name, cut};
    const comp = await selectComposition({serveUrl, id, inputProps, browserExecutable});
    const timeline = comp.props.timeline;
    const seconds = comp.durationInFrames / comp.fps;
    meta[cut] = {totalFrames: comp.durationInFrames, posterFrame: timeline.posterFrame};
    const base = `${cut}-${name}`;
    const master = `master-${base}.mp4`;
    const tr = Date.now();
    let last = -1;
    await renderMedia({
      composition: comp, serveUrl, inputProps, browserExecutable,
      codec: 'h264', crf: 12, outputLocation: resolve(out, master),
      onProgress: ({progress}) => {
        const p = Math.floor(progress * 10);
        if (p !== last) { last = p; console.log(`${id} ${p * 10}%`); }
      },
    });
    console.log(`${id} master in ${((Date.now() - tr) / 1000).toFixed(0)} s`);

    const target = BUDGETS[cut].target;
    const mp4Kbps = bitrateKbps(target, seconds, music ? 128 : 0);
    const webmKbps = bitrateKbps(target, seconds, music ? 96 : 0);
    const log = `ff2pass-${base}`;

    // H.264 MP4, two-pass.
    const x264 = ['-c:v', 'libx264', '-profile:v', 'high', '-pix_fmt', 'yuv420p', '-b:v', `${mp4Kbps}k`, '-passlogfile', log];
    ffmpeg('-i', master, ...x264, '-pass', '1', '-an', '-f', 'null', '/dev/null');
    ffmpeg('-i', master, ...x264, '-pass', '2', ...(music ? ['-c:a', 'aac', '-b:a', '128k'] : ['-an']), '-movflags', '+faststart', `${base}.mp4`);

    // VP9 WebM, two-pass.
    const vp9 = ['-c:v', 'libvpx-vp9', '-pix_fmt', 'yuv420p', '-b:v', `${webmKbps}k`, '-row-mt', '1', '-passlogfile', log];
    ffmpeg('-i', master, ...vp9, '-pass', '1', '-an', '-f', 'null', '/dev/null');
    ffmpeg('-i', master, ...vp9, '-pass', '2', ...(music ? ['-c:a', 'libopus', '-b:a', '96k'] : ['-an']), `${base}.webm`);

    // JPG poster from the master at the poster frame. The v1 WebP poster is gone, v2 only needs the JPG.
    const at = (timeline.posterFrame / comp.fps).toFixed(4);
    ffmpeg('-i', master, '-vf', `select=eq(n\\,${timeline.posterFrame})`, '-frames:v', '1', '-q:v', '3', `${base}-poster.jpg`);
    console.log(`${base}: poster at frame ${timeline.posterFrame} (${at} s)`);

    for (const f of [`${log}-0.log`, `${log}-0.log.mbtree`]) rmSync(resolve(out, f), {force: true});
  }
}

writeFileSync(resolve(out, 'render.json'), JSON.stringify({footage, cuts: meta, startedAt: new Date(t0).toISOString(), renderedAt: new Date().toISOString()}, null, 2) + '\n');
console.log(`done in ${((Date.now() - t0) / 1000).toFixed(0)} s`);
