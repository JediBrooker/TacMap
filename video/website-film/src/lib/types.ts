export type Device = 'ios' | 'android';
export type Side = 'left' | 'right' | 'center';
export interface Tap { t: number; x: number; y: number }            // clip seconds; x,y 0..1 of screen
export interface ClipEntry { file: string; device: Device; size: [number, number]; duration: number;
  placeholder: boolean; cuts: number[]; taps: Tap[];
  source: { recordedAt: string; appVersion: string; commit: string } | null }
export interface ClipManifest { version: 1; fps: 30; clips: Record<string, ClipEntry> }
export interface PushIn { at: number; hold: number; rect: [number, number, number, number] } // shot seconds; rect 0..1 of screen
export interface ShotSpec { id: string; kind: 'phone' | 'team' | 'end'; beats: number; clips: string[]; pushIns: PushIn[] }
export interface Music { file: string; licence: string; offsetSeconds: number }
export interface Storyboard { id: 'full' | 'teaser'; durationRange: [number, number]; fps: 30; bpm: number; posterShot: string; music: Music | null; shots: ShotSpec[] }
export type Captions = Record<string, string>;
export interface TimelineShot extends ShotSpec { from: number; durationInFrames: number; caption: string;
  clipEntries: ClipEntry[]; prevSide: Side | null; nextSide: Side | null }
export interface Timeline { fps: number; totalFrames: number; posterFrame: number; shots: TimelineShot[] }
