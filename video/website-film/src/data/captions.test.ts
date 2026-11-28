import {expect, test} from 'vitest';
import en from './captions/en.json';
import fullBoard from './storyboard-full.json';
import teaserBoard from './storyboard-teaser.json';
import {fitsOneLine} from '../lib/caption';
import {layoutFor, teamLayoutFor} from '../lib/layout';
import type {Storyboard} from '../lib/types';

const captions = en as Record<string, string>;
const boards = [fullBoard, teaserBoard] as unknown as Storyboard[];

test('en captions are the exact approved strings', () => {
  expect(en).toEqual({
    symbols: 'Your plan, on the map.',
    room: 'Start a team room in seconds.',
    'team-live': 'See your team, live.',
    'team-updates': 'Add it once. Everyone sees it.',
    encryption: 'End-to-end encrypted.',
    readout: 'MGRS, lat/long or UTM.',
    track: "Record where you've been.",
    heatmap: 'Read the terrain at a glance.',
    sight: 'See what you can see.',
    rings: 'Range rings in a tap.',
    drawings: 'Draw the plan.',
    paper: 'Any paper map, calibrated.',
    geopdf: 'GeoPDFs just work.',
    't-symbols': 'Your plan, on the map.',
    't-team': 'See your team, live.',
    't-encryption': 'End-to-end encrypted.',
    't-heatmap': 'Read the terrain at a glance.',
    't-sight': 'See what you can see.',
    't-paper': 'Any paper map, calibrated.',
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
