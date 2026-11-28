import type {Captions, ClipEntry, ClipManifest, Storyboard, Timeline, TimelineShot} from './types';

export class TimelineError extends Error {}

/** Task 2 replaces the side machinery; until then every shot sits in the same spot. */
export const PHONE_SIDE = 'left' as const;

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
      // TeamShot never reads pushIns, so one here would silently do nothing
      if (spec.pushIns.length > 0) {
        throw new TimelineError(`shot "${spec.id}" is a team shot, which ignores pushIns`);
      }
    }

    const shotSeconds = spec.beats * secondsPerBeat;
    spec.clips.forEach((name, i) => {
      if (clipEntries[i].duration < shotSeconds) {
        throw new TimelineError(
          `clip "${name}" is ${clipEntries[i].duration.toFixed(2)} s; shot "${spec.id}" needs ${shotSeconds.toFixed(2)} s`,
        );
      }
    });

    const captionKey = spec.kind === 'end' ? 'tagline' : spec.id;
    const caption = captions[captionKey];
    if (caption === undefined) throw new TimelineError(`no caption for shot "${spec.id}"`);

    shots.push({
      ...spec, from, durationInFrames: end - from, caption, clipEntries, prevSide: null, nextSide: null,
    });
  }

  shots.forEach((s, i) => {
    // the phone has one fixed place now, so a neighbour just means "there is one"
    s.prevSide = i > 0 ? PHONE_SIDE : null;
    s.nextSide = i < shots.length - 1 ? PHONE_SIDE : null;
  });

  const totalFrames = shots.reduce((n, s) => n + s.durationInFrames, 0);
  const totalSeconds = totalFrames / sb.fps;
  const [minSeconds, maxSeconds] = sb.durationRange;
  if (totalSeconds < minSeconds || totalSeconds > maxSeconds) {
    throw new TimelineError(`film "${sb.id}" is ${totalSeconds.toFixed(1)} s; must be ${minSeconds}–${maxSeconds} s`);
  }

  const poster = shots.find(s => s.id === sb.posterShot);
  if (!poster) throw new TimelineError(`unknown poster shot "${sb.posterShot}"`);
  const posterFrame = poster.from + Math.floor(poster.durationInFrames / 2);

  return {fps: sb.fps, totalFrames, posterFrame, shots};
}
