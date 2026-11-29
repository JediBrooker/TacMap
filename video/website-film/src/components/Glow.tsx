import React from 'react';
import {AbsoluteFill} from 'remotion';
import {screenRectFor} from '../lib/layout';
import type {HeldFrame, Pose} from '../lib/motion';
import type {ClipEntry} from '../lib/types';
import {ClipVideo} from './ClipVideo';

const SCALE = 1.6;
const BLUR_PX = 80;
const OPACITY = 0.35;
// Lifts dark UI (sheets, settings) enough to throw some light; white maps are already clipped so they barely change.
const BRIGHTNESS = 1.8;
// Fade the glow out before it reaches the frame's edges, which must stay the page's colour.
const EDGE = '9%';
const FADE_X = `linear-gradient(to right, transparent, #000 ${EDGE}, #000 calc(100% - ${EDGE}), transparent)`;
const FADE_Y = `linear-gradient(to bottom, transparent, #000 ${EDGE}, #000 calc(100% - ${EDGE}), transparent)`;

/**
 * The screen's light on the room: the same clip, enlarged, heavily blurred and faint, behind the phone.
 * It sits still with the phone, only its colour follows what's on screen. During a screen crossfade the held
 * frame's glow fades out under the new one, so the colour doesn't step at the cut either.
 */
export const Glow: React.FC<{
  clip: ClipEntry; height: number; pose: Pose; opacity?: number; held?: HeldFrame | null; screenOpacity?: number;
  startFrame?: number;
}> = ({clip, height, pose, opacity = 1, held = null, screenOpacity = 1, startFrame = 0}) => {
  const r = screenRectFor(clip.size, height * pose.scale);
  const w = r.width * SCALE;
  const h = r.height * SCALE;
  const style = (layerOpacity: number): React.CSSProperties => ({
    position: 'absolute', left: pose.x - w / 2, top: pose.y - h / 2, width: w, height: h,
    filter: `blur(${BLUR_PX}px) brightness(${BRIGHTNESS})`, opacity: OPACITY * opacity * layerOpacity,
  });
  const crossfading = held !== null && screenOpacity < 1;
  return (
    <AbsoluteFill style={{WebkitMaskImage: FADE_X, maskImage: FADE_X}}>
      <AbsoluteFill style={{WebkitMaskImage: FADE_Y, maskImage: FADE_Y}}>
        {crossfading && (
          <ClipVideo clip={held.clip} startFrame={held.startFrame} freezeAt={held.frame} style={style(1 - screenOpacity)} />
        )}
        <ClipVideo clip={clip} startFrame={startFrame} style={style(crossfading ? screenOpacity : 1)} />
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
