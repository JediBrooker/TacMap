/** Frames each letter takes to animate in (or out). */
export const LETTER_FRAMES = 12;
/** Caption enters at this shot frame. */
export const CAPTION_IN = 10;
/** Caption starts leaving this many frames before the shot ends. */
export const CAPTION_OUT_BEFORE_END = 14;

export interface LetterStyle { opacity: number; blurPx: number; translateY: number }

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
const easeOut = (t: number) => 1 - (1 - t) ** 3;

/**
 * Style of letter `i` at `frame`. Each letter starts 1 frame after the one before it and takes
 * LETTER_FRAMES to go opacity 0→1, blur 8→0 px, translateY 18→0 px. The exit runs the same, in reverse, from `outFrame`.
 */
export function letterStyle(i: number, frame: number, inFrame: number, outFrame: number): LetterStyle {
  const entered = easeOut(clamp01((frame - inFrame - i) / LETTER_FRAMES));
  const left = easeOut(clamp01((frame - outFrame - i) / LETTER_FRAMES));
  const shown = entered * (1 - left);
  return {opacity: shown, blurPx: 8 * (1 - shown), translateY: 18 * (1 - shown)};
}

/** Rough one-line check: chars × 0.56 × fontSize ≤ width. */
export function fitsOneLine(text: string, fontSize: number, width: number): boolean {
  return text.length * 0.56 * fontSize <= width;
}
