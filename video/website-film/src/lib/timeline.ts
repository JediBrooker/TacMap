import type {Captions, ClipEntry, ClipManifest, Storyboard, Timeline, TimelineShot} from './types';

export class TimelineError extends Error {}

export function buildTimeline(sb: Storyboard, manifest: ClipManifest, captions: Captions): Timeline {
  const secondsPerBeat = 60 / sb.bpm;
  let beatsSoFar = 0;
  const shots: TimelineShot[] = [];

  for (const spec of sb.shots) {
    const from = Math.round(beatsSoFar * sb.fps * secondsPerBeat);
    beatsSoFar += spec.beats;
    const end = Math.round(beatsSoFar * sb.fps * secondsPerBeat);

    const clipEntries: ClipEntry[] = spec.clips.map(name => {
      const entry = manifest.clips[name];
      if (!entry) throw new TimelineError(`unknown clip "${name}" in shot "${spec.id}"`);
      return entry;
    });

    if (spec.kind === 'phone' && clipEntries.length !== 1) {
      throw new TimelineError(`shot "${spec.id}" needs exactly one clip`);
    }
    if (spec.kind === 'end' && clipEntries.length !== 0) {
      throw new TimelineError(`shot "${spec.id}" must have no clips`);
    }
    if (spec.kind === 'team') {
      const ios = clipEntries.filter(c => c.device === 'ios').length;
      const android = clipEntries.filter(c => c.device === 'android').length;
      if (clipEntries.length !== 2 || ios !== 1 || android !== 1) {
        throw new TimelineError(`shot "${spec.id}" needs one ios and one android clip`);
      }
    }

    const clipStart = spec.clipStart ?? 0;
    if (!Number.isFinite(clipStart) || clipStart < 0) {
      throw new TimelineError(`shot "${spec.id}" has clipStart ${clipStart}; must be 0 or more`);
    }
    if (spec.kind === 'end' && clipStart !== 0) throw new TimelineError(`shot "${spec.id}" has no clip to start into`);
    const clipStartFrame = Math.round(clipStart * sb.fps);
    // the shot plays clip time clipStart .. clipStart + shot length, so the clip has to last that long.
    // checked in frames, the same rounding the renderer uses
    const shotSeconds = spec.beats * secondsPerBeat;
    const needFrames = clipStartFrame + (end - from);
    spec.clips.forEach((name, i) => {
      if (Math.round(clipEntries[i].duration * sb.fps) < needFrames) {
        const fromText = clipStart ? ` from ${clipStart.toFixed(2)} s` : '';
        throw new TimelineError(
          `clip "${name}" is ${clipEntries[i].duration.toFixed(2)} s; shot "${spec.id}" needs ${shotSeconds.toFixed(2)} s${fromText}`,
        );
      }
    });

    const captionKey = spec.kind === 'end' ? 'tagline' : spec.id;
    const caption = captions[captionKey];
    if (caption === undefined) throw new TimelineError(`no caption for shot "${spec.id}"`);

    shots.push({...spec, from, durationInFrames: end - from, caption, clipEntries, clipStartFrame});
  }

  const totalFrames = shots.reduce((n, s) => n + s.durationInFrames, 0);
  const totalSeconds = totalFrames / sb.fps;
  const [minSeconds, maxSeconds] = sb.durationRange;
  if (totalSeconds < minSeconds || totalSeconds > maxSeconds) {
    throw new TimelineError(`film "${sb.id}" is ${totalSeconds.toFixed(1)} s; must be ${minSeconds}–${maxSeconds} s`);
  }

  // a bad fade would mute the cut without a word (musicVolume clamps), so refuse it here instead
  const fade = sb.music?.fadeOutSeconds;
  if (fade !== undefined && !(Number.isFinite(fade) && fade > 0 && fade <= totalSeconds)) {
    throw new TimelineError(`film "${sb.id}" music.fadeOutSeconds is ${fade}; must be more than 0 and at most ${totalSeconds.toFixed(1)} s`);
  }

  const poster = shots.find(s => s.id === sb.posterShot);
  if (!poster) throw new TimelineError(`unknown poster shot "${sb.posterShot}"`);
  const posterFrame = poster.from + Math.floor(poster.durationInFrames / 2);

  return {fps: sb.fps, totalFrames, posterFrame, shots};
}
