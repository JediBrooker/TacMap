import React from 'react';
import type {CalloutBox} from '../lib/callout';
import type {ClipEntry} from '../lib/types';
import {ClipVideo} from './ClipVideo';

const CARD = '#0b1013';
// thin light ring then a dark one, like the owner's preview cards, plus a soft drop so it lifts off the phone in tall
const FRAME = '0 0 0 1.5px rgba(231,237,236,0.38), 0 0 0 4px #050708, 0 18px 44px rgba(0,0,0,0.55)';

/**
 * A callout: the same clip as the phone, at the same frame, cropped to `rect` and blown up into `box`.
 * It's the real footage, just bigger. Nothing is redrawn. Sits in the shot's Sequence so it's in sync with
 * the phone for free.
 */
export const CalloutCard: React.FC<{
  clip: ClipEntry; rect: [number, number, number, number]; box: CalloutBox; opacity: number; translateY: number;
  startFrame?: number;
}> = ({clip, rect, box, opacity, translateY, startFrame = 0}) => {
  const [x, y, w, h] = rect;
  // the whole screen at card scale, shifted so the crop lands in the card
  const fullW = box.width / w;
  const fullH = box.height / h;
  return (
    <div style={{
      position: 'absolute', left: box.x, top: box.y, width: box.width, height: box.height, overflow: 'hidden',
      borderRadius: Math.min(16, box.height * 0.12), background: CARD, boxShadow: FRAME, opacity,
      transform: translateY ? `translateY(${translateY}px)` : undefined,
    }}>
      <ClipVideo clip={clip} startFrame={startFrame} style={{
        position: 'absolute', display: 'block', left: -x * fullW, top: -y * fullH, width: fullW, height: fullH,
        maxWidth: 'none',
      }} />
    </div>
  );
};
