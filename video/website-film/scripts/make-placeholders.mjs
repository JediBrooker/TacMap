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
const sb = JSON.parse(readFileSync(resolve(root, 'src/data/storyboard.json'), 'utf8'));

const FPS = 30;
const images = ['hud.jpg', 'layers.jpg', 'symbols.jpg', 'unit-sync.jpg'];
const android = new Set(['signal', 'team-android']);
const secondsPerBeat = 60 / sb.bpm;

mkdirSync(out, {recursive: true});
const clips = {};
let n = 0;
for (const shot of sb.shots) {
  for (const id of shot.clips) {
    const device = android.has(id) ? 'android' : 'ios';
    const [w, h] = device === 'android' ? [1080, 2400] : [1080, 2340];
    const duration = Math.round((shot.beats * secondsPerBeat + 0.5) * FPS) / FPS;
    const frames = Math.round(duration * FPS);
    const vf = [
      `scale=${w * 2}:${h * 2}:force_original_aspect_ratio=increase`,
      `crop=${w * 2}:${h * 2}`,
      `zoompan=z='1+0.03*on/${frames}':x='iw/2-iw/zoom/2':y='ih/2-ih/zoom/2':d=1:s=${w}x${h}:fps=${FPS}`,
      `drawtext=fontfile=${font}:text='PLACEHOLDER · ${id}':fontcolor=white:fontsize=56:box=1:boxcolor=black@0.6:boxborderw=20:x=(w-text_w)/2:y=h*0.08`,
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
}
writeFileSync(resolve(out, 'manifest.json'), JSON.stringify({version: 1, fps: 30, clips}, null, 2) + '\n');
console.log(`wrote ${Object.keys(clips).length} placeholder clips to ${out}`);
