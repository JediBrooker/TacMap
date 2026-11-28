"""Run from the repo root:

    python3 -m unittest discover -s scripts/film_capture -p 'test_*.py'
"""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from trim import (aligned_segments, clip_taps, cut_times, ffmpeg_filter,  # noqa: E402
                  output_duration, to_output_time, validate_shots)

SEG = [{"recording": "r", "from": 10, "to": 14, "speed": 1}, {"recording": "r", "from": 20, "to": 28, "speed": 2}]


class MathTests(unittest.TestCase):
    def test_duration(self): self.assertEqual(output_duration(SEG), 8.0)
    def test_time_in_sped_segment(self): self.assertEqual(to_output_time(24, "r", SEG), 6.0)
    def test_time_in_removed_span(self): self.assertIsNone(to_output_time(16, "r", SEG))
    def test_cuts(self): self.assertEqual(cut_times(SEG), [4.0])

    def test_taps_dropped_and_rescaled(self):
        taps = [{"wall": 1000 + 12, "x": .5, "y": .5}, {"wall": 1000 + 16, "x": .1, "y": .1},
                {"wall": 1000 + 26, "x": .2, "y": .3}]
        self.assertEqual(clip_taps(taps, 1000, 0, "r", SEG),
                         [{"t": 2.0, "x": .5, "y": .5}, {"t": 7.0, "x": .2, "y": .3}])

    def test_tap_offset_applied(self):
        taps = [{"wall": 1000 + 11, "x": .5, "y": .5}]
        self.assertEqual(clip_taps(taps, 1000, 1.0, "r", SEG), [{"t": 2.0, "x": .5, "y": .5}])

    def test_alignment(self):
        self.assertEqual(aligned_segments([{"recording": "a", "from": 10, "to": 20, "speed": 1}], 1000.0, 1002.5, "b"),
                         [{"recording": "b", "from": 7.5, "to": 17.5, "speed": 1}])

    def test_fps_before_trim(self):
        f = ffmpeg_filter(SEG, {"r": 0})
        for chain in f.split(";")[:2]:
            self.assertLess(chain.index("fps=30"), chain.index("trim="))
        self.assertIn("concat=n=2", f)
        self.assertIn("scale=1080:-2", f)


class ValidationTests(unittest.TestCase):
    def shots(self, **clip):
        c = {"segments": [{"recording": "r", "from": 0, "to": 1, "speed": 1}], "alignWith": None}
        c.update(clip)
        return {"recordings": {"r": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0}},
                "clips": {"signal": c}}

    def test_ok(self): validate_shots(self.shots(), {"signal"})
    def test_unknown_recording(self):
        with self.assertRaisesRegex(ValueError, "unknown recording"):
            validate_shots(self.shots(segments=[{"recording": "x", "from": 0, "to": 1, "speed": 1}]), {"signal"})
    def test_to_before_from(self):
        with self.assertRaisesRegex(ValueError, "to <= from"):
            validate_shots(self.shots(segments=[{"recording": "r", "from": 2, "to": 1, "speed": 1}]), {"signal"})
    def test_bad_speed(self):
        with self.assertRaisesRegex(ValueError, "speed"):
            validate_shots(self.shots(segments=[{"recording": "r", "from": 0, "to": 1, "speed": 0}]), {"signal"})
    def test_unknown_clip(self):
        with self.assertRaisesRegex(ValueError, "not in the storyboard"):
            validate_shots(self.shots(), {"offline"})
    def test_unknown_align(self):
        with self.assertRaisesRegex(ValueError, "alignWith"):
            validate_shots(self.shots(alignWith="nope"), {"signal"})
    def test_align_needs_recording(self):
        s = self.shots()
        s["clips"]["signal"]["alignWith"] = "signal"
        with self.assertRaises(ValueError):
            validate_shots(s, {"signal"})

    def test_committed_shots_valid(self):
        root = HERE.parents[1]
        sb = json.loads((root / "video/website-film/src/data/storyboard.json").read_text())
        ids = {c for s in sb["shots"] for c in s["clips"]}
        shots = json.loads((HERE / "shots.json").read_text())
        self.assertEqual(set(shots["clips"]), ids)
        validate_shots(shots, ids)  # placeholder times are fine until Task 11


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "ffmpeg not installed")
class CliTests(unittest.TestCase):
    def test_end_to_end(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            raw, out = d / "raw", d / "out"
            raw.mkdir()
            for rec, w, h in (("ios-a", 320, 640), ("and-b", 360, 720)):
                subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i",
                                f"testsrc=size={w}x{h}:rate=60:duration=6", "-pix_fmt", "yuv420p",
                                str(raw / f"{rec}.mp4")], check=True)
            (raw / "ios-a.rec.json").write_text(json.dumps({"startWall": 1000.0, "device": "ios", "size": [320, 640]}))
            (raw / "and-b.rec.json").write_text(json.dumps({"startWall": 1001.0, "device": "android", "size": [360, 720]}))
            (raw / "ios-a.taps.json").write_text(json.dumps({"taps": [{"wall": 1001.5, "x": .5, "y": .25}, {"wall": 1005.5, "x": .1, "y": .1}]}))
            (raw / "and-b.taps.json").write_text(json.dumps({"taps": [{"wall": 1003.5, "x": .4, "y": .6}]}))
            sb = d / "storyboard.json"
            sb.write_text(json.dumps({"shots": [{"clips": ["team-ios", "team-android"]}]}))
            shots = d / "shots.json"
            shots.write_text(json.dumps({
                "recordings": {"ios-a": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0},
                               "and-b": {"device": "android", "test": "t", "airplaneAt": 0, "tapOffset": 0}},
                "clips": {"team-ios": {"segments": [{"recording": "ios-a", "from": 1, "to": 2, "speed": 1},
                                                    {"recording": "ios-a", "from": 3, "to": 5, "speed": 2}],
                                       "alignWith": None},
                          "team-android": {"segments": [], "recording": "and-b", "alignWith": "team-ios"}},
                "fixtures": {"paperPoints": []}}))
            subprocess.run([sys.executable, str(HERE / "trim.py"), "--raw", str(raw), "--out", str(out),
                            "--shots", str(shots), "--storyboard", str(sb), "--app-version", "9.9 (1)"], check=True)
            m = json.loads((out / "manifest.json").read_text())
            self.assertEqual(m["version"], 1)
            self.assertEqual(m["fps"], 30)
            e = m["clips"]["team-ios"]
            self.assertEqual(e["file"], "clips/team-ios.mp4")
            self.assertEqual(e["size"], [1080, 2160])
            self.assertEqual(e["duration"], 2.0)
            self.assertEqual(e["cuts"], [1.0])
            self.assertFalse(e["placeholder"])
            self.assertEqual(e["taps"], [{"t": 0.5, "x": .5, "y": .25}])
            self.assertEqual(e["source"]["appVersion"], "9.9 (1)")
            a = m["clips"]["team-android"]
            self.assertEqual(a["device"], "android")
            self.assertEqual(a["duration"], 2.0)
            self.assertEqual(a["taps"], [{"t": 1.25, "x": .4, "y": .6}])
            p = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries",
                                "stream=width,height,r_frame_rate,pix_fmt,codec_name", "-of", "json",
                                str(out / "team-ios.mp4")], capture_output=True, text=True, check=True)
            s = json.loads(p.stdout)["streams"][0]
            self.assertEqual((s["width"], s["height"], s["r_frame_rate"], s["codec_name"]),
                             (1080, 2160, "30/1", "h264"))
            n = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a", "-show_entries",
                                "stream=index", "-of", "csv", str(out / "team-ios.mp4")],
                               capture_output=True, text=True, check=True)
            self.assertEqual(n.stdout.strip(), "")


if __name__ == "__main__":
    unittest.main()
