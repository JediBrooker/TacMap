import React from 'react';
import {AbsoluteFill} from 'remotion';

/** The site's --void. The frame's edges stay exactly this colour so the video sits seamlessly on the page. */
export const VOID = '#0E1519';

/**
 * Background: --void with a soft vignette. The vignette lifts the centre toward the site's --panel tone
 * rather than darkening the edges, so the edges still match the page.
 */
export const Stage: React.FC<{children?: React.ReactNode}> = ({children}) => (
  <AbsoluteFill style={{backgroundColor: VOID}}>
    <AbsoluteFill style={{
      background: 'radial-gradient(closest-side at 50% 50%, rgba(32, 48, 57, 0.75), rgba(32, 48, 57, 0.3) 55%, rgba(32, 48, 57, 0) 100%)',
    }} />
    {children}
  </AbsoluteFill>
);
