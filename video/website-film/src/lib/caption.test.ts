import {expect, test} from 'vitest';
import en from '../data/captions/en.json';
import fullBoard from '../data/storyboard-full.json';
import teaserBoard from '../data/storyboard-teaser.json';

const storyboard = {shots: [...fullBoard.shots, ...teaserBoard.shots]};
import {captionFrames, fitsOneLine, letterStyle, TAGLINE_IN} from './caption';
import {endCardLayoutFor, layoutFor, teamLayoutFor} from './layout';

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
test('the team caption and the tagline fit one line in both layouts', () => {
  for (const k of ['wide', 'tall'] as const) {
    const team = teamLayoutFor(k).caption;
    const tagline = endCardLayoutFor(k).tagline;
    for (const shot of storyboard.shots.filter(s => s.kind === 'team'))
      expect(fitsOneLine((en as Record<string, string>)[shot.id], team.fontSize, team.width), shot.id).toBe(true);
    expect(fitsOneLine(en.tagline, tagline.fontSize, tagline.width)).toBe(true);
  }
});
test('every letter of every caption has left by the last frame of its shot', () => {
  const captions = en as Record<string, string>;
  for (const shot of storyboard.shots.filter(s => s.kind !== 'end')) {
    const duration = shot.beats * 15;
    const text = captions[shot.id];
    const letters = Array.from(text);
    const {inFrame, outFrame} = captionFrames(duration);
    letters.forEach((_, i) => {
      const s = letterStyle(i, letters.length, duration - 1, inFrame, outFrame);
      expect(s.opacity, `${shot.id} letter ${i}`).toBeLessThan(0.01);
    });
  }
});
test('the tagline has fully appeared before the final fade and never leaves', () => {
  const end = fullBoard.shots.find(s => s.kind === 'end')!;
  const duration = end.beats * 15;
  const letters = Array.from(en.tagline);
  const shown = (frame: number) => letters.map((_, i) => letterStyle(i, letters.length, frame, TAGLINE_IN, duration).opacity);
  expect(TAGLINE_IN).toBe(24);
  expect(shown(TAGLINE_IN)).toEqual(letters.map(() => 0));
  for (let f = duration - 21; f < duration; f++) expect(shown(f)).toEqual(letters.map(() => 1));
});
test('caption frames: in at CAPTION_IN, out CAPTION_OUT_BEFORE_END before the end', () =>
  expect(captionFrames(180)).toEqual({inFrame: 10, outFrame: 164}));
