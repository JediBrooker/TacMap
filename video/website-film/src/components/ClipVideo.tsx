import React from 'react';
import {Freeze, OffthreadVideo, staticFile} from 'remotion';
import type {ClipEntry} from '../lib/types';

/**
 * A clip's video, muted. With `freezeAt` it shows just that frame of the clip (sequence-relative), which is
 * how a shot holds the previous shot's last frame under its own screen for the crossfade.
 */
export const ClipVideo: React.FC<{clip: ClipEntry; freezeAt?: number; style: React.CSSProperties}> = ({
  clip, freezeAt, style,
}) => {
  const video = <OffthreadVideo src={staticFile(clip.file)} muted style={style} />;
  return freezeAt === undefined ? video : <Freeze frame={freezeAt}>{video}</Freeze>;
};
