import {expect, test} from 'vitest';
import en from '../data/captions/en.json';
import storyboard from '../data/storyboard.json';
import {CAPTION_OUT_BEFORE_END, fitsOneLine, letterStyle} from './caption';
import {layoutFor} from './layout';

test('before entry', () => expect(letterStyle(0, 20, 9, 10, 100).opacity).toBe(0));
test('stagger', () => {
  expect(letterStyle(5, 20, 15, 10, 100).opacity).toBe(0);
  expect(letterStyle(5, 20, 15 + 12, 10, 100)).toEqual({opacity: 1, blurPx: 0, translateY: 0});
});
test('exit mirrors entry for letter 0', () => {
  expect(letterStyle(0, 20, 100, 10, 100).opacity).toBe(1);
  expect(letterStyle(0, 20, 100 + 1, 10, 100).opacity).toBeLessThan(1);
  expect(letterStyle(0, 20, 100 + 12, 10, 100).opacity).toBe(0);
});
test('mid entry is part-revealed', () => {
  const s = letterStyle(0, 20, 16, 10, 100);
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
test('every letter of every caption has left by the last frame of its shot', () => {
  const captions = en as Record<string, string>;
  for (const shot of storyboard.shots.filter(s => s.kind === 'phone')) {
    const duration = shot.beats * 15;
    const text = captions[shot.id];
    const letters = Array.from(text);
    letters.forEach((_, i) => {
      const s = letterStyle(i, letters.length, duration - 1, 10, duration - CAPTION_OUT_BEFORE_END);
      expect(s.opacity, `${shot.id} letter ${i}`).toBeLessThan(0.01);
    });
  }
});
