import {describe, expect, test} from 'vitest';
import {buildTimeline} from './timeline';
import type {Captions, ClipEntry, ClipManifest, Storyboard} from './types';
import fullJson from '../data/storyboard-full.json';
import teaserJson from '../data/storyboard-teaser.json';
import en from '../data/captions/en.json';

const sb = fullJson as unknown as Storyboard;
const teaser = teaserJson as unknown as Storyboard;
const names = ['symbols', 'room', 'team-live-ios', 'team-live-android', 'team-updates-ios', 'team-updates-android',
  'encryption-ios', 'encryption-android', 'readout', 'track', 'heatmap', 'sight', 'rings', 'drawings', 'paper', 'geopdf'];
const entry = (name: string, duration = 30): ClipEntry => ({
  file: `clips/${name}.mp4`,
  device: name.endsWith('-android') ? 'android' : 'ios',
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
    expect(t.totalFrames).toBe(249 * 15);
    expect(t.shots.map(s => s.id)).toEqual(['symbols', 'room', 'team-live', 'team-updates', 'encryption', 'readout', 'track',
      'heatmap', 'sight', 'rings', 'drawings', 'paper', 'geopdf', 'end']);
    expect(t.shots[1].from).toBe(14 * 15);
  });
  test('teaser storyboard builds within its range', () => {
    const t = buildTimeline(teaser, manifest10s, en);
    expect(t.totalFrames).toBe(74 * 15);
    expect(t.shots.map(s => s.id)).toEqual(['t-symbols', 't-team', 't-encryption', 't-heatmap', 't-sight', 't-paper', 'end']);
    expect(t.shots[1].caption).toBe('Unit Sync · Shared Locations');
  });
  test('range comes from the storyboard', () =>
    expect(() => buildTimeline({...teaser, durationRange: [60, 70]}, manifest10s, en))
      .toThrow('film "teaser" is 37.0 s; must be 60–70 s'));
  test('non-integer frames per beat round cumulatively', () => {
    expect(buildTimeline({...sb, bpm: 118}, manifest10s, en).totalFrames).toBe(Math.round(249 * 30 * 60 / 118));
  });
  test('shots carry no side, the phone has one place', () => {
    for (const s of buildTimeline(sb, manifest10s, en).shots) expect(Object.keys(s)).not.toContain('prevSide');
  });
  test('end shot uses the tagline caption', () => {
    const s = buildTimeline(sb, manifest10s, en).shots;
    expect(s[13].caption).toBe('Offline field maps. Pay once.');
    expect(s[2].clipEntries.map(c => c.device)).toEqual(['ios', 'android']);
  });
  test('unknown clip', () => expect(() => buildTimeline(withClip('paper', 'nope'), manifest10s, en))
    .toThrow('unknown clip "nope" in shot "paper"'));
  test('clip too short', () => expect(() => buildTimeline(sb, withDuration('paper', 3.2), en))
    .toThrow('clip "paper" is 3.20 s; shot "paper" needs 18.00 s'));
  test('film too long', () => expect(() => buildTimeline(withBeats('end', 66), manifest10s, en))
    .toThrow('film "full" is 150.5 s; must be 120–150 s'));
  test('missing caption', () => expect(() => buildTimeline(sb, manifest10s, omit(en, 'track')))
    .toThrow('no caption for shot "track"'));
  test('team shots take callouts now, one per device', () => {
    const ok: Storyboard = {...sb, shots: sb.shots.map(s => (s.id === 'team-live'
      ? {...s, callouts: [{at: 2, hold: 1, rect: [0.05, 0.3, 0.5, 0.2] as [number, number, number, number], device: 'android' as const}]} : s))};
    expect(buildTimeline(ok, manifest10s, en).shots[2].callouts).toHaveLength(1);
  });
  test('team shot needs one ios and one android clip', () => expect(() =>
    buildTimeline(sb, withDevice('team-live-android', 'ios'), en)).toThrow('shot "team-live" needs one ios and one android clip'));
});

const withClipStart = (board: Storyboard, shot: string, clipStart: number): Storyboard =>
  ({...board, shots: board.shots.map(s => (s.id === shot ? {...s, clipStart} : s))});

describe('music fade-out', () => {
  const withFade = (fadeOutSeconds: number): Storyboard => ({...sb, music: {...sb.music!, fadeOutSeconds}});
  test('the full cut fades over 4 s and builds', () => {
    expect(sb.music?.fadeOutSeconds).toBe(4);
    expect(() => buildTimeline(withFade(124.5), manifest10s, en)).not.toThrow();
  });
  test('a fade that would mute or overrun the cut is refused', () => {
    expect(() => buildTimeline(withFade(-1), manifest10s, en))
      .toThrow('film "full" music.fadeOutSeconds is -1; must be more than 0 and at most 124.5 s');
    expect(() => buildTimeline(withFade(0), manifest10s, en)).toThrow('music.fadeOutSeconds is 0');
    expect(() => buildTimeline(withFade(125), manifest10s, en)).toThrow('music.fadeOutSeconds is 125');
    expect(() => buildTimeline(withFade(Number.NaN), manifest10s, en)).toThrow('music.fadeOutSeconds is NaN');
  });
});

describe('clipStart', () => {
  test('defaults to 0 and comes through in frames', () => {
    const t = buildTimeline(sb, manifest10s, en);
    expect(t.shots.every(s => s.clipStartFrame === 0)).toBe(true);
    const moved = buildTimeline(withClipStart(sb, 'paper', 2.5), manifest10s, en);
    expect(moved.shots.find(s => s.id === 'paper')!.clipStartFrame).toBe(75);
  });
  test('the teaser starts some shots into their clips', () => {
    const t = buildTimeline(teaser, manifest10s, en);
    expect(t.shots.find(s => s.id === 't-paper')!.clipStartFrame).toBe(Math.round(12.5 * 30));
  });
  test('the clip has to last from clipStart to the end of the shot', () => {
    // paper is 18 s here, so a 20 s clip leaves exactly 2 s to start into
    expect(() => buildTimeline(withClipStart(sb, 'paper', 2), withDuration('paper', 20), en)).not.toThrow();
    expect(() => buildTimeline(withClipStart(sb, 'paper', 2.1), withDuration('paper', 20), en))
      .toThrow('clip "paper" is 20.00 s; shot "paper" needs 18.00 s from 2.10 s');
  });
  test('a team shot checks both clips from the same clipStart', () => {
    // team-live is 9 s; android is the short one
    expect(() => buildTimeline(withClipStart(sb, 'team-live', 2), withDuration('team-live-android', 10), en))
      .toThrow('clip "team-live-android" is 10.00 s; shot "team-live" needs 9.00 s from 2.00 s');
  });
  test('negative or non-numbers are refused', () => {
    expect(() => buildTimeline(withClipStart(sb, 'paper', -0.5), manifest10s, en))
      .toThrow('shot "paper" has clipStart -0.5; must be 0 or more');
    expect(() => buildTimeline(withClipStart(sb, 'paper', Number.NaN), manifest10s, en))
      .toThrow('shot "paper" has clipStart NaN; must be 0 or more');
  });
  test('the end card has no clip to start into', () => {
    expect(() => buildTimeline(withClipStart(sb, 'end', 1), manifest10s, en))
      .toThrow('shot "end" has no clip to start into');
  });
});
