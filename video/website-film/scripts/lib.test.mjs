import {describe, expect, test} from 'vitest';
import {BUDGETS, bitrateKbps, checkProbe, meanLuma709, releaseManifestProblems, staleFiles} from './lib.mjs';

const probeFixture = (o = {}) => ({
  streams: [
    {codec_type: 'video', codec_name: o.codec ?? 'h264', width: o.width ?? 1920, height: o.height ?? 1080},
    ...(o.audio ? [{codec_type: 'audio', codec_name: 'aac'}] : []),
  ],
  format: {duration: String(o.duration ?? 48), size: String(o.size ?? 8_000_000)},
});
const wideMp4 = {width: 1920, height: 1080, seconds: 48, maxBytes: BUDGETS.teaser.limit, videoCodec: 'h264', audio: false};

describe('lib', () => {
  test('bitrate from budget', () => {
    expect(bitrateKbps(8_000_000, 48, 128)).toBe(1072);
    expect(bitrateKbps(8_000_000, 48, 0)).toBe(1200);
  });
  test('probe problems are named', () =>
    expect(checkProbe(probeFixture({width: 1280, size: 13_000_000}), wideMp4)).toEqual([
      'width 1280, expected 1920',
      'size 13000000 bytes, limit 12000000',
    ]));
  test('budgets are per cut', () => {
    expect(BUDGETS).toEqual({teaser: {target: 8_000_000, limit: 12_000_000}, full: {target: 20_000_000, limit: 24_000_000}});
  });
  test('a 21 MB file fails the teaser limit but fits the full cut', () => {
    const big = probeFixture({size: 21_000_000});
    expect(checkProbe(big, wideMp4)).toEqual(['size 21000000 bytes, limit 12000000']);
    expect(checkProbe(big, {...wideMp4, maxBytes: BUDGETS.full.limit})).toEqual([]);
  });
  test('good probe is clean', () => expect(checkProbe(probeFixture(), wideMp4)).toEqual([]));
  test('codec, duration and audio mismatches', () =>
    expect(checkProbe(probeFixture({codec: 'vp9', duration: 40, audio: true}), wideMp4)).toEqual([
      'duration 40.00 s, expected 48.00 s',
      'video codec vp9, expected h264',
      'has audio, expected none',
    ]));
  test('mean luma is Rec.709 over rgb24', () => {
    expect(meanLuma709(Buffer.from([255, 0, 0, 0, 255, 0]))).toBeCloseTo((0.2126 * 255 + 0.7152 * 255) / 2, 5);
    expect(meanLuma709(Buffer.from([14, 21, 25]))).toBeCloseTo(0.2126 * 14 + 0.7152 * 21 + 0.0722 * 25, 5);
  });
});

describe('staleness', () => {
  test('names files older than the render start', () => {
    const t = Date.parse('2026-11-28T08:00:00Z');
    expect(staleFiles([{name: 'a.mp4', mtimeMs: t + 5}, {name: 'b.webm', mtimeMs: t - 1000}], t)).toEqual(['b.webm']);
    expect(staleFiles([{name: 'a.mp4', mtimeMs: t}], t)).toEqual([]);
  });
});

describe('releaseManifestProblems', () => {
  const sb = {shots: [{clips: ['a']}, {clips: ['b', 'c']}, {clips: []}]};
  const real = id => ({file: `clips/${id}.mp4`, placeholder: false, source: {recordedAt: 'x', appVersion: 'y', commit: 'z'}});
  test('a full real manifest is fine', () =>
    expect(releaseManifestProblems({clips: {a: real('a'), b: real('b'), c: real('c')}}, sb)).toEqual([]));
  test('an empty clips map fails instead of passing', () => {
    const p = releaseManifestProblems({clips: {}}, sb);
    expect(p).toContain('public/clips/manifest.json has no clips');
    expect(p).toContain('clip "a" (used by the storyboard) is not in public/clips/manifest.json');
    expect(releaseManifestProblems({}, sb)).toContain('public/clips/manifest.json has no clips');
  });
  test('missing, placeholder and sourceless clips are named', () =>
    expect(releaseManifestProblems({clips: {a: {...real('a'), placeholder: true}, b: {...real('b'), source: null}}}, sb)).toEqual([
      'clip "c" (used by the storyboard) is not in public/clips/manifest.json',
      'clip "a" in public/clips/manifest.json is a placeholder',
      'clip "b" has no source',
    ]));
});
