import {expect, test} from 'vitest';
import en from '../data/captions/en.json';
import fullBoard from '../data/storyboard-full.json';
import teaserBoard from '../data/storyboard-teaser.json';
import {CAPTION_FRAMES, captionFrames, captionStyle, fitsOneLine, TAGLINE_IN, teamCaptionFrames} from './caption';
import {TEAM_EASE_FRAMES} from './motion';
import {endCardLayoutFor, layoutFor, teamLayoutFor} from './layout';

const storyboard = {shots: [...fullBoard.shots, ...teaserBoard.shots]};
const captions = en as Record<string, string>;

test('hidden before it enters', () => {
  expect(CAPTION_FRAMES).toBe(12);
  expect(captionStyle(9, 10, 100).opacity).toBe(0);
  expect(captionStyle(10, 10, 100)).toEqual({opacity: 0, translateY: 12});
});
test('fades and rises in over 12 frames', () => {
  const mid = captionStyle(16, 10, 100);
  expect(mid.opacity).toBeGreaterThan(0);
  expect(mid.opacity).toBeLessThan(1);
  expect(mid.translateY).toBeGreaterThan(0);
  expect(mid.translateY).toBeLessThan(12);
  expect(captionStyle(22, 10, 100)).toEqual({opacity: 1, translateY: 0});
});
test('the exit is the entry in reverse', () => {
  expect(captionStyle(100, 10, 100)).toEqual({opacity: 1, translateY: 0});
  expect(captionStyle(101, 10, 100).opacity).toBeLessThan(1);
  expect(captionStyle(112, 10, 100)).toEqual({opacity: 0, translateY: 12});
  for (let d = 0; d <= 12; d++) expect(captionStyle(112 - d, 10, 100)).toEqual(captionStyle(10 + d, 10, 100));
});
test('every caption of both storyboards fits one line in both layouts', () => {
  for (const k of ['wide', 'tall'] as const)
    for (const shot of storyboard.shots.filter(s => s.kind !== 'end')) {
      const box = shot.kind === 'team' ? teamLayoutFor(k).caption : layoutFor(k).caption;
      expect(fitsOneLine(captions[shot.id], box.fontSize, box.width), `${k} ${shot.id}`).toBe(true);
    }
});
test('the tagline fits one line in both layouts', () => {
  for (const k of ['wide', 'tall'] as const) {
    const tagline = endCardLayoutFor(k).tagline;
    expect(fitsOneLine(en.tagline, tagline.fontSize, tagline.width)).toBe(true);
  }
});
test('every caption has left by the last frame of its shot', () => {
  for (const shot of storyboard.shots.filter(s => s.kind !== 'end')) {
    const duration = shot.beats * 15;
    const {inFrame, outFrame} = captionFrames(duration);
    expect(captionStyle(duration - 1, inFrame, outFrame).opacity, shot.id).toBe(0);
  }
});
test('the tagline has fully appeared before the final fade and never leaves', () => {
  const end = fullBoard.shots.find(s => s.kind === 'end')!;
  const duration = end.beats * 15;
  expect(TAGLINE_IN).toBe(24);
  expect(captionStyle(TAGLINE_IN, TAGLINE_IN, duration).opacity).toBe(0);
  for (let f = duration - 21; f < duration; f++) expect(captionStyle(f, TAGLINE_IN, duration).opacity).toBe(1);
});
test('caption frames: in at CAPTION_IN, out CAPTION_OUT_BEFORE_END before the end', () =>
  expect(captionFrames(180)).toEqual({inFrame: 10, outFrame: 164}));
test('a team caption stays clear of the phones\' ease in and out', () => {
  // in the middle of the chapter it's just the usual timing
  expect(teamCaptionFrames(300, true, true)).toEqual(captionFrames(300));
  const {inFrame, outFrame} = teamCaptionFrames(300, false, false);
  expect(captionStyle(TEAM_EASE_FRAMES, inFrame, outFrame).opacity).toBe(0);
  expect(captionStyle(300 - 1 - TEAM_EASE_FRAMES, inFrame, outFrame).opacity).toBe(0);
  expect(captionStyle(150, inFrame, outFrame).opacity).toBe(1);
});
