import React from 'react';
import {AbsoluteFill, useCurrentFrame, useVideoConfig} from 'remotion';
import {captionFrames} from '../lib/caption';
import {layoutFor, teamLayoutFor, type LayoutKind} from '../lib/layout';
import {edgeFade, kicked, pairPoses, phonePose} from '../lib/motion';
import type {ClipEntry, TimelineShot} from '../lib/types';
import {Caption} from './Caption';
import {Glow} from './Glow';
import {Phone} from './Phone';

const byDevice = (shot: TimelineShot, device: ClipEntry['device']) => {
  const clip = shot.clipEntries.find(c => c.device === device);
  if (!clip) throw new Error(`team shot "${shot.id}" has no ${device} clip`);
  return clip;
};

/**
 * The team shot: the iOS phone on the left and the Android phone on the right, each playing its own clip
 * with its own taps and glow. They turn in and out together with the single shots' turn (see pairPoses).
 */
export const TeamShot: React.FC<{shot: TimelineShot; layout: LayoutKind}> = ({shot, layout}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const L = layoutFor(layout);
  const T = teamLayoutFor(layout);
  const group = phonePose(frame, shot.durationInFrames, shot.prevSide, shot.side, shot.nextSide, L);
  const opacity = edgeFade(frame, shot.durationInFrames, shot.prevSide, shot.nextSide);
  const [leftPose, rightPose] = pairPoses(group, T, L);
  // Each phone kicks at its own clip's cuts.
  const phones = [
    {clip: byDevice(shot, 'ios'), base: leftPose},
    {clip: byDevice(shot, 'android'), base: rightPose},
  ].map(({clip, base}) => ({clip, pose: kicked(base, frame, fps, clip.cuts)}));

  return (
    <AbsoluteFill>
      {/* Both glows first, so neither lies over the other phone. */}
      {phones.map(({clip, pose}) => (
        <Glow key={clip.file} clip={clip} height={T.phoneHeight} pose={pose} opacity={opacity} />
      ))}
      {phones.map(({clip, pose}) => (
        <Phone key={clip.file} clip={clip} height={T.phoneHeight} pose={pose} opacity={opacity} frame={frame} fps={fps} />
      ))}
      <Caption text={shot.caption} box={T.caption} canvasWidth={L.width} {...captionFrames(shot.durationInFrames)} />
    </AbsoluteFill>
  );
};
