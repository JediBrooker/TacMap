import React from 'react';
import {useCurrentFrame} from 'remotion';
import '@fontsource/inter/600.css';
import {captionStyle} from '../lib/caption';
import type {CaptionBox} from '../lib/layout';
import {useFontReady} from './useFontReady';

/** One caption line: the whole line fades and rises in from `inFrame` and back out from `outFrame` (sequence frames). */
export const Caption: React.FC<{
  text: string; box: CaptionBox; inFrame: number; outFrame: number;
}> = ({text, box, inFrame, outFrame}) => {
  useFontReady('600 64px Inter');
  const frame = useCurrentFrame();
  const s = captionStyle(frame, inFrame, outFrame);
  if (s.opacity <= 0) return null;
  return (
    <div style={{
      position: 'absolute', left: box.x, top: box.y, width: box.width,
      transform: `translateY(-50%) translateY(${s.translateY}px)`, opacity: s.opacity,
      textAlign: box.align, whiteSpace: 'nowrap', fontFamily: 'Inter, sans-serif', fontWeight: 600,
      fontSize: box.fontSize, lineHeight: 1.2, color: '#E7EDEC',
    }}>
      {text}
    </div>
  );
};
