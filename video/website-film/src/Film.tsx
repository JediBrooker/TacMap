import React from 'react';
import {AbsoluteFill, Audio, Sequence, staticFile, useCurrentFrame, useVideoConfig} from 'remotion';
import {EndCard} from './components/EndCard';
import {Shot} from './components/Shot';
import {Stage, VOID} from './components/Stage';
import {TeamShot} from './components/TeamShot';
import type {LayoutKind} from './lib/layout';
import {loopSeamOpacity, musicVolume} from './lib/motion';
import fullBoard from './data/storyboard-full.json';
import teaserBoard from './data/storyboard-teaser.json';
import type {Storyboard, TimelineShot, Timeline} from './lib/types';

export type Layout = LayoutKind;
export type Cut = 'full' | 'teaser';
export type FilmProps = {
  footage: 'placeholder' | 'real';
  layout: Layout;
  cut: Cut;
  timeline?: Timeline;
};

type ShotProps = {shot: TimelineShot; prev: TimelineShot | null; next: TimelineShot | null; layout: Layout};

const ShotByKind: React.FC<ShotProps> = ({shot, prev, next, layout}) => {
  switch (shot.kind) {
    case 'phone': return <Shot shot={shot} prev={prev} next={next} layout={layout} />;
    case 'team': return <TeamShot shot={shot} prev={prev} next={next} layout={layout} />;
    case 'end': return <EndCard shot={shot} layout={layout} />;
  }
};

/** The film fades in from --void and back out to it, so its first and last frames match for a seamless loop. */
const LoopSeam: React.FC = () => {
  const frame = useCurrentFrame();
  const {durationInFrames} = useVideoConfig();
  const opacity = loopSeamOpacity(frame, durationInFrames);
  return opacity > 0 ? <AbsoluteFill style={{backgroundColor: VOID, opacity}} /> : null;
};

/**
 * The soundtrack, one excerpt per cut (each storyboard's `music`). The film still reads fine muted, this just
 * sits under it. Both excerpts start on the track's first beat (offset 0). In the teaser the 16 s and 32 s
 * phrase starts land on shot cuts; the full demo fades out slowly under its end card.
 */
const Soundtrack: React.FC<{cut: Cut}> = ({cut}) => {
  const {fps, durationInFrames} = useVideoConfig();
  const music = ((cut === 'full' ? fullBoard : teaserBoard) as Storyboard).music;
  if (!music) return null;
  // buildTimeline has already refused a fade that isn't > 0 and within the cut
  const outFrames = music.fadeOutSeconds === undefined ? undefined : Math.round(music.fadeOutSeconds * fps);
  return (
    <Audio
      src={staticFile(music.file)}
      trimBefore={Math.round(music.offsetSeconds * fps)}
      volume={f => musicVolume(f, durationInFrames, outFrames)}
    />
  );
};

export const Film: React.FC<{timeline?: Timeline; layout: Layout; cut: Cut}> = ({timeline, layout, cut}) => (
  <Stage>
    <Soundtrack cut={cut} />
    {timeline?.shots.map((shot, i, shots) => (
      <Sequence key={shot.id} from={shot.from} durationInFrames={shot.durationInFrames} name={shot.id}>
        {/* neighbours, so a shot knows what to crossfade from and whether the team chapter starts or ends here */}
        <ShotByKind shot={shot} prev={shots[i - 1] ?? null} next={shots[i + 1] ?? null} layout={layout} />
      </Sequence>
    ))}
    <LoopSeam />
  </Stage>
);
