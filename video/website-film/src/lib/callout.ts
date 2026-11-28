import {layoutFor, phoneBoxFor, teamLayoutFor, type Box, type LayoutKind} from './layout';
import type {Callout, Device} from './types';

/** Frames a callout card takes to fade and rise in, and to go back out. Same feel as the caption. */
export const CALLOUT_FRAMES = 12;
/** Most a crop gets blown up, relative to how big it is on the phone. Past this the footage goes soft. */
export const MAX_CALLOUT_SCALE = 2.5;
/** Less than this and it's not really a callout, just a second copy of the screen. */
export const MIN_CALLOUT_SCALE = 1.1;
/** How far below its spot the card starts, in px. */
const RISE_PX = 16;
/** Keep the card this far off the frame edges (leaves room for its ring and shadow). */
const MARGIN = 48;
/** Wide: gap between the card and the phone. */
const PHONE_GAP = 40;
/** Gap between the card and the caption, and (tall) between the card and the crop it's showing. */
const GAP = 24;
/** Tall: the card is laid over the phone, so it can be at most a third of the phone tall. */
const TALL_MAX_HEIGHT = 1 / 3;

export interface CalloutState { visible: Callout; opacity: number; translateY: number }

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
const easeOut = (t: number) => 1 - (1 - t) ** 3;

/**
 * Which callout (if any) is up at shot frame `frame`, and how far in it is. Fades and rises in over
 * CALLOUT_FRAMES from `at`, holds `hold` seconds, then fades back out, gone CALLOUT_FRAMES after at + hold.
 * Callouts in a shot don't overlap (the storyboard test pins that), so the first match wins.
 */
export function calloutStyle(frame: number, fps: number, callouts: Callout[]): CalloutState | null {
  for (const c of callouts) {
    const start = c.at * fps;
    const end = (c.at + c.hold) * fps + CALLOUT_FRAMES;
    if (frame <= start || frame >= end) continue;
    const shown = Math.min(easeOut(clamp01((frame - start) / CALLOUT_FRAMES)), easeOut(clamp01((end - frame) / CALLOUT_FRAMES)));
    return {visible: c, opacity: shown, translateY: RISE_PX * (1 - shown)};
  }
  return null;
}

export interface CalloutBox extends Box {
  /** Card size over the crop's size on the phone, i.e. how much it's magnified. */
  scale: number;
}

/** Biggest scale that fits a w x h crop into a space, capped at MAX_CALLOUT_SCALE. Negative if there's no space. */
const fit = (w: number, h: number, spaceW: number, spaceH: number) => Math.min(MAX_CALLOUT_SCALE, spaceW / w, spaceH / h);

/**
 * Where the card for a crop `rect` (0..1 of the screen) goes, and how big. The card is the crop at the same
 * aspect, magnified up to MAX_CALLOUT_SCALE, and it never sits on the bit of screen it's showing.
 *
 * - wide, lone phone: in the caption column, left-aligned with the caption, just under it (<= 900 px wide).
 * - wide, team: the caption's under the pair there, so the card goes on the outside of its own phone
 *   (iPhone's to the left, Android's to the right), level with the crop where it can be.
 * - tall: centred (team: over its own phone as far as the frame allows), no wider than the caption. Over the
 *   phone's lower part when the crop is up top, or just
 *   under the caption when the crop is lower down; whichever gives the bigger card. At most a third of the
 *   phone tall so the phone mostly stays visible.
 *
 * Throws if the rect is too big to come out at least MIN_CALLOUT_SCALE, so a bad storyboard rect fails loudly.
 */
export function calloutBox(
  layout: LayoutKind, rect: [number, number, number, number], clipSize: readonly [number, number], team: boolean,
  device: Device = 'ios',
): CalloutBox {
  const L = layoutFor(layout);
  const caption = team ? teamLayoutFor(layout).caption : L.caption;
  const {phone, screen} = phoneBoxFor(layout, clipSize, team, device);
  const crop = {
    x: screen.x + rect[0] * screen.width, y: screen.y + rect[1] * screen.height,
    width: rect[2] * screen.width, height: rect[3] * screen.height,
  };
  const captionTop = caption.y - 0.6 * caption.fontSize;
  const captionBottom = caption.y + 0.6 * caption.fontSize;
  const tooBig = () => new Error(
    `callout rect [${rect.join(', ')}] is too big for a callout card (${layout}${team ? `, team ${device}` : ''})`,
  );
  const sized = (x: number, y: number, scale: number): CalloutBox =>
    ({x, y, width: crop.width * scale, height: crop.height * scale, scale});

  if (layout === 'wide' && !team) {
    const top = captionBottom + GAP;
    const scale = fit(crop.width, crop.height, caption.width, L.height - MARGIN - top);
    if (scale < MIN_CALLOUT_SCALE) throw tooBig();
    return sized(caption.x, top, scale);
  }

  if (layout === 'wide') {
    const left = device === 'ios' ? MARGIN : phone.x + phone.width + PHONE_GAP;
    const right = device === 'ios' ? phone.x - PHONE_GAP : L.width - MARGIN;
    const top = MARGIN;
    const bottom = captionTop - GAP;
    const scale = fit(crop.width, crop.height, right - left, bottom - top);
    if (scale < MIN_CALLOUT_SCALE) throw tooBig();
    const w = crop.width * scale;
    const h = crop.height * scale;
    // level with the crop if there's room, pushed back in if not
    const y = Math.min(Math.max(crop.y + crop.height / 2 - h / 2, top), bottom - h);
    return sized(device === 'ios' ? right - w : left, y, scale);
  }

  // tall: try above the crop (just under the caption) and below it (down over the phone's lower part)
  const maxH = phone.height * TALL_MAX_HEIGHT;
  const aboveTop = captionBottom + GAP;
  const aboveBottom = crop.y - GAP;
  const belowTop = crop.y + crop.height + GAP;
  const belowBottom = L.height - MARGIN;
  const above = fit(crop.width, crop.height, caption.width, Math.min(maxH, aboveBottom - aboveTop));
  const below = fit(crop.width, crop.height, caption.width, Math.min(maxH, belowBottom - belowTop));
  const scale = Math.max(above, below);
  if (scale < MIN_CALLOUT_SCALE) throw tooBig();
  // lone phone: centred. Team: over its own phone, so the other one stays clear when the card's narrow enough
  const w = crop.width * scale;
  const cx = team ? phone.x + phone.width / 2 : L.width / 2;
  const x = Math.min(Math.max(cx - w / 2, caption.x), caption.x + caption.width - w);
  return below >= above ? sized(x, belowBottom - crop.height * scale, scale) : sized(x, aboveTop, scale);
}
