import type {Side} from './types';

export type LayoutKind = 'wide' | 'tall';

export interface CaptionBox {
  /** Left edge of the caption box, in frame px. Wide: for a phone on the left; mirror it for a phone on the right. */
  x: number;
  /** Vertical centre of the caption line, in frame px. */
  y: number;
  width: number;
  align: 'left' | 'center';
  fontSize: number;
}

export interface StageLayout {
  width: number;
  height: number;
  /** Outer height of the phone (screen plus bezel), in frame px. */
  phoneHeight: number;
  /** Phone centre x for each side, in frame px. */
  phoneX: Record<Side, number>;
  /** Phone centre y, in frame px. */
  phoneY: number;
  caption: CaptionBox;
}

export interface ScreenRect {
  /** Screen (video) size in px; same aspect as the clip. */
  width: number;
  height: number;
  /** Bezel thickness around the screen. The phone's outer size is screen + 2 × bezel. */
  bezel: number;
  /** Corner radius of the screen. The frame's outer radius is radius + bezel. */
  radius: number;
}

const BEZEL = 0.0145;  // of phone height: thin, like a modern phone
const RADIUS = 0.135;  // of screen width: large, modern-phone corners

export function layoutFor(kind: LayoutKind): StageLayout {
  if (kind === 'wide') {
    // Phone on one side, the caption beside it. Sides mirror about the centre.
    return {
      width: 1920, height: 1080, phoneHeight: 900,
      phoneX: {left: 360, right: 1560, center: 960}, phoneY: 540,
      caption: {x: 655, y: 540, width: 1200, align: 'left', fontSize: 64},
    };
  }
  // Tall (4:5): phone centred, caption centred above it.
  return {
    width: 1080, height: 1350, phoneHeight: 980,
    phoneX: {left: 540, right: 540, center: 540}, phoneY: 730,
    caption: {x: 60, y: 150, width: 960, align: 'center', fontSize: 52},
  };
}

/** The phone's screen for a clip of `clipSize` (px) in a phone `phoneHeight` tall: never stretches the clip. */
export function screenRectFor(clipSize: readonly [number, number], phoneHeight: number): ScreenRect {
  const [w, h] = clipSize;
  const bezel = phoneHeight * BEZEL;
  const height = phoneHeight - 2 * bezel;
  const width = (height * w) / h;
  return {width, height, bezel, radius: Math.min(width, height) * RADIUS};
}

export interface TeamLayout {
  /** Outer height of each of the two phones: 0.82 of the single phone's. */
  phoneHeight: number;
  /** The iOS phone rests this far left of the stage's centre phone x, the Android phone this far right. */
  offsetX: number;
  /** The pair's centre y at rest. While edge-on the phones are at the single phone's place (see pairPoses). */
  phoneY: number;
  caption: CaptionBox;
}

const TEAM_SCALE = 0.82;

/** Team shot: two phones side by side, the caption centred under them (wide) or above them (tall). */
export function teamLayoutFor(kind: LayoutKind): TeamLayout {
  const phoneHeight = layoutFor(kind).phoneHeight * TEAM_SCALE;
  const offsetX = 0.3 * phoneHeight;
  if (kind === 'wide') {
    return {phoneHeight, offsetX, phoneY: 480, caption: {x: 360, y: 950, width: 1200, align: 'center', fontSize: 64}};
  }
  return {phoneHeight, offsetX, phoneY: 740, caption: {x: 60, y: 250, width: 960, align: 'center', fontSize: 52}};
}

export interface EndCardLayout {
  /** Side and vertical centre of the app icon. */
  icon: {size: number; y: number};
  /** Font size and vertical centre of the "TacMap" name. */
  name: {fontSize: number; y: number};
  tagline: CaptionBox;
  /**
   * Height of the App Store badge (the Google Play image carries its own padding, so it is drawn 1.5× as tall,
   * as on the site), the badges' vertical centre, and the gap between the two images.
   */
  badges: {height: number; y: number; gap: number};
}

/** End card: icon, name, tagline and store badges stacked and centred, the block centred in the frame. */
export function endCardLayoutFor(kind: LayoutKind): EndCardLayout {
  const {width, height} = layoutFor(kind);
  const s = kind === 'wide'
    ? {icon: 184, name: 112, tagline: 64, badge: 68}
    : {icon: 200, name: 112, tagline: 52, badge: 64};
  // Heights of the stacked items and the gaps between them, top to bottom.
  const items = [s.icon, s.name * 1.2, s.tagline * 1.2, s.badge];
  const gaps = [0.16 * s.icon, 0.2 * s.name, 1.1 * s.badge];
  const total = items.reduce((a, b) => a + b, 0) + gaps.reduce((a, b) => a + b, 0);
  const centres: number[] = [];
  let y = (height - total) / 2;
  items.forEach((h, i) => {
    centres.push(y + h / 2);
    y += h + (gaps[i] ?? 0);
  });
  const captionWidth = kind === 'wide' ? 1200 : 960;
  return {
    icon: {size: s.icon, y: centres[0]},
    name: {fontSize: s.name, y: centres[1]},
    tagline: {x: (width - captionWidth) / 2, y: centres[2], width: captionWidth, align: 'center', fontSize: s.tagline},
    badges: {height: s.badge, y: centres[3], gap: 0.4 * s.badge},
  };
}
