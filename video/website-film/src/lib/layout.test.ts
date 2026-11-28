import {expect, test} from 'vitest';
import {endCardLayoutFor, layoutFor, phoneBoxFor, screenRectFor, teamLayoutFor} from './layout';

test('screen keeps clip aspect', () => {
  for (const size of [[1320, 2868], [1080, 2400], [1080, 2340]] as const) {
    const r = screenRectFor(size, 900);
    expect(Math.abs(r.width / r.height - size[0] / size[1])).toBeLessThan(0.005);
  }
});

test('screen plus bezel fills the phone height', () => {
  const r = screenRectFor([1080, 2340], 900);
  expect(r.height + 2 * r.bezel).toBeCloseTo(900);
});

test('layout sizes: one big phone, about 92% of the frame wide and 78% tall', () => {
  expect(layoutFor('wide')).toMatchObject({
    width: 1920, height: 1080, phoneHeight: 994, phoneX: 620, phoneY: 540,
    caption: {width: 900, fontSize: 52, align: 'left'},
  });
  expect(layoutFor('tall')).toMatchObject({
    width: 1080, height: 1350, phoneHeight: 1053, phoneX: 540, caption: {width: 960, fontSize: 48, align: 'center'},
  });
});

const IOS: [number, number] = [1080, 2340];
const ANDROID: [number, number] = [1080, 2400];
/** Drop-shadow allowance around a phone, in frame px. */
const SLACK = 24;

test('wide caption sits beside the phone, tall caption above it', () => {
  const w = layoutFor('wide');
  for (const size of [IOS, ANDROID]) {
    const r = screenRectFor(size, w.phoneHeight);
    expect(w.caption.x).toBeGreaterThan(w.phoneX + r.width / 2 + r.bezel + 60);
  }
  expect(w.caption.x + w.caption.width).toBeLessThanOrEqual(w.width - 40);
  expect(w.phoneY - w.phoneHeight / 2).toBeGreaterThan(0);
  expect(w.phoneY + w.phoneHeight / 2).toBeLessThan(w.height);

  const t = layoutFor('tall');
  expect(t.caption.x + t.caption.width / 2).toBe(t.width / 2);
  expect(t.caption.y - 0.6 * t.caption.fontSize).toBeGreaterThan(0);
  expect(t.caption.y + t.caption.fontSize).toBeLessThan(t.phoneY - t.phoneHeight / 2);
  expect(t.phoneY + t.phoneHeight / 2).toBeLessThan(t.height - SLACK);
});

test('team phones are 80% (wide) and 70% (tall) of the frame, side by side inside it', () => {
  expect(teamLayoutFor('wide').phoneHeight).toBe(864);
  expect(teamLayoutFor('tall').phoneHeight).toBe(945);
  for (const k of ['wide', 'tall'] as const) {
    const L = layoutFor(k);
    const T = teamLayoutFor(k);
    const half = (size: [number, number]) => {
      const r = screenRectFor(size, T.phoneHeight);
      return r.width / 2 + r.bezel;
    };
    const iosX = L.width / 2 - T.offsetX;
    const androidX = L.width / 2 + T.offsetX;
    expect(iosX - half(IOS), k).toBeGreaterThan(60);
    expect(androidX + half(ANDROID), k).toBeLessThan(L.width - 60);
    // even where it starts its slide in, the Android phone stays off the frame edge
    expect(androidX + T.slideX + half(ANDROID), `${k} slide`).toBeLessThan(L.width - 20);
    expect(androidX - half(ANDROID) - (iosX + half(IOS)), `${k} gap`).toBeGreaterThanOrEqual(40);
    expect(T.phoneY - T.phoneHeight / 2, k).toBeGreaterThan(SLACK);
    expect(T.phoneY + T.phoneHeight / 2, k).toBeLessThan(L.height - SLACK);
  }
});

test('team caption is centred: under the pair when wide, above it when tall', () => {
  for (const k of ['wide', 'tall'] as const) {
    const {width} = layoutFor(k);
    const c = teamLayoutFor(k).caption;
    expect(c.align).toBe('center');
    expect(c.x + c.width / 2).toBe(width / 2);
  }
  const w = teamLayoutFor('wide');
  expect(w.caption.y - 0.6 * w.caption.fontSize).toBeGreaterThan(w.phoneY + w.phoneHeight / 2 + SLACK);
  expect(w.caption.y + 0.6 * w.caption.fontSize).toBeLessThan(layoutFor('wide').height);
  const t = teamLayoutFor('tall');
  expect(t.caption.y + 0.6 * t.caption.fontSize).toBeLessThan(t.phoneY - t.phoneHeight / 2 - SLACK);
  expect(t.caption.y - 0.6 * t.caption.fontSize).toBeGreaterThan(0);
});

test('end card stacks icon, name, tagline and badges, centred in the frame', () => {
  for (const k of ['wide', 'tall'] as const) {
    const L = layoutFor(k);
    const E = endCardLayoutFor(k);
    const spans: [number, number][] = [
      [E.icon.y - E.icon.size / 2, E.icon.y + E.icon.size / 2],
      [E.name.y - 0.6 * E.name.fontSize, E.name.y + 0.6 * E.name.fontSize],
      [E.tagline.y - 0.6 * E.tagline.fontSize, E.tagline.y + 0.6 * E.tagline.fontSize],
      [E.badges.y - E.badges.height / 2, E.badges.y + E.badges.height / 2],
    ];
    spans.slice(1).forEach(([top], i) => expect(top, `${k} item ${i + 1}`).toBeGreaterThan(spans[i][1]));
    const top = spans[0][0];
    const bottom = spans[spans.length - 1][1];
    expect(top, k).toBeGreaterThan(0.1 * L.height);
    expect(bottom, k).toBeLessThan(0.9 * L.height);
    expect(Math.abs((top + bottom) / 2 - L.height / 2), k).toBeLessThan(0.04 * L.height);
    expect(E.tagline.align).toBe('center');
    expect(E.tagline.x + E.tagline.width / 2).toBe(L.width / 2);
    // App Store badge (119.66 × 40) and the padded Google Play image (646 × 250, drawn 1.5× as tall) side by side.
    const badgesWidth = (E.badges.height * 119.66) / 40 + E.badges.gap + (1.5 * E.badges.height * 646) / 250;
    expect(badgesWidth, k).toBeLessThan(0.8 * L.width);
    // Apple's minimum clear space is a quarter of the badge height.
    expect(E.badges.gap, k).toBeGreaterThanOrEqual(E.badges.height / 4);
  }
});

test('phoneBoxFor: the phone and its screen where Phone draws them, lone or in the pair', () => {
  for (const k of ['wide', 'tall'] as const) {
    const L = layoutFor(k);
    const T = teamLayoutFor(k);
    const lone = phoneBoxFor(k, IOS, false, 'ios');
    const r = screenRectFor(IOS, L.phoneHeight);
    expect(lone.phone.x + lone.phone.width / 2).toBeCloseTo(L.phoneX, 9);
    expect(lone.phone.y + lone.phone.height / 2).toBeCloseTo(L.phoneY, 9);
    expect(lone.phone.height).toBeCloseTo(L.phoneHeight, 9);
    expect(lone.screen).toEqual({x: lone.phone.x + r.bezel, y: lone.phone.y + r.bezel, width: r.width, height: r.height});
    // the pair matches teamPoses at blend 1: iPhone left of centre, Android right
    for (const [device, size, sign] of [['ios', IOS, -1], ['android', ANDROID, 1]] as const) {
      const b = phoneBoxFor(k, size, true, device);
      expect(b.phone.x + b.phone.width / 2).toBeCloseTo(L.width / 2 + sign * T.offsetX, 9);
      expect(b.phone.y + b.phone.height / 2).toBeCloseTo(T.phoneY, 9);
      expect(b.phone.height).toBeCloseTo(T.phoneHeight, 9);
      expect(b.screen.width / b.screen.height).toBeCloseTo(size[0] / size[1], 9);
    }
  }
});
