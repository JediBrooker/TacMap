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
export interface ShotSpec { id: string; kind: 'phone' | 'team' | 'end'; beats: number; clips: string[]; callouts: Callout[] }
export interface Music { file: string; licence: string; offsetSeconds: number }
export interface Storyboard { id: 'full' | 'teaser'; durationRange: [number, number]; fps: 30; bpm: number; posterShot: string; music: Music | null; shots: ShotSpec[] }
export type Captions = Record<string, string>;
export interface TimelineShot extends ShotSpec { from: number; durationInFrames: number; caption: string;
  clipEntries: ClipEntry[] }
export interface Timeline { fps: number; totalFrames: number; posterFrame: number; shots: TimelineShot[] }
