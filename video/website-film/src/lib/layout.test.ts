import {expect, test} from 'vitest';
import {layoutFor, screenRectFor} from './layout';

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

test('layout sizes', () => {
  expect(layoutFor('wide')).toMatchObject({
    width: 1920, height: 1080, phoneHeight: 900, caption: {width: 1200, fontSize: 64, align: 'left'},
  });
  expect(layoutFor('tall')).toMatchObject({
    width: 1080, height: 1350, phoneHeight: 980, caption: {width: 960, fontSize: 52, align: 'center'},
  });
});

test('wide caption sits beside the phone, tall caption above it', () => {
  const w = layoutFor('wide');
  const wideRect = screenRectFor([1080, 2340], w.phoneHeight);
  const phoneRight = w.phoneX.left + wideRect.width / 2 + wideRect.bezel;
  expect(w.caption.x).toBeGreaterThan(phoneRight);
  expect(w.caption.x + w.caption.width).toBeLessThanOrEqual(w.width);

  const t = layoutFor('tall');
  expect(t.caption.x + t.caption.width / 2).toBe(t.width / 2);
  expect(t.caption.y + t.caption.fontSize).toBeLessThan(t.phoneY - t.phoneHeight / 2);
  expect(t.phoneY + t.phoneHeight / 2).toBeLessThan(t.height);
});
