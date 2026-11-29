import React from 'react';
import {AbsoluteFill, useCurrentFrame, useVideoConfig} from 'remotion';
import {calloutBox, calloutStyle} from '../lib/callout';
import {teamCaptionFrames} from '../lib/caption';
import {layoutFor, teamLayoutFor, type LayoutKind} from '../lib/layout';
import {exitFade, heldFrame, screenCrossfade, teamBlend, teamPoses} from '../lib/motion';
import type {Device, TimelineShot} from '../lib/types';
import {CalloutCard} from './CalloutCard';
import {Caption} from './Caption';
import {Glow} from './Glow';
import {Phone} from './Phone';

const byDevice = (shot: TimelineShot, device: Device) => {
  const clip = shot.clipEntries.find(c => c.device === device);
  if (!clip) throw new Error(`team shot "${shot.id}" has no ${device} clip`);
  return clip;
};

/**
 * A team shot: the iOS phone on the left, the Android phone on the right, each with its own clip, taps and glow.
 * At the start of the team chapter the lone iPhone eases (once, TEAM_EASE_FRAMES) to its place in the pair while
 * the Android phone slides and fades in; at the chapter's end they ease back. Between two team shots nothing
 * moves, the screens just crossfade. A callout crops whichever phone it names (`device`, iPhone by default) and
 * sits on the outside of that phone in wide.
 */
export const TeamShot: React.FC<{
  shot: TimelineShot; prev: TimelineShot | null; next: TimelineShot | null; layout: LayoutKind;
}> = ({shot, prev, next, layout}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const L = layoutFor(layout);
  const T = teamLayoutFor(layout);
  const fromTeam = prev?.kind === 'team';
  const toTeam = next?.kind === 'team';
  const blend = teamBlend(frame, shot.durationInFrames, fromTeam, toTeam);
  const [iosPose, androidPose] = teamPoses(blend, L, T);
  const exit = !next || next.kind === 'end' ? exitFade(frame, shot.durationInFrames) : 1;
  const callout = calloutStyle(frame, fps, shot.callouts);
  const calloutDevice = callout?.visible.device ?? 'ios';
  const calloutClip = byDevice(shot, calloutDevice);
  const phones = ([['ios', iosPose, 1], ['android', androidPose, blend]] as const).map(([device, pose, shown]) => {
    const held = heldFrame(prev, device);
    return {
      clip: byDevice(shot, device), pose, held, opacity: shown * exit,
      screenOpacity: held ? screenCrossfade(frame, shot.durationInFrames) : 1,
    };
  });

  return (
    <AbsoluteFill>
      {/* Both glows first, so neither lies over the other phone. */}
      {phones.map(p => (
        <Glow
          key={p.clip.device} clip={p.clip} height={L.phoneHeight} pose={p.pose} opacity={p.opacity}
          held={p.held} screenOpacity={p.screenOpacity} startFrame={shot.clipStartFrame}
        />
      ))}
      {/* Android under the iPhone: in tall the two overlap for the first half of the ease, and the Android
          phone should come out from behind it, not be laid see-through over the top. */}
      {[...phones].reverse().map(p => (
        <Phone
          key={p.clip.device} clip={p.clip} height={L.phoneHeight} pose={p.pose} opacity={p.opacity}
          frame={frame} fps={fps} held={p.held} screenOpacity={p.screenOpacity} startFrame={shot.clipStartFrame}
        />
      ))}
      {callout && (
        <CalloutCard
          clip={calloutClip} rect={callout.visible.rect}
          box={calloutBox(layout, callout.visible.rect, calloutClip.size, true, calloutDevice)}
          opacity={callout.opacity * exit} translateY={callout.translateY} startFrame={shot.clipStartFrame}
        />
      )}
      <Caption text={shot.caption} box={T.caption} {...teamCaptionFrames(shot.durationInFrames, fromTeam, toTeam)} />
    </AbsoluteFill>
  );
};
