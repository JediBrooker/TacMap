import React from 'react';
import {Composition, staticFile} from 'remotion';
import type {CalculateMetadataFunction} from 'remotion';
import {Film, type FilmProps} from './Film';
import {buildTimeline} from './lib/timeline';
import type {ClipManifest, Storyboard} from './lib/types';
import fullBoard from './data/storyboard-full.json';
import teaserBoard from './data/storyboard-teaser.json';
import en from './data/captions/en.json';

const boards = {full: fullBoard as unknown as Storyboard, teaser: teaserBoard as unknown as Storyboard};

const calculateMetadata: CalculateMetadataFunction<FilmProps> = async ({props}) => {
  const path = props.footage === 'real' ? 'clips/manifest.json' : 'placeholder-clips/manifest.json';
  const res = await fetch(staticFile(path));
  if (!res.ok) throw new Error(`cannot load ${path} (${res.status}); run "npm run placeholders"?`);
  const manifest = (await res.json()) as ClipManifest;
  const timeline = buildTimeline(boards[props.cut], manifest, en);
  return {durationInFrames: timeline.totalFrames, props: {...props, timeline}};
};

const Wide: React.FC<FilmProps> = p => <Film timeline={p.timeline} layout="wide" cut={p.cut} />;
const Tall: React.FC<FilmProps> = p => <Film timeline={p.timeline} layout="tall" cut={p.cut} />;

// Default footage is placeholder for now: the committed real manifest is still the v1 clip set,
// so it can't build the v2 timelines. Task 7 puts 'real' back once the new clips land.
const make = (id: string, cut: FilmProps['cut'], layout: FilmProps['layout']) => (
  <Composition
    id={id} component={layout === 'wide' ? Wide : Tall}
    width={layout === 'wide' ? 1920 : 1080} height={layout === 'wide' ? 1080 : 1350}
    fps={30} durationInFrames={1440}
    defaultProps={{footage: 'placeholder', layout, cut} satisfies FilmProps}
    calculateMetadata={calculateMetadata}
  />
);

export const Root: React.FC = () => (
  <>
    {make('FullWide', 'full', 'wide')}
    {make('FullTall', 'full', 'tall')}
    {make('TeaserWide', 'teaser', 'wide')}
    {make('TeaserTall', 'teaser', 'tall')}
  </>
);
