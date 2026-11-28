import type {StageLayout, TeamLayout} from './layout';
import type {ClipEntry, Device, PushIn, TimelineShot} from './types';

export interface Pose {
  /** Phone centre in frame px. */
  x: number;
  y: number;
  /** Multiplies the phone height the caller passes to Phone. 1 for a single phone. */
  scale: number;
}

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
const lerp = (a: number, b: number, t: number) => a + (b - a) * t;
const easeInOutCubic = (t: number) => (t < 0.5 ? 4 * t ** 3 : 1 - (-2 * t + 2) ** 3 / 2);

/**
 * Where the phone is at shot-local `frame`. Always the same spot, flat and full size: v1's drift, tilt
 * and edge-on turns are gone for good. Frame and duration stay in the signature so the test can pin
 * "every frame of a shot gets the same pose" and nobody sneaks idle motion back in.
 */
export function phonePose(_frame: number, _durationInFrames: number, layout: StageLayout): Pose {
  return {x: layout.phoneX, y: layout.phoneY, scale: 1};
}

/** Frames of the team chapter's one ease in (and one ease out). */
export const TEAM_EASE_FRAMES = 15;

/**
 * How far into the side-by-side pair layout a team shot is, 0..1 (0 = the lone phone's place).
 * Eases in over TEAM_EASE_FRAMES only when the previous shot isn't a team shot, and back out over the last
 * TEAM_EASE_FRAMES only when the next one isn't. Between two team shots it just sits at 1.
 */
export function teamBlend(frame: number, durationInFrames: number, fromTeam: boolean, toTeam: boolean): number {
  const easeIn = fromTeam ? 1 : easeInOutCubic(clamp01(frame / TEAM_EASE_FRAMES));
  const easeOut = toTeam ? 1 : easeInOutCubic(clamp01((durationInFrames - 1 - frame) / TEAM_EASE_FRAMES));
  return Math.min(easeIn, easeOut);
}

/**
 * The two team phones (iOS, Android) at `blend` (see teamBlend). At 0 the iPhone is exactly the lone phone
 * (same pose as phonePose) so the cut into the chapter can't be seen; at 1 both sit side by side at the team
 * height. Scales are relative to the stage's phoneHeight. The Android phone's opacity is the blend itself,
 * the caller does that.
 */
export function teamPoses(blend: number, stage: StageLayout, team: TeamLayout): [Pose, Pose] {
  const pairScale = team.phoneHeight / stage.phoneHeight;
  const iosX = stage.width / 2 - team.offsetX;
  const androidX = stage.width / 2 + team.offsetX;
  // lerp(a, b, 0) is exactly a, so at blend 0 this really is the lone phone, not a float off it
  return [
    {x: lerp(stage.phoneX, iosX, blend), y: lerp(stage.phoneY, team.phoneY, blend), scale: lerp(1, pairScale, blend)},
    {x: androidX + (1 - blend) * team.slideX, y: team.phoneY, scale: pairScale},
  ];
}

/** Frames of the screen crossfade from one shot into the next. */
export const CROSSFADE_FRAMES = 8;

/** Opacity of this shot's screen over the previous shot's held last frame: 0 -> 1 over CROSSFADE_FRAMES. */
export function screenCrossfade(frame: number, _durationInFrames: number): number {
  return clamp01(frame / CROSSFADE_FRAMES);
}

/** A still frame of the previous shot's clip, shown under the incoming screen while it crossfades. */
export interface HeldFrame { clip: ClipEntry; frame: number; pushIns: PushIn[] }

/**
 * The previous shot's last frame on `device`, or null if there's nothing to crossfade from (first shot,
 * after the end card, or the previous shot had no phone of that device).
 */
export function heldFrame(prev: TimelineShot | null, device: Device): HeldFrame | null {
  if (!prev || prev.kind === 'end') return null;
  const clip = prev.clipEntries.find(c => c.device === device);
  if (!clip) return null;
  return {clip, frame: prev.durationInFrames - 1, pushIns: prev.kind === 'phone' ? prev.pushIns : []};
}

/** Frames the phone takes to fade away before the end card, so it isn't a hard cut to an empty frame. */
export const EXIT_FRAMES = 12;

/** Opacity of a shot's phone when the next shot is the end card: 1, then down to 0 on the last frame. */
export function exitFade(frame: number, durationInFrames: number): number {
  return clamp01((durationInFrames - 1 - frame) / EXIT_FRAMES);
}

/** Frames each way of a push-in's ease. */
export const PUSH_FRAMES = 20;
const MAX_PUSH_SCALE = 2.4;
/** At full push the rect fills this much of the screen (on its longer side), so there's a bit of air round it. */
const PUSH_FILL = 0.9;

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
