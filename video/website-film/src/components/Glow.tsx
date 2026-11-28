import React from 'react';
import {AbsoluteFill, OffthreadVideo, staticFile} from 'remotion';
import {screenRectFor} from '../lib/layout';
import type {Pose} from '../lib/motion';
import type {ClipEntry} from '../lib/types';

const SCALE = 1.6;
const BLUR_PX = 80;
const OPACITY = 0.35;
// Lifts dark UI (sheets, settings) enough to throw some light; white maps are already clipped so they barely change.
const BRIGHTNESS = 1.8;
// Fade the glow out before it reaches the frame's edges, which must stay the page's colour.
const EDGE = '9%';
const FADE_X = `linear-gradient(to right, transparent, #000 ${EDGE}, #000 calc(100% - ${EDGE}), transparent)`;
const FADE_Y = `linear-gradient(to bottom, transparent, #000 ${EDGE}, #000 calc(100% - ${EDGE}), transparent)`;

/** The screen's light on the room: the same clip, enlarged, heavily blurred and faint, behind the phone. */
export const Glow: React.FC<{clip: ClipEntry; height: number; pose: Pose; opacity?: number}> = ({
  clip, height, pose, opacity = 1,
}) => {
  const r = screenRectFor(clip.size, height);
  const w = r.width * SCALE * pose.scale;
  const h = r.height * SCALE * pose.scale;
  // Dims as the screen turns away and is gone edge-on (±90°), which is exactly where one shot's clip hands over
  // to the next, so the glow's colour never steps at a turn.
  const facing = Math.max(0, Math.cos((pose.rotateY * Math.PI) / 180));
  return (
    <AbsoluteFill style={{WebkitMaskImage: FADE_X, maskImage: FADE_X}}>
      <AbsoluteFill style={{WebkitMaskImage: FADE_Y, maskImage: FADE_Y}}>
        <OffthreadVideo
          src={staticFile(clip.file)}
          muted
          style={{
            position: 'absolute', left: pose.x - w / 2, top: pose.y - h / 2, width: w, height: h,
            filter: `blur(${BLUR_PX}px) brightness(${BRIGHTNESS})`, opacity: OPACITY * opacity * facing,
          }}
        />
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
