import {expect, test} from 'vitest';
import {layoutFor} from './layout';
import {phonePose} from './motion';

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
