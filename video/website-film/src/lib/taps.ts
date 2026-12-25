import type {Tap} from './types';

/** Frames a tap ring stays on screen. */
export const TAP_FRAMES = 15;

export interface TapStyle { x: number; y: number; opacity: number; scale: number }

/** Rings for the taps alive at `frame` (x, y are 0..1 of the screen). Clip time = shot frame / fps. */
export function tapStyles(frame: number, fps: number, taps: Tap[]): TapStyle[] {
  const out: TapStyle[] = [];
  for (const tap of taps) {
    const age = frame - tap.t * fps;
    if (age < 0 || age >= TAP_FRAMES) continue;
    const p = age / TAP_FRAMES;
    out.push({x: tap.x, y: tap.y, opacity: 0.9 * (1 - p), scale: 0.6 + 0.8 * p});
  }
  return out;
}
