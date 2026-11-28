import {describe, expect, test} from 'vitest';
import {bitrateKbps, checkProbe, meanLuma709, staleFiles} from './lib.mjs';

const probeFixture = (o = {}) => ({
  streams: [
    {codec_type: 'video', codec_name: o.codec ?? 'h264', width: o.width ?? 1920, height: o.height ?? 1080},
    ...(o.audio ? [{codec_type: 'audio', codec_name: 'aac'}] : []),
  ],
  format: {duration: String(o.duration ?? 48), size: String(o.size ?? 8_000_000)},
});
const wideMp4 = {width: 1920, height: 1080, seconds: 48, maxBytes: 12_000_000, videoCodec: 'h264', audio: false};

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
