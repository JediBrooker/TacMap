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
