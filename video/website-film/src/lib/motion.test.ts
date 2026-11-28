import {expect, test} from 'vitest';
import {layoutFor} from './layout';
import {cutKick, phonePose, pushIn} from './motion';

const L = layoutFor('wide');

test('rest pose mid-shot', () => {
  const p = phonePose(75, 150, 'left', 'right', 'left', layoutFor('wide'));
  expect(Math.abs(p.rotateY)).toBeLessThanOrEqual(8); expect(Math.abs(p.rotateX)).toBeLessThanOrEqual(6);
});

test('edge-on at boundaries', () => {
  expect(phonePose(0, 150, 'left', 'right', 'left', L).rotateY).toBeCloseTo(-90);
  expect(phonePose(149, 150, 'left', 'right', 'left', L).rotateY).toBeCloseTo(90, 0);
});

test('first shot fades in instead of turning', () =>
  expect(phonePose(0, 180, null, 'left', 'right', L).rotateY).toBeGreaterThan(-90));

test('deterministic', () => expect(phonePose(40, 150, 'left', 'right', 'left', L)).toEqual(phonePose(40, 150, 'left', 'right', 'left', L)));

test('outgoing and incoming phones meet at the same place', () => {
  const out = phonePose(179, 180, null, 'left', 'right', L);
  const inc = phonePose(0, 150, 'left', 'right', 'left', L);
  expect(out.x).toBeCloseTo(inc.x, 0);
  expect(out.y).toBeCloseTo(inc.y, 0);
  expect(out.scale).toBeCloseTo(inc.scale, 2);
});

test('push-in reaches target and returns', () => {
  const p = [{at: 1, hold: 1, rect: [0.35, 0.05, 0.3, 0.1] as [number, number, number, number]}];
  expect(pushIn(29, 30, p).scale).toBe(1);
  expect(pushIn(30 + 18, 30, p)).toMatchObject({scale: 2.4, originX: 0.5, originY: 0.1});
  expect(pushIn(30 + 18 + 30 + 18, 30, p).scale).toBe(1);
});

test('kick only around cuts', () => {
  expect(cutKick(60, 30, [2])).not.toEqual({rotateY: 0, scale: 1});
  expect(cutKick(50, 30, [2])).toEqual({rotateY: 0, scale: 1});
});
