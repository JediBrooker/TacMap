import {describe, expect, test} from 'vitest';
import {buildTimeline} from './timeline';
import type {Captions, ClipEntry, ClipManifest, Storyboard} from './types';
import sbJson from '../data/storyboard.json';
import en from '../data/captions/en.json';

const sb = sbJson as Storyboard;
const names = ['signal', 'offline', 'paper', 'symbols', 'night', 'team-ios', 'team-android', 'account', 'sight'];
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
  test('default storyboard is 48 s at 30 fps', () => {
    const t = buildTimeline(sb, manifest10s, en);
    expect(t.totalFrames).toBe(1440);
    expect(t.shots.map(s => s.from)).toEqual([0, 180, 330, 510, 660, 780, 960, 1080, 1230]);
    expect(t.posterFrame).toBe(180 + 75);
  });
  test('non-integer frames per beat round cumulatively', () => {
    expect(buildTimeline({...sb, bpm: 118}, manifest10s, en).totalFrames).toBe(1464);
  });
  test('sides of neighbours are exposed', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect([s[0].prevSide, s[0].nextSide, s[8].nextSide]).toEqual([null, 'right', null]);
  });
  test('end shot uses the tagline caption', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect(s[8].caption).toBe('Offline field maps. Pay once.');
    expect(s[5].clipEntries.map(c => c.device)).toEqual(['ios', 'android']);
  });
  test('unknown clip', () => expect(() => buildTimeline(withClip('paper', 'nope'), manifest10s, en))
    .toThrow('unknown clip "nope" in shot "paper"'));
  test('clip too short', () => expect(() => buildTimeline(sb, withDuration('paper', 3.2), en))
    .toThrow('clip "paper" is 3.20 s; shot "paper" needs 6.00 s'));
  test('film too long', () => expect(() => buildTimeline(withBeats('end', 38), manifest10s, en))
    .toThrow('film is 60.0 s; must be 45–55 s'));
  test('missing caption', () => expect(() => buildTimeline(sb, manifest10s, omit(en, 'night')))
    .toThrow('no caption for shot "night"'));
  test('team shot needs one ios and one android clip', () => expect(() =>
    buildTimeline(sb, withDevice('team-android', 'ios'), en)).toThrow('shot "team" needs one ios and one android clip'));
});
