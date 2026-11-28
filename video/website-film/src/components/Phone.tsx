import React from 'react';
import {AbsoluteFill, OffthreadVideo, staticFile} from 'remotion';
import {screenRectFor} from '../lib/layout';
import type {Pose} from '../lib/motion';
import {pushIn} from '../lib/motion';
import type {ClipEntry, PushIn} from '../lib/types';
import {TapCircles} from './TapCircles';

/** Camera distance for the 3D turn and tilt; the camera looks at the centre of the frame. */
const PERSPECTIVE_PX = 2200;
const BEZEL = '#050708';
const SIDE = 'linear-gradient(90deg, #101416, #3a4347 45%, #59646a 50%, #3a4347 55%, #101416)';
/** The phone's sides fade in between these angles; at rest they would be a stray hairline. */
const SIDES_FROM_DEG = 12;
const SIDES_FULL_DEG = 30;

/**
 * A generic modern phone drawn in code: thin near-black bezel, large corner radius, a thin rim whose
 * highlight sweeps with rotateY, a soft drop shadow and a little thickness that shows when it turns
 * edge-on. The screen plays `clip` at the clip's own aspect. `height` is the phone's outer height.
 */
export const Phone: React.FC<{
  clip: ClipEntry; height: number; pose: Pose; opacity?: number; frame?: number; fps?: number; pushIns?: PushIn[];
}> = ({
  clip, height, pose, opacity = 1, frame = 0, fps = 30, pushIns = [],
}) => {
  const push = pushIn(frame, fps, pushIns);
  const r = screenRectFor(clip.size, height);
  const outerW = r.width + 2 * r.bezel;
  const outerH = r.height + 2 * r.bezel;
  const outerR = r.radius + r.bezel;
  const rim = Math.max(1.5, height * 0.0022);
  const depth = height * 0.02;
  const box: React.CSSProperties = {
    position: 'absolute', left: pose.x - outerW / 2, top: pose.y - outerH / 2, width: outerW, height: outerH,
  };
  const rotate = `rotateY(${pose.rotateY}deg) rotateX(${pose.rotateX}deg) rotateZ(${pose.rotateZ}deg) scale(${pose.scale})`;

  // Light from the upper left: the bright part of the rim sweeps around as the phone turns.
  const angle = 135 + pose.rotateY * 2.5;
  const lit = 0.5 + 0.2 * Math.sin((pose.rotateY * Math.PI) / 180);
  const rimFill = `linear-gradient(${angle}deg, rgba(255,255,255,${lit}) 0%, rgba(255,255,255,0.12) 18%,`
    + ' rgba(255,255,255,0.05) 50%, rgba(255,255,255,0.12) 82%, rgba(255,255,255,0.32) 100%), #1c2226';

  const turned = Math.abs(pose.rotateY);
  const sideOpacity = Math.min(1, (turned - SIDES_FROM_DEG) / (SIDES_FULL_DEG - SIDES_FROM_DEG));
  const side = (left: number): React.CSSProperties => ({
    position: 'absolute', left, top: outerR * 0.7, width: depth, height: outerH - outerR * 1.4,
    borderRadius: depth / 2, background: SIDE, transform: 'rotateY(90deg)', opacity: sideOpacity,
  });

  return (
    // Opacity lives on this flat wrapper: opacity on a preserve-3d element would flatten it.
    <AbsoluteFill style={{perspective: PERSPECTIVE_PX, perspectiveOrigin: '50% 50%', opacity}}>
      {/* Drop shadow: a separate element, so the 3D sides never slice it. */}
      <div style={{
        ...box, borderRadius: outerR, background: 'rgba(0,0,0,0.6)', filter: `blur(${height * 0.035}px)`,
        transform: `translateY(${height * 0.03}px) ${rotate}`,
      }} />
      <div style={{...box, transformStyle: 'preserve-3d', transform: rotate}}>
        {turned > SIDES_FROM_DEG && (
          <>
            <div style={side(-depth / 2)} />
            <div style={side(outerW - depth / 2)} />
          </>
        )}
        <div style={{
          position: 'absolute', inset: 0, boxSizing: 'border-box', padding: rim, borderRadius: outerR,
          background: rimFill, transform: `translateZ(${depth / 2}px)`,
        }}>
          <div style={{
            width: '100%', height: '100%', boxSizing: 'border-box', padding: r.bezel - rim,
            borderRadius: outerR - rim, background: BEZEL,
          }}>
            <div style={{width: r.width, height: r.height, borderRadius: r.radius, overflow: 'hidden', position: 'relative'}}>
              {/* Zoom layer: the push-in scales video and tap rings together; the phone frame stays put. */}
              <div style={{
                position: 'absolute', inset: 0, transformOrigin: `${push.originX * 100}% ${push.originY * 100}%`,
                transform: `scale(${push.scale})`,
              }}>
                <OffthreadVideo
                  src={staticFile(clip.file)}
                  muted
                  style={{display: 'block', width: '100%', height: '100%', objectFit: 'cover'}}
                />
                <TapCircles taps={clip.taps} frame={frame} fps={fps} diameter={r.width * 0.16} counterScale={push.scale} />
              </div>
            </div>
          </div>
        </div>
      </div>
    </AbsoluteFill>
  );
};
