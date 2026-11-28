import React from 'react';
import {AbsoluteFill, Sequence} from 'remotion';
import type {Timeline} from './lib/types';

export type Layout = 'wide' | 'tall';
export type FilmProps = {
  footage: 'placeholder' | 'real';
  layout: Layout;
  timeline?: Timeline;
};

// Root component; later tasks replace the labelled boxes with the phone, captions and end card.
export const Film: React.FC<{timeline?: Timeline; layout: Layout}> = ({timeline}) => (
  <AbsoluteFill style={{backgroundColor: '#0E1519'}}>
    {timeline?.shots.map(shot => (
      <Sequence key={shot.id} from={shot.from} durationInFrames={shot.durationInFrames} name={shot.id}>
        <AbsoluteFill style={{alignItems: 'center', justifyContent: 'center'}}>
          <div style={{
            border: '2px solid #E7EDEC', color: '#E7EDEC', padding: '32px 48px', textAlign: 'center',
            fontFamily: 'sans-serif', fontSize: 48,
          }}>
            <div style={{opacity: 0.6, fontSize: 32}}>{shot.id}</div>
            <div>{shot.caption}</div>
          </div>
        </AbsoluteFill>
      </Sequence>
    ))}
  </AbsoluteFill>
);
