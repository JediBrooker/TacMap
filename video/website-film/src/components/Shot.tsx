import React from 'react';
import {AbsoluteFill, useCurrentFrame, useVideoConfig} from 'remotion';
import {calloutBox, calloutStyle} from '../lib/callout';
import {captionFrames} from '../lib/caption';
import {layoutFor, type LayoutKind} from '../lib/layout';
import {exitFade, heldFrame, phonePose, screenCrossfade} from '../lib/motion';
import type {TimelineShot} from '../lib/types';
import {CalloutCard} from './CalloutCard';
import {Caption} from './Caption';
import {Glow} from './Glow';
import {Phone} from './Phone';

/**
 * One phone shot: the glow, the phone playing the shot's clip, any callout cards, the caption. Frame 0 is the
 * shot's first frame. The phone never moves, callouts or not. Coming from another shot with a phone of the
 * same device, the screen crossfades from that shot's last frame; going into the end card the phone fades away.
 */
export const Shot: React.FC<{
  shot: TimelineShot; prev: TimelineShot | null; next: TimelineShot | null; layout: LayoutKind;
}> = ({shot, prev, next, layout}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const L = layoutFor(layout);
  const clip = shot.clipEntries[0];
  const pose = phonePose(frame, shot.durationInFrames, L);
  const held = heldFrame(prev, clip.device);
  const screenOpacity = held ? screenCrossfade(frame, shot.durationInFrames) : 1;
  const opacity = !next || next.kind === 'end' ? exitFade(frame, shot.durationInFrames) : 1;
  const callout = calloutStyle(frame, fps, shot.callouts);

  return (
    <AbsoluteFill>
      <Glow
        clip={clip} height={L.phoneHeight} pose={pose} opacity={opacity} held={held} screenOpacity={screenOpacity}
        startFrame={shot.clipStartFrame}
      />
      <Phone
        clip={clip} height={L.phoneHeight} pose={pose} opacity={opacity} frame={frame} fps={fps}
        held={held} screenOpacity={screenOpacity} startFrame={shot.clipStartFrame}
      />
      {callout && (
        <CalloutCard
          clip={clip} rect={callout.visible.rect} box={calloutBox(layout, callout.visible.rect, clip.size, false)}
          opacity={callout.opacity * opacity} translateY={callout.translateY} startFrame={shot.clipStartFrame}
        />
      )}
      <Caption text={shot.caption} box={L.caption} {...captionFrames(shot.durationInFrames)} />
    </AbsoluteFill>
  );
};
