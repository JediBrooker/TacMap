import {expect, test} from 'vitest';
import {layoutFor, teamLayoutFor} from './layout';
import {
  CROSSFADE_FRAMES, EXIT_FRAMES, PUSH_FRAMES, TEAM_EASE_FRAMES, exitFade, heldFrame, loopSeamOpacity, musicVolume,
  phonePose, pushIn, pushView, screenCrossfade, teamBlend, teamPoses,
} from './motion';
import type {ClipEntry, TimelineShot} from './types';

const L = layoutFor('wide');
const range = (from: number, to: number) => Array.from({length: to - from}, (_, i) => from + i);

test('phone never moves inside a shot', () => {
  for (const k of ['wide', 'tall'] as const) {
    const ps = range(0, 300).map(f => phonePose(f, 300, layoutFor(k)));
    expect(new Set(ps.map(p => JSON.stringify(p))).size).toBe(1);
  }
});

test('the phone rests at the layout place, flat and full size', () => {
  expect(phonePose(0, 300, L)).toEqual({x: L.phoneX, y: L.phoneY, scale: 1});
});

test('team blend eases only at a boundary with a non-team shot', () => {
  expect(TEAM_EASE_FRAMES).toBe(15);
  expect(teamBlend(0, 300, false, true)).toBe(0);
  expect(teamBlend(15, 300, false, true)).toBe(1);
  expect(teamBlend(0, 300, true, true)).toBe(1);
  expect(teamBlend(299, 300, true, true)).toBe(1);
  // and back out at the end when the next shot is a single phone
  expect(teamBlend(299, 300, true, false)).toBe(0);
  expect(teamBlend(299 - 15, 300, true, false)).toBe(1);
  // still for the whole middle
  for (const f of range(15, 285)) expect(teamBlend(f, 300, false, false)).toBe(1);
  // and it really eases, never jumps
  const ramp = range(0, 16).map(f => teamBlend(f, 300, false, true));
  ramp.slice(1).forEach((v, i) => expect(v).toBeGreaterThan(ramp[i]));
});

test('screen crossfades in over 8 frames', () => {
  expect(CROSSFADE_FRAMES).toBe(8);
  expect(screenCrossfade(0, 300)).toBe(0);
  expect(screenCrossfade(4, 300)).toBeCloseTo(0.5);
  expect(screenCrossfade(8, 300)).toBe(1);
  expect(screenCrossfade(299, 300)).toBe(1);
});

test('a phone fades out over its last frames before the end card', () => {
  expect(exitFade(300 - 1 - EXIT_FRAMES, 300)).toBe(1);
  expect(exitFade(299, 300)).toBe(0);
  expect(exitFade(0, 300)).toBe(1);
});

const clip = (device: 'ios' | 'android'): ClipEntry => ({
  file: `clips/${device}.mp4`, device, size: device === 'ios' ? [1080, 2340] : [1080, 2400], duration: 30,
  placeholder: true, cuts: [], taps: [], source: null,
});
const shot = (kind: TimelineShot['kind'], clips: ClipEntry[], durationInFrames = 240): TimelineShot => ({
  id: kind, kind, beats: durationInFrames / 15, clips: clips.map(c => c.file), pushIns: [], from: 0,
  durationInFrames, caption: '', clipEntries: clips,
});

test('the held frame is the previous shot\'s last frame on the same device', () => {
  const ios = clip('ios');
  const android = clip('android');
  expect(heldFrame(null, 'ios')).toBeNull();
  expect(heldFrame(shot('end', []), 'ios')).toBeNull();
  expect(heldFrame(shot('phone', [ios], 240), 'ios')).toEqual({clip: ios, frame: 239, pushIns: []});
  expect(heldFrame(shot('phone', [ios], 240), 'android')).toBeNull();
  expect(heldFrame(shot('team', [ios, android], 180), 'android')).toEqual({clip: android, frame: 179, pushIns: []});
});

test('team phones: the iPhone starts at the single phone place, the pair ends side by side', () => {
  for (const k of ['wide', 'tall'] as const) {
    const S = layoutFor(k);
    const T = teamLayoutFor(k);
    const [ios0, android0] = teamPoses(0, S, T);
    // exactly the single phone at blend 0, so the cut into the team shot is invisible
    expect(ios0).toEqual(phonePose(0, 1, S));
    expect(android0.x).toBeGreaterThan(S.width / 2 + T.offsetX);
    const [ios1, android1] = teamPoses(1, S, T);
    expect(ios1.x).toBeCloseTo(S.width / 2 - T.offsetX, 6);
    expect(android1.x).toBeCloseTo(S.width / 2 + T.offsetX, 6);
    for (const p of [ios1, android1]) {
      expect(p.y).toBeCloseTo(T.phoneY, 6);
      expect(p.scale * S.phoneHeight).toBeCloseTo(T.phoneHeight, 6);
    }
  }
});

test('push-in reaches target and returns', () => {
  expect(PUSH_FRAMES).toBe(20);
  const p = [{at: 1, hold: 1, rect: [0.35, 0.05, 0.3, 0.1] as [number, number, number, number]}];
  expect(pushIn(29, 30, p).scale).toBe(1);
  // x is centred on the rect; the rect is near the top, so y clamps to the top edge (origin 0)
  expect(pushIn(30 + 20, 30, p)).toMatchObject({scale: 2.4, originX: 0.5, originY: 0});
  expect(pushIn(30 + 20 + 30 + 20, 30, p).scale).toBe(1);
});

type Rect = [number, number, number, number];
const inside = (r: Rect, view: Rect) => {
  const eps = 1e-9;
  return r[0] >= view[0] - eps && r[1] >= view[1] - eps
    && r[0] + r[2] <= view[0] + view[2] + eps && r[1] + r[3] <= view[1] + view[3] + eps;
};
const onScreen = (view: Rect) => view[0] >= -1e-9 && view[1] >= -1e-9
  && view[0] + view[2] <= 1 + 1e-9 && view[1] + view[3] <= 1 + 1e-9;

test('a mid-screen push-in centres on its rect', () => {
  const rect: Rect = [0.35, 0.45, 0.3, 0.1];
  const v = pushView(pushIn(50, 30, [{at: 1, hold: 1, rect}]));
  expect(v[0] + v[2] / 2).toBeCloseTo(0.5, 9);
  expect(v[1] + v[3] / 2).toBeCloseTo(0.5, 9);
});

test('edge rects stay fully on screen through the whole push-in', () => {
  const rects: Rect[] = [
    [0.15, 0, 0.72, 0.035],   // touching the top, like the MGRS readout
    [0.2, 0.96, 0.6, 0.04],   // touching the bottom
    [0, 0.4, 0.3, 0.1],       // touching the left
    [0.8, 0.5, 0.2, 0.2],     // touching the right
    [0, 0, 0.1, 0.1],         // a corner, max zoom
    [0.4, 0.4, 0.05, 0.05],   // tiny, caps at max zoom
  ];
  for (const rect of rects) {
    const p = [{at: 1, hold: 1, rect}];
    for (let f = 30; f <= 30 + 20 + 30 + 20; f++) {
      const v = pushView(pushIn(f, 30, p));
      expect(onScreen(v)).toBe(true);
      expect(inside(rect, v)).toBe(true);
    }
  }
  // the top-edge one really does push in, about the top edge
  const top = pushIn(50, 30, [{at: 1, hold: 1, rect: rects[0]}]);
  expect(top.scale).toBeCloseTo(0.9 / 0.72, 9);
  expect(top.originY).toBe(0);
});

test('a rect wider than the push fill never zooms out', () => {
  expect(pushIn(50, 30, [{at: 1, hold: 1, rect: [0.02, 0.3, 0.96, 0.2]}]).scale).toBe(1);
});

test('the film starts and ends on solid void for a seamless loop', () => {
  const total = 1440;
  expect(loopSeamOpacity(0, total)).toBe(1);
  expect(loopSeamOpacity(total - 1, total)).toBe(1);
  for (let f = 1; f < 12; f++) {
    expect(loopSeamOpacity(f, total)).toBeLessThan(loopSeamOpacity(f - 1, total));
    expect(loopSeamOpacity(f, total)).toBeGreaterThan(0);
  }
  for (const f of [12, 100, 700, total - 21]) expect(loopSeamOpacity(f, total)).toBe(0);
  for (let f = total - 20; f < total; f++) {
    expect(loopSeamOpacity(f, total)).toBeGreaterThan(loopSeamOpacity(f - 1, total));
  }
});

test('music fades in over 15 frames and out over the last 45', () => {
  expect(musicVolume(0, 1560)).toBe(0);
  expect(musicVolume(15, 1560)).toBe(1);
  expect(musicVolume(700, 1560)).toBe(1);
  expect(musicVolume(1559 - 45, 1560)).toBe(1);
  expect(musicVolume(1559 - 22.5, 1560)).toBeCloseTo(0.5);
  expect(musicVolume(1559, 1560)).toBe(0);
});
