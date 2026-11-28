import {describe, expect, test} from 'vitest';
import {buildTimeline} from './timeline';
import {PUSH_FRAMES, TURN_FRAMES, pushIn} from './motion';
import type {Captions, ClipEntry, ClipManifest, Storyboard} from './types';
import sbJson from '../data/storyboard.json';
import en from '../data/captions/en.json';

const sb = sbJson as Storyboard;
const names = ['signal', 'offline', 'paper', 'symbols', 'rescue', 'night', 'team-ios', 'team-android', 'account', 'sight'];
const entry = (name: string, duration = 10): ClipEntry => ({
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
  test('default storyboard is 52 s at 30 fps', () => {
    const t = buildTimeline(sb, manifest10s, en);
    expect(t.totalFrames).toBe(1560);
    expect(t.shots.map(s => s.id)).toEqual(
      ['signal', 'offline', 'paper', 'symbols', 'rescue', 'night', 'team', 'account', 'sight', 'end']);
    expect(t.shots.map(s => s.from)).toEqual([0, 180, 330, 480, 630, 780, 900, 1080, 1200, 1350]);
    expect(t.posterFrame).toBe(180 + 75);
  });
  test('non-integer frames per beat round cumulatively', () => {
    expect(buildTimeline({...sb, bpm: 118}, manifest10s, en).totalFrames).toBe(1586);
  });
  test('sides of neighbours are exposed', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect([s[0].prevSide, s[0].nextSide, s[9].nextSide]).toEqual([null, 'right', null]);
    // military symbols right, SAR markers left, night right: phone shots keep alternating
    expect([s[3].side, s[4].prevSide, s[4].side, s[4].nextSide]).toEqual(['right', 'right', 'left', 'right']);
  });
  test('end shot uses the tagline caption', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect(s[9].caption).toBe('Offline field maps. Pay once.');
    expect(s[6].clipEntries.map(c => c.device)).toEqual(['ios', 'android']);
  });
  test('unknown clip', () => expect(() => buildTimeline(withClip('paper', 'nope'), manifest10s, en))
    .toThrow('unknown clip "nope" in shot "paper"'));
  test('clip too short', () => expect(() => buildTimeline(sb, withDuration('paper', 3.2), en))
    .toThrow('clip "paper" is 3.20 s; shot "paper" needs 5.00 s'));
  test('film too long', () => expect(() => buildTimeline(withBeats('end', 30), manifest10s, en))
    .toThrow('film is 60.0 s; must be 45–55 s'));
  test('missing caption', () => expect(() => buildTimeline(sb, manifest10s, omit(en, 'night')))
    .toThrow('no caption for shot "night"'));
  test('team shot refuses pushIns, it would ignore them', () => {
    const bad: Storyboard = {...sb, shots: sb.shots.map(s => (s.id === 'team' ? {...s, pushIns: [{at: 1, hold: 1, rect: [0, 0, 1, 1] as [number, number, number, number]}]} : s))};
    expect(() => buildTimeline(bad, manifest10s, en)).toThrow('shot "team" is a team shot, which ignores pushIns');
  });
  test('team shot needs one ios and one android clip', () => expect(() =>
    buildTimeline(sb, withDevice('team-android', 'ios'), en)).toThrow('shot "team" needs one ios and one android clip'));
});

describe('storyboard push-ins', () => {
  const secondsPerBeat = 60 / sb.bpm;
  test('the shots the brief asks for have one, and only phone shots do', () => {
    const withPush = sb.shots.filter(s => s.pushIns.length > 0).map(s => s.id);
    expect(withPush).toEqual(['offline', 'paper', 'rescue', 'account', 'sight']);
    for (const s of sb.shots.filter(s => s.pushIns.length > 0)) expect(s.kind).toBe('phone');
  });
  test('each rect is on screen and each push starts after the turn in and before the shot ends', () => {
    for (const s of sb.shots) {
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
  test('sight is back to 1x for a second before the turn out, so the red Blocked line reads whole', () => {
    const sight = sb.shots.find(s => s.id === 'sight')!;
    const shotFrames = sight.beats * secondsPerBeat * sb.fps;
    for (const p of sight.pushIns) {
      const end = p.at * sb.fps + PUSH_FRAMES + p.hold * sb.fps + PUSH_FRAMES;
      expect(end).toBeLessThanOrEqual(shotFrames - 1 - TURN_FRAMES - sb.fps);
      expect(pushIn(Math.round(end) + 1, sb.fps, sight.pushIns).scale).toBe(1);
    }
  });
});
