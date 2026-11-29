import React from 'react';
import {Freeze, OffthreadVideo, staticFile} from 'remotion';
import type {ClipEntry} from '../lib/types';

/**
 * A clip's video, muted, starting `startFrame` frames into the clip (the shot's clipStart). With `freezeAt` it
 * shows just that frame (sequence-relative, so clip frame startFrame + freezeAt), which is how a shot holds the
 * previous shot's last frame under its own screen for the crossfade.
 */
export const ClipVideo: React.FC<{clip: ClipEntry; startFrame?: number; freezeAt?: number; style: React.CSSProperties}> = ({
  clip, startFrame = 0, freezeAt, style,
}) => {
  const video = (
    <OffthreadVideo src={staticFile(clip.file)} muted style={style} trimBefore={startFrame > 0 ? startFrame : undefined} />
  );
  return freezeAt === undefined ? video : <Freeze frame={freezeAt}>{video}</Freeze>;
};
