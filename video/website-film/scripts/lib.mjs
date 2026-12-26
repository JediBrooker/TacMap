// Pure helpers shared by render.mjs and verify.mjs.

// Per-cut file budgets: the teaser autoplays on the page, the full demo loads only on play.
export const BUDGETS = {
  teaser: {target: 8_000_000, limit: 12_000_000},
  full: {target: 20_000_000, limit: 24_000_000},
};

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

// Release problems with the real clip manifest. An empty or partial manifest has to fail too,
// not pass just because there's nothing in it to complain about.
export function releaseManifestProblems(manifest, storyboard) {
  const problems = [];
  const clips = manifest?.clips ?? {};
  if (Object.keys(clips).length === 0) problems.push('public/clips/manifest.json has no clips');
  const wanted = [...new Set(storyboard.shots.flatMap(s => s.clips))];
  for (const id of wanted) if (!clips[id]) problems.push(`clip "${id}" (used by the storyboard) is not in public/clips/manifest.json`);
  for (const [id, c] of Object.entries(clips)) {
    if (c.placeholder === true) problems.push(`clip "${id}" in public/clips/manifest.json is a placeholder`);
    if (c.source == null) problems.push(`clip "${id}" has no source`);
  }
  return problems;
}
