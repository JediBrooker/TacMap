import React from 'react';
import {AbsoluteFill} from 'remotion';
import {screenRectFor} from '../lib/layout';
import type {HeldFrame, Pose} from '../lib/motion';
import type {ClipEntry} from '../lib/types';
import {ClipVideo} from './ClipVideo';
import {TapCircles} from './TapCircles';

const BEZEL = '#050708';
// Light from the upper left, fixed. The phone never turns so the rim highlight doesn't need to move either.
const RIM_FILL = 'linear-gradient(135deg, rgba(255,255,255,0.5) 0%, rgba(255,255,255,0.12) 18%,'
  + ' rgba(255,255,255,0.05) 50%, rgba(255,255,255,0.12) 82%, rgba(255,255,255,0.32) 100%), #1c2226';
const VIDEO_STYLE: React.CSSProperties = {display: 'block', width: '100%', height: '100%', objectFit: 'cover'};

/** The screen video (or a held frame of it) plus taps. Never zoomed: small stuff gets a callout card instead. */
const ScreenLayer: React.FC<{
  clip: ClipEntry; frame: number; fps: number; tapDiameter: number; startFrame?: number; freeze?: boolean; opacity?: number;
}> = ({clip, frame, fps, tapDiameter, startFrame = 0, freeze = false, opacity = 1}) => (
  <div style={{position: 'absolute', inset: 0, opacity}}>
    <ClipVideo clip={clip} startFrame={startFrame} freezeAt={freeze ? frame : undefined} style={VIDEO_STYLE} />
    {/* taps are in clip time, so they get the clip offset too */}
    {!freeze && <TapCircles taps={clip.taps} frame={frame + startFrame} fps={fps} diameter={tapDiameter} />}
  </div>
);

/**
 * A generic modern phone drawn in code: thin near-black bezel, big corner radius, a thin lit rim and a soft
 * drop shadow. It's flat on purpose, no 3D at all. The screen plays `clip` at the clip's own aspect.
 * The phone is laid out at `height * pose.scale` (not CSS-scaled), so a scale of 1 is pixel-identical every time.
 * While `held` is set and `screenOpacity` < 1, the held frame sits under the screen and the clip fades in over it.
 * `startFrame` is the shot's clipStartFrame.
 */
export const Phone: React.FC<{
  clip: ClipEntry; height: number; pose: Pose; opacity?: number; frame?: number; fps?: number;
  held?: HeldFrame | null; screenOpacity?: number; startFrame?: number;
}> = ({
  clip, height: baseHeight, pose, opacity = 1, frame = 0, fps = 30, held = null, screenOpacity = 1, startFrame = 0,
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
              <ScreenLayer
                clip={held.clip} frame={held.frame} startFrame={held.startFrame} fps={fps} tapDiameter={tapDiameter} freeze
              />
            )}
            <ScreenLayer
              clip={clip} frame={frame} fps={fps} tapDiameter={tapDiameter} startFrame={startFrame}
              opacity={crossfading ? screenOpacity : 1}
            />
          </div>
        </div>
      </div>
    </AbsoluteFill>
  );
};
