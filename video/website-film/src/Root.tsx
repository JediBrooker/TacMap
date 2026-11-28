import React from 'react';
import {Composition, staticFile} from 'remotion';
import type {CalculateMetadataFunction} from 'remotion';
import {Film, type FilmProps} from './Film';
import {buildTimeline} from './lib/timeline';
import type {ClipManifest, Storyboard} from './lib/types';
import storyboard from './data/storyboard.json';
import en from './data/captions/en.json';

const calculateMetadata: CalculateMetadataFunction<FilmProps> = async ({props}) => {
  const path = props.footage === 'real' ? 'clips/manifest.json' : 'placeholder-clips/manifest.json';
  const res = await fetch(staticFile(path));
  if (!res.ok) throw new Error(`cannot load ${path} (${res.status}); run "npm run placeholders"?`);
  const manifest = (await res.json()) as ClipManifest;
  const timeline = buildTimeline(storyboard as Storyboard, manifest, en);
  return {durationInFrames: timeline.totalFrames, props: {...props, timeline}};
};

const Wide: React.FC<FilmProps> = p => <Film timeline={p.timeline} layout="wide" />;
const Tall: React.FC<FilmProps> = p => <Film timeline={p.timeline} layout="tall" />;

export const Root: React.FC = () => (
  <>
    <Composition
      id="FilmWide" component={Wide} width={1920} height={1080} fps={30} durationInFrames={1440}
      defaultProps={{footage: 'placeholder', layout: 'wide'} satisfies FilmProps}
      calculateMetadata={calculateMetadata}
    />
    <Composition
      id="FilmTall" component={Tall} width={1080} height={1350} fps={30} durationInFrames={1440}
      defaultProps={{footage: 'placeholder', layout: 'tall'} satisfies FilmProps}
      calculateMetadata={calculateMetadata}
    />
  </>
);
