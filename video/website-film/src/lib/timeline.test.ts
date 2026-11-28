import {describe, expect, test} from 'vitest';
import {buildTimeline} from './timeline';
import {PUSH_FRAMES, TURN_FRAMES, pushIn} from './motion';
import type {Captions, ClipEntry, ClipManifest, Storyboard} from './types';
import fullJson from '../data/storyboard-full.json';
import teaserJson from '../data/storyboard-teaser.json';
import en from '../data/captions/en.json';

const sb = fullJson as unknown as Storyboard;
const teaser = teaserJson as unknown as Storyboard;
const names = ['symbols', 'room', 'team-ios', 'team-android', 'readout', 'track', 'heatmap', 'sight', 'rings', 'drawings', 'paper', 'geopdf'];
const entry = (name: string, duration = 30): ClipEntry => ({
  file: `clips/${name}.mp4`,
  device: name === 'team-android' ? 'android' : 'ios',
  size: [1080, 2340], duration, placeholder: true, cuts: [], taps: [], source: null,
});
const manifest10s: ClipManifest = {
  version: 1, fps: 30, clips: Object.fromEntries(names.map(n => [n, entry(n)])),
};
const withClip = (shot: string, clip: string): Storyboard =>
  ({...sb, shots: sb.shots.map(s => (s.id === shot ? {...s, clips: [clip]} : s))});
const withDuration = (clip: string, duration: number): ClipManifest =>
  ({...manifest10s, clips: {...manifest10s.clips, [clip]: entry(clip, duration)}});
const withBeats = (shot: string, beats: number): Storyboard =>
  ({...sb, shots: sb.shots.map(s => (s.id === shot ? {...s, beats} : s))});
const withDevice = (clip: string, device: 'ios' | 'android'): ClipManifest =>
  ({...manifest10s, clips: {...manifest10s.clips, [clip]: {...entry(clip), device}}});
const omit = (c: Captions, key: string): Captions => {
  const {[key]: _, ...rest} = c;
  return rest;
};

describe('buildTimeline', () => {
  test('full storyboard builds within its range', () => {
    const t = buildTimeline(sb, manifest10s, en);
    expect(t.totalFrames).toBe(264 * 15);
    expect(t.shots.map(s => s.id)).toEqual(['symbols', 'room', 'team-live', 'team-updates', 'encryption', 'readout', 'track',
      'heatmap', 'sight', 'rings', 'drawings', 'paper', 'geopdf', 'end']);
    expect(t.shots[1].from).toBe(16 * 15);
  });
  test('teaser storyboard builds within its range', () => {
    const t = buildTimeline(teaser, manifest10s, en);
    expect(t.totalFrames).toBe(66 * 15);
    expect(t.shots.map(s => s.id)).toEqual(['t-symbols', 't-team', 't-encryption', 't-heatmap', 't-sight', 't-paper', 'end']);
    expect(t.shots[1].caption).toBe('See your team, live.');
  });
  test('range comes from the storyboard', () =>
    expect(() => buildTimeline({...teaser, durationRange: [60, 70]}, manifest10s, en))
      .toThrow('film "teaser" is 33.0 s; must be 60–70 s'));
  test('non-integer frames per beat round cumulatively', () => {
    expect(buildTimeline({...sb, bpm: 118}, manifest10s, en).totalFrames).toBe(Math.round(264 * 30 * 60 / 118));
  });
  test('first and last shots have no neighbour on their open side', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect([s[0].prevSide === null, s[0].nextSide !== null, s[13].nextSide === null]).toEqual([true, true, true]);
  });
  test('end shot uses the tagline caption', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect(s[13].caption).toBe('Offline field maps. Pay once.');
    expect(s[2].clipEntries.map(c => c.device)).toEqual(['ios', 'android']);
  });
  test('unknown clip', () => expect(() => buildTimeline(withClip('paper', 'nope'), manifest10s, en))
    .toThrow('unknown clip "nope" in shot "paper"'));
  test('clip too short', () => expect(() => buildTimeline(sb, withDuration('paper', 3.2), en))
    .toThrow('clip "paper" is 3.20 s; shot "paper" needs 20.00 s'));
  test('film too long', () => expect(() => buildTimeline(withBeats('end', 60), manifest10s, en))
    .toThrow('film "full" is 155.0 s; must be 120–150 s'));
  test('missing caption', () => expect(() => buildTimeline(sb, manifest10s, omit(en, 'track')))
    .toThrow('no caption for shot "track"'));
  test('team shot refuses pushIns, it would ignore them', () => {
    const bad: Storyboard = {...sb, shots: sb.shots.map(s => (s.id === 'team-live' ? {...s, pushIns: [{at: 1, hold: 1, rect: [0, 0, 1, 1] as [number, number, number, number]}]} : s))};
    expect(() => buildTimeline(bad, manifest10s, en)).toThrow('shot "team-live" is a team shot, which ignores pushIns');
  });
  test('team shot needs one ios and one android clip', () => expect(() =>
    buildTimeline(sb, withDevice('team-android', 'ios'), en)).toThrow('shot "team-live" needs one ios and one android clip'));
});

describe('storyboard push-ins', () => {
  const secondsPerBeat = 60 / sb.bpm;
  test('team shots carry none, and each rect (once there are any) is on screen', () => {
    for (const board of [sb, teaser])
      for (const s of board.shots) {
        if (s.kind === 'team') expect(s.pushIns).toEqual([]);
        for (const p of s.pushIns) {
          const [x, y, w, h] = p.rect;
          expect(Math.min(x, y)).toBeGreaterThanOrEqual(0);
          expect(w).toBeGreaterThan(0); expect(h).toBeGreaterThan(0);
          expect(x + w).toBeLessThanOrEqual(1); expect(y + h).toBeLessThanOrEqual(1);
          expect(p.at * sb.fps).toBeGreaterThanOrEqual(TURN_FRAMES);
          expect(p.at).toBeLessThan(s.beats * secondsPerBeat - 1);
          expect(p.hold).toBeGreaterThan(0);
        }
      }
  });
  test('pushIn is back to 1x after a push finishes', () => {
    const pushes = [{at: 2, hold: 1, rect: [0.1, 0.1, 0.5, 0.2] as [number, number, number, number]}];
    const end = 2 * sb.fps + PUSH_FRAMES + sb.fps + PUSH_FRAMES;
    expect(pushIn(Math.round(end) + 1, sb.fps, pushes).scale).toBe(1);
  });
});
