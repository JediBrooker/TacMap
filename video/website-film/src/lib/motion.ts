import type {StageLayout, TeamLayout} from './layout';
import type {PushIn, Side} from './types';

export interface Pose {
  /** Phone centre in frame px. */
  x: number;
  y: number;
  scale: number;
  /** Degrees. rotateY ±90 is edge-on. */
  rotateX: number;
  rotateY: number;
  rotateZ: number;
}

/** Frames of the edge-on turn at each end of a shot that has a neighbour. */
export const TURN_FRAMES = 8;
/** Frames of the fade-in rise of a shot with no previous shot (and the fall of one with no next shot). */
export const ENTRY_FRAMES = 24;
/** The phone pulls back slightly while it is edge-on. */
const TURN_SCALE = 0.9;

const lerp = (a: number, b: number, t: number) => a + (b - a) * t;
const mix = (a: Pose, b: Pose, t: number): Pose => ({
  x: lerp(a.x, b.x, t), y: lerp(a.y, b.y, t), scale: lerp(a.scale, b.scale, t),
  rotateX: lerp(a.rotateX, b.rotateX, t), rotateY: lerp(a.rotateY, b.rotateY, t), rotateZ: lerp(a.rotateZ, b.rotateZ, t),
});

// "Back" easings with a small overshoot (about 4 %): the incoming turn lands with a little spring,
// the outgoing turn winds up slightly first. Both reach the same speed at the boundary, so the turn reads as one move.
const easeOutBack = (t: number) => 1 + 2 * (t - 1) ** 3 + (t - 1) ** 2;
const easeInBack = (t: number) => 2 * t ** 3 - t ** 2;
const easeOutCubic = (t: number) => 1 - (1 - t) ** 3;
const easeInCubic = (t: number) => t ** 3;

/** The resting pose: angled a little toward the caption, with a slow drift made of incommensurate sines. */
function restPose(frame: number, side: Side, layout: StageLayout): Pose {
  const yaw = side === 'left' ? 4 : side === 'right' ? -4 : 0;
  const px = layout.phoneHeight / 900;
  return {
    x: layout.phoneX[side] + 5 * px * Math.sin(frame * 0.021 + 4.1),
    y: layout.phoneY + 9 * px * Math.sin(frame * 0.047 + 0.3),
    scale: 1 + 0.008 * Math.sin(frame * 0.033 + 1.1),
    rotateX: 2 + 2.2 * Math.sin(frame * 0.029 + 1.7),
    rotateY: yaw + 2.6 * Math.sin(frame * 0.038 + 0.6),
    rotateZ: 0.7 * Math.sin(frame * 0.025 + 2.3),
  };
}

/** Edge-on pose halfway between this shot's side and the neighbour's side, where the two shots meet. */
function edgeOn(side: Side, other: Side, layout: StageLayout, rotateY: number): Pose {
  return {
    x: (layout.phoneX[side] + layout.phoneX[other]) / 2, y: layout.phoneY, scale: TURN_SCALE,
    rotateX: 0, rotateY, rotateZ: 0,
  };
}

/** Lying back and lower, for a shot that rises in (or falls away) instead of turning. */
function settle(side: Side, layout: StageLayout): Pose {
  return {
    x: layout.phoneX[side], y: layout.phoneY + 50 * (layout.phoneHeight / 900), scale: 0.92,
    rotateX: 16, rotateY: (side === 'right' ? 12 : -12), rotateZ: 0,
  };
}

/**
 * Pose of a shot's phone at shot-local `frame`.
 * A shot with a neighbour meets it edge-on: its first TURN_FRAMES turn rotateY −90 → rest from the
 * midpoint toward `fromSide`; its last TURN_FRAMES turn rest → +90 toward `toSide`. The drift is
 * blended out during the turns, so the boundary frames are exactly ±90. Without a neighbour, the
 * phone rises in (or falls away) over ENTRY_FRAMES; the caller fades its opacity.
 */
export function phonePose(
  frame: number, durationInFrames: number, fromSide: Side | null, side: Side, toSide: Side | null,
  layout: StageLayout,
): Pose {
  let pose = restPose(frame, side, layout);

  if (fromSide === null) {
    if (frame < ENTRY_FRAMES) pose = mix(settle(side, layout), pose, easeOutCubic(Math.max(0, frame) / ENTRY_FRAMES));
  } else if (frame < TURN_FRAMES) {
    pose = mix(edgeOn(side, fromSide, layout, -90), pose, easeOutBack(Math.max(0, frame) / TURN_FRAMES));
  }

  const last = durationInFrames - 1;
  if (toSide === null) {
    const start = last - ENTRY_FRAMES;
    if (frame > start) pose = mix(pose, settle(side, layout), easeInCubic(Math.min(1, (frame - start) / ENTRY_FRAMES)));
  } else {
    const start = last - TURN_FRAMES;
    if (frame > start) pose = mix(pose, edgeOn(side, toSide, layout, 90), easeInBack(Math.min(1, (frame - start) / TURN_FRAMES)));
  }
  return pose;
}

/** Frames each way of a push-in's ease. */
export const PUSH_FRAMES = 18;
const MAX_PUSH_SCALE = 2.4;
/** At full push the rect fills this much of the screen (on its longer side), so there's a bit of air round it. */
const PUSH_FILL = 0.9;
const easeInOutCubic = (t: number) => (t < 0.5 ? 4 * t ** 3 : 1 - (-2 * t + 2) ** 3 / 2);

/**
 * Where to put the transform origin on one axis so a rect [start, start + size] sits in the middle of the
 * zoomed view at `scale`, pushed back in if that would run off the screen.
 * With origin o and scale s the view shows o * (1 - 1/s) .. that + 1/s, so any o in 0..1 keeps the zoomed
 * video covering the whole screen. Clamping o (not the rect) is what stops edge rects getting chopped.
 */
function pushOrigin(start: number, size: number, scale: number): number {
  if (scale <= 1) return start + size / 2;
  const view = 1 / scale;
  const from = Math.min(Math.max(start + size / 2 - view / 2, 0), 1 - view);
  return from / (1 - view);
}

/**
 * Zoom of the screen video toward a rect (0..1 of the screen). Eases in over PUSH_FRAMES from `at` seconds,
 * holds `hold` seconds, eases back. The target scale fits the rect's longer side to PUSH_FILL of the screen
 * (never below 1, never past MAX_PUSH_SCALE). The origin is fixed per push-in and clamped so the zoomed
 * screen never leaves the phone screen and the whole rect stays in view at every step of the ease.
 * The phone frame is not affected.
 */
export function pushIn(frame: number, fps: number, pushIns: PushIn[]): {scale: number; originX: number; originY: number} {
  for (const p of pushIns) {
    const start = p.at * fps;
    const holdEnd = start + PUSH_FRAMES + p.hold * fps;
    const end = holdEnd + PUSH_FRAMES;
    if (frame < start || frame > end) continue;
    const [x, y, w, h] = p.rect;
    const target = Math.max(1, Math.min(MAX_PUSH_SCALE, PUSH_FILL / Math.max(w, h)));
    const t = frame < start + PUSH_FRAMES ? (frame - start) / PUSH_FRAMES
      : frame <= holdEnd ? 1 : 1 - (frame - holdEnd) / PUSH_FRAMES;
    const e = easeInOutCubic(t);
    return {scale: (1 - e) + e * target, originX: pushOrigin(x, w, target), originY: pushOrigin(y, h, target)};
  }
  return {scale: 1, originX: 0.5, originY: 0.5};
}

/** The part of the screen (0..1, as [x, y, w, h]) that's visible inside the phone for a pushIn() result. */
export function pushView(push: {scale: number; originX: number; originY: number}): [number, number, number, number] {
  const view = 1 / push.scale;
  return [push.originX * (1 - view), push.originY * (1 - view), view, view];
}

/** Frames either side of a cut over which the phone kicks. */
export const KICK_FRAMES = 4;

/** A quick rotateY flick and dip in scale around each cut, so a cut inside a clip reads as a phone move. */
export function cutKick(frame: number, fps: number, cuts: number[]): {rotateY: number; scale: number} {
  for (const c of cuts) {
    const d = frame - c * fps;
    if (Math.abs(d) >= KICK_FRAMES) continue;
    const w = (1 + Math.cos((Math.PI * d) / KICK_FRAMES)) / 2;
    return {rotateY: -6 * Math.sin((Math.PI * d) / KICK_FRAMES), scale: 1 - 0.03 * w};
  }
  return {rotateY: 0, scale: 1};
}

/** `pose` with the cut kick for `cuts` (clip seconds) at shot-local `frame`, so a cut reads as a phone move. */
export function kicked(pose: Pose, frame: number, fps: number, cuts: number[]): Pose {
  const k = cutKick(frame, fps, cuts);
  return {...pose, rotateY: pose.rotateY + k.rotateY, scale: pose.scale * k.scale};
}

/** Frames of the fade of a shot with no neighbour on a side (it rises in or falls away instead of turning). */
export const FADE_FRAMES = 15;
const clamp01 = (v: number) => Math.min(1, Math.max(0, v));

/** Opacity of a shot's phone: 1, except fading in with no previous shot and out with no next shot. */
export function edgeFade(frame: number, durationInFrames: number, fromSide: Side | null, toSide: Side | null): number {
  const last = durationInFrames - 1;
  const fadeIn = fromSide === null ? clamp01(frame / FADE_FRAMES) : 1;
  const fadeOut = toSide === null ? clamp01((last - frame) / FADE_FRAMES) : 1;
  return Math.min(fadeIn, fadeOut);
}

/**
 * The team shot's two phones (iOS left, Android right) from the group pose (phonePose of the team shot).
 * They spread with the cosine of the turn: edge-on (±90°) both sit exactly where the neighbouring single
 * phone meets them; facing the viewer they rest `offsetX` either side of the group, at the team's height.
 */
export function pairPoses(group: Pose, team: TeamLayout, stage: StageLayout): [Pose, Pose] {
  const spread = Math.max(0, Math.cos((group.rotateY * Math.PI) / 180));
  const y = group.y + spread * (team.phoneY - stage.phoneY);
  return [
    {...group, x: group.x - spread * team.offsetX, y},
    {...group, x: group.x + spread * team.offsetX, y},
  ];
}

/** The film fades in from the page's colour over its first frames and out to it over its last. */
export const SEAM_IN_FRAMES = 12;
export const SEAM_OUT_FRAMES = 20;

/** Opacity of a solid --void overlay: 1 on the first and last frame, 0 between the two fades. */
export function loopSeamOpacity(frame: number, totalFrames: number): number {
  const fadeIn = clamp01(1 - frame / SEAM_IN_FRAMES);
  const fadeOut = clamp01((frame - (totalFrames - 1 - SEAM_OUT_FRAMES)) / SEAM_OUT_FRAMES);
  return Math.max(fadeIn, fadeOut);
}

const MUSIC_IN_FRAMES = 15;
const MUSIC_OUT_FRAMES = 45;

/** Music gain 0..1: a short fade-in (the track's first beat is abrupt) and a 45 frame fade-out to silence on the last frame. */
export function musicVolume(frame: number, totalFrames: number): number {
  const fadeIn = clamp01(frame / MUSIC_IN_FRAMES);
  const fadeOut = clamp01((totalFrames - 1 - frame) / MUSIC_OUT_FRAMES);
  return Math.min(fadeIn, fadeOut);
}
