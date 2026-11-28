// Pure helpers shared by render.mjs and verify.mjs.

export const BUDGET_BYTES = 8_000_000;
export const LIMIT_BYTES = 12_000_000;

export function bitrateKbps(budgetBytes, seconds, audioKbps) {
  return Math.floor((budgetBytes * 8 * 0.9) / seconds / 1000 - audioKbps);
}

// probe: ffprobe -show_format -show_streams -of json
export function checkProbe(probe, expected) {
  const problems = [];
  const video = (probe.streams ?? []).find(s => s.codec_type === 'video');
  const hasAudio = (probe.streams ?? []).some(s => s.codec_type === 'audio');
  if (!video) return ['no video stream'];
  if (video.width !== expected.width) problems.push(`width ${video.width}, expected ${expected.width}`);
  if (video.height !== expected.height) problems.push(`height ${video.height}, expected ${expected.height}`);
  const seconds = Number(probe.format?.duration);
  if (!(Math.abs(seconds - expected.seconds) <= 0.1))
    problems.push(`duration ${seconds.toFixed(2)} s, expected ${expected.seconds.toFixed(2)} s`);
  if (video.codec_name !== expected.videoCodec)
    problems.push(`video codec ${video.codec_name}, expected ${expected.videoCodec}`);
  if (hasAudio !== expected.audio) problems.push(expected.audio ? 'no audio, expected audio' : 'has audio, expected none');
  const size = Number(probe.format?.size);
  if (size > expected.maxBytes) problems.push(`size ${size} bytes, limit ${expected.maxBytes}`);
  return problems;
}

// Mean Rec.709 luma (0-255) of a packed rgb24 buffer.
export function meanLuma709(rgb) {
  const px = Math.floor(rgb.length / 3);
  if (px === 0) return 0;
  let sum = 0;
  for (let i = 0; i < px * 3; i += 3) sum += 0.2126 * rgb[i] + 0.7152 * rgb[i + 1] + 0.0722 * rgb[i + 2];
  return sum / px;
}

// Names of files last modified before the render began (leftovers from an earlier run).
export function staleFiles(files, startedAtMs) {
  return files.filter(f => f.mtimeMs < startedAtMs).map(f => f.name);
}
