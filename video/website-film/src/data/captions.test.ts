import {expect, test} from 'vitest';
import en from './captions/en.json';
import fullBoard from './storyboard-full.json';
import teaserBoard from './storyboard-teaser.json';
import {fitsOneLine} from '../lib/caption';
import {layoutFor, teamLayoutFor} from '../lib/layout';
import type {Storyboard} from '../lib/types';

const captions = en as Record<string, string>;
const boards = [fullBoard, teaserBoard] as unknown as Storyboard[];

test('the on-screen labels name the demonstrated features', () => {
  expect(en).toEqual({
    symbols: 'NATO APP-6 Symbology',
    room: 'Unit Sync · Team Rooms',
    'team-live': 'Unit Sync · Shared Locations',
    'team-updates': 'Unit Sync · Symbol Sharing',
    encryption: 'End-to-End Encryption',
    readout: 'Coordinate Formats',
    track: 'Track Recording',
    heatmap: 'Terrain Heat-map',
    sight: 'Elevation Profile',
    rings: 'Range Rings',
    drawings: 'Drawings',
    paper: 'PDF Calibration',
    geopdf: 'GeoPDF Import',
    't-symbols': 'NATO APP-6 Symbology',
    't-team': 'Unit Sync · Shared Locations',
    't-encryption': 'End-to-End Encryption',
    't-heatmap': 'Terrain Heat-map',
    't-sight': 'Elevation Profile',
    't-paper': 'PDF Calibration',
    tagline: 'Offline field maps. Pay once.',
  });
});

test('every shot of both cuts has a caption, none over 30 characters', () => {
  for (const sb of boards)
    for (const shot of sb.shots) {
      const text = captions[shot.kind === 'end' ? 'tagline' : shot.id];
      expect(text, `${sb.id}/${shot.id}`).toBeTruthy();
    }
  for (const [id, text] of Object.entries(captions)) expect(text.length, id).toBeLessThanOrEqual(30);
});

test('every caption fits one line in both layouts', () => {
  for (const sb of boards)
    for (const shot of sb.shots.filter(s => s.kind !== 'end')) {
      const text = captions[shot.id];
      for (const k of ['wide', 'tall'] as const) {
        const box = shot.kind === 'team' ? teamLayoutFor(k).caption : layoutFor(k).caption;
        expect(fitsOneLine(text, box.fontSize, box.width), `${sb.id}/${shot.id}/${k}`).toBe(true);
      }
    }
});
