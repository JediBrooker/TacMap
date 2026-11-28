import {existsSync, readFileSync} from 'node:fs';
import {resolve} from 'node:path';
import {describe, expect, test} from 'vitest';
import {buildTimeline} from './timeline';
import type {ClipManifest, Storyboard} from './types';
import fullJson from '../data/storyboard-full.json';
import teaserJson from '../data/storyboard-teaser.json';
import en from '../data/captions/en.json';

const publicDir = resolve(__dirname, '../../public');
const manifests = ['placeholder-clips/manifest.json', 'clips/manifest.json'];
const present = manifests.filter(m => existsSync(resolve(publicDir, m)));

describe('clip manifests', () => {
  test('at least one manifest exists (run `npm run placeholders` on a fresh clone)', () => {
    expect(present.length).toBeGreaterThan(0);
  });

  test.each(present)('%s: every file exists', rel => {
    const manifest = JSON.parse(readFileSync(resolve(publicDir, rel), 'utf8')) as ClipManifest;
    for (const [id, clip] of Object.entries(manifest.clips)) {
      expect(existsSync(resolve(publicDir, clip.file)), `${id}: ${clip.file}`).toBe(true);
    }
  });

  // The committed real manifest is still the v1 clip set until Task 7, so only the placeholders have to build.
  const placeholder = 'placeholder-clips/manifest.json';
  test.skipIf(!present.includes(placeholder))('placeholder manifest builds both timelines', () => {
    const manifest = JSON.parse(readFileSync(resolve(publicDir, placeholder), 'utf8')) as ClipManifest;
    expect(() => buildTimeline(fullJson as unknown as Storyboard, manifest, en)).not.toThrow();
    expect(() => buildTimeline(teaserJson as unknown as Storyboard, manifest, en)).not.toThrow();
  });
});
