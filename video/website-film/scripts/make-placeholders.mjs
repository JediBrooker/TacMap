// Generates stand-in clips (public/placeholder-clips/*.mp4 + manifest.json) from real app screens.
// Output is git-ignored. Run `npm run placeholders` before `npm test` on a fresh clone.
import {execFileSync} from 'node:child_process';
import {mkdirSync, readFileSync, writeFileSync} from 'node:fs';
import {dirname, resolve} from 'node:path';
import {fileURLToPath} from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const repo = resolve(root, '../..');
const out = resolve(root, 'public/placeholder-clips');
const screens = resolve(repo, 'site/public/assets/screens');
const font = resolve(repo, 'scripts/fonts/JetBrainsMono-Regular.ttf');
const boards = ['full', 'teaser'].map(id => JSON.parse(readFileSync(resolve(root, `src/data/storyboard-${id}.json`), 'utf8')));

const FPS = 30;
// Some ffmpeg builds (Homebrew's default) have no drawtext filter; the label is nice to have, not required.
const hasDrawtext = execFileSync('ffmpeg', ['-hide_banner', '-filters']).toString().includes(' drawtext ');
if (!hasDrawtext) console.log('ffmpeg has no drawtext filter, placeholders will have no id label');
const images = ['hud.jpg', 'layers.jpg', 'symbols.jpg', 'unit-sync.jpg'];
const secondsPerBeat = 60 / boards[0].bpm;

// One clip per id, long enough for the latest point any shot (in either cut) plays it to: clipStart + shot length.
const longest = new Map();
for (const sb of boards)
  for (const shot of sb.shots)
    for (const id of shot.clips) longest.set(id, Math.max(longest.get(id) ?? 0, (shot.clipStart ?? 0) + shot.beats * secondsPerBeat));

mkdirSync(out, {recursive: true});
const clips = {};
let n = 0;
for (const [id, seconds] of longest) {
    const device = id.endsWith('-android') ? 'android' : 'ios';
    const [w, h] = device === 'android' ? [1080, 2400] : [1080, 2340];
    const duration = Math.round((seconds + 0.5) * FPS) / FPS;
    const frames = Math.round(duration * FPS);
    const vf = [
      `scale=${w * 2}:${h * 2}:force_original_aspect_ratio=increase`,
      `crop=${w * 2}:${h * 2}`,
      `zoompan=z='1+0.03*on/${frames}':x='iw/2-iw/zoom/2':y='ih/2-ih/zoom/2':d=1:s=${w}x${h}:fps=${FPS}`,
      ...(hasDrawtext ? [`drawtext=fontfile=${font}:text='PLACEHOLDER · ${id}':fontcolor=white:fontsize=56:box=1:boxcolor=black@0.6:boxborderw=20:x=(w-text_w)/2:y=h*0.08`] : []),
      'format=yuv420p',
    ].join(',');
    execFileSync('ffmpeg', [
      '-y', '-loglevel', 'error', '-loop', '1', '-framerate', String(FPS),
      '-i', resolve(screens, images[n++ % images.length]),
      '-vf', vf, '-frames:v', String(frames), '-r', String(FPS),
      '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '23', '-movflags', '+faststart',
      resolve(out, `${id}.mp4`),
    ]);
    clips[id] = {
      file: `placeholder-clips/${id}.mp4`, device, size: [w, h], duration,
      placeholder: true, cuts: id === 'paper' ? [2.0, 3.5] : [],
      taps: [{t: 1.0, x: 0.5, y: 0.5}], source: null,
    };
}
writeFileSync(resolve(out, 'manifest.json'), JSON.stringify({version: 1, fps: 30, clips}, null, 2) + '\n');
console.log(`wrote ${Object.keys(clips).length} placeholder clips to ${out}`);
