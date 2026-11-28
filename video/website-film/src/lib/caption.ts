/** Frames each letter takes to animate in (or out). */
export const LETTER_FRAMES = 12;
/** Caption enters at this shot frame. */
export const CAPTION_IN = 10;
/** Caption starts leaving this many frames before the shot ends. */
export const CAPTION_OUT_BEFORE_END = 16;
/** The exit stagger is compressed so the whole line has left within this many frames of outFrame. */
const EXIT_SPREAD = 4;
/** The end card's tagline enters at this frame of the end card and stays until the film's final fade. */
export const TAGLINE_IN = 24;

/** In and out frames of a shot's caption (phone and team shots). */
export function captionFrames(durationInFrames: number): {inFrame: number; outFrame: number} {
  return {inFrame: CAPTION_IN, outFrame: durationInFrames - CAPTION_OUT_BEFORE_END};
}

export interface LetterStyle { opacity: number; blurPx: number; translateY: number }

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
const easeOut = (t: number) => 1 - (1 - t) ** 3;

/**
 * Style of letter `i` at `frame`. Each letter starts 1 frame after the one before it and takes
 * LETTER_FRAMES to go opacity 0→1, blur 8→0 px, translateY 18→0 px. The exit runs the same in reverse from `outFrame`,
 * but with the stagger compressed (min(1, 4/(count-1)) frames per letter) so the last of `count` letters is gone
 * by outFrame + 4 + LETTER_FRAMES.
 */
export function letterStyle(i: number, count: number, frame: number, inFrame: number, outFrame: number): LetterStyle {
  const exitStep = count > 1 ? Math.min(1, EXIT_SPREAD / (count - 1)) : 1;
  const entered = easeOut(clamp01((frame - inFrame - i) / LETTER_FRAMES));
  const left = easeOut(clamp01((frame - outFrame - i * exitStep) / LETTER_FRAMES));
  const shown = entered * (1 - left);
  return {opacity: shown, blurPx: 8 * (1 - shown), translateY: 18 * (1 - shown)};
}

/** Rough one-line check: chars × 0.56 × fontSize ≤ width. */
export function fitsOneLine(text: string, fontSize: number, width: number): boolean {
  return text.length * 0.56 * fontSize <= width;
}
