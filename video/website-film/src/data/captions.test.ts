import {expect, test} from 'vitest';
import en from './captions/en.json';

test('en captions are the exact approved strings', () => {
  expect(en).toEqual({
    signal: 'Lose signal. Keep the map.',
    offline: 'Your field map. Ready offline.',
    paper: 'Bring any paper map.',
    symbols: 'Plan in real symbols.',
    rescue: 'Search and rescue markers too.',
    night: 'Red light after dark.',
    team: 'One map for the whole team.',
    account: 'No account. No server to set up.',
    sight: 'See what you can see.',
    tagline: 'Offline field maps. Pay once.',
  });
});
