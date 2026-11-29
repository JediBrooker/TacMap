import {layoutFor, phoneBoxFor, teamLayoutFor, type Box, type LayoutKind} from './layout';
import type {Callout, Device} from './types';

/** Frames a callout card takes to fade and rise in, and to go back out. Same feel as the caption. */
export const CALLOUT_FRAMES = 12;
/**
 * Most a crop gets blown up, relative to how big it is on the phone. Past this the footage goes soft, unless
 * the phone is drawn so small that 2.5x is still under the clip's own pixels (wide team): then the card can go
 * up to 1:1 with the source, see maxScaleFor.
 */
export const MAX_CALLOUT_SCALE = 2.5;
/** Wide team: a side column card smaller than this isn't worth it, so try laying it over the phone instead. */
export const WIDE_TEAM_SIDE_MIN = 2;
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

/**
 * The cap for a card on a screen `screenWidth` px wide showing a `clipWidth` px clip: 2.5x, or the clip's own
 * pixels if that's more. Real footage at 1:1 isn't soft, it's just the recording.
 */
export const maxScaleFor = (screenWidth: number, clipWidth: number) => Math.max(MAX_CALLOUT_SCALE, clipWidth / screenWidth);

/**
 * Where the card for a crop `rect` (0..1 of the screen) goes, and how big. The card is the crop at the same
 * aspect, magnified up to maxScaleFor (2.5x, more only where the source has the pixels), and it never sits on
 * the bit of screen it's showing.
 *
 * - wide, lone phone: in the caption column, left-aligned with the caption, just under it (<= 900 px wide).
 * - wide, team: the caption's under the pair there, so the card goes on the outside of its own phone
 *   (iPhone's to the left, Android's to the right), level with the crop where it can be. If that column
 *   can't give WIDE_TEAM_SIDE_MIN, the card goes over its own phone's lower or upper part instead (like tall),
 *   clear of the crop and of the other phone.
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
  // only wide team draws the phone small enough to need the 1:1 allowance. Tall keeps 2.5x: its cards sit
  // over the phones, so bigger there just hides more phone
  const cap = layout === 'wide' && team ? maxScaleFor(screen.width, clipSize[0]) : MAX_CALLOUT_SCALE;
  // biggest scale that fits the crop into a space, capped. Negative if there's no space
  const fit = (spaceW: number, spaceH: number) => Math.min(cap, spaceW / crop.width, spaceH / crop.height);

  if (layout === 'wide' && !team) {
    const top = captionBottom + GAP;
    const scale = fit(caption.width, L.height - MARGIN - top);
    if (scale < MIN_CALLOUT_SCALE) throw tooBig();
    return sized(caption.x, top, scale);
  }

  if (layout === 'wide') {
    const left = device === 'ios' ? MARGIN : phone.x + phone.width + PHONE_GAP;
    const right = device === 'ios' ? phone.x - PHONE_GAP : L.width - MARGIN;
    const top = MARGIN;
    const bottom = captionTop - GAP;
    const side = fit(right - left, bottom - top);
    if (side >= WIDE_TEAM_SIDE_MIN) return sideCard(side);
    // The side column is only ~420 px, so a wide crop (a whole sentence) comes out too small there. Lay it
    // over its own phone instead, like tall does: below or above the crop, a third of the phone tall at most.
    // It stays in its own phone's half of the frame, which keeps it ~40 px off the other phone whatever that
    // phone's aspect is (we only know this clip's size here).
    const spanLeft = device === 'ios' ? MARGIN : L.width / 2;
    const spanRight = device === 'ios' ? L.width / 2 : L.width - MARGIN;
    const maxH = phone.height * TALL_MAX_HEIGHT;
    const below = fit(spanRight - spanLeft, Math.min(maxH, bottom - (crop.y + crop.height + GAP)));
    const above = fit(spanRight - spanLeft, Math.min(maxH, crop.y - GAP - top));
    const over = Math.max(below, above);
    if (over <= side) {
      if (side < MIN_CALLOUT_SCALE) throw tooBig();
      return sideCard(side);
    }
    const w = crop.width * over;
    const h = crop.height * over;
    // centred on its own phone, then pushed off the other one and kept inside the frame
    const x = Math.min(Math.max(phone.x + phone.width / 2 - w / 2, spanLeft), spanRight - w);
    return sized(x, below >= above ? crop.y + crop.height + GAP : crop.y - GAP - h, over);

    function sideCard(scale: number): CalloutBox {
      const sw = crop.width * scale;
      const sh = crop.height * scale;
      // level with the crop if there's room, pushed back in if not
      const y = Math.min(Math.max(crop.y + crop.height / 2 - sh / 2, top), bottom - sh);
      return sized(device === 'ios' ? right - sw : left, y, scale);
    }
  }

  // tall: try above the crop (just under the caption) and below it (down over the phone's lower part)
  const maxH = phone.height * TALL_MAX_HEIGHT;
  const aboveTop = captionBottom + GAP;
  const aboveBottom = crop.y - GAP;
  const belowTop = crop.y + crop.height + GAP;
  const belowBottom = L.height - MARGIN;
  const above = fit(caption.width, Math.min(maxH, aboveBottom - aboveTop));
  const below = fit(caption.width, Math.min(maxH, belowBottom - belowTop));
  const scale = Math.max(above, below);
  if (scale < MIN_CALLOUT_SCALE) throw tooBig();
  // lone phone: centred. Team: over its own phone, so the other one stays clear when the card's narrow enough
  const w = crop.width * scale;
  const cx = team ? phone.x + phone.width / 2 : L.width / 2;
  const x = Math.min(Math.max(cx - w / 2, caption.x), caption.x + caption.width - w);
  return below >= above ? sized(x, belowBottom - crop.height * scale, scale) : sized(x, aboveTop, scale);
}
