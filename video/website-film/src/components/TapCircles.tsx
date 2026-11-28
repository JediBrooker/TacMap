import React from 'react';
import {tapStyles} from '../lib/taps';
import type {Tap} from '../lib/types';

const ACCENT = '#FF5A24';

/**
 * Tap rings at the real tap positions. Fills its (screen-sized) parent, so it lives inside the zoomed
 * screen layer and follows push-ins. `counterScale` keeps the ring's size constant while zoomed.
 */
export const TapCircles: React.FC<{taps: Tap[]; frame: number; fps: number; diameter: number; counterScale?: number}> = ({
  taps, frame, fps, diameter, counterScale = 1,
}) => (
  <>
    {tapStyles(frame, fps, taps).map((s, i) => {
      const d = diameter / counterScale;
      return (
        <div key={i} style={{
          position: 'absolute', left: `${s.x * 100}%`, top: `${s.y * 100}%`, width: d, height: d,
          marginLeft: -d / 2, marginTop: -d / 2, borderRadius: '50%', boxSizing: 'border-box',
          border: `${Math.max(2, d * 0.07)}px solid ${ACCENT}`, background: 'rgba(255,90,36,0.14)',
          opacity: s.opacity, transform: `scale(${s.scale})`, boxShadow: '0 0 12px rgba(255,90,36,0.5)',
        }}>
          <div style={{
            position: 'absolute', left: '50%', top: '50%', width: d * 0.22, height: d * 0.22,
            marginLeft: -d * 0.11, marginTop: -d * 0.11, borderRadius: '50%', background: '#fff',
          }} />
        </div>
      );
    })}
  </>
);
