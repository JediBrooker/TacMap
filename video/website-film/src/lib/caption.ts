import {TEAM_EASE_FRAMES} from './motion';

/** Frames the caption line takes to fade and rise in (and to go back out). */
export const CAPTION_FRAMES = 12;
/** How far below its spot the line starts, in px. */
const RISE_PX = 12;
/** Caption enters at this shot frame. */
export const CAPTION_IN = 10;
/** Caption starts leaving this many frames before the shot ends. */
export const CAPTION_OUT_BEFORE_END = 16;
/** The end card's tagline enters at this frame of the end card and stays until the film's final fade. */
export const TAGLINE_IN = 24;

/** In and out frames of a shot's caption (phone and team shots). */
export function captionFrames(durationInFrames: number): {inFrame: number; outFrame: number} {
  return {inFrame: CAPTION_IN, outFrame: durationInFrames - CAPTION_OUT_BEFORE_END};
}

/**
 * Caption frames for a team shot. Where the chapter starts or ends (no team shot on that side) the phones are
 * easing, and in wide the growing iPhone runs right over the caption, so it waits for the ease in and is gone
 * before the ease out starts.
 */
export function teamCaptionFrames(durationInFrames: number, fromTeam: boolean, toTeam: boolean): {inFrame: number; outFrame: number} {
  const {inFrame, outFrame} = captionFrames(durationInFrames);
  return {
    inFrame: fromTeam ? inFrame : Math.max(inFrame, TEAM_EASE_FRAMES),
    outFrame: toTeam ? outFrame : Math.min(outFrame, durationInFrames - 1 - TEAM_EASE_FRAMES - CAPTION_FRAMES),
  };
}

export interface CaptionStyle { opacity: number; translateY: number }

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
const easeOut = (t: number) => 1 - (1 - t) ** 3;

/**
 * Style of the whole caption line at `frame`: fades in and rises RISE_PX -> 0 over CAPTION_FRAMES from
 * `inFrame`, then the exact reverse from `outFrame` (gone by outFrame + CAPTION_FRAMES). Way calmer than
 * v1's letter ripple, which got old fast over a 2 minute film.
 */
export function captionStyle(frame: number, inFrame: number, outFrame: number): CaptionStyle {
  const entered = easeOut(clamp01((frame - inFrame) / CAPTION_FRAMES));
  const staying = easeOut(clamp01((outFrame + CAPTION_FRAMES - frame) / CAPTION_FRAMES));
  const shown = Math.min(entered, staying);
  return {opacity: shown, translateY: RISE_PX * (1 - shown)};
}

/** Rough one-line check: chars × 0.56 × fontSize ≤ width. */
export function fitsOneLine(text: string, fontSize: number, width: number): boolean {
  return text.length * 0.56 * fontSize <= width;
}
