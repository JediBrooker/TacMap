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
import type {TimelineShot, Timeline} from './lib/types';

export type Layout = LayoutKind;
export type Cut = 'full' | 'teaser';
export type FilmProps = {
  footage: 'placeholder' | 'real';
  layout: Layout;
  cut: Cut;
  timeline?: Timeline;
};

const ShotByKind: React.FC<{shot: TimelineShot; layout: Layout}> = ({shot, layout}) => {
  switch (shot.kind) {
    case 'phone': return <Shot shot={shot} layout={layout} />;
    case 'team': return <TeamShot shot={shot} layout={layout} />;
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
 * The soundtrack. The film still reads fine muted, this just sits under it. The offset is into the
 * committed excerpt, picked so the 16 s phrase start lands on a shot cut. The other phrase starts don't line up with cuts.
 */
const Soundtrack: React.FC<{cut: Cut}> = ({cut}) => {
  const {fps, durationInFrames} = useVideoConfig();
  const {music} = cut === 'full' ? fullBoard : teaserBoard;
  if (!music) return null;
  return (
    <Audio
      src={staticFile(music.file)}
      trimBefore={Math.round(music.offsetSeconds * fps)}
      volume={f => musicVolume(f, durationInFrames)}
    />
  );
};

export const Film: React.FC<{timeline?: Timeline; layout: Layout; cut: Cut}> = ({timeline, layout, cut}) => (
  <Stage>
    <Soundtrack cut={cut} />
    {timeline?.shots.map(shot => (
      <Sequence key={shot.id} from={shot.from} durationInFrames={shot.durationInFrames} name={shot.id}>
        <ShotByKind shot={shot} layout={layout} />
      </Sequence>
    ))}
    <LoopSeam />
  </Stage>
);
