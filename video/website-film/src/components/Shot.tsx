import React from 'react';
import {AbsoluteFill, interpolate, useCurrentFrame} from 'remotion';
import {layoutFor, type LayoutKind} from '../lib/layout';
import {cutKick, phonePose} from '../lib/motion';
import type {TimelineShot} from '../lib/types';
import {CAPTION_IN, CAPTION_OUT_BEFORE_END} from '../lib/caption';
import {Caption} from './Caption';
import {Glow} from './Glow';
import {Phone} from './Phone';

const FADE_FRAMES = 15;
const FPS = 30;
const clamp = {extrapolateLeft: 'clamp', extrapolateRight: 'clamp'} as const;

/** One phone shot: the glow, then the phone playing the shot's clip. Frame 0 is the shot's first frame. */
export const Shot: React.FC<{shot: TimelineShot; layout: LayoutKind}> = ({shot, layout}) => {
  const frame = useCurrentFrame();
  const L = layoutFor(layout);
  const clip = shot.clipEntries[0];
  const last = shot.durationInFrames - 1;
  const base = phonePose(frame, shot.durationInFrames, shot.prevSide, shot.side, shot.nextSide, L);
  // Cuts inside the clip are hidden by a quick kick of the phone.
  const kick = cutKick(frame, FPS, clip.cuts);
  const pose = {...base, rotateY: base.rotateY + kick.rotateY, scale: base.scale * kick.scale};
  // A shot with no neighbour on a side fades on that side instead of turning (see phonePose).
  const fadeIn = shot.prevSide === null ? interpolate(frame, [0, FADE_FRAMES], [0, 1], clamp) : 1;
  const fadeOut = shot.nextSide === null ? interpolate(frame, [last - FADE_FRAMES, last], [1, 0], clamp) : 1;
  const opacity = Math.min(fadeIn, fadeOut);

  return (
    <AbsoluteFill>
      <Glow clip={clip} height={L.phoneHeight} pose={pose} opacity={opacity} />
      <Phone clip={clip} height={L.phoneHeight} pose={pose} opacity={opacity} frame={frame} fps={FPS} pushIns={shot.pushIns} />
      <Caption
        text={shot.caption} box={L.caption} canvasWidth={L.width}
        inFrame={CAPTION_IN} outFrame={shot.durationInFrames - CAPTION_OUT_BEFORE_END}
        mirrored={layout === 'wide' && shot.side === 'right'}
      />
    </AbsoluteFill>
  );
};
