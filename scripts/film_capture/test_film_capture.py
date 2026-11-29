"""Run from the repo root:

    python3 -m unittest discover -s scripts/film_capture -p 'test_*.py'
"""
import contextlib
import io
import json
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from trim import (aligned_segments, check_bounds, clip_taps, clips_to_resolve, cut_times, ffmpeg_filter,  # noqa: E402
                  input_args, merge_manifest, output_duration, to_output_time, validate_shots, video_start)
from record import (adb_instrument_cmd, airplane_check, airplane_cmd, airplane_delay, android_args,  # noqa: E402
                    android_build_cmd, android_install_cmds, android_push_fixture_cmd,
                    android_record_cmd, android_reverse_cmd, film_simulator_cmds,
                    find_film_simulator, simulator_name, film_prepare_cmds, FILM_SIM_NAME, clock_delta,
                    convert_taps, instrument_passed, ios_extra_env,
                    ios_fresh_install_cmds, parse_device_taps, ios_record_cmd, ios_build_settings_cmd, app_path_from_build_settings, ios_status_bar_cmd, masked,
                    new_room_code, paper_points_env, parse_device_time, plan_groups, recording_started,
                    xcodebuild_build_cmd, xcodebuild_cmd, AirplaneCue, Runner,
                    ANDROID_FILM_PACKAGE, ANDROID_FILM_PROPERTY, IOS_GEOPDF_TAKES,
                    IOSRecorder, AndroidRecorder, files_storage_dir, ios_files_dir_cmd, IOS_FILES_TAKES,
                    ios_keyboard_tip_cmds)
from unittest import mock  # noqa: E402
import record  # noqa: E402
try:
    from pypdf import PdfReader
    from strip_georef import strip
except ImportError:  # strip_georef needs pypdf; the other tests don't
    PdfReader = strip = None

SEG = [{"recording": "r", "from": 10, "to": 14, "speed": 1}, {"recording": "r", "from": 20, "to": 28, "speed": 2}]


class MathTests(unittest.TestCase):
    def test_duration(self): self.assertEqual(output_duration(SEG[:1]), 4.0)
    def test_duration_with_xfade(self): self.assertAlmostEqual(output_duration(SEG), 7.8)
    def test_time_in_second_segment_with_xfade(self): self.assertAlmostEqual(to_output_time(24, "r", SEG), 5.8)
    def test_time_in_first_segment_unshifted(self): self.assertEqual(to_output_time(12, "r", SEG), 2.0)
    def test_filter_uses_xfade(self):
        f = ffmpeg_filter(SEG, {"r": 0})
        self.assertIn("xfade=transition=fade:duration=0.2", f)
        self.assertNotIn("concat", f)
        self.assertIn("offset=3.8", f)
    def test_three_segments_chain_offsets(self):
        three = SEG + [{"recording": "r", "from": 30, "to": 33, "speed": 1}]
        f = ffmpeg_filter(three, {"r": 0})
        self.assertIn("offset=3.8", f)
        self.assertIn("offset=7.6", f)  # 4 + 4 + 3 - 0.2 - 0.2 ... joins at 3.8 and 7.6
        self.assertAlmostEqual(output_duration(three), 10.6)
    def test_single_segment_has_no_xfade(self):
        f = ffmpeg_filter(SEG[:1], {"r": 0})
        self.assertNotIn("xfade", f)
        self.assertIn("[out]", f)
    def test_segment_shorter_than_fade_rejected(self):
        with self.assertRaises(ValueError):
            ffmpeg_filter(SEG + [{"recording": "r", "from": 30, "to": 30.1, "speed": 1}], {"r": 0})
    def test_time_in_removed_span(self): self.assertIsNone(to_output_time(16, "r", SEG))
    def test_cuts_are_fade_midpoints(self): self.assertAlmostEqual(cut_times(SEG)[0], 3.9)

    def test_taps_dropped_and_rescaled(self):
        taps = [{"wall": 1000 + 12, "x": .5, "y": .5}, {"wall": 1000 + 16, "x": .1, "y": .1},
                {"wall": 1000 + 26, "x": .2, "y": .3}]
        self.assertEqual(clip_taps(taps, 1000, 0, "r", SEG),
                         [{"t": 2.0, "x": .5, "y": .5}, {"t": 6.8, "x": .2, "y": .3}])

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
        self.assertIn("scale=1080:-2", f)

    def test_video_start_adds_lag(self):
        self.assertEqual(video_start({"startWall": 1000.0}, {}), 1000.0)
        self.assertEqual(video_start({"startWall": 1000.0}, {"startLag": 0.6}), 1000.6)

    def test_alignment_with_start_lag(self):
        # android's first frame lands 0.6 s after its startWall, so the same host moment is 0.6 s earlier in its video
        ios = video_start({"startWall": 1050.893}, {"startLag": 0.0})
        android = video_start({"startWall": 1050.454}, {"startLag": 0.6})
        segs = aligned_segments([{"recording": "a", "from": 80.3, "to": 86.1, "speed": 2}], ios, android, "b")
        self.assertAlmostEqual(segs[0]["from"], 80.3 + 0.439 - 0.6)
        self.assertAlmostEqual(segs[0]["to"], 86.1 + 0.439 - 0.6)

    def test_taps_use_start_lag(self):
        taps = [{"wall": 1000 + 12.5, "x": .5, "y": .5}]
        start = video_start({"startWall": 1000.0}, {"startLag": 0.5})
        self.assertEqual(clip_taps(taps, start, 0, "r", SEG), [{"t": 2.0, "x": .5, "y": .5}])

    def test_bad_start_lag_rejected(self):
        for lag in (-1, "0.5", True, 9):
            with self.assertRaises(ValueError):
                validate_shots({"recordings": {"r": {"device": "ios", "startLag": lag}}, "clips": {}}, set())

    def test_inputs_ignore_dts(self):
        # the ios-team take timed frames by dts without this and came out ~16 s off its taps
        self.assertEqual(input_args(Path("/raw/a.mp4")), ["-fflags", "+igndts", "-i", "/raw/a.mp4"])


class OnlyTests(unittest.TestCase):
    CLIPS = {"symbols": {"segments": [{"recording": "s"}]}, "rescue": {"segments": [{"recording": "r"}]},
             "team-ios": {"segments": [{"recording": "i"}]},
             "team-android": {"segments": [], "recording": "a", "alignWith": "team-ios"}}

    def test_all_clips_without_only(self):
        self.assertEqual(clips_to_resolve(self.CLIPS, None), set(self.CLIPS))

    def test_only_plus_aligned_primary(self):
        self.assertEqual(clips_to_resolve(self.CLIPS, ["rescue"]), {"rescue"})
        self.assertEqual(clips_to_resolve(self.CLIPS, ["team-android"]), {"team-android", "team-ios"})

    def test_only_unknown_clip(self):
        with self.assertRaisesRegex(ValueError, "not a clip in shots.json: nope"):
            clips_to_resolve(self.CLIPS, ["rescue", "nope"])

    def test_merge_keeps_old_entries_in_shots_order(self):
        old = {"symbols": {"v": 1}, "team-ios": {"v": 1}, "gone": {"v": 1}, "rescue": {"v": 0}}
        merged = merge_manifest(old, {"rescue": {"v": 2}}, ["symbols", "rescue", "team-ios", "team-android"])
        self.assertEqual(merged, {"symbols": {"v": 1}, "rescue": {"v": 2}, "team-ios": {"v": 1}})
        self.assertEqual(list(merged), ["symbols", "rescue", "team-ios"])


class BoundsTests(unittest.TestCase):
    def test_valid(self):
        self.assertEqual(check_bounds(SEG, {"r": 28.0}, "c"), [])
    def test_overshoot(self):
        errs = check_bounds(SEG, {"r": 25.0}, "c")
        self.assertEqual(len(errs), 1)
        self.assertIn("clip c", errs[0]); self.assertIn("recording r", errs[0]); self.assertIn("to=28", errs[0])
    def test_negative_aligned_from(self):
        segs = aligned_segments([{"recording": "a", "from": 1, "to": 5, "speed": 1}], 1000.0, 1003.0, "b")
        errs = check_bounds(segs, {"b": 10.0}, "team-android")
        self.assertEqual(len(errs), 1)
        self.assertIn("from=-2", errs[0])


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

    # shots.json still lists the v1 clip ids; Task 3 rewrites it for the v2 storyboards.
    @unittest.skip("shots.json is still the v1 clip set until Task 3")
    def test_committed_shots_valid(self):
        root = HERE.parents[1]
        data = root / "video/website-film/src/data"
        ids = set()
        for name in ("storyboard-full.json", "storyboard-teaser.json"):
            sb = json.loads((data / name).read_text())
            ids |= {c for s in sb["shots"] for c in s["clips"]}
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
            self.assertEqual(e["duration"], 1.8)
            for cid in ("team-ios", "team-android"):
                pr = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of",
                                     "csv=p=0", str(out / f"{cid}.mp4")], capture_output=True, text=True, check=True)
                self.assertLess(abs(float(pr.stdout) - m["clips"][cid]["duration"]), 1 / 30)
            self.assertEqual(e["cuts"], [0.9])
            self.assertFalse(e["placeholder"])
            self.assertEqual(e["taps"], [{"t": 0.5, "x": .5, "y": .25}])
            self.assertEqual(e["source"]["appVersion"], "9.9 (1)")
            a = m["clips"]["team-android"]
            self.assertEqual(a["device"], "android")
            self.assertEqual(a["duration"], 1.8)
            self.assertEqual(a["taps"], [{"t": 1.05, "x": .4, "y": .6}])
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


def _first_rgb(path):
    px = subprocess.run(["ffmpeg", "-v", "error", "-i", str(path), "-frames:v", "1", "-f", "rawvideo",
                         "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout
    return tuple(px[:3])


def _last_rgb(path):
    px = subprocess.run(["ffmpeg", "-v", "error", "-sseof", "-0.1", "-i", str(path), "-f", "rawvideo",
                         "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout
    return tuple(px[-3:])


def _red_then_blue(path, extra_bsf=None):
    """10 s clip, red for 5 s then blue. extra_bsf rewrites its timestamps on a copy pass."""
    clean = path.with_name(path.stem + ".clean.mp4") if extra_bsf else path
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "color=c=red:size=64x128:rate=30:duration=5",
                    "-f", "lavfi", "-i", "color=c=blue:size=64x128:rate=30:duration=5", "-filter_complex",
                    "[0][1]concat=n=2:v=1", "-c:v", "libx264", "-bf", "0", "-pix_fmt", "yuv420p", str(clean)],
                   check=True)
    if extra_bsf:
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(clean), "-c", "copy", "-bsf:v", extra_bsf, str(path)],
                       check=True)
        clean.unlink()


def _is_red(rgb): return rgb[0] > 200 and rgb[2] < 60
def _is_blue(rgb): return rgb[2] > 200 and rgb[0] < 60


def _run_trim(d, recs, clips, clip_ids, extra=()):
    (d / "sb.json").write_text(json.dumps({"shots": [{"clips": clip_ids}]}))
    (d / "shots.json").write_text(json.dumps({"recordings": recs, "clips": clips}))
    subprocess.run([sys.executable, str(HERE / "trim.py"), "--raw", str(d), "--out", str(d / "o"),
                    "--shots", str(d / "shots.json"), "--storyboard", str(d / "sb.json"), "--app-version", "1",
                    *extra], check=True)
    return d / "o"


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "ffmpeg not installed")
class CliTimestampTests(unittest.TestCase):
    def test_join_is_a_crossfade(self):
        # 1 s of red then 1 s of blue: 2 - 0.2 = 1.8 s out, and the middle of the join is a blend
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            _red_then_blue(d / "r.mp4")
            (d / "r.rec.json").write_text(json.dumps({"startWall": 1.0, "device": "ios", "size": [64, 128]}))
            (d / "r.taps.json").write_text(json.dumps({"taps": []}))
            out = _run_trim(d, {"r": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0}},
                            {"fade": {"segments": [{"recording": "r", "from": 4, "to": 5, "speed": 1},
                                                   {"recording": "r", "from": 5, "to": 6, "speed": 1}],
                                      "alignWith": None}}, ["fade"])
            dur = float(subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of",
                                        "csv=p=0", str(out / "fade.mp4")], capture_output=True, text=True,
                                       check=True).stdout)
            self.assertAlmostEqual(dur, 1.8, delta=0.04)
            px = subprocess.run(["ffmpeg", "-v", "error", "-ss", "0.9", "-i", str(out / "fade.mp4"), "-frames:v", "1",
                                 "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout
            r, _, b = px[:3]
            self.assertGreater(r, 60)
            self.assertGreater(b, 60)
            self.assertTrue(_is_red(_first_rgb(out / "fade.mp4")))
            self.assertTrue(_is_blue(_last_rgb(out / "fade.mp4")))
            m = json.loads((out / "manifest.json").read_text())["clips"]["fade"]
            self.assertEqual(m["cuts"], [0.9])
            self.assertEqual(m["duration"], 1.8)

    def test_duplicate_pts_with_junk_dts_is_cut_on_pts(self):
        # Like ios-team: dts 5 s behind pts and one duplicate pts (frame 10). Without +igndts ffmpeg switches to
        # dts after the dup, so 3-4 s comes out blue (really 8-9 s). It has to be red.
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            _red_then_blue(d / "r.mp4", "setts=pts=if(eq(N\\,10)\\,PREV_INPTS\\,PTS):dts=DTS-5/TB")
            (d / "r.rec.json").write_text(json.dumps({"startWall": 1.0, "device": "ios", "size": [64, 128]}))
            (d / "r.taps.json").write_text(json.dumps({"taps": []}))
            out = _run_trim(d, {"r": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0}},
                            {"signal": {"segments": [{"recording": "r", "from": 3, "to": 4, "speed": 1}],
                                        "alignWith": None}}, ["signal"])
            self.assertTrue(_is_red(_first_rgb(out / "signal.mp4")))
            self.assertTrue(_is_red(_last_rgb(out / "signal.mp4")))

    def test_start_lag_shifts_aligned_clip(self):
        # Both start at host 1000, android's first frame really 1 s later. team-ios 4.5-5.5 ends blue; the same
        # host moments are 3.5-4.5 in the android video, so team-android stays red.
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            for rec, dev in (("i", "ios"), ("a", "android")):
                _red_then_blue(d / f"{rec}.mp4")
                (d / f"{rec}.rec.json").write_text(json.dumps({"startWall": 1000.0, "device": dev, "size": [64, 128]}))
                (d / f"{rec}.taps.json").write_text(json.dumps({"taps": [{"wall": 1005.2, "x": .5, "y": .5}]}))
            out = _run_trim(d, {"i": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0},
                                "a": {"device": "android", "test": "t", "airplaneAt": 0, "tapOffset": 0,
                                      "startLag": 1.0}},
                            {"team-ios": {"segments": [{"recording": "i", "from": 4.5, "to": 5.5, "speed": 1}],
                                          "alignWith": None},
                             "team-android": {"segments": [], "recording": "a", "alignWith": "team-ios"}},
                            ["team-ios", "team-android"])
            self.assertTrue(_is_blue(_last_rgb(out / "team-ios.mp4")))
            self.assertTrue(_is_red(_last_rgb(out / "team-android.mp4")))
            m = json.loads((out / "manifest.json").read_text())
            self.assertEqual(m["clips"]["team-ios"]["taps"], [{"t": 0.7, "x": .5, "y": .5}])
            # the same tap is 5.2 s into the ios video but 4.2 s into the android one
            self.assertEqual(m["clips"]["team-android"]["taps"], [{"t": 0.7, "x": .5, "y": .5}])


    def test_only_recuts_one_clip_and_keeps_the_rest(self):
        recs = {"i": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0},
                "a": {"device": "android", "test": "t", "airplaneAt": 0, "tapOffset": 0},
                "n": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0}}
        ids = ["team-ios", "rescue", "team-android"]
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            for rec in recs:
                _red_then_blue(d / f"{rec}.mp4")
                (d / f"{rec}.rec.json").write_text(json.dumps({"startWall": 1000.0, "device": "ios", "size": [64, 128]}))
                (d / f"{rec}.taps.json").write_text(json.dumps({"taps": []}))
            clips = {"team-ios": {"segments": [{"recording": "i", "from": 1, "to": 2, "speed": 1}], "alignWith": None},
                     "rescue": {"segments": [{"recording": "n", "from": 1, "to": 2, "speed": 1}], "alignWith": None},
                     "team-android": {"segments": [], "recording": "a", "alignWith": "team-ios"}}
            out = _run_trim(d, recs, clips, ids)
            before = {c: (out / f"{c}.mp4").read_bytes() for c in ("team-ios", "team-android")}
            old = json.loads((out / "manifest.json").read_text())["clips"]
            # the other clips' raw videos are gone and their segments now point at blue, so re-cutting
            # them would either fail or change them. --only rescue must leave them alone
            (d / "i.mp4").unlink()
            (d / "a.mp4").unlink()
            clips["team-ios"]["segments"][0].update({"from": 6, "to": 7})
            clips["rescue"]["segments"][0].update({"from": 6, "to": 8})
            _run_trim(d, recs, clips, ids, extra=["--only", "rescue"])
            self.assertTrue(_is_blue(_first_rgb(out / "rescue.mp4")))
            for c, data in before.items():
                self.assertEqual((out / f"{c}.mp4").read_bytes(), data, c)
            m = json.loads((out / "manifest.json").read_text())["clips"]
            self.assertEqual(list(m), ids)
            self.assertEqual({c: m[c] for c in before}, {c: old[c] for c in before})
            self.assertEqual(m["rescue"]["duration"], 2.0)

    def test_only_needs_an_existing_manifest(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "sb.json").write_text(json.dumps({"shots": [{"clips": ["rescue"]}]}))
            (d / "shots.json").write_text(json.dumps({
                "recordings": {"n": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0}},
                "clips": {"rescue": {"segments": [{"recording": "n", "from": 1, "to": 2, "speed": 1}],
                                     "alignWith": None}}}))
            p = subprocess.run([sys.executable, str(HERE / "trim.py"), "--raw", str(d), "--out", str(d / "o"),
                                "--shots", str(d / "shots.json"), "--storyboard", str(d / "sb.json"),
                                "--app-version", "1", "--only", "rescue"], capture_output=True, text=True)
            self.assertNotEqual(p.returncode, 0)
            self.assertIn("run without --only first", p.stderr)


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "ffmpeg not installed")
class CliBoundsTest(unittest.TestCase):
    def test_overshoot_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=size=320x640:rate=30:duration=3",
                            "-pix_fmt", "yuv420p", str(d / "r.mp4")], check=True)
            (d / "r.rec.json").write_text(json.dumps({"startWall": 1.0, "device": "ios", "size": [320, 640]}))
            (d / "r.taps.json").write_text(json.dumps({"taps": []}))
            (d / "sb.json").write_text(json.dumps({"shots": [{"clips": ["signal"]}]}))
            (d / "shots.json").write_text(json.dumps({
                "recordings": {"r": {"device": "ios", "test": "t", "airplaneAt": 0, "tapOffset": 0}},
                "clips": {"signal": {"segments": [{"recording": "r", "from": 1, "to": 9, "speed": 1}], "alignWith": None}}}))
            p = subprocess.run([sys.executable, str(HERE / "trim.py"), "--raw", str(d), "--out", str(d / "o"),
                                "--shots", str(d / "shots.json"), "--storyboard", str(d / "sb.json"),
                                "--app-version", "1"], capture_output=True, text=True)
            self.assertNotEqual(p.returncode, 0)
            self.assertIn("clip signal", p.stderr)
            self.assertFalse((d / "o" / "signal.mp4").exists())


POINTS = [{"page": [676.742, 487.37], "mgrs": "10SEG 48000 80000"},
          {"page": [1149.142, 484.526], "mgrs": "10SEG 52000 80000"},
          {"page": [1151.979, 956.929], "mgrs": "10SEG 52000 84000"},
          {"page": [679.583, 959.768], "mgrs": "10SEG 48000 84000"}]
XCODE_COMMON = ["-project", "ios/TacticalMaps.xcodeproj", "-scheme", "TacticalMaps", "-configuration", "Debug",
                "-destination", "platform=iOS Simulator,id=UDID"]


class RecordCommandTests(unittest.TestCase):
    def test_ios_record(self):
        self.assertEqual(ios_record_cmd("UDID", "/raw/ios-night.mp4"),
                         ["xcrun", "simctl", "io", "UDID", "recordVideo", "--codec=h264", "--force",
                          "/raw/ios-night.mp4"])

    def test_xcodebuild_test(self):
        self.assertEqual(
            xcodebuild_cmd("testFilmPaper", "UDID", "/raw", "ios-paper",
                           {"FILM_PAPER_POINTS": "1,2,10SEG 1 2", "FILM_GEOPDF": "/fx/geo.pdf"}),
            ["env", "TEST_RUNNER_FILM_OUTPUT=/raw", "TEST_RUNNER_FILM_RECORDING=ios-paper",
             "TEST_RUNNER_FILM_GEOPDF=/fx/geo.pdf", "TEST_RUNNER_FILM_PAPER_POINTS=1,2,10SEG 1 2",
             "xcodebuild", "test-without-building"] + XCODE_COMMON +
            ["-parallel-testing-enabled", "NO", "-only-testing:TacticalMapsUITests/FilmCaptureTests/testFilmPaper"])

    def test_xcodebuild_build(self):
        self.assertEqual(xcodebuild_build_cmd("UDID"), ["xcodebuild", "build-for-testing"] + XCODE_COMMON)

    def test_android_record_limit_per_take(self):
        self.assertEqual(android_record_cmd("S", "/r.mp4", 300)[-2:], ["300", "/r.mp4"])

    def test_android_record(self):
        # screenrecord stops by itself at 180 s (the most older devices accept): explicit, and longer than any take
        self.assertEqual(android_record_cmd("emulator-5560", "/data/local/tmp/film-android-team.mp4"),
                         ["adb", "-s", "emulator-5560", "shell", "screenrecord", "--bit-rate", "12000000",
                          "--time-limit", "180", "/data/local/tmp/film-android-team.mp4"])

    def test_adb_instrument(self):
        self.assertEqual(
            adb_instrument_cmd("emulator-5560", "filmTeamAndroid",
                               {"teamCode": "3:ABCDEFGHJKMNPQRS", "filmOutput": "files/film-capture"}),
            ["adb", "-s", "emulator-5560", "shell", "am", "instrument", "-w",
             "-e", "class", "com.tacmap.film.FilmCaptureTest#filmTeamAndroid",
             "-e", "filmOutput", "files/film-capture", "-e", "teamCode", "3:ABCDEFGHJKMNPQRS",
             "com.tacmap.film.test/androidx.test.runner.AndroidJUnitRunner"])

    def test_airplane_mode(self):
        self.assertEqual(airplane_cmd("emulator-5560", True),
                         ["adb", "-s", "emulator-5560", "shell", "cmd", "connectivity", "airplane-mode", "enable"])
        self.assertEqual(airplane_cmd("emulator-5560", False),
                         ["adb", "-s", "emulator-5560", "shell", "cmd", "connectivity", "airplane-mode", "disable"])

    def test_android_build_is_the_film_app(self):
        self.assertEqual(android_build_cmd(),
                         ["./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest",
                          "-PtacmapFilmCapture=true"])

    def test_android_fixture_and_relay(self):
        self.assertEqual(android_push_fixture_cmd("S"),
                         ["adb", "-s", "S", "shell", "-T", "run-as", "com.tacmap.film", "sh", "-c",
                          "'mkdir -p files/film-fixtures && cat > files/film-fixtures/USGS_SF_North.pdf'"])
        self.assertEqual(android_reverse_cmd("S"), ["adb", "-s", "S", "reverse", "tcp:8794", "tcp:8794"])

    def test_adb_instrument_quotes_values_for_the_device_shell(self):
        self.assertIn("'a b'", adb_instrument_cmd("s", "t", {"k": "a b"}))

    def test_status_bar_overrides_time_and_battery_only(self):
        self.assertEqual(ios_status_bar_cmd("UDID"),
                         ["xcrun", "simctl", "status_bar", "UDID", "override", "--time", "9:41",
                          "--batteryState", "charged", "--batteryLevel", "100"])

    def test_ios_fresh_install(self):
        self.assertEqual(ios_fresh_install_cmds("UDID", "/dd/TacMap.app"),
                         [["xcrun", "simctl", "uninstall", "UDID", "com.tacticalmaps.app"],
                          ["xcrun", "simctl", "install", "UDID", "/dd/TacMap.app"]])

    def test_no_derived_data_in_repo(self):
        # Xcode's default DerivedData: nothing points the build inside the repo
        self.assertNotIn("-derivedDataPath", xcodebuild_build_cmd("UDID"))
        self.assertEqual(ios_build_settings_cmd("UDID"), ["xcodebuild", "-showBuildSettings", "-json"] + XCODE_COMMON)

    def test_device_taps_that_arent_json_are_missing(self):
        # a crashed take: run-as prints its error where the log should be
        self.assertIsNone(parse_device_taps("cat: files/film-capture/android-team.taps.json: No such file"))
        self.assertIsNone(parse_device_taps(""))
        self.assertIsNone(parse_device_taps("[]"))
        self.assertEqual(parse_device_taps('{"taps": [], "marks": []}'), {"taps": [], "marks": []})

    def test_app_path_from_build_settings(self):
        text = json.dumps([
            {"target": "TacticalMapsTests", "buildSettings": {"WRAPPER_EXTENSION": "xctest",
                                                             "TARGET_BUILD_DIR": "/x", "FULL_PRODUCT_NAME": "T.xctest"}},
            {"target": "TacticalMaps", "buildSettings": {"WRAPPER_EXTENSION": "app", "TARGET_BUILD_DIR": "/dd/Debug",
                                                        "FULL_PRODUCT_NAME": "TacMap.app"}}])
        self.assertEqual(app_path_from_build_settings(text), "/dd/Debug/TacMap.app")
        with self.assertRaises(ValueError):
            app_path_from_build_settings("[]")

    def test_android_install(self):
        apk = "android/app/build/outputs/apk/debug/app-debug.apk"
        test_apk = "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
        # then the film app gets compiled ahead of time, so a fresh install's first launch isn't JIT-only
        self.assertEqual(android_install_cmds("S", fresh=False),
                         [["adb", "-s", "S", "install", "-r", apk], ["adb", "-s", "S", "install", "-r", test_apk],
                          ["adb", "-s", "S", "shell", "cmd", "package", "compile", "-m", "speed", "-f",
                           "com.tacmap.film"]])
        self.assertEqual(android_install_cmds("S", fresh=True)[0], ["adb", "-s", "S", "uninstall", "com.tacmap.film"])
        self.assertEqual(android_install_cmds("S", fresh=True)[1:], android_install_cmds("S", fresh=False))


class AirplaneTests(unittest.TestCase):
    MARKS = [{"name": "map-ready", "wall": 1020.0}, {"name": "hold-end", "wall": 1032.0}]

    def test_delay_counts_from_start_wall(self):
        self.assertEqual(airplane_delay(1000.0, 20.0, 1003.5), 16.5)
        self.assertEqual(airplane_delay(1000.0, 20.0, 1025.0), 0.0)

    def test_check_quiet_when_the_map_is_up_either_side(self):
        self.assertIsNone(airplane_check(1000.0, 1024.0, self.MARKS))

    def test_check_warns_with_a_better_airplane_at(self):
        for wall in (1021.0, 1030.0):  # too close to the map appearing, or to the end of the hold
            warning = airplane_check(1000.0, wall, self.MARKS)
            self.assertIn("airplaneAt", warning)
            self.assertIn("24.0", warning)  # map-ready 20 s after startWall, plus 4 s

    def test_check_warns_without_marks_or_switch(self):
        self.assertIn("by eye", airplane_check(1000.0, 1024.0, []))
        self.assertIn("never came on", airplane_check(1000.0, None, self.MARKS))

    def test_cue_switches_on_at_its_time_then_off(self):
        runner = FakeRunner()
        cue = AirplaneCue(runner, "S", 0.05)
        start = time.time()
        cue.start(start)
        time.sleep(0.4)
        cue.cancel()
        cue.off()
        self.assertEqual(runner.cmds, [airplane_cmd("S", True), airplane_cmd("S", False)])
        self.assertGreaterEqual(cue.wall, start + 0.05)

    def test_cue_past_the_end_of_the_take_only_switches_off(self):
        runner = FakeRunner()
        cue = AirplaneCue(runner, "S", 30)
        cue.start(time.time())
        cue.cancel()
        cue.off()
        self.assertEqual(runner.cmds, [airplane_cmd("S", False)])
        self.assertIsNone(cue.wall)

    def test_cue_that_failed_reports_no_switch(self):
        runner = FakeRunner(effect=lambda cmd, out: 1)
        cue = AirplaneCue(runner, "S", 0)
        cue.start(time.time())
        time.sleep(0.3)
        cue.cancel()
        self.assertIsNone(cue.wall)

    def test_cue_off_warns_loudly_when_the_disable_fails(self):
        cue = AirplaneCue(FakeRunner(effect=lambda cmd, out: 1), "S", 30)
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            cue.off()
        self.assertIn("airplane mode may still be ON", err.getvalue())

    def test_cue_off_is_quiet_when_the_disable_works(self):
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            AirplaneCue(FakeRunner(), "S", 30).off()
        self.assertEqual(err.getvalue(), "")


class FinishTests(unittest.TestCase):
    """A take whose harness never wrote taps.json (skipped or crashed) must come back as failed."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.raw = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def finish(self, recorder):
        err = io.StringIO()
        with mock.patch.object(record, "write_rec_json"), contextlib.redirect_stderr(err):
            return recorder.finish(), err.getvalue()

    def test_failed_normalise_restores_the_take_and_finish_carries_on(self):
        (self.raw / "ios-night.taps.json").write_text(json.dumps({"taps": [{"wall": 1010.0, "x": 0.5, "y": 0.5}],
                                                                   "marks": []}))
        runner = FakeRunner(effect=lambda cmd, out: 1 if cmd[0] == "ffmpeg" else 0)
        rec = IOSRecorder(runner, "U", "ios-night", self.raw)
        rec.start_wall = 1000.0
        with mock.patch.object(record, "write_rec_json") as meta:
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                ok = rec.finish()
        self.assertFalse(ok)
        self.assertIn("ios-night", err.getvalue())
        mp4, orig = str(self.raw / "ios-night.mp4"), str(self.raw / "ios-night.orig.mp4")
        cmds = [c for c in runner.cmds if c[0] in ("mv", "rm", "ffmpeg")]
        self.assertEqual([c[0] for c in cmds], ["mv", "ffmpeg", "rm", "mv"])
        self.assertEqual(cmds[-1], ["mv", orig, mp4])  # simctl's file back where it was
        meta.assert_called_once()  # rec.json still written...
        self.assertNotIn("dtsLag", meta.call_args.kwargs)  # ...without claiming a CFR copy
        shifted = json.loads((self.raw / "ios-night.taps.json").read_text())["taps"][0]["wall"]
        self.assertAlmostEqual(shifted, 1010.2)  # and the taps still moved to the touch

    def test_leftover_orig_without_mp4_is_put_back_first(self):
        (self.raw / "ios-night.orig.mp4").write_text("x")
        runner = FakeRunner()
        ok, lag = record.normalise_ios_take(runner, self.raw, "ios-night")
        self.assertTrue(ok)
        self.assertEqual(runner.cmds[0], ["mv", str(self.raw / "ios-night.orig.mp4"), str(self.raw / "ios-night.mp4")])

    def test_ios_without_taps_fails(self):
        rec = IOSRecorder(FakeRunner(), "U", "ios-night", self.raw)
        rec.start_wall = 1000.0
        ok, err = self.finish(rec)
        self.assertFalse(ok)
        self.assertIn("ios-night", err)

    def test_ios_with_taps_passes(self):
        (self.raw / "ios-night.taps.json").write_text("{}")
        rec = IOSRecorder(FakeRunner(), "U", "ios-night", self.raw)
        rec.start_wall = 1000.0
        self.assertTrue(self.finish(rec)[0])

    def test_ios_taps_move_to_the_touch_marks_stay(self):
        # FilmCaptureTests logs a tap just before XCUITest synthesises it; the touch lands ~0.2 s later
        log = {"taps": [{"wall": 1010.0, "x": 0.5, "y": 0.5}], "marks": [{"name": "done", "wall": 1012.0}]}
        (self.raw / "ios-night.taps.json").write_text(json.dumps(log))
        rec = IOSRecorder(FakeRunner(), "U", "ios-night", self.raw)
        rec.start_wall = 1000.0
        with mock.patch.object(record, "write_rec_json") as meta:
            self.assertTrue(rec.finish())
        out = json.loads((self.raw / "ios-night.taps.json").read_text())
        self.assertEqual(out["taps"], [{"wall": 1010.0 + record.IOS_TAP_LATENCY, "x": 0.5, "y": 0.5}])
        self.assertEqual(out["marks"], log["marks"])
        self.assertEqual(meta.call_args.kwargs["tapLatency"], record.IOS_TAP_LATENCY)

    def test_shift_taps(self):
        log = {"taps": [{"wall": 5.0, "x": 1, "y": 2}], "marks": [{"name": "m", "wall": 5.0}]}
        self.assertEqual(record.shift_taps(log, 0.2),
                         {"taps": [{"wall": 5.2, "x": 1, "y": 2}], "marks": [{"name": "m", "wall": 5.0}]})
        self.assertEqual(log["taps"][0]["wall"], 5.0)  # input left alone
        self.assertEqual(record.shift_taps({}, 0.2), {})
        self.assertTrue(0.1 <= record.IOS_TAP_LATENCY <= 0.3)  # the measured median was 0.22 s

    def test_android_without_taps_fails(self):
        class NoTaps(FakeRunner):
            def capture(self, cmd, placeholder):
                return "cat: no such file"
        rec = AndroidRecorder(NoTaps(), "S", "android-team", self.raw)
        rec.start_wall, rec.delta = 1000.0, 0.0
        self.assertFalse(self.finish(rec)[0])

    def test_android_with_taps_passes(self):
        class Taps(FakeRunner):
            def capture(self, cmd, placeholder):
                return '{"taps": [], "marks": []}'
        rec = AndroidRecorder(Taps(), "S", "android-team", self.raw)
        rec.start_wall, rec.delta = 1000.0, 0.0
        self.assertTrue(self.finish(rec)[0])

    def test_dry_run_counts_as_passed(self):
        self.assertTrue(IOSRecorder(Runner(True), "U", "ios-night", self.raw).finish())


class OwnerAppIsNeverNamedTests(unittest.TestCase):
    def test_no_backup_restore_and_no_owner_package(self):
        src = (HERE / "record.py").read_text()
        self.assertNotIn("--backup", src)
        self.assertNotIn("--restore", src)
        self.assertNotRegex(src, r'com\.tacmap(?![.\w])')


class RecordHelperTests(unittest.TestCase):
    def test_paper_points(self):
        self.assertEqual(paper_points_env(POINTS),
                         "676.742,487.37,10SEG 48000 80000;1149.142,484.526,10SEG 52000 80000;"
                         "1151.979,956.929,10SEG 52000 84000;679.583,959.768,10SEG 48000 84000")

    def test_paper_points_need_four_filled_in(self):
        for bad in (POINTS[:2], POINTS[:3] + [{"page": [0, 0], "mgrs": ""}],
                    POINTS[:3] + [{"page": [1, 2], "mgrs": "10SEG 1;2"}]):
            with self.assertRaisesRegex(ValueError, "paperPoints"):
                paper_points_env(bad)

    def test_blank_points_are_refused(self):
        with self.assertRaises(ValueError):
            paper_points_env([{"page": [0.0, 0.0], "mgrs": ""}] * 4)

    def test_committed_points_are_usable(self):
        shots = json.loads((HERE / "shots.json").read_text())
        self.assertEqual(paper_points_env(shots["fixtures"]["paperPoints"]).count(";"), 3)

    def test_ios_env_paper_only_gets_points(self):
        shots = {"fixtures": {"paperPoints": POINTS}}
        night = ios_extra_env("ios-night", shots, Path("/fx"), Path("/fc/room.private"))
        self.assertEqual(night, {"FILM_GEOPDF": "/fx/USGS_SF_North.pdf",
                                 "FILM_PAPER_PDF": "/fx/USGS_SF_North_paper.pdf",
                                 "FILM_ROOM_FILE": "/fc/room.private"})
        paper = ios_extra_env("ios-paper", shots, Path("/fx"), Path("/fc/room.private"))
        self.assertEqual(paper["FILM_PAPER_POINTS"], paper_points_env(POINTS))

    def test_groups(self):
        # the Android team take starts first, so it is waiting in the room before the iPhone places its symbol
        self.assertEqual(plan_groups(["ios-night", "android-team", "ios-team", "ios-account"], android=True),
                         [[("ios-night", True)], [("android-team", True), ("ios-team", True)],
                          [("android-team", False), ("ios-account", True)]])
        self.assertEqual(plan_groups(["ios-team", "ios-account"], android=False),
                         [[("ios-team", True)], [("ios-account", True)]])

    def test_android_args(self):
        # Only the imported map demo uses the fixture.
        self.assertEqual(android_args("android-signal", "3:X"),
                         {"filmOutput": "files/film-capture", "filmRecording": "android-signal",
                          "filmGeoPdf": "files/film-fixtures/USGS_SF_North.pdf"})
        self.assertEqual(android_args("android-team", "3:X"),
                         {"filmOutput": "files/film-capture", "filmRecording": "android-team",
                          "teamCode": "3:X"})
        self.assertEqual(android_args("android-team", "3:X", companion=True)["filmCompanion"], "true")

    def test_film_app_id_stays_in_step(self):
        # record.py's property, build.gradle.kts's suffix and the harness's own check name the same app, so no
        # take, install or uninstall can land on the owner's com.tacmap
        root = HERE.parents[1]
        gradle = (root / "android/app/build.gradle.kts").read_text()
        kotlin = (root / "android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt").read_text()
        prop, value = ANDROID_FILM_PROPERTY.removeprefix("-P").split("=")
        self.assertEqual(value, "true")
        self.assertIn(f'providers.gradleProperty("{prop}").orNull == "true"', gradle)
        suffix = ANDROID_FILM_PACKAGE.removeprefix("com.tacmap")
        self.assertEqual(suffix, ".film")
        self.assertIn(f'applicationIdSuffix = "{suffix}"', gradle)
        # a Gradle run naming the harness without the property is refused before anything is installed
        self.assertIn('"android.testInstrumentationRunnerArguments.$name"', gradle)
        self.assertIn(f'"{ANDROID_FILM_PACKAGE}."', gradle)
        self.assertIn(f'check(context.packageName == "{ANDROID_FILM_PACKAGE}")', kotlin)

    def test_both_phones_show_the_same_team_map(self):
        # Both devices show satellite imagery at the same camera position.
        root = HERE.parents[1]
        swift = (root / "ios/TacticalMapsUITests/FilmCaptureTests.swift").read_text()
        kotlin = (root / "android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt").read_text()
        ios_camera = re.search(r'teamCamera = "([^"]+)"', swift).group(1)
        android_camera = re.search(r'TEAM_CAMERA = "([^"]+)"', kotlin).group(1)
        self.assertEqual(android_camera.split(",")[:3], ios_camera.split(","))
        ios_team = swift.split("func testFilmTeamIOS()")[1].split("    func ")[0]
        self.assertIn("launchSatellite(camera: teamCamera)", ios_team)
        android_team = kotlin.split("fun filmTeamAndroid()")[1].split("    fun ")[0]
        # the recorded take is online; only an unrecorded named companion skips the imagery
        self.assertIn("launch(camera = TEAM_CAMERA, online = !unseen)", android_team)
        self.assertIn('val unseen = args.containsKey("filmCallsign") && args.getString("filmCompanion") == "true"',
                      android_team)
        self.assertIn('L10n.text("Satellite (Esri)")', android_team)

    def test_shots_name_real_harness_tests(self):
        root = HERE.parents[1]
        harness = {"ios": (root / "ios/TacticalMapsUITests/FilmCaptureTests.swift").read_text(),
                   "android": (root / "android/app/src/androidTest/java/com/tacmap/film"
                               / "FilmCaptureTest.kt").read_text()}
        shots = json.loads((HERE / "shots.json").read_text())
        for rec, r in shots["recordings"].items():
            decl = ("func " if r["device"] == "ios" else "fun ") + r["test"] + "()"
            self.assertIn(decl, harness[r["device"]], f"{rec}: no {decl} in the {r['device']} harness")
        self.assertGreater(shots["recordings"]["android-signal"]["airplaneAt"], 0)
        # the v2 map-feature takes: online satellite, each with a fix near its camera so FROM ME reads
        v2 = {"ios-v2-symbols": "testFilmV2Symbols", "ios-v2-readout": "testFilmV2Readout",
              "ios-v2-track": "testFilmV2Track", "ios-v2-heatmap": "testFilmV2Heatmap",
              "ios-v2-sight": "testFilmV2Sight", "ios-v2-rings": "testFilmV2Rings",
              "ios-v2-drawings": "testFilmV2Drawings"}
        for rec, test in v2.items():
            r = shots["recordings"][rec]
            self.assertEqual((r["device"], r["test"]), ("ios", test), rec)
            self.assertEqual(len(r["location"]), 2, rec)
            body = re.split(r"\n    (?:private )?func |\n    // MARK", harness["ios"].split(f"func {test}()")[1])[0]
            self.assertNotIn("geoPDF()", body, f"{rec} must stay on the online basemap")
        route = shots["recordings"]["ios-v2-track"]["route"]
        self.assertGreaterEqual(len(route["points"]), 2)
        self.assertEqual(route["points"][0], shots["recordings"]["ios-v2-track"]["location"])
        self.assertGreater(route["after"], 0)

    def test_ios_location_cmd(self):
        self.assertEqual(record.ios_location_cmd("UDID", 37.752, -122.447),
                         ["xcrun", "simctl", "location", "UDID", "set", "37.752,-122.447"])

    def test_ios_route_cmd(self):
        self.assertEqual(record.ios_route_cmd("UDID", [[37.7889, -122.4339], [37.7902, -122.4375]], 6),
                         ["xcrun", "simctl", "location", "UDID", "start", "--speed=6",
                          "37.7889,-122.4339", "37.7902,-122.4375"])
        self.assertEqual(record.ios_route_cmd("U", [[1, 2], [3, 4]], 1.4)[4:6], ["start", "--speed=1.4"])
        with self.assertRaises(ValueError):
            record.ios_route_cmd("U", [[1, 2]], 6)  # simctl wants two waypoints at least

    def test_geopdf_preflight_matches_harness(self):
        # preflight only checks for the GeoPDF fixture on the takes in IOS_GEOPDF_TAKES, so a new
        # take that imports it has to be listed there or a missing fixture shows up mid-run
        swift = (HERE.parents[1] / "ios/TacticalMapsUITests/FilmCaptureTests.swift").read_text()
        shots = json.loads((HERE / "shots.json").read_text())
        uses = {rec for rec, r in shots["recordings"].items() if r["device"] == "ios"
                and "try geoPDF()" in swift.split(f"func {r['test']}()")[1].split("\n    func ")[0]}
        self.assertEqual(uses, {"ios-offline"})
        self.assertEqual(uses, IOS_GEOPDF_TAKES)

    def test_clock(self):
        self.assertEqual(parse_device_time("1700000003500000000\n"), 1700000003.5)
        self.assertEqual(parse_device_time("1700000003\n"), 1700000003.0)
        self.assertEqual(clock_delta(1700000000.0, 1700000003.5, 1700000001.0), 3.0)
        with self.assertRaises(ValueError):
            parse_device_time("date: bad format")

    def test_device_taps_move_to_the_host_clock(self):
        self.assertEqual(convert_taps([{"wall": 1003.5, "x": .4, "y": .6}], 3.0), [{"wall": 1000.5, "x": .4, "y": .6}])

    def test_recording_started(self):
        self.assertTrue(recording_started("Recording started\n"))
        self.assertFalse(recording_started("Wrote video to: /raw/ios-night.mp4\n"))

    def test_room_code(self):
        code = new_room_code()
        self.assertRegex(code, r"^3:[23456789ABCDEFGHJKMNPQRSTVWXYZ]{16}$")
        self.assertNotEqual(code, new_room_code())

    def test_masked(self):
        self.assertEqual(masked(["adb", "-e", "teamCode", "3:XYZ"], ["3:XYZ"]),
                         ["adb", "-e", "teamCode", "<room code>"])

    def test_instrument_result(self):
        self.assertTrue(instrument_passed("INSTRUMENTATION_CODE: -1\nOK (1 test)\n"))
        self.assertFalse(instrument_passed("FAILURES!!!\nTests run: 1,  Failures: 1\n"))
        self.assertFalse(instrument_passed("INSTRUMENTATION_FAILED: com.tacmap.test/x\n"))


class FilesSeedTests(unittest.TestCase):
    """The v2 import takes pick the fixtures in the real Files picker, from On My iPhone."""
    GROUPS = ("group.com.apple.DocumentManager\t/Sim/Devices/FILM-UDID/data/Containers/Shared/AppGroup/A\n"
              "group.com.apple.FileProvider.LocalStorage\t/Sim/Devices/FILM-UDID/data/Containers/Shared/AppGroup/B\n"
              "group.com.apple.tipsnext\t/Sim/Devices/FILM-UDID/data/Containers/Shared/AppGroup/C\n")

    def test_files_dir_cmd(self):
        self.assertEqual(ios_files_dir_cmd("FILM-UDID"),
                         ["xcrun", "simctl", "get_app_container", "FILM-UDID", "com.apple.DocumentsApp", "groups"])

    def test_on_my_iphone_is_the_local_storage_group(self):
        self.assertEqual(files_storage_dir(self.GROUPS, "FILM-UDID"),
                         Path("/Sim/Devices/FILM-UDID/data/Containers/Shared/AppGroup/B/File Provider Storage"))

    def test_storage_of_another_simulator_is_refused(self):
        with self.assertRaisesRegex(ValueError, "FILM-UDID"):
            files_storage_dir(self.GROUPS.replace("Devices/FILM-UDID/", "Devices/OWNER-UDID/"), "FILM-UDID")

    def test_missing_group_is_refused(self):
        with self.assertRaisesRegex(ValueError, "LocalStorage"):
            files_storage_dir("group.com.apple.DocumentManager\t/Sim/Devices/FILM-UDID/x\n", "FILM-UDID")
        with self.assertRaises(ValueError):
            files_storage_dir("", "FILM-UDID")

    def test_only_the_import_takes_seed(self):
        self.assertEqual(IOS_FILES_TAKES, {"ios-v2-paper", "ios-v2-geopdf"})
        shots = json.loads((HERE / "shots.json").read_text())
        self.assertEqual(shots["recordings"]["ios-v2-paper"]["test"], "testFilmV2Paper")
        self.assertEqual(shots["recordings"]["ios-v2-geopdf"]["test"], "testFilmV2GeoPdf")
        # imported maps, not the satellite basemap: no simulated fix needed
        for rec in IOS_FILES_TAKES:
            self.assertEqual(shots["recordings"][rec]["device"], "ios")
            self.assertNotIn("location", shots["recordings"][rec])

    def test_keyboard_tip_is_marked_seen(self):
        # iOS shows "Speed up your typing by sliding your finger..." over the first keyboard on a fresh
        # sim. marking it seen is setup, like the status bar: nothing on screen is faked
        for cmd in ios_keyboard_tip_cmds("FILM-UDID"):
            self.assertEqual(cmd[:4], ["xcrun", "simctl", "spawn", "FILM-UDID"])
            self.assertEqual(cmd[4:6], ["defaults", "write"])
            self.assertEqual(cmd[-3:], ["DidShowContinuousPathIntroduction", "-bool", "true"])
        self.assertTrue(ios_keyboard_tip_cmds("U"))

    def test_v2_paper_gets_the_points(self):
        shots = {"fixtures": {"paperPoints": POINTS}}
        env = ios_extra_env("ios-v2-paper", shots, Path("/fx"), Path("/fc/room.private"))
        self.assertEqual(env["FILM_PAPER_POINTS"], paper_points_env(POINTS))
        self.assertNotIn("FILM_PAPER_POINTS", ios_extra_env("ios-v2-geopdf", shots, Path("/fx"), Path("/r")))


class FakeRunner(Runner):
    """Runs nothing: records each command, and `effect(cmd, stdout_path)` plays the device's part."""

    def __init__(self, effect=lambda cmd, out: 0, container="/container"):
        super().__init__(dry=False)
        self.effect, self.container, self.cmds = effect, container, []

    def show(self, cmd, cwd=None, suffix=""):
        pass

    def note(self, text):
        pass

    def capture(self, cmd, placeholder):
        self.cmds.append(cmd)
        return self.container

    def run(self, cmd, cwd=None, check=True, stdin_path=None, stdout_path=None):
        self.cmds.append(cmd)
        return subprocess.CompletedProcess(cmd, self.effect(cmd, stdout_path))


DEVICES = {"devices": {
    "com.apple.CoreSimulator.SimRuntime.iOS-18-0": [
        {"name": "iPhone 16", "udid": "OWNER-UDID", "state": "Shutdown", "isAvailable": True},
        {"name": "TacMap Film", "udid": "FILM-UDID", "state": "Shutdown", "isAvailable": True}],
    "com.apple.CoreSimulator.SimRuntime.iOS-17-0": [
        {"name": "TacMap Film Old", "udid": "OTHER", "state": "Shutdown", "isAvailable": True}]}}


class FilmSimulatorTests(unittest.TestCase):
    def test_create_and_erase_commands(self):
        self.assertEqual(FILM_SIM_NAME, "TacMap Film")
        self.assertEqual(film_simulator_cmds("com.apple.CoreSimulator.SimDeviceType.iPhone-16-Pro-Max",
                                             "com.apple.CoreSimulator.SimRuntime.iOS-18-0"),
                         [["xcrun", "simctl", "create", "TacMap Film",
                           "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Pro-Max",
                           "com.apple.CoreSimulator.SimRuntime.iOS-18-0"]])
        self.assertEqual(film_prepare_cmds("U"),
                         [["xcrun", "simctl", "shutdown", "U"], ["xcrun", "simctl", "erase", "U"],
                          ["xcrun", "simctl", "boot", "U"], ["xcrun", "simctl", "bootstatus", "U", "-b"]])

    def test_find(self):
        self.assertEqual(find_film_simulator(DEVICES), "FILM-UDID")

    def test_find_not_found_ignores_other_names(self):
        other = {"devices": {"rt": [{"name": "iPhone 16", "udid": "A"}, {"name": "TacMap Film 2", "udid": "B"},
                                    {"name": "tacmap film", "udid": "C"}]}}
        self.assertIsNone(find_film_simulator(other))
        self.assertIsNone(find_film_simulator({"devices": {}}))
        self.assertIsNone(find_film_simulator({}))

    def test_find_skips_unavailable(self):
        d = {"devices": {"rt": [{"name": "TacMap Film", "udid": "A", "isAvailable": False}]}}
        self.assertIsNone(find_film_simulator(d))

    def test_simulator_name(self):
        self.assertEqual(simulator_name(DEVICES, "OWNER-UDID"), "iPhone 16")
        self.assertEqual(simulator_name(DEVICES, "FILM-UDID"), "TacMap Film")
        self.assertIsNone(simulator_name(DEVICES, "missing"))


class DryRunTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = Path(self.tmp.name).resolve()  # macOS: /var is a symlink to /private/var
        shots = json.loads((HERE / "shots.json").read_text())
        shots["fixtures"]["paperPoints"] = POINTS
        (self.d / "shots.json").write_text(json.dumps(shots))

    def tearDown(self):
        self.tmp.cleanup()

    def dry(self, *args, check=True):
        p = subprocess.run([sys.executable, str(HERE / "record.py"), "--dry-run", "--raw", str(self.d / "raw"),
                            "--fixtures", str(self.d / "fx"), "--room", str(self.d / "room.private"),
                            "--shots", str(self.d / "shots.json"), *args],
                           capture_output=True, text=True)
        if check:
            self.assertEqual(p.returncode, 0, p.stderr)
        return p

    def assertInOrder(self, out, *parts):
        pos = -1
        for part in parts:
            i = out.find(part, pos + 1)
            self.assertGreater(i, pos, f"{part!r} missing or out of order in:\n{out}")
            pos = i

    def test_ios_night(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-night").stdout
        raw = self.d / "raw"
        self.assertInOrder(out,
                           "+ cd ios && xcodegen generate --quiet",
                           "+ xcodebuild build-for-testing",
                           "+ xcrun simctl status_bar UDID override --time 9:41",
                           f"+ xcrun simctl io UDID recordVideo --codec=h264 --force {raw}/ios-night.mp4 &",
                           "Recording started",
                           f"+ env TEST_RUNNER_FILM_OUTPUT={raw} TEST_RUNNER_FILM_RECORDING=ios-night",
                           "-only-testing:TacticalMapsUITests/FilmCaptureTests/testFilmNight",
                           "SIGINT",
                           f"{raw}/ios-night.rec.json",
                           "+ xcrun simctl status_bar UDID clear")
        self.assertNotIn("uninstall", out)
        self.assertNotIn("adb", out)

    def test_room_arrivals_gate_distinct_guests_on_the_ios_roster(self):
        out = self.dry("--ios-udid", "I", "--android-serial", "emulator-5560",
                       "--extra-serials", "emulator-5562", "emulator-5564", "--only", "ios-room-arrivals").stdout
        self.assertInOrder(out, "emulator-5560 emu avd name", "emulator-5562 emu avd name",
                           "testFilmRoomArrivals", "before BRAVO joins",
                           "emulator-5560 shell am instrument", "filmCallsign BRAVO",
                           "before CHARLIE joins", "emulator-5562 shell am instrument", "filmCallsign CHARLIE",
                           "before DELTA joins", "emulator-5564 shell am instrument", "filmCallsign DELTA")
        self.assertEqual(out.count("teamCode '<room code>'"), 3)
        same = self.dry("--ios-udid", "I", "--android-serial", "S", "--extra-serials", "S", "T",
                        "--only", "ios-room-arrivals", check=False)
        self.assertNotEqual(same.returncode, 0)
        self.assertIn("distinct film emulator serials", same.stderr)

    def test_satellite_pan_sets_a_fix_before_recording(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-satellite-pan").stdout
        self.assertInOrder(out, "simctl privacy UDID grant location com.tacticalmaps.app",
                           "simctl location UDID set 37.752,-122.447", "simctl io UDID recordVideo",
                           "/testFilmSatellitePan", "simctl location UDID clear")

    def test_v2_track_walks_its_route_during_the_take(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-v2-track").stdout
        self.assertInOrder(out, "simctl privacy UDID grant location com.tacticalmaps.app",
                           "simctl location UDID set 37.7889,-122.4339", "simctl io UDID recordVideo",
                           "at startWall + ", "simctl location UDID start --speed=6 37.7889,-122.4339",
                           "/testFilmV2Track", "simctl location UDID clear")

    def test_v2_takes_without_a_route_only_set_a_fix(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-v2-heatmap").stdout
        self.assertInOrder(out, "simctl location UDID set ", "simctl io UDID recordVideo", "/testFilmV2Heatmap")
        self.assertNotIn("location UDID start", out)

    def test_paper_passes_points(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-paper").stdout
        self.assertIn("'TEST_RUNNER_FILM_PAPER_POINTS=676.742,487.37,10SEG 48000 80000;", out)

    def test_paper_refused_without_points(self):
        shots = json.loads((self.d / "shots.json").read_text())
        shots["fixtures"]["paperPoints"] = [{"page": [0.0, 0.0], "mgrs": ""}] * 4
        (self.d / "blank.json").write_text(json.dumps(shots))
        p = subprocess.run([sys.executable, str(HERE / "record.py"), "--dry-run", "--ios-udid", "UDID",
                            "--shots", str(self.d / "blank.json"), "--only", "ios-paper"],
                           capture_output=True, text=True)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("paperPoints", p.stderr)

    def test_ios_session_starts_from_an_erased_film_simulator(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-night", "ios-sight").stdout
        self.assertInOrder(out, "+ xcodebuild build-for-testing",
                           "+ xcrun simctl shutdown UDID", "+ xcrun simctl erase UDID",
                           "+ xcrun simctl boot UDID", "+ xcrun simctl bootstatus UDID -b",
                           "+ xcrun simctl install UDID", "+ xcrun simctl status_bar UDID override",
                           "recordVideo")
        self.assertEqual(out.count("simctl erase"), 1)  # once per session, not per take
        for owner in ("rsync", "get_app_container", "ios-data", "uninstall"):
            self.assertNotIn(owner, out)

    def test_fresh_install_is_one_erase(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-night", "--fresh-install").stdout
        self.assertNotIn("rsync", out)
        self.assertEqual(out.count("simctl erase"), 1)

    def test_non_film_simulator_is_refused(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        p = self.dry("--ios-udid", "OWNER-UDID", "--only", "ios-night", "--simctl-devices-json", str(devs),
                     check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("TacMap Film", p.stderr)
        self.assertNotIn("erase", p.stdout)
        self.assertNotIn("boot", p.stdout)

    def test_devices_file_refused_on_real_runs(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        p = subprocess.run([sys.executable, str(HERE / "record.py"), "--ios-udid", "OWNER-UDID", "--only",
                            "ios-night", "--simctl-devices-json", str(devs), "--shots", str(self.d / "shots.json")],
                           capture_output=True, text=True)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("--dry-run", p.stderr)
        self.assertEqual(p.stdout, "")  # no command was shown or run

    def test_film_simulator_is_accepted(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        out = self.dry("--ios-udid", "FILM-UDID", "--only", "ios-night", "--simctl-devices-json", str(devs)).stdout
        self.assertIn("+ xcrun simctl erase FILM-UDID", out)

    def test_unknown_udid_is_refused(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        p = self.dry("--ios-udid", "NOPE", "--only", "ios-night", "--simctl-devices-json", str(devs), check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertNotIn("erase", p.stdout)

    def test_setup_film_simulator_creates_when_missing(self):
        devs = self.d / "none.json"
        devs.write_text(json.dumps({"devices": {}}))
        out = self.dry("--setup-film-simulator", "--device-type", "DT", "--runtime", "RT",
                       "--simctl-devices-json", str(devs)).stdout
        self.assertIn("+ xcrun simctl create 'TacMap Film' DT RT", out)

    def test_setup_film_simulator_reuses_existing(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        out = self.dry("--setup-film-simulator", "--device-type", "DT", "--runtime", "RT",
                       "--simctl-devices-json", str(devs)).stdout
        self.assertNotIn("create", out)
        self.assertIn("FILM-UDID", out)

    def test_setup_needs_device_type_and_runtime(self):
        p = self.dry("--setup-film-simulator", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("--device-type", p.stderr)

    def test_android_fresh_install_only_touches_the_film_app(self):
        out = self.dry("--ios-udid", "UDID", "--android-serial", "S", "--fresh-install",
                       "--only", "ios-night", "android-signal").stdout
        self.assertInOrder(out, "+ cd android && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest "
                                "-PtacmapFilmCapture=true",
                           "+ xcrun simctl erase UDID",
                           "+ adb -s S uninstall com.tacmap.film\n",
                           "+ adb -s S install -r android/app/build/outputs/apk/debug/app-debug.apk")
        for owner in ("uninstall com.tacmap\n", "run-as com.tacmap ", "android-data.tar", "force-stop com.tacmap"):
            self.assertNotIn(owner, out)

    def test_android_signal(self):
        out = self.dry("--android-serial", "S", "--only", "android-signal").stdout
        self.assertInOrder(out,
                           "+ cd android && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest "
                           "-PtacmapFilmCapture=true",
                           "+ adb -s S install -r android/app/build/outputs/apk/androidTest/debug/",
                           "+ adb -s S shell -T run-as com.tacmap.film sh -c ",
                           f"cat > files/film-fixtures/USGS_SF_North.pdf'\"'\"'' < {self.d}/fx/USGS_SF_North.pdf",
                           "+ adb -s S shell run-as com.tacmap.film rm -f files/film-capture/android-signal.taps.json",
                           "+ adb -s S shell date +%s%N",
                           "screenrecord --bit-rate 12000000 --time-limit 180 "
                           "/data/local/tmp/film-android-signal.mp4 &",
                           "startWall + 20 s",
                           "+ adb -s S shell cmd connectivity airplane-mode enable",
                           "-e class 'com.tacmap.film.FilmCaptureTest#filmSignal' "
                           "-e filmGeoPdf files/film-fixtures/USGS_SF_North.pdf -e filmOutput files/film-capture "
                           "-e filmRecording android-signal "
                           "com.tacmap.film.test/androidx.test.runner.AndroidJUnitRunner",
                           "+ adb -s S shell pkill -INT screenrecord",
                           "+ adb -s S shell cmd connectivity airplane-mode disable",
                           "+ adb -s S pull /data/local/tmp/film-android-signal.mp4",
                           "+ adb -s S exec-out run-as com.tacmap.film cat files/film-capture/android-signal.taps.json")
        self.assertNotIn("reverse", out)
        self.assertNotIn("uninstall", out)

    def test_team_pair_and_account_companion(self):
        out = self.dry("--ios-udid", "UDID", "--android-serial", "S",
                       "--only", "ios-team", "android-team", "ios-account").stdout
        team, account = out.split("# ios-account\n")
        self.assertIn("+ adb -s S shell date +%s%N", team)
        self.assertIn("teamCode '<room code>'", team)
        # Android first: recorder, then its test, so it waits in the room before the iPhone adds the symbol
        self.assertInOrder(team, "screenrecord", "recordVideo", "#filmTeamAndroid", "20 s head start",
                           "testFilmTeamIOS")
        # the companion goes first too, so it's in the room before the iPhone looks for members
        self.assertInOrder(account, "-e filmCompanion true", "20 s head start", "testFilmAccount")
        self.assertNotIn("airplane-mode", out)
        self.assertNotIn("filmCompanion", team)
        self.assertIn("recordVideo", account)
        self.assertNotIn("screenrecord", account)
        self.assertInOrder(out, "./gradlew :app:assembleDebug", "+ adb -s S install -r",
                           "+ adb -s S reverse tcp:8794 tcp:8794", "+ adb -s S emu geo fix -122.445 37.774",
                           "# android-team")

    def test_imported_map_takes_need_the_geopdf(self):
        # not a dry run: the missing fixture stops it before any command
        for device, rec in (("--android-serial", "android-signal"), ("--ios-udid", "ios-offline")):
            p = subprocess.run([sys.executable, str(HERE / "record.py"), device, "S", "--only", rec,
                                "--raw", str(self.d / "raw"), "--fixtures", str(self.d / "fx"),
                                "--room", str(self.d / "room.private"), "--shots", str(self.d / "shots.json")],
                               capture_output=True, text=True)
            self.assertNotEqual(p.returncode, 0)
            self.assertIn(f"{self.d}/fx/USGS_SF_North.pdf", p.stderr)
            self.assertEqual(p.stdout, "")

    def test_v2_imports_seed_on_my_iphone_after_install(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        out = self.dry("--ios-udid", "FILM-UDID", "--only", "ios-v2-paper", "ios-v2-geopdf",
                       "--simctl-devices-json", str(devs)).stdout
        storage = "/Devices/FILM-UDID/data/Containers/Shared/AppGroup/<LocalStorage>/File Provider Storage"
        self.assertInOrder(out, "+ xcrun simctl erase FILM-UDID", "+ xcrun simctl install FILM-UDID",
                           "+ xcrun simctl get_app_container FILM-UDID com.apple.DocumentsApp groups",
                           "+ mkdir -p ", storage,
                           f"+ cp {self.d}/fx/USGS_SF_North.pdf ", storage + "/USGS_SF_North.pdf",
                           f"+ cp {self.d}/fx/USGS_SF_North_paper.pdf ", storage + "/USGS_SF_North_paper.pdf",
                           "recordVideo", "/testFilmV2Paper", "recordVideo", "/testFilmV2GeoPdf")
        self.assertEqual(out.count("get_app_container"), 1)  # once per session, before the first take
        self.assertInOrder(out, "+ xcrun simctl install FILM-UDID",
                           "+ xcrun simctl spawn FILM-UDID defaults write ", "DidShowContinuousPathIntroduction",
                           "recordVideo")
        self.assertEqual(out.count("+ cp "), 2)
        self.assertNotIn("OWNER-UDID", out)
        self.assertNotIn("OTHER", out)
        self.assertIn("'TEST_RUNNER_FILM_PAPER_POINTS=676.742,487.37,10SEG 48000 80000;", out)

    def test_v2_imports_never_seed_another_simulator(self):
        devs = self.d / "devices.json"
        devs.write_text(json.dumps(DEVICES))
        for udid in ("OWNER-UDID", "OTHER", "NOPE"):
            p = self.dry("--ios-udid", udid, "--only", "ios-v2-paper", "--simctl-devices-json", str(devs),
                         check=False)
            self.assertNotEqual(p.returncode, 0)
            self.assertNotIn("get_app_container", p.stdout)
            self.assertNotIn("+ cp ", p.stdout)
            self.assertNotIn("mkdir", p.stdout)

    def test_other_takes_dont_seed(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-v2-heatmap", "ios-paper").stdout
        self.assertNotIn("get_app_container", out)
        self.assertNotIn("File Provider Storage", out)

    def test_v2_imports_need_both_fixtures(self):
        # not a dry run: the missing fixtures stop it before any command
        for rec in ("ios-v2-paper", "ios-v2-geopdf"):
            p = subprocess.run([sys.executable, str(HERE / "record.py"), "--ios-udid", "S", "--only", rec,
                                "--raw", str(self.d / "raw"), "--fixtures", str(self.d / "fx"),
                                "--room", str(self.d / "room.private"), "--shots", str(self.d / "shots.json")],
                               capture_output=True, text=True)
            self.assertNotEqual(p.returncode, 0)
            self.assertIn(f"{self.d}/fx/USGS_SF_North.pdf", p.stderr)
            self.assertIn(f"{self.d}/fx/USGS_SF_North_paper.pdf", p.stderr)
            self.assertEqual(p.stdout, "")

    def test_unknown_recording(self):
        p = self.dry("--ios-udid", "UDID", "--only", "ios-nope", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("ios-nope", p.stderr)

    def test_android_recording_needs_serial(self):
        p = self.dry("--ios-udid", "UDID", "--only", "android-team", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("--android-serial", p.stderr)

    def test_team_pair_brings_charlie_and_delta_first(self):
        out = self.dry("--ios-udid", "I", "--android-serial", "emulator-5560",
                       "--extra-serials", "emulator-5562", "emulator-5564",
                       "--only", "android-v2-team", "ios-v2-team").stdout
        shots = json.loads((self.d / "shots.json").read_text())
        charlie, delta = shots["recordings"]["android-v2-team"]["companions"]
        bravo = shots["recordings"]["android-v2-team"]["location"]
        self.assertInOrder(out, "emulator-5560 emu avd name", "emulator-5562 emu avd name",
                           "emulator-5564 emu avd name", "./gradlew :app:assembleDebug")
        for serial in ("emulator-5560", "emulator-5562", "emulator-5564"):
            self.assertIn(f"+ adb -s {serial} install -r android/app/build/outputs/apk/debug/app-debug.apk", out)
            self.assertIn(f"+ adb -s {serial} reverse tcp:8794 tcp:8794", out)
        self.assertIn(f"+ adb -s emulator-5562 emu geo fix {charlie['location'][1]} {charlie['location'][0]}", out)
        self.assertIn(f"+ adb -s emulator-5564 emu geo fix {delta['location'][1]} {delta['location'][0]}", out)
        self.assertIn(f"+ adb -s emulator-5560 emu geo fix {bravo[1]} {bravo[0]}", out)
        self.assertInOrder(out, "emulator-5562 shell am instrument", "filmCallsign CHARLIE",
                           "emulator-5564 shell am instrument", "filmCallsign DELTA",
                           "head start", "screenrecord", "recordVideo",
                           "#filmTeamV2Android", "20 s head start", "/testFilmV2TeamIOS",
                           "+ adb -s emulator-5562 shell am force-stop com.tacmap.film",
                           "+ adb -s emulator-5564 shell am force-stop com.tacmap.film")
        self.assertIn("DELTA walks", out)
        # API 36's screenrecord takes more than 180 s, and four phones need it
        self.assertIn("screenrecord --bit-rate 12000000 --time-limit 420 /data/local/tmp/film-android-v2-team.mp4", out)
        # the ones standing still keep hearing their fix, so a late listener still gets one
        self.assertInOrder(out, "head start", "BRAVO stays put", "screenrecord")
        self.assertIn("CHARLIE stays put", out)
        self.assertEqual(out.count("teamCode '<room code>'"), 3)
        self.assertEqual(out.count("filmCompanion true"), 2)
        self.assertNotIn("filmCallsign BRAVO", out)
        self.assertNotRegex(out, r"com\.tacmap(?![.\w])")  # only ever com.tacmap.film

    def test_team_pair_needs_two_more_film_emulators(self):
        p = self.dry("--ios-udid", "I", "--android-serial", "emulator-5560",
                     "--only", "android-v2-team", "ios-v2-team", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("--extra-serials", p.stderr)
        same = self.dry("--ios-udid", "I", "--android-serial", "S", "--extra-serials", "T", "S",
                        "--only", "android-v2-team", "ios-v2-team", check=False)
        self.assertNotEqual(same.returncode, 0)
        self.assertIn("distinct film emulator serials", same.stderr)

    def test_extra_serials_still_refused_for_solo_takes(self):
        p = self.dry("--ios-udid", "I", "--android-serial", "S", "--extra-serials", "T", "U",
                     "--only", "ios-v2-room", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("--extra-serials", p.stderr)

    def test_room_take_is_ios_only_with_a_fix(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-v2-room").stdout
        self.assertInOrder(out, "simctl privacy UDID grant location com.tacticalmaps.app",
                           "simctl location UDID set ", "simctl io UDID recordVideo",
                           "TEST_RUNNER_FILM_ROOM_FILE=", "/testFilmV2Room")
        self.assertNotIn("adb", out)

    def test_room_takes_never_touch_a_pasteboard(self):
        # with Simulator's pasteboard sync on, the sim pasteboard is the Mac's (and Universal Clipboard's)
        for rec in ("ios-v2-room", "ios-room-arrivals"):
            args = ("--android-serial", "emulator-5560", "--extra-serials", "emulator-5562", "emulator-5564") \
                if rec == "ios-room-arrivals" else ()
            out = self.dry("--ios-udid", "UDID", *args, "--only", rec).stdout
            self.assertNotIn("pbcopy", out)
            self.assertNotIn("pbpaste", out)

    def test_ios_takes_get_a_cfr_copy_and_a_log_check(self):
        raw = self.d / "raw"
        out = self.dry("--ios-udid", "UDID", "--only", "ios-v2-room").stdout
        self.assertInOrder(out, "/testFilmV2Room", "SIGINT the recorder",
                           f"+ ffprobe -v error -select_streams v -show_entries packet=pts_time,dts_time -of csv=p=0 "
                           f"{raw}/ios-v2-room.mp4",
                           f"+ mv {raw}/ios-v2-room.mp4 {raw}/ios-v2-room.orig.mp4",
                           f"+ ffmpeg -v error -y -fflags +igndts -i {raw}/ios-v2-room.orig.mp4 -vf fps=30",
                           f"{raw}/ios-v2-room.rec.json",
                           "scrub the room code out of the take's logs")

    def test_normalise_existing_takes_offline(self):
        raw = self.d / "raw"
        out = self.dry("--normalise-ios", "ios-v2-team", "ios-v2-rings").stdout
        self.assertInOrder(out, f"+ mv {raw}/ios-v2-team.mp4 {raw}/ios-v2-team.orig.mp4",
                           f"-i {raw}/ios-v2-team.orig.mp4", f"+ mv {raw}/ios-v2-rings.mp4")
        self.assertNotIn("xcodebuild", out)
        self.assertNotIn("simctl", out)


class TeamV2Tests(unittest.TestCase):
    """Task 6: the room take, then a four member team (two recorded phones, CHARLIE and DELTA unrecorded)."""

    def setUp(self):
        self.shots = json.loads((HERE / "shots.json").read_text())

    def test_runner_gives_up_on_a_hung_unchecked_command(self):
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            self.assertIsNone(Runner(False).run(["sleep", "5"], check=False, timeout=0.2))
        self.assertIn("gave up after 0.2 s: sleep 5", err.getvalue())
        with self.assertRaises(subprocess.TimeoutExpired):
            Runner(False).run(["sleep", "5"], timeout=0.2)

    def test_no_pasteboard_anywhere(self):
        for path in (HERE / "record.py", HERE.parents[1] / "ios/TacticalMapsUITests/FilmCaptureTests.swift"):
            src = path.read_text()
            for word in ("pbcopy", "pasteCode", "Allow Paste", "input_text"):
                self.assertNotIn(word, src, f"{path.name} still has {word}")

    def write_logs(self, raw, logs):
        for name, text in logs.items():
            (raw / name).write_text(text)

    def check(self, logs, expected):
        with tempfile.TemporaryDirectory() as d:
            raw = Path(d)
            self.write_logs(raw, logs)
            err = io.StringIO()
            with contextlib.redirect_stderr(err), contextlib.redirect_stdout(io.StringIO()):
                failed = record.check_take_logs(Runner(False), raw, ["3:ABCDEFGHJKMNPQRS"], expected)
            texts = {p.name: p.read_text() for p in raw.glob("*.log")}
        return failed, texts, err.getvalue()

    def test_expected_scrub_of_the_xcodebuild_log_passes(self):
        # typeText logs the code once in the room take's xcodebuild log: scrubbed, and the take is fine
        failed, texts, err = self.check({"ios-v2-room.xcodebuild.log": "Type '3:ABCDEFGHJKMNPQRS\\n' into",
                                         "android-v2-team.instrument.log": "OK (1 test)"},
                                        {"ios-v2-room.xcodebuild.log"})
        self.assertEqual(failed, [])
        self.assertNotIn("ABCDEFGHJKMNPQRS", texts["ios-v2-room.xcodebuild.log"])
        self.assertIn("<room code>", texts["ios-v2-room.xcodebuild.log"])
        self.assertNotIn("ABCDEFGHJKMNPQRS", err)

    def test_code_in_an_unexpected_log_fails(self):
        failed, texts, err = self.check({"ios-v2-room.xcodebuild.log": "Type '3:ABCDEFGHJKMNPQRS'",
                                         "android-v2-team.instrument.log": "teamCode 3:ABCDEFGHJKMNPQRS"},
                                        {"ios-v2-room.xcodebuild.log"})
        self.assertEqual(failed, ["android-v2-team.instrument.log (room code)"])
        self.assertNotIn("ABCDEFGHJKMNPQRS", "".join(texts.values()))  # scrubbed all the same
        self.assertNotIn("ABCDEFGHJKMNPQRS", err)
        self.assertIn("android-v2-team.instrument.log", err)

    def test_code_left_after_scrubbing_fails(self):
        # a log that can't be scrubbed (written to again, say) still counts
        with mock.patch.object(record, "scrub_logs", return_value=[]):
            failed, _, _ = self.check({"ios-v2-room.xcodebuild.log": "Type '3:ABCDEFGHJKMNPQRS'"},
                                      {"ios-v2-room.xcodebuild.log"})
        self.assertEqual(failed, ["ios-v2-room.xcodebuild.log (room code still there)"])

    def test_room_takes_expect_their_xcodebuild_log(self):
        self.assertEqual(record.expected_code_logs([("ios-v2-room", True), ("ios-v2-heatmap", True)]),
                         {"ios-v2-room.xcodebuild.log"})
        self.assertEqual(record.expected_code_logs([("android-v2-team", True), ("ios-v2-team", True)]),
                         {"ios-v2-team.xcodebuild.log"})
        self.assertIn("ios-room-arrivals.xcodebuild.log", record.expected_code_logs([("ios-room-arrivals", True)]))

    def test_scrub_room_codes(self):
        text = "Find the 3:ABCDEFGHJKMNPQRS Button\nType '3:ZZZZZZZZZZZZZZZZ\\n'\nnothing here 3:abc\n"
        clean, n = record.scrub_room_codes(text, ["3:ABCDEFGHJKMNPQRS"])
        self.assertEqual(n, 2)  # the given code, and anything else shaped like one
        self.assertNotIn("ABCDEFGHJKMNPQRS", clean)
        self.assertNotIn("ZZZZZZZZZZZZZZZZ", clean)
        self.assertIn("3:abc", clean)
        self.assertEqual(record.scrub_room_codes("clean", ["3:ABCDEFGHJKMNPQRS"]), ("clean", 0))

    def test_dts_lag_from_ffprobe_packets(self):
        # simctl's dts trail its pts by seconds: a player that times frames by dts shows every event that
        # much early (the 2026-11-29 ios-v2-team: 4.1 s)
        packets = "0.000000,-4.096667\n22.363333,18.230000\n22.333333,18.236667\nN/A,N/A\n167.485000,163.388333\n"
        self.assertAlmostEqual(record.dts_lag(packets), 4.1, places=1)
        self.assertEqual(record.dts_lag(""), 0.0)

    def test_ios_normalise_cmd_reads_pts_and_writes_cfr(self):
        cmd = record.ios_normalise_cmd("/r/a.orig.mp4", "/r/a.mp4")
        self.assertEqual(cmd[:7], ["ffmpeg", "-v", "error", "-y", "-fflags", "+igndts", "-i"])
        self.assertEqual(cmd[7], "/r/a.orig.mp4")
        self.assertIn("fps=30", cmd)
        self.assertEqual(cmd[-1], "/r/a.mp4")

    def test_harness_never_puts_the_code_in_a_query(self):
        # typeText(code) is the one expected log line (record.py scrubs it); queries must not carry it
        swift = (HERE.parents[1] / "ios/TacticalMapsUITests/FilmCaptureTests.swift").read_text()
        self.assertNotRegex(swift, r'(CONTAINS|BEGINSWITH|ENDSWITH|==|LIKE|MATCHES)[^"]*%@", code')
        self.assertIn('"label BEGINSWITH %@", "Unit room code"', swift)
        kotlin = (HERE.parents[1] / "android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt").read_text()
        # both team tests flag the opening join, where the code is on screen
        ios_team = swift.split("func testFilmV2TeamIOS()")[1].split("\n    func ")[0]
        self.assertLess(ios_team.index('mark("code-shown")'), ios_team.index("try openRoom()"))
        android_team = kotlin.split("fun filmTeamV2Android()")[1].split("\n    fun ")[0]
        self.assertLess(android_team.index('mark("code-shown")'), android_team.index("joinRoom(code)"))

    @unittest.skipUnless((record.FILM / "raw").is_dir(), "no local takes")
    def test_take_logs_hold_no_room_code(self):
        # run after any take: no log in the ignored capture folder may carry a join code
        room = record.FILM / "room.private"
        codes = [room.read_text().strip()] if room.exists() else []
        leaks = [str(p) for p in record.FILM.glob("raw*/*.log")
                 if record.scrub_room_codes(p.read_text(errors="replace"), codes)[1]]
        self.assertEqual(leaks, [], "room code in take logs (python3 scripts/film_capture/record.py --scrub-logs)")

    def test_android_geo_cmd_puts_longitude_first(self):
        # adb's geo fix is <longitude> <latitude>, the other way round from shots.json
        self.assertEqual(record.android_geo_cmd("emulator-5562", 37.7775, -122.442),
                         ["adb", "-s", "emulator-5562", "emu", "geo", "fix", "-122.442", "37.7775"])

    def test_team_pair_runs_android_first(self):
        self.assertIn(("android-v2-team", "ios-v2-team"), record.TOGETHER)
        self.assertEqual(plan_groups(["ios-v2-room", "ios-v2-team", "android-v2-team"], android=True),
                         [[("ios-v2-room", True)], [("android-v2-team", True), ("ios-v2-team", True)]])

    def test_room_and_team_takes_use_the_room(self):
        for rec in ("ios-v2-room", "ios-v2-team", "android-v2-team"):
            self.assertIn(rec, record.ROOM_TAKES)
        self.assertEqual(android_args("android-v2-team", "3:X")["teamCode"], "3:X")

    def test_walk_fixes_step_along_the_route(self):
        fixes = record.walk_fixes([[37.0, -122.0], [37.0, -122.01], [37.01, -122.01]], 5)
        self.assertEqual(fixes[0], (37.0, -122.0))
        self.assertEqual(fixes[-1], (37.01, -122.01))
        self.assertEqual(len(fixes), 9)  # 4 steps a leg, the corner only once
        self.assertEqual(fixes[4], (37.0, -122.01))
        self.assertAlmostEqual(fixes[2][1], -122.005)
        with self.assertRaises(ValueError):
            record.walk_fixes([[37.0, -122.0]], 5)

    def test_shots_place_four_members_near_the_camera(self):
        recs = self.shots["recordings"]
        self.assertEqual((recs["ios-v2-room"]["device"], recs["ios-v2-room"]["test"]), ("ios", "testFilmV2Room"))
        self.assertEqual((recs["ios-v2-team"]["device"], recs["ios-v2-team"]["test"]), ("ios", "testFilmV2TeamIOS"))
        self.assertEqual((recs["android-v2-team"]["device"], recs["android-v2-team"]["test"]),
                         ("android", "filmTeamV2Android"))
        for rec in ("ios-v2-room", "ios-v2-team", "android-v2-team"):
            self.assertEqual(len(recs[rec]["location"]), 2, rec)
        route = recs["ios-v2-team"]["route"]
        self.assertEqual(route["points"][0], recs["ios-v2-team"]["location"])
        companions = recs["android-v2-team"]["companions"]
        self.assertEqual([c["callsign"] for c in companions], ["CHARLIE", "DELTA"])
        self.assertEqual(sum("walk" in c for c in companions), 1)  # one of them walks
        spots = [recs["ios-v2-team"]["location"], recs["android-v2-team"]["location"]]
        spots += [c["location"] for c in companions]
        for lat, lon in spots:  # a few hundred metres from the team camera, so all four are in frame
            self.assertLess(abs(lat - 37.774), 0.006)
            self.assertLess(abs(lon + 122.445), 0.006)
        self.assertEqual(len({tuple(s) for s in spots}), 4)

    def test_harness_marks_the_team_moments(self):
        root = HERE.parents[1]
        swift = (root / "ios/TacticalMapsUITests/FilmCaptureTests.swift").read_text()
        kotlin = (root / "android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt").read_text()
        room = swift.split("func testFilmV2Room()")[1].split("\n    func ")[0]
        self.assertIn('"code-hidden"', room)
        team = swift.split("func testFilmV2TeamIOS()")[1].split("\n    func ")[0]
        for name in ("peer-visible", "team-visible", "symbol-sent", "symbol-arrived", "e2e-visible"):
            self.assertIn(f'"{name}"', team)
        android = kotlin.split("fun filmTeamV2Android()")[1].split("\n    fun ")[0]
        for name in ("peer-visible", "team-visible", "symbol-arrived", "symbol-sent"):
            self.assertIn(f'"{name}"', android)
        self.assertIn('L10n.text("Satellite (Esri)")', android)
        self.assertIn("Mission payload content is end-to-end encrypted.", swift)

    def test_team_cameras_and_spots_agree(self):
        # the iPhone finds BRAVO's symbol at bravoSpot from BRAVO's marker at bravoFix, so those have to be
        # the Android camera's centre and the Android emulator's geo fix
        root = HERE.parents[1]
        swift = (root / "ios/TacticalMapsUITests/FilmCaptureTests.swift").read_text()
        kotlin = (root / "android/app/src/androidTest/java/com/tacmap/film/FilmCaptureTest.kt").read_text()
        ios_cam = re.search(r'teamV2Camera = "([^"]+)"', swift).group(1).split(",")
        android_cam = re.search(r'TEAM_V2_CAMERA = "([^"]+)"', kotlin).group(1).split(",")
        spot = re.search(r"bravoSpot = \(lat: ([-\d.]+), lon: ([-\d.]+)\)", swift).groups()
        fix = re.search(r"bravoFix = \(lat: ([-\d.]+), lon: ([-\d.]+)\)", swift).groups()
        zoom = re.search(r"teamV2Zoom = ([\d.]+)", swift).group(1)
        self.assertEqual([float(v) for v in android_cam[:2]], [float(v) for v in spot])
        self.assertEqual(float(android_cam[2]), float(ios_cam[2]))
        self.assertEqual(float(ios_cam[2]), float(zoom))
        self.assertEqual([float(v) for v in fix], self.shots["recordings"]["android-v2-team"]["location"])
        # the Android test stops itself before its longer recorder does
        limit_ms = int(re.search(r"TEAM_V2_LIMIT_MS = ([\d_]+)L", kotlin).group(1).replace("_", ""))
        self.assertLess(limit_ms, self.shots["recordings"]["android-v2-team"]["screenrecordLimit"] * 1000)


@unittest.skipUnless(PdfReader, "pypdf not installed")
class StripGeorefTests(unittest.TestCase):
    def test_strip_removes_viewports(self):
        src = HERE.parents[1] / "testdata/geopdf/tacmap_grid_sf_iso.pdf"
        with tempfile.TemporaryDirectory() as d:
            dst = Path(d) / "plain.pdf"
            strip(src, dst)
            before, after = PdfReader(str(src)), PdfReader(str(dst))
            self.assertTrue(any("/VP" in p for p in before.pages))
            self.assertEqual(len(after.pages), len(before.pages))
            for page in after.pages:
                for key in ("/VP", "/LGIDict", "/Measure"):
                    self.assertNotIn(key, page)

    def test_strip_removes_lgidict(self):
        src = HERE.parents[1] / "testdata/geopdf/tacmap_grid_sf_lgictm.pdf"
        with tempfile.TemporaryDirectory() as d:
            dst = Path(d) / "plain.pdf"
            strip(src, dst)
            after = PdfReader(str(dst))
            self.assertTrue(all("/LGIDict" not in p for p in after.pages))
            self.assertNotIn("/LGIDict", after.trailer["/Root"])
            self.assertEqual(len(after.pages), len(PdfReader(str(src)).pages))

    def test_strip_removes_catalog_viewports(self):
        src = HERE.parents[1] / "testdata/geopdf/tacmap_budget_catalog_vp_runs_out.pdf"
        self.assertIn("/VP", PdfReader(str(src)).trailer["/Root"])
        with tempfile.TemporaryDirectory() as d:
            dst = Path(d) / "plain.pdf"
            strip(src, dst)
            after = PdfReader(str(dst))
            self.assertNotIn("/VP", after.trailer["/Root"])
            self.assertNotIn("/LGIDict", after.trailer["/Root"])
            for page in after.pages:
                for key in ("/VP", "/LGIDict", "/Measure"):
                    self.assertNotIn(key, page)
            self.assertEqual(len(after.pages), len(PdfReader(str(src)).pages))

    def test_cli(self):
        src = HERE.parents[1] / "testdata/geopdf/tacmap_grid_sf_iso.pdf"
        with tempfile.TemporaryDirectory() as d:
            dst = Path(d) / "out" / "plain.pdf"
            subprocess.run([sys.executable, str(HERE / "strip_georef.py"), str(src), str(dst)], check=True)
            self.assertTrue(all("/VP" not in p for p in PdfReader(str(dst)).pages))


if __name__ == "__main__":
    unittest.main()
