import React from 'react';
import {AbsoluteFill, useCurrentFrame, useVideoConfig} from 'remotion';
import {layoutFor, type LayoutKind} from '../lib/layout';
import {edgeFade, kicked, phonePose} from '../lib/motion';
import type {TimelineShot} from '../lib/types';
import {captionFrames} from '../lib/caption';
import {Caption} from './Caption';
import {Glow} from './Glow';
import {Phone} from './Phone';

/** One phone shot: the glow, then the phone playing the shot's clip. Frame 0 is the shot's first frame. */
export const Shot: React.FC<{shot: TimelineShot; layout: LayoutKind}> = ({shot, layout}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const L = layoutFor(layout);
  const clip = shot.clipEntries[0];
  const base = phonePose(frame, shot.durationInFrames, shot.prevSide, shot.side, shot.nextSide, L);
  // Cuts inside the clip are hidden by a quick kick of the phone.
  const pose = kicked(base, frame, fps, clip.cuts);
  // A shot with no neighbour on a side fades on that side instead of turning (see phonePose).
  const opacity = edgeFade(frame, shot.durationInFrames, shot.prevSide, shot.nextSide);

  return (
    <AbsoluteFill>
      <Glow clip={clip} height={L.phoneHeight} pose={pose} opacity={opacity} />
      <Phone clip={clip} height={L.phoneHeight} pose={pose} opacity={opacity} frame={frame} fps={fps} pushIns={shot.pushIns} />
      <Caption
        text={shot.caption} box={L.caption} canvasWidth={L.width}
        {...captionFrames(shot.durationInFrames)}
        mirrored={layout === 'wide' && shot.side === 'right'}
      />
    </AbsoluteFill>
  );
};
