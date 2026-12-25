import assert from "node:assert/strict";
import { readFile, readdir, stat } from "node:fs/promises";
import test from "node:test";

const pub = new URL("../public/", import.meta.url);
const read = (f) => readFile(new URL(f, pub), "utf8");
const readJson = async (rel) => JSON.parse(await readFile(new URL(rel, import.meta.url), "utf8"));
const data = "../../video/website-film/src/data/";

const TEASER_MAX = 12_000_000;
const DEMO_MAX = 24_000_000;

const pages = [
  ["index.html", "assets/video/"],
  ["de.html", "/assets/video/"],
];

const videosOf = (doc) => doc.match(/<video\b[^>]*>[\s\S]*?<\/video>/g);
const pick = (doc, name) => videosOf(doc).find((v) => v.includes(`${name}-wide.mp4`));

for (const [file, prefix] of pages) {
  for (const [name, max] of [["teaser", TEASER_MAX], ["demo", DEMO_MAX]]) {
    test(`${file}: ${name} video is wired right`, async () => {
      const doc = await read(file);
      const film = doc.indexOf('id="film"');
      const compare = doc.indexOf('id="compare"');
      assert.ok(film > -1, "no #film section");
      assert.ok(film < compare, "#film should come before #compare");
      assert.ok(doc.indexOf(`${name}-wide.mp4`) > film && doc.indexOf(`${name}-wide.mp4`) < compare, `${name} not inside #film`);

      const video = pick(doc, name);
      assert.ok(video, `no ${name} video`);
      const tag = video.match(/<video\b[^>]*>/)[0];
      const attrs = (a) => new RegExp(`\\s${a}(\\s|=|>)`).test(tag);
      if (name === "teaser") {
        for (const a of ["autoplay", "muted", "loop", "playsinline", "controls"]) assert.ok(attrs(a), `teaser lacks ${a}`);
        assert.ok(tag.includes('preload="metadata"'));
      } else {
        for (const a of ["controls", "playsinline"]) assert.ok(attrs(a), `demo lacks ${a}`);
        for (const a of ["autoplay", "muted", "loop"]) assert.ok(!attrs(a), `demo must not have ${a}`);
        assert.ok(tag.includes('preload="none"'));
      }

      const sources = [...video.matchAll(/<source\b([^>]*)>/g)].map((m) => m[1]);
      const srcs = sources.map((s) => s.match(/src="([^"]+)"/)[1]);
      assert.deepEqual(srcs, [
        `${prefix}${name}-tall.webm`, `${prefix}${name}-tall.mp4`,
        `${prefix}${name}-wide.webm`, `${prefix}${name}-wide.mp4`,
      ]);
      const hasMedia = sources.map((s) => s.includes('media="(max-width: 700px)"'));
      assert.deepEqual(hasMedia, [true, true, false, false]);
      assert.ok(video.includes(`poster="${prefix}${name}-wide-poster.jpg"`));
      assert.ok(video.includes('width="1920" height="1080"'));

      for (const s of [...srcs, `${prefix}${name}-wide-poster.jpg`]) {
        const info = await stat(new URL(s.replace(/^\//, ""), pub));
        const limit = s.endsWith(".jpg") ? 2_000_000 : max;
        assert.ok(info.size > 0 && info.size <= limit, `${s} is ${info.size} bytes`);
      }
    });
  }

  test(`${file}: nothing references the old film- files`, async () => {
    assert.ok(!(await read(file)).includes("film-"), "stale film- reference");
  });
}

test("old film- files are gone and no tall poster ships", async () => {
  const files = await readdir(new URL("assets/video/", pub));
  assert.deepEqual(files.filter((f) => f.startsWith("film-")), []);
  // a plain poster attr can't switch by media query without JS, so only the wide one exists
  assert.ok(!files.includes("teaser-tall-poster.jpg"));
  assert.ok(!files.includes("demo-tall-poster.jpg"));
});

test("phones get a 4:5 box for both videos from first paint, in both languages", async () => {
  // the tall cuts are 4:5 but the attrs say 16:9, so without this rule the box jumps when metadata lands
  const rule = "@media(max-width:700px){#film video{aspect-ratio:4/5}}";
  for (const file of ["index.html", "de.html"]) {
    const doc = await read(file);
    assert.ok(doc.includes(rule), `${file} lacks the 4:5 phone rule`);
    // #film video covers both only if both videos live inside the section
    assert.ok(pick(doc, "teaser") && pick(doc, "demo"));
  }
});

test("demo heading shows the real runtime, in both languages", async () => {
  assert.match(await read("index.html"), /<h2 class="demo-head">Watch the full demo \(2:04\)<\/h2>/);
  assert.match(await read("de.html"), /<h2 class="demo-head">Die ganze Demo ansehen \(2:04\)<\/h2>/);
});

// storyboard shot -> caption id. the end card carries the tagline
const captionId = (shot) => (shot === "end" ? "tagline" : shot);

for (const [name, board] of [["teaser", "storyboard-teaser.json"], ["demo", "storyboard-full.json"]]) {
  test(`index.html ${name} aria-label carries every caption, in storyboard order`, async () => {
    const captions = await readJson(`${data}captions/en.json`);
    const { shots } = await readJson(`${data}${board}`);
    const label = pick(await read("index.html"), name).match(/aria-label="([^"]*)"/)[1];
    let from = 0;
    for (const shot of shots) {
      const line = captions[captionId(shot.id)];
      if (!line) continue;
      const at = label.indexOf(line, from);
      assert.ok(at > -1, `aria-label is missing or misordered "${shot.id}": ${line}`);
      from = at + line.length;
    }
  });

  test(`de.html ${name} aria-label has one entry per caption line`, async () => {
    const captions = await readJson(`${data}captions/en.json`);
    const { shots } = await readJson(`${data}${board}`);
    const expected = shots.filter((s) => captions[captionId(s.id)]).length;
    const en = pick(await read("index.html"), name).match(/aria-label="([^"]*)"/)[1];
    const de = pick(await read("de.html"), name).match(/aria-label="([^"]*)"/)[1];
    // german wording differs, so just check the sentence count matches the english label
    const sentences = (s) => s.split(/\.\s+/).length;
    assert.equal(sentences(de), sentences(en));
    assert.ok(expected > 0);
  });
}
