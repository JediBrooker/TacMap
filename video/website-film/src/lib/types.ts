export type Device = 'ios' | 'android';
export interface Tap { t: number; x: number; y: number }            // clip seconds; x,y 0..1 of screen
export interface ClipEntry { file: string; device: Device; size: [number, number]; duration: number;
  placeholder: boolean; cuts: number[]; taps: Tap[];
  source: { recordedAt: string; appVersion: string; commit: string } | null }
export interface ClipManifest { version: 1; fps: 30; clips: Record<string, ClipEntry> }
/**
 * An enlarged crop of the live screen, shown in a card beside the phone. `at`/`hold` in shot seconds, rect is
 * [x, y, w, h] 0..1 of the clip's screen. `device` picks the phone in a team shot (iPhone if left out).
 */
export interface Callout { at: number; hold: number; rect: [number, number, number, number]; device?: Device }
/**
 * `clipStart` (seconds, default 0) is where in its clip(s) a shot starts playing. A team shot's two clips are
 * cut aligned, so it applies to both and they stay in step. Lets the teaser reuse the full cut's clips and
 * still land on the result.
 */
export interface ShotSpec {
  id: string; kind: 'phone' | 'team' | 'end'; beats: number; clips: string[]; callouts: Callout[]; clipStart?: number;
}
/** `fadeOutSeconds`: how long the music takes to fade to nothing at the end (default 1.5 s; > 0 and no longer than the cut). */
export interface Music { file: string; licence: string; offsetSeconds: number; fadeOutSeconds?: number }
export interface Storyboard { id: 'full' | 'teaser'; durationRange: [number, number]; fps: 30; bpm: number; posterShot: string; music: Music | null; shots: ShotSpec[] }
export type Captions = Record<string, string>;
export interface TimelineShot extends ShotSpec { from: number; durationInFrames: number; caption: string;
  clipEntries: ClipEntry[];
  /** clipStart in frames: clip frame = shot frame + this. */
  clipStartFrame: number }
export interface Timeline { fps: number; totalFrames: number; posterFrame: number; shots: TimelineShot[] }
