import {expect, test} from 'vitest';
import {tapStyles} from './taps';

test('tap lifetime', () => {
  expect(tapStyles(29, 30, [{t: 1, x: 0.5, y: 0.5}])).toEqual([]);
  expect(tapStyles(30, 30, [{t: 1, x: 0.5, y: 0.5}])[0].opacity).toBeCloseTo(0.9);
  expect(tapStyles(45, 30, [{t: 1, x: 0.5, y: 0.5}])).toEqual([]);
});
