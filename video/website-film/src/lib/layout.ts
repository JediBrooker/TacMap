export type LayoutKind = 'wide' | 'tall';

export interface CaptionBox {
  /** Left edge of the caption box, in frame px. */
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
  /** Phone centre x, in frame px. The phone has exactly one place. */
  phoneX: number;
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
    // Big phone left of centre (92% of the height), caption to its right. 900 px at 52 fits 30 chars.
    return {
      width: 1920, height: 1080, phoneHeight: 994, phoneX: 620, phoneY: 540,
      caption: {x: 960, y: 540, width: 900, align: 'left', fontSize: 52},
    };
  }
  // Tall (4:5): phone centred (78% of the height), sat low so the caption has room above it.
  return {
    width: 1080, height: 1350, phoneHeight: 1053, phoneX: 540, phoneY: 760,
    caption: {x: 60, y: 130, width: 960, align: 'center', fontSize: 48},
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
  /** Outer height of each of the two phones. */
  phoneHeight: number;
  /** The iOS phone rests this far left of the frame's centre, the Android phone this far right. */
  offsetX: number;
  /** The pair's centre y. */
  phoneY: number;
  /** The Android phone slides in from this far right of its spot. Tall has hardly any room, so it barely moves. */
  slideX: number;
  caption: CaptionBox;
}

/**
 * Team shot: two phones side by side, centred, the caption under them (wide) or above them (tall).
 * offsetX is picked per layout so the gap between the two phones lands around 50-80 px.
 */
export function teamLayoutFor(kind: LayoutKind): TeamLayout {
  if (kind === 'wide') {
    return {phoneHeight: 864, offsetX: 245, phoneY: 472, slideX: 160, caption: {x: 510, y: 990, width: 900, align: 'center', fontSize: 52}};
  }
  // bottom edge lines up with the single phone's, so the iPhone shrinks down toward it and the caption doesn't move
  return {phoneHeight: 945, offsetX: 248, phoneY: 814, slideX: 40, caption: {x: 60, y: 130, width: 960, align: 'center', fontSize: 48}};
}

/** A plain rect in frame px, top-left corner plus size. */
export interface Box { x: number; y: number; width: number; height: number }

/**
 * Where a phone sits once it's at rest: its outer frame and its screen, in frame px. Lone phone (team false)
 * is the one place from layoutFor; in a team shot it's the pair spot from teamLayoutFor (iPhone left, Android
 * right), i.e. teamPoses at blend 1. Callout cards use this to stay off the phone and find the crop.
 */
export function phoneBoxFor(
  kind: LayoutKind, clipSize: readonly [number, number], team: boolean, device: 'ios' | 'android' = 'ios',
): {phone: Box; screen: Box} {
  const L = layoutFor(kind);
  const T = teamLayoutFor(kind);
  const height = team ? T.phoneHeight : L.phoneHeight;
  const cx = team ? L.width / 2 + (device === 'ios' ? -T.offsetX : T.offsetX) : L.phoneX;
  const cy = team ? T.phoneY : L.phoneY;
  const r = screenRectFor(clipSize, height);
  const outerW = r.width + 2 * r.bezel;
  const outerH = r.height + 2 * r.bezel;
  const phone = {x: cx - outerW / 2, y: cy - outerH / 2, width: outerW, height: outerH};
  return {phone, screen: {x: phone.x + r.bezel, y: phone.y + r.bezel, width: r.width, height: r.height}};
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
