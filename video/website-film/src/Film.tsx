import React from 'react';
import {AbsoluteFill, Sequence} from 'remotion';
import {Shot} from './components/Shot';
import {Stage} from './components/Stage';
import type {LayoutKind} from './lib/layout';
import type {TimelineShot, Timeline} from './lib/types';

export type Layout = LayoutKind;
export type FilmProps = {
  footage: 'placeholder' | 'real';
  layout: Layout;
  timeline?: Timeline;
};

// Stand-in for the team shot and end card until they are built (Task 6).
const LabelledBox: React.FC<{shot: TimelineShot}> = ({shot}) => (
  <AbsoluteFill style={{alignItems: 'center', justifyContent: 'center'}}>
    <div style={{
      border: '2px solid #E7EDEC', color: '#E7EDEC', padding: '32px 48px', textAlign: 'center',
      fontFamily: 'sans-serif', fontSize: 48,
    }}>
      <div style={{opacity: 0.6, fontSize: 32}}>{shot.id}</div>
      <div>{shot.caption}</div>
    </div>
  </AbsoluteFill>
);

export const Film: React.FC<{timeline?: Timeline; layout: Layout}> = ({timeline, layout}) => (
  <Stage>
    {timeline?.shots.map(shot => (
      <Sequence key={shot.id} from={shot.from} durationInFrames={shot.durationInFrames} name={shot.id}>
        {shot.kind === 'phone' ? <Shot shot={shot} layout={layout} /> : <LabelledBox shot={shot} />}
      </Sequence>
    ))}
  </Stage>
);
