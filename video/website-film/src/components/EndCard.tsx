import React from 'react';
import {AbsoluteFill, Easing, Img, interpolate, spring, staticFile, useCurrentFrame, useVideoConfig} from 'remotion';
import '@fontsource/inter/700.css';
import {TAGLINE_IN} from '../lib/caption';
import {endCardLayoutFor, layoutFor, type LayoutKind} from '../lib/layout';
import type {TimelineShot} from '../lib/types';
import {Caption} from './Caption';
import {useFontReady} from './useFontReady';

const INK = '#E7EDEC';
const clamp = {extrapolateLeft: 'clamp', extrapolateRight: 'clamp'} as const;
const easeOut = Easing.out(Easing.cubic);
/** The Google Play image is 646 × 250 with 41 px of transparent padding on each side. */
const GOOGLE_PAD = 41 / 250;

/**
 * The end card, centred: the app icon scales in (frames 0–20), "TacMap" rises in (10–30), the tagline
 * ripples in from TAGLINE_IN and stays, the store badges fade in (40–55). Badges and icon are used unaltered.
 * The film's closing fade to --void is the loop seam in Film.
 */
export const EndCard: React.FC<{shot: TimelineShot; layout: LayoutKind}> = ({shot, layout}) => {
  useFontReady('700 64px Inter');
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const L = layoutFor(layout);
  const E = endCardLayoutFor(layout);

  const pop = spring({frame, fps, durationInFrames: 20, config: {damping: 13}});
  const iconScale = interpolate(pop, [0, 1], [0.6, 1]);
  const iconOpacity = interpolate(frame, [0, 8], [0, 1], clamp);
  const name = interpolate(frame, [10, 30], [0, 1], {...clamp, easing: easeOut});
  const badges = interpolate(frame, [40, 55], [0, 1], {...clamp, easing: easeOut});
  const googleHeight = 1.5 * E.badges.height;

  return (
    <AbsoluteFill>
      <Img
        src={staticFile('brand/app-icon-512.png')}
        style={{
          position: 'absolute', left: (L.width - E.icon.size) / 2, top: E.icon.y - E.icon.size / 2,
          width: E.icon.size, height: E.icon.size, borderRadius: E.icon.size * 0.225,
          boxShadow: '0 18px 50px rgba(0,0,0,0.45)', opacity: iconOpacity, transform: `scale(${iconScale})`,
        }}
      />
      <div style={{
        position: 'absolute', left: 0, width: L.width, top: E.name.y, textAlign: 'center',
        transform: `translateY(-50%) translateY(${24 * (1 - name)}px)`, opacity: name,
        filter: name < 1 ? `blur(${8 * (1 - name)}px)` : undefined,
        fontFamily: 'Inter, sans-serif', fontWeight: 700, fontSize: E.name.fontSize, lineHeight: 1.2, color: INK,
        letterSpacing: '-0.01em',
      }}>TacMap</div>
      <Caption text={shot.caption} box={E.tagline} canvasWidth={L.width} inFrame={TAGLINE_IN} outFrame={shot.durationInFrames} />
      <div style={{
        position: 'absolute', left: 0, width: L.width, top: E.badges.y, display: 'flex', justifyContent: 'center',
        alignItems: 'center', gap: E.badges.gap, opacity: badges,
        // The Google Play image's own right padding would pull the visible pair left of centre; balance it.
        paddingLeft: GOOGLE_PAD * googleHeight, boxSizing: 'border-box',
        transform: `translateY(-50%) translateY(${16 * (1 - badges)}px)`,
      }}>
        <Img src={staticFile('brand/app-store.svg')} style={{display: 'block', height: E.badges.height, width: 'auto'}} />
        <Img src={staticFile('brand/google-play.png')} style={{display: 'block', height: googleHeight, width: 'auto'}} />
      </div>
    </AbsoluteFill>
  );
};
