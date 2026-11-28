import assert from "node:assert/strict";
import { readFile, stat } from "node:fs/promises";
import test from "node:test";

const pub = new URL("../public/", import.meta.url);
const read = (f) => readFile(new URL(f, pub), "utf8");
const MAX_BYTES = 12_000_000;

const pages = [
  ["index.html", "assets/video/film-"],
  ["de.html", "/assets/video/film-"],
];

for (const [file, prefix] of pages) {
  test(`${file}: film section sits before compare and wires the right sources`, async () => {
    const doc = await read(file);
    const film = doc.indexOf('id="film"');
    const compare = doc.indexOf('id="compare"');
    assert.ok(film > -1, "no #film section");
    assert.ok(film < compare, "#film should come before #compare");

    const video = doc.match(/<video\b[^>]*>[\s\S]*?<\/video>/g).find((v) => v.includes("film-"));
    assert.ok(video, "no film video");
    assert.match(video, /<video autoplay muted loop playsinline controls/);

    const sources = [...video.matchAll(/<source\b([^>]*)>/g)].map((m) => m[1]);
    const srcs = sources.map((s) => s.match(/src="([^"]+)"/)[1]);
    assert.deepEqual(srcs, [
      `${prefix}tall.webm`, `${prefix}tall.mp4`, `${prefix}wide.webm`, `${prefix}wide.mp4`,
    ]);
    const hasMedia = sources.map((s) => s.includes('media="(max-width: 700px)"'));
    assert.deepEqual(hasMedia, [true, true, false, false]);
    assert.ok(video.includes(`poster="${prefix}wide-poster.jpg"`));
    assert.ok(video.includes('width="1920" height="1080"'));

    // every referenced file is really there and small enough
    for (const s of [...srcs, `${prefix}wide-poster.jpg`]) {
      const info = await stat(new URL(s.replace(/^\//, ""), pub));
      assert.ok(info.size > 0 && info.size <= MAX_BYTES, `${s} is ${info.size} bytes`);
    }
  });
}

test("phones get a 4:5 film box from first paint, in both languages", async () => {
  // the tall cut is 4:5 but the attrs say 16:9, so without this rule the box jumps when metadata lands
  const rule = "@media(max-width:700px){#film video{aspect-ratio:4/5}}";
  for (const file of ["index.html", "de.html"]) {
    assert.ok((await read(file)).includes(rule), `${file} lacks the 4:5 phone rule`);
  }
  // no tall poster is shipped (a plain poster attr can't switch by media query without JS)
  await assert.rejects(stat(new URL("assets/video/film-tall-poster.jpg", pub)));
  await assert.rejects(stat(new URL("assets/video/film-wide-poster.webp", pub)));
});

test("index.html aria-label carries every caption line", async () => {
  const doc = await read("index.html");
  const captions = JSON.parse(
    await readFile(new URL("../../video/website-film/src/data/captions/en.json", import.meta.url), "utf8"),
  );
  const video = doc.match(/<video\b[^>]*>[\s\S]*?<\/video>/g).find((v) => v.includes("film-"));
  const label = video.match(/aria-label="([^"]*)"/)[1];
  for (const [id, line] of Object.entries(captions)) {
    assert.ok(label.includes(line), `aria-label is missing "${id}": ${line}`);
  }
});
