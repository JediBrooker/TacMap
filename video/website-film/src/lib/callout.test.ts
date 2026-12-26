import {describe, expect, test} from 'vitest';
import {CALLOUT_FRAMES, MAX_CALLOUT_SCALE, MIN_CALLOUT_SCALE, WIDE_TEAM_SIDE_MIN, calloutBox, calloutStyle, maxScaleFor} from './callout';
import {layoutFor, phoneBoxFor, teamLayoutFor, type Box, type LayoutKind} from './layout';
import {CROSSFADE_FRAMES, TEAM_EASE_FRAMES} from './motion';
import type {Callout, Device, Storyboard} from './types';
import fullJson from '../data/storyboard-full.json';
import teaserJson from '../data/storyboard-teaser.json';

type Rect = [number, number, number, number];
const IOS: [number, number] = [1080, 2340];
const ANDROID: [number, number] = [1080, 2400];
const sizeOf = (d: Device) => (d === 'ios' ? IOS : ANDROID);
const KINDS: LayoutKind[] = ['wide', 'tall'];
/** Room for the card's ring and drop shadow, in frame px. */
const SLACK = 24;

const overlaps = (a: Box, b: Box) =>
  a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height;
const grow = (b: Box, by: number): Box => ({x: b.x - by, y: b.y - by, width: b.width + 2 * by, height: b.height + 2 * by});
/** Where the crop sits on the phone, in frame px. */
const cropOnFrame = (kind: LayoutKind, rect: Rect, device: Device, team: boolean): Box => {
  const {screen} = phoneBoxFor(kind, sizeOf(device), team, device);
  return {x: screen.x + rect[0] * screen.width, y: screen.y + rect[1] * screen.height,
    width: rect[2] * screen.width, height: rect[3] * screen.height};
};

/** What the wide team side column alone would give, worked out here from the layout, not from callout.ts. */
const sideColumnScale = (rect: Rect, device: Device): number => {
  const {phone, screen} = phoneBoxFor('wide', sizeOf(device), true, device);
  const L = layoutFor('wide');
  const T = teamLayoutFor('wide');
  const w = device === 'ios' ? phone.x - 40 - 48 : L.width - 48 - (phone.x + phone.width + 40);
  const h = T.caption.y - 0.6 * T.caption.fontSize - 24 - 48;
  return Math.min(maxScaleFor(screen.width, sizeOf(device)[0]), w / (rect[2] * screen.width), h / (rect[3] * screen.height));
};

// The sort of things that get called out: the top readout, the format chip, the encryption line,
// a couple of member rows, a calibration fit down the bottom, a ring label off to one side.
const RECTS: Rect[] = [
  [0.03, 0.06, 0.94, 0.1],
  [0.6, 0.06, 0.3, 0.05],
  [0.08, 0.55, 0.84, 0.08],
  [0.05, 0.3, 0.5, 0.2],
  [0.1, 0.82, 0.8, 0.1],
  [0.7, 0.45, 0.25, 0.06],
  [0, 0, 0.2, 0.05],
  [0.4, 0.95, 0.6, 0.05],
];
const CASES = KINDS.flatMap(kind => RECTS.flatMap(rect => [
  {kind, rect, team: false, device: 'ios' as Device},
  {kind, rect, team: true, device: 'ios' as Device},
  {kind, rect, team: true, device: 'android' as Device},
]));
const label = (c: typeof CASES[number]) => `${c.kind} ${c.team ? `team ${c.device}` : 'phone'} [${c.rect.join(', ')}]`;

describe('calloutStyle', () => {
  const c: Callout = {at: 2, hold: 1.5, rect: [0.1, 0.1, 0.5, 0.1]};
  test('fades in over 12 frames from `at`, holds, and is gone 12 frames after at + hold', () => {
    expect(CALLOUT_FRAMES).toBe(12);
    expect(calloutStyle(0, 30, [c])).toBeNull();
    expect(calloutStyle(59, 30, [c])).toBeNull();
    const rising = calloutStyle(66, 30, [c]);
    expect(rising?.visible).toBe(c);
    expect(rising!.opacity).toBeGreaterThan(0);
    expect(rising!.opacity).toBeLessThan(1);
    expect(rising!.translateY).toBeGreaterThan(0);
    expect(calloutStyle(72, 30, [c])).toEqual({visible: c, opacity: 1, translateY: 0});
    expect(calloutStyle(105, 30, [c])).toEqual({visible: c, opacity: 1, translateY: 0});
    const leaving = calloutStyle(111, 30, [c]);
    expect(leaving!.opacity).toBeGreaterThan(0);
    expect(leaving!.opacity).toBeLessThan(1);
    expect(calloutStyle(117, 30, [c])).toBeNull();
    expect(calloutStyle(200, 30, [c])).toBeNull();
  });
  test('never jumps: opacity climbs every frame of the fade in', () => {
    const ramp = Array.from({length: 13}, (_, i) => calloutStyle(60 + i, 30, [c])?.opacity ?? 0);
    ramp.slice(1).forEach((v, i) => expect(v).toBeGreaterThan(ramp[i]));
  });
  test('picks whichever callout is up', () => {
    const d: Callout = {at: 5, hold: 1, rect: [0.2, 0.5, 0.6, 0.1]};
    expect(calloutStyle(72, 30, [c, d])?.visible).toBe(c);
    expect(calloutStyle(170, 30, [c, d])?.visible).toBe(d);
    expect(calloutStyle(130, 30, [c, d])).toBeNull();
    expect(calloutStyle(72, 30, [])).toBeNull();
  });
});

describe('calloutBox', () => {
  test.each(CASES.map(c => [label(c), c] as const))('%s: keeps the crop aspect', (_, {kind, rect, team, device}) => {
    const b = calloutBox(kind, rect, sizeOf(device), team, device);
    const [w, h] = sizeOf(device);
    expect(b.width / b.height).toBeCloseTo((rect[2] * w) / (rect[3] * h), 6);
  });

  test.each(CASES.map(c => [label(c), c] as const))('%s: stays inside the frame', (_, {kind, rect, team, device}) => {
    const b = calloutBox(kind, rect, sizeOf(device), team, device);
    const {width, height} = layoutFor(kind);
    expect(b.x).toBeGreaterThanOrEqual(SLACK);
    expect(b.y).toBeGreaterThanOrEqual(SLACK);
    expect(b.x + b.width).toBeLessThanOrEqual(width - SLACK);
    expect(b.y + b.height).toBeLessThanOrEqual(height - SLACK);
  });

  test.each(CASES.map(c => [label(c), c] as const))('%s: magnifies, but never past 2.5x or the source pixels', (_, {kind, rect, team, device}) => {
    expect(MAX_CALLOUT_SCALE).toBe(2.5);
    expect(MIN_CALLOUT_SCALE).toBe(1.1);
    const b = calloutBox(kind, rect, sizeOf(device), team, device);
    const crop = cropOnFrame(kind, rect, device, team);
    const {screen} = phoneBoxFor(kind, sizeOf(device), team, device);
    // scale really is card size over the crop's size on the phone
    expect(b.width / crop.width).toBeCloseTo(b.scale, 6);
    expect(b.scale).toBeGreaterThanOrEqual(1.1);
    // past 2.5x only in wide team, and then never past the clip's own pixels
    const cap = kind === 'wide' && team ? Math.max(2.5, sizeOf(device)[0] / screen.width) : 2.5;
    expect(b.scale).toBeLessThanOrEqual(cap + 1e-9);
  });

  test('the cap only goes past 2.5x where the phone is drawn under 1:1 / 2.5 of the clip', () => {
    expect(maxScaleFor(444, 1080)).toBe(2.5);  // wide lone phone: 2.5x is already past the source pixels
    expect(maxScaleFor(386, 1080)).toBeCloseTo(1080 / 386, 9);  // wide team phone: room for 1:1
  });

  test.each(CASES.map(c => [label(c), c] as const))('%s: never covers the cropped bit on the phone', (_, {kind, rect, team, device}) => {
    const b = calloutBox(kind, rect, sizeOf(device), team, device);
    expect(overlaps(b, cropOnFrame(kind, rect, device, team))).toBe(false);
  });

  test.each(CASES.filter(c => c.kind === 'wide').map(c => [label(c), c] as const))(
    '%s: wide never overlaps the other phone, and only its own when the side column is too small', (_, {rect, team, device}) => {
      const b = calloutBox('wide', rect, sizeOf(device), team, device);
      if (!team) {
        expect(overlaps(grow(b, SLACK), phoneBoxFor('wide', IOS, false, 'ios').phone)).toBe(false);
        return;
      }
      const own = phoneBoxFor('wide', sizeOf(device), true, device).phone;
      const other = phoneBoxFor('wide', sizeOf(device === 'ios' ? 'android' : 'ios'), true, device === 'ios' ? 'android' : 'ios').phone;
      expect(overlaps(grow(b, SLACK), other)).toBe(false);
      if (overlaps(b, own)) {
        // the side column couldn't do WIDE_TEAM_SIDE_MIN, and going over the phone got a bigger card
        expect(sideColumnScale(rect, device)).toBeLessThan(WIDE_TEAM_SIDE_MIN);
        expect(b.scale).toBeGreaterThan(sideColumnScale(rect, device));
      }
    });

  test.each(CASES.map(c => [label(c), c] as const))('%s: stays clear of the caption', (_, {kind, rect, team, device}) => {
    const b = calloutBox(kind, rect, sizeOf(device), team, device);
    const c = team ? teamLayoutFor(kind).caption : layoutFor(kind).caption;
    const cap: Box = {x: c.x, y: c.y - 0.6 * c.fontSize, width: c.width, height: 1.2 * c.fontSize};
    expect(overlaps(b, cap)).toBe(false);
  });

  test('wide single phone: the card sits in the caption column, under the caption, at most 900 px wide', () => {
    const L = layoutFor('wide');
    for (const rect of RECTS) {
      const b = calloutBox('wide', rect, IOS, false);
      expect(b.x).toBe(L.caption.x);
      expect(b.width).toBeLessThanOrEqual(900);
      expect(b.x + b.width).toBeLessThanOrEqual(L.caption.x + L.caption.width);
      expect(b.y).toBeGreaterThan(L.caption.y + 0.6 * L.caption.fontSize);
    }
  });

  test('wide team: the card sits on the outside of its own phone when that column gives 2x', () => {
    const W = layoutFor('wide').width;
    for (const rect of RECTS) for (const device of ['ios', 'android'] as const) {
      const b = calloutBox('wide', rect, sizeOf(device), true, device);
      const own = phoneBoxFor('wide', sizeOf(device), true, device).phone;
      // either way it stays on its own phone's half
      if (device === 'ios') expect(b.x + b.width).toBeLessThanOrEqual(W / 2 + 1e-9);
      else expect(b.x).toBeGreaterThanOrEqual(W / 2 - 1e-9);
      if (sideColumnScale(rect, device) >= WIDE_TEAM_SIDE_MIN) expect(overlaps(b, own)).toBe(false);
    }
  });

  test('wide team: a whole-width sentence goes over its own phone and comes out at least 2x', () => {
    const rect: Rect = [0.07, 0.775, 0.84, 0.06];
    expect(sideColumnScale(rect, 'ios')).toBeLessThan(1.5);
    expect(calloutBox('wide', rect, IOS, true, 'ios').scale).toBeGreaterThanOrEqual(2);
  });

  test('tall: centred under a lone phone, over its own phone in a team shot, at most the caption width', () => {
    const t = layoutFor('tall');
    for (const rect of RECTS) {
      const b = calloutBox('tall', rect, IOS, false);
      expect(b.x + b.width / 2).toBeCloseTo(t.width / 2, 6);
      expect(b.width).toBeLessThanOrEqual(t.caption.width);
      for (const device of ['ios', 'android'] as const) {
        const tb = calloutBox('tall', rect, sizeOf(device), true, device);
        const own = phoneBoxFor('tall', sizeOf(device), true, device).phone;
        expect(tb.width).toBeLessThanOrEqual(t.caption.width);
        expect(tb.x).toBeGreaterThanOrEqual(t.caption.x);
        expect(tb.x + tb.width).toBeLessThanOrEqual(t.caption.x + t.caption.width + 1e-9);
        // leans toward its own phone, and sits right over it when it's narrow enough to
        if (device === 'ios') expect(tb.x + tb.width / 2).toBeLessThanOrEqual(t.width / 2 + 1e-9);
        else expect(tb.x + tb.width / 2).toBeGreaterThanOrEqual(t.width / 2 - 1e-9);
        if (tb.width <= own.width) expect(tb.x + tb.width / 2).toBeCloseTo(own.x + own.width / 2, 6);
      }
    }
  });

  test('the top readout comes out big enough to read in a single-phone shot', () => {
    for (const kind of KINDS) expect(calloutBox(kind, [0.03, 0.06, 0.94, 0.1], IOS, false).scale).toBeGreaterThanOrEqual(2);
  });

  test('a rect too big to magnify is refused', () => {
    for (const kind of KINDS)
      for (const team of [false, true])
        expect(() => calloutBox(kind, [0, 0, 1, 1], IOS, team)).toThrow('too big for a callout');
  });

  test('team defaults to the iPhone', () => {
    expect(calloutBox('wide', RECTS[3], IOS, true)).toEqual(calloutBox('wide', RECTS[3], IOS, true, 'ios'));
  });
});

/**
 * Everything wrong with a storyboard's callouts, as readable strings. Empty means fine. A function rather than
 * inline expects so the test can also feed it boards that should fail.
 */
function calloutProblems(sb: Storyboard): string[] {
  const problems: string[] = [];
  const secondsPerBeat = 60 / sb.bpm;
  for (const s of sb.shots) {
    const at = `${sb.id}/${s.id}`;
    if (!Array.isArray(s.callouts)) { problems.push(`${at}: callouts is not an array`); continue; }
    if (Object.keys(s).includes('pushIns')) problems.push(`${at}: still has pushIns`);
    if (s.kind === 'end' && s.callouts.length) problems.push(`${at}: the end card can't have callouts`);
    const frames = Math.round(s.beats * secondsPerBeat * sb.fps);
    // team shots may open or close the chapter, so stay off the phones' ease too
    const lead = s.kind === 'team' ? Math.max(CROSSFADE_FRAMES, TEAM_EASE_FRAMES) : CROSSFADE_FRAMES;
    const tail = s.kind === 'team' ? TEAM_EASE_FRAMES : 0;
    const sorted = [...s.callouts].sort((a, b) => a.at - b.at);
    sorted.forEach((c, i) => {
      const where = `${at} callout at ${c.at}`;
      const [x, y, w, h] = c.rect;
      if (Math.min(x, y) < 0 || w <= 0 || h <= 0 || x + w > 1 || y + h > 1) problems.push(`${where}: rect off the screen`);
      if (!(c.hold > 0)) problems.push(`${where}: hold must be > 0`);
      if (c.at * sb.fps < lead) problems.push(`${where}: starts before frame ${lead}`);
      if ((c.at + c.hold) * sb.fps + CALLOUT_FRAMES > frames - tail) problems.push(`${where}: still up after the shot ends`);
      if (s.kind === 'phone' && c.device !== undefined) problems.push(`${where}: a phone shot callout can't pick a device`);
      const next = sorted[i + 1];
      if (next && (c.at + c.hold) * sb.fps + CALLOUT_FRAMES > next.at * sb.fps) problems.push(`${where}: overlaps the next`);
      const device = c.device ?? 'ios';
      for (const kind of KINDS) {
        try { calloutBox(kind, c.rect, sizeOf(device), s.kind === 'team', device); }
        catch { problems.push(`${where}: no room for the card in ${kind}`); }
      }
    });
  }
  return problems;
}

describe('storyboard callouts', () => {
  const boards = [fullJson, teaserJson] as unknown as Storyboard[];
  test('every callout lies inside its shot, one at a time, on screen, with room for its card', () => {
    for (const sb of boards) expect(calloutProblems(sb), sb.id).toEqual([]);
  });

  test('the full cut\'s encryption statement reads at 28 px or more in wide', () => {
    const shot = (fullJson as unknown as Storyboard).shots.find(s => s.id === 'encryption')!;
    const c = shot.callouts.find(k => k.rect[1] > 0.7)!;
    const size: [number, number] = [1080, 2346];  // the real encryption-ios clip
    const b = calloutBox('wide', c.rect, size, true, 'ios');
    const {screen} = phoneBoxFor('wide', size, true, 'ios');
    // a line of the statement is 28 clip px from ascender to descender (measured off the clip)
    const linePx = 28 * b.scale * screen.width / size[0];
    expect(b.scale).toBeGreaterThanOrEqual(2.6);
    expect(linePx).toBeGreaterThanOrEqual(27.5);
  });

  test('the check does catch bad callouts', () => {
    const base = fullJson as unknown as Storyboard;
    const withCallouts = (id: string, callouts: Callout[]): Storyboard =>
      ({...base, shots: base.shots.map(s => (s.id === id ? {...s, callouts} : s))});
    const r = (x: number, y: number, w: number, h: number): Rect => [x, y, w, h];
    // readout is a 20 beat (10 s) phone shot
    expect(calloutProblems(withCallouts('readout', [{at: 1, hold: 1, rect: r(0.5, 0.9, 0.6, 0.05)}])))
      .toEqual(['full/readout callout at 1: rect off the screen']);
    expect(calloutProblems(withCallouts('readout', [{at: 9, hold: 1, rect: r(0.1, 0.1, 0.5, 0.05)}])))
      .toEqual(['full/readout callout at 9: still up after the shot ends']);
    expect(calloutProblems(withCallouts('readout', [{at: 0.1, hold: 1, rect: r(0.1, 0.1, 0.5, 0.05)}])))
      .toEqual(['full/readout callout at 0.1: starts before frame 8']);
    expect(calloutProblems(withCallouts('readout', [
      {at: 1, hold: 2, rect: r(0.1, 0.1, 0.5, 0.05)}, {at: 3, hold: 1, rect: r(0.1, 0.5, 0.5, 0.05)},
    ]))).toEqual(['full/readout callout at 1: overlaps the next']);
    expect(calloutProblems(withCallouts('readout', [{at: 1, hold: 1, rect: r(0, 0, 1, 1)}])))
      .toEqual(['full/readout callout at 1: no room for the card in wide', 'full/readout callout at 1: no room for the card in tall']);
    expect(calloutProblems(withCallouts('readout', [{at: 1, hold: 1, rect: r(0.1, 0.1, 0.5, 0.05), device: 'android'}])))
      .toEqual(['full/readout callout at 1: a phone shot callout can\'t pick a device']);
    expect(calloutProblems(withCallouts('end', [{at: 1, hold: 1, rect: r(0.1, 0.1, 0.5, 0.05)}])))
      .toContain('full/end: the end card can\'t have callouts');
    // encryption is a team shot that closes the chapter, so its last 15 frames are off limits too
    expect(calloutProblems(withCallouts('encryption', [{at: 5, hold: 1.2, rect: r(0.1, 0.1, 0.4, 0.05), device: 'ios'}])))
      .toEqual(['full/encryption callout at 5: still up after the shot ends']);
  });
});
