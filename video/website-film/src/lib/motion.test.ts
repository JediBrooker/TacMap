import {expect, test} from 'vitest';
import {layoutFor, teamLayoutFor} from './layout';
import {
  CROSSFADE_FRAMES, EXIT_FRAMES, TEAM_EASE_FRAMES, exitFade, heldFrame, loopSeamOpacity, musicVolume,
  phonePose, screenCrossfade, teamBlend, teamPoses,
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
const shot = (kind: TimelineShot['kind'], clips: ClipEntry[], durationInFrames = 240, clipStartFrame = 0): TimelineShot => ({
  id: kind, kind, beats: durationInFrames / 15, clips: clips.map(c => c.file), callouts: [], from: 0,
  durationInFrames, caption: '', clipEntries: clips, clipStartFrame,
});

test('the held frame is the previous shot\'s last frame on the same device', () => {
  const ios = clip('ios');
  const android = clip('android');
  expect(heldFrame(null, 'ios')).toBeNull();
  expect(heldFrame(shot('end', []), 'ios')).toBeNull();
  expect(heldFrame(shot('phone', [ios], 240), 'ios')).toEqual({clip: ios, frame: 239, startFrame: 0});
  expect(heldFrame(shot('phone', [ios], 240), 'android')).toBeNull();
  expect(heldFrame(shot('team', [ios, android], 180), 'android')).toEqual({clip: android, frame: 179, startFrame: 0});
});

test('a held frame from a shot that started into its clip keeps that offset', () => {
  const ios = clip('ios');
  // shot played clip frames 60..299, so its last frame on screen was clip frame 299
  const held = heldFrame(shot('phone', [ios], 240, 60), 'ios');
  expect(held).toEqual({clip: ios, frame: 239, startFrame: 60});
  expect(held!.startFrame + held!.frame).toBe(299);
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
  // a cut can ask for a longer fade-out
  expect(musicVolume(1559 - 120, 1560, 120)).toBe(1);
  expect(musicVolume(1559 - 60, 1560, 120)).toBeCloseTo(0.5);
  expect(musicVolume(1559, 1560, 120)).toBe(0);
});
