import {existsSync, readFileSync} from 'node:fs';
import {resolve} from 'node:path';
import {describe, expect, test} from 'vitest';
import {buildTimeline} from './timeline';
import type {ClipManifest, Storyboard} from './types';
import sbJson from '../data/storyboard.json';
import en from '../data/captions/en.json';

const publicDir = resolve(__dirname, '../../public');
const manifests = ['placeholder-clips/manifest.json', 'clips/manifest.json'];
const present = manifests.filter(m => existsSync(resolve(publicDir, m)));

describe('clip manifests', () => {
  test('at least one manifest exists (run `npm run placeholders` on a fresh clone)', () => {
    expect(present.length).toBeGreaterThan(0);
  });

  test.each(present)('%s builds a timeline and every file exists', rel => {
    const manifest = JSON.parse(readFileSync(resolve(publicDir, rel), 'utf8')) as ClipManifest;
    expect(() => buildTimeline(sbJson as Storyboard, manifest, en)).not.toThrow();
    for (const [id, clip] of Object.entries(manifest.clips)) {
      expect(existsSync(resolve(publicDir, clip.file)), `${id}: ${clip.file}`).toBe(true);
    }
  });
});
