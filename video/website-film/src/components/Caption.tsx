import React, {useEffect, useState} from 'react';
import {cancelRender, continueRender, delayRender, useCurrentFrame} from 'remotion';
import '@fontsource/inter/600.css';
import {letterStyle} from '../lib/caption';
import type {CaptionBox} from '../lib/layout';

const FONT = '600 64px Inter';

/** Holds rendering until Inter 600 is loaded, so no frame is drawn in a fallback font. */
function useInterReady() {
  const [handle] = useState(() => delayRender('Loading Inter 600'));
  useEffect(() => {
    document.fonts.load(FONT).then(() => document.fonts.ready).then(() => continueRender(handle), cancelRender);
  }, [handle]);
}

/** One caption line: letters ripple in from `inFrame` and out from `outFrame` (frames of the current sequence). */
export const Caption: React.FC<{
  text: string; box: CaptionBox; inFrame: number; outFrame: number; mirrored?: boolean; canvasWidth: number;
}> = ({text, box, inFrame, outFrame, mirrored = false, canvasWidth}) => {
  useInterReady();
  const frame = useCurrentFrame();
  const left = mirrored ? canvasWidth - box.x - box.width : box.x;
  return (
    <div style={{
      position: 'absolute', left, top: box.y, width: box.width, transform: 'translateY(-50%)',
      textAlign: box.align, whiteSpace: 'nowrap', fontFamily: 'Inter, sans-serif', fontWeight: 600,
      fontSize: box.fontSize, lineHeight: 1.2, color: '#E7EDEC',
    }}>
      {Array.from(text).map((ch, i, all) => {
        const s = letterStyle(i, all.length, frame, inFrame, outFrame);
        return (
          <span key={i} style={{
            display: 'inline-block', whiteSpace: 'pre', opacity: s.opacity,
            filter: s.blurPx > 0 ? `blur(${s.blurPx}px)` : undefined, transform: `translateY(${s.translateY}px)`,
          }}>{ch}</span>
        );
      })}
    </div>
  );
};
