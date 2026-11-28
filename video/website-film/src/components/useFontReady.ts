import {useEffect, useState} from 'react';
import {cancelRender, continueRender, delayRender} from 'remotion';

/** Holds rendering until `font` (a CSS font shorthand, e.g. '600 64px Inter') is loaded, so no frame uses a fallback. */
export function useFontReady(font: string) {
  const [handle] = useState(() => delayRender(`Loading ${font}`));
  useEffect(() => {
    document.fonts.load(font).then(() => document.fonts.ready).then(() => continueRender(handle), cancelRender);
  }, [font, handle]);
}
