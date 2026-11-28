import React from 'react';
import {AbsoluteFill} from 'remotion';
import {screenRectFor} from '../lib/layout';
import type {HeldFrame, Pose} from '../lib/motion';
import {pushIn} from '../lib/motion';
import type {ClipEntry, PushIn} from '../lib/types';
import {ClipVideo} from './ClipVideo';
import {TapCircles} from './TapCircles';

const BEZEL = '#050708';
// Light from the upper left, fixed. The phone never turns so the rim highlight doesn't need to move either.
const RIM_FILL = 'linear-gradient(135deg, rgba(255,255,255,0.5) 0%, rgba(255,255,255,0.12) 18%,'
  + ' rgba(255,255,255,0.05) 50%, rgba(255,255,255,0.12) 82%, rgba(255,255,255,0.32) 100%), #1c2226';
const VIDEO_STYLE: React.CSSProperties = {display: 'block', width: '100%', height: '100%', objectFit: 'cover'};

/** The screen video (or a held frame of it) plus taps, zoomed by any push-in. The phone frame isn't touched. */
const ScreenLayer: React.FC<{
  clip: ClipEntry; frame: number; fps: number; pushIns: PushIn[]; tapDiameter: number; freeze?: boolean; opacity?: number;
}> = ({clip, frame, fps, pushIns, tapDiameter, freeze = false, opacity = 1}) => {
  const push = pushIn(frame, fps, pushIns);
  return (
    <div style={{
      position: 'absolute', inset: 0, opacity, transformOrigin: `${push.originX * 100}% ${push.originY * 100}%`,
      transform: push.scale === 1 ? undefined : `scale(${push.scale})`,
    }}>
      <ClipVideo clip={clip} freezeAt={freeze ? frame : undefined} style={VIDEO_STYLE} />
      {!freeze && <TapCircles taps={clip.taps} frame={frame} fps={fps} diameter={tapDiameter} counterScale={push.scale} />}
    </div>
  );
};

/**
 * A generic modern phone drawn in code: thin near-black bezel, big corner radius, a thin lit rim and a soft
 * drop shadow. It's flat on purpose, no 3D at all. The screen plays `clip` at the clip's own aspect.
 * The phone is laid out at `height * pose.scale` (not CSS-scaled), so a scale of 1 is pixel-identical every time.
 * While `held` is set and `screenOpacity` < 1, the held frame sits under the screen and the clip fades in over it.
 */
export const Phone: React.FC<{
  clip: ClipEntry; height: number; pose: Pose; opacity?: number; frame?: number; fps?: number; pushIns?: PushIn[];
  held?: HeldFrame | null; screenOpacity?: number;
}> = ({
  clip, height: baseHeight, pose, opacity = 1, frame = 0, fps = 30, pushIns = [], held = null, screenOpacity = 1,
}) => {
  const height = baseHeight * pose.scale;
  const r = screenRectFor(clip.size, height);
  const outerW = r.width + 2 * r.bezel;
  const outerH = r.height + 2 * r.bezel;
  const outerR = r.radius + r.bezel;
  const rim = Math.max(1.5, height * 0.0022);
  const box: React.CSSProperties = {
    position: 'absolute', left: pose.x - outerW / 2, top: pose.y - outerH / 2, width: outerW, height: outerH,
  };
  const tapDiameter = r.width * 0.16;
  const crossfading = held !== null && screenOpacity < 1;

  return (
    <AbsoluteFill style={{opacity}}>
      <div style={{
        ...box, borderRadius: outerR, background: 'rgba(0,0,0,0.6)', filter: `blur(${height * 0.035}px)`,
        transform: `translateY(${height * 0.03}px)`,
      }} />
      <div style={{...box, boxSizing: 'border-box', padding: rim, borderRadius: outerR, background: RIM_FILL}}>
        <div style={{
          width: '100%', height: '100%', boxSizing: 'border-box', padding: r.bezel - rim,
          borderRadius: outerR - rim, background: BEZEL,
        }}>
          <div style={{width: r.width, height: r.height, borderRadius: r.radius, overflow: 'hidden', position: 'relative'}}>
            {crossfading && (
              <ScreenLayer clip={held.clip} frame={held.frame} fps={fps} pushIns={held.pushIns} tapDiameter={tapDiameter} freeze />
            )}
            <ScreenLayer
              clip={clip} frame={frame} fps={fps} pushIns={pushIns} tapDiameter={tapDiameter}
              opacity={crossfading ? screenOpacity : 1}
            />
          </div>
        </div>
      </div>
    </AbsoluteFill>
  );
};
