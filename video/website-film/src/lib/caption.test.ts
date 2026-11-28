import {expect, test} from 'vitest';
import en from '../data/captions/en.json';
import {fitsOneLine, letterStyle} from './caption';
import {layoutFor} from './layout';

test('before entry', () => expect(letterStyle(0, 9, 10, 100).opacity).toBe(0));
test('stagger', () => {
  expect(letterStyle(5, 15, 10, 100).opacity).toBe(0);
  expect(letterStyle(5, 15 + 12, 10, 100)).toEqual({opacity: 1, blurPx: 0, translateY: 0});
});
test('exit mirrors entry', () => expect(letterStyle(0, 100 + 12, 10, 100).opacity).toBe(0));
test('mid entry is part-revealed', () => {
  const s = letterStyle(0, 16, 10, 100);
  expect(s.opacity).toBeGreaterThan(0);
  expect(s.opacity).toBeLessThan(1);
  expect(s.blurPx).toBeGreaterThan(0);
  expect(s.translateY).toBeGreaterThan(0);
});
test('every caption fits one line in both layouts', () => {
  for (const k of ['wide', 'tall'] as const)
    for (const text of Object.values(en))
      expect(fitsOneLine(text, layoutFor(k).caption.fontSize, layoutFor(k).caption.width)).toBe(true);
});
