"""Run from the repo root:

    python3 -m unittest discover -s scripts/film_capture -p 'test_*.py'
"""
import argparse
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from trim import (aligned_segments, check_bounds, clip_taps, cut_times, ffmpeg_filter,  # noqa: E402
                  output_duration, to_output_time, validate_shots)
from record import (adb_instrument_cmd, android_backup_cmd, android_install_cmds,  # noqa: E402
                    android_record_cmd, android_restore_cmds, backup, clock_delta, convert_taps,
                    instrument_passed, ios_backup_cmd, ios_backup_valid, ios_extra_env, ios_fresh_install_cmds,
                    ios_record_cmd, ios_restore_cmds, ios_status_bar_cmd, masked, new_room_code,
                    paper_points_env, parse_device_time, plan_groups, recording_started, restore,
                    tar_entries, xcodebuild_build_cmd, xcodebuild_cmd, Runner)
try:
    from pypdf import PdfReader
    from strip_georef import strip
except ImportError:  # strip_georef needs pypdf; the other tests don't
    PdfReader = strip = None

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
            for cid in ("team-ios", "team-android"):
                pr = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of",
                                     "csv=p=0", str(out / f"{cid}.mp4")], capture_output=True, text=True, check=True)
                self.assertLess(abs(float(pr.stdout) - m["clips"][cid]["duration"]), 1 / 30)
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
                "-destination", "platform=iOS Simulator,id=UDID", "-derivedDataPath", "ios/build/simulator"]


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

    def test_android_record(self):
        self.assertEqual(android_record_cmd("emulator-5560", "/data/local/tmp/film-android-team.mp4"),
                         ["adb", "-s", "emulator-5560", "shell", "screenrecord", "--bit-rate", "12000000",
                          "/data/local/tmp/film-android-team.mp4"])

    def test_adb_instrument(self):
        self.assertEqual(
            adb_instrument_cmd("emulator-5560", "filmTeamAndroid",
                               {"teamCode": "3:ABCDEFGHJKMNPQRS", "filmOutput": "files/film-capture"}),
            ["adb", "-s", "emulator-5560", "shell", "am", "instrument", "-w",
             "-e", "class", "com.tacmap.film.FilmCaptureTest#filmTeamAndroid",
             "-e", "filmOutput", "files/film-capture", "-e", "teamCode", "3:ABCDEFGHJKMNPQRS",
             "com.tacmap.test/androidx.test.runner.AndroidJUnitRunner"])

    def test_adb_instrument_quotes_values_for_the_device_shell(self):
        self.assertIn("'a b'", adb_instrument_cmd("s", "t", {"k": "a b"}))

    def test_status_bar_overrides_time_and_battery_only(self):
        self.assertEqual(ios_status_bar_cmd("UDID"),
                         ["xcrun", "simctl", "status_bar", "UDID", "override", "--time", "9:41",
                          "--batteryState", "charged", "--batteryLevel", "100"])

    def test_ios_backup_restore_install(self):
        self.assertEqual(ios_backup_cmd("/c", "/b/ios-data"), ["rsync", "-a", "/c/", "/b/ios-data/"])
        self.assertEqual(ios_restore_cmds("UDID", "/c", "/b/ios-data"),
                         [["xcrun", "simctl", "terminate", "UDID", "com.tacticalmaps.app"],
                          ["rsync", "-a", "--delete", "--exclude=/.com.apple.mobile_container_manager.metadata.plist",
                           "/b/ios-data/", "/c/"]])
        self.assertEqual(ios_fresh_install_cmds("UDID"),
                         [["xcrun", "simctl", "uninstall", "UDID", "com.tacticalmaps.app"],
                          ["xcrun", "simctl", "install", "UDID",
                           "ios/build/simulator/Build/Products/Debug-iphonesimulator/TacticalMaps.app"]])

    def test_android_backup_restore_install(self):
        self.assertEqual(android_backup_cmd("S"),
                         ["adb", "-s", "S", "shell", "-T", "run-as", "com.tacmap", "sh", "-c",
                          "'tar -cf - $(ls -d files shared_prefs databases no_backup 2>/dev/null)'"])
        self.assertEqual(android_restore_cmds("S"),
                         [["adb", "-s", "S", "shell", "am", "force-stop", "com.tacmap"],
                          ["adb", "-s", "S", "shell", "-T", "run-as", "com.tacmap", "sh", "-c",
                           "'rm -rf files shared_prefs databases no_backup'"],
                          ["adb", "-s", "S", "shell", "-T", "run-as", "com.tacmap", "tar", "-xf", "-"]])
        apk = "android/app/build/outputs/apk/debug/app-debug.apk"
        test_apk = "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
        self.assertEqual(android_install_cmds("S", fresh=False),
                         [["adb", "-s", "S", "install", "-r", apk], ["adb", "-s", "S", "install", "-r", test_apk]])
        self.assertEqual(android_install_cmds("S", fresh=True)[0], ["adb", "-s", "S", "uninstall", "com.tacmap"])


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

    def test_committed_placeholders_are_refused(self):
        shots = json.loads((HERE / "shots.json").read_text())
        with self.assertRaises(ValueError):
            paper_points_env(shots["fixtures"]["paperPoints"])

    def test_ios_env_paper_only_gets_points(self):
        shots = {"fixtures": {"paperPoints": POINTS}}
        night = ios_extra_env("ios-night", shots, Path("/fx"), Path("/fc/room.private"))
        self.assertEqual(night, {"FILM_GEOPDF": "/fx/USGS_SF_North.pdf",
                                 "FILM_PAPER_PDF": "/fx/USGS_SF_North_paper.pdf",
                                 "FILM_ROOM_FILE": "/fc/room.private"})
        paper = ios_extra_env("ios-paper", shots, Path("/fx"), Path("/fc/room.private"))
        self.assertEqual(paper["FILM_PAPER_POINTS"], paper_points_env(POINTS))

    def test_groups(self):
        self.assertEqual(plan_groups(["ios-night", "android-team", "ios-team", "ios-account"], android=True),
                         [[("ios-night", True)], [("ios-team", True), ("android-team", True)],
                          [("ios-account", True), ("android-team", False)]])
        self.assertEqual(plan_groups(["ios-team", "ios-account"], android=False),
                         [[("ios-team", True)], [("ios-account", True)]])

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


def tar_bytes(names=("files/library.json",)):
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w") as t:
        for name in names:
            info = tarfile.TarInfo(name)
            info.size = 2
            t.addfile(info, io.BytesIO(b"{}"))
    return buf.getvalue()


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


class BackupValidationTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def args(self, ios=None, android=None):
        return argparse.Namespace(ios_udid=ios, android_serial=android, backup_dir=self.d / "backup")

    def test_ios_valid(self):
        self.assertFalse(ios_backup_valid(self.d / "missing"))
        (self.d / "empty").mkdir()
        self.assertFalse(ios_backup_valid(self.d / "empty"))
        (self.d / "empty/Library").mkdir()
        self.assertTrue(ios_backup_valid(self.d / "empty"))

    def test_tar_entries(self):
        good, text, empty = self.d / "good.tar", self.d / "text.tar", self.d / "empty.tar"
        good.write_bytes(tar_bytes())
        text.write_bytes(b"run-as: package not debuggable: com.tacmap\n")
        empty.write_bytes(tar_bytes(names=()))
        self.assertEqual(tar_entries(good), ["files/library.json"])
        self.assertEqual(tar_entries(text), [])
        self.assertEqual(tar_entries(empty), [])
        self.assertEqual(tar_entries(self.d / "missing.tar"), [])

    def android_effect(self, data, code=0):
        def effect(cmd, out):
            if out:
                Path(out).write_bytes(data)
            return code
        return effect

    def test_android_backup_renamed_only_when_valid(self):
        runner = FakeRunner(self.android_effect(tar_bytes()))
        backup(runner, self.args(android="S"))
        self.assertEqual(runner.cmds, [android_backup_cmd("S")])
        self.assertEqual(tar_entries(self.d / "backup/android-data.tar"), ["files/library.json"])
        self.assertFalse((self.d / "backup/android-data.tar.partial").exists())

    def test_android_backup_with_error_text_or_failure_is_not_kept(self):
        for data, code in ((b"run-as: package not debuggable\n", 0), (tar_bytes(), 1), (b"", 0)):
            runner = FakeRunner(self.android_effect(data, code))
            with self.assertRaises(SystemExit) as e:
                backup(runner, self.args(android="S"))
            self.assertIn("Android backup failed", str(e.exception.code))
            self.assertFalse((self.d / "backup/android-data.tar").exists())

    def test_ios_backup_renamed_only_when_rsync_succeeds(self):
        def rsync(code, copy=True):
            def effect(cmd, out):
                if copy:
                    Path(cmd[-1], "Library").mkdir(parents=True)
                return code
            return effect
        with self.assertRaises(SystemExit):
            backup(FakeRunner(rsync(23)), self.args(ios="UDID"))
        self.assertFalse((self.d / "backup/ios-data").exists())
        with self.assertRaises(SystemExit):
            backup(FakeRunner(rsync(0, copy=False)), self.args(ios="UDID"))
        self.assertFalse((self.d / "backup/ios-data").exists())
        runner = FakeRunner(rsync(0))
        backup(runner, self.args(ios="UDID"))
        self.assertEqual(runner.cmds[-1], ios_backup_cmd("/container", self.d / "backup/ios-data.partial"))
        self.assertTrue(ios_backup_valid(self.d / "backup/ios-data"))
        self.assertFalse((self.d / "backup/ios-data.partial").exists())

    def test_restore_refuses_invalid_backup_before_wiping(self):
        (self.d / "backup").mkdir()
        (self.d / "backup/android-data.tar").write_bytes(b"error: closed\n")
        runner = FakeRunner()
        with self.assertRaises(SystemExit):
            restore(runner, self.args(android="S"))
        self.assertEqual(runner.cmds, [])
        self.assertTrue((self.d / "backup/android-data.tar").exists())

    def test_restore_checks_both_backups_before_touching_either(self):
        (self.d / "backup/ios-data/Library").mkdir(parents=True)
        (self.d / "backup/android-data.tar").write_bytes(b"")
        runner = FakeRunner()
        with self.assertRaises(SystemExit):
            restore(runner, self.args(ios="UDID", android="S"))
        self.assertEqual(runner.cmds, [])

    def test_restore_valid_android_backup(self):
        (self.d / "backup").mkdir()
        (self.d / "backup/android-data.tar").write_bytes(tar_bytes())
        runner = FakeRunner()
        restore(runner, self.args(android="S"))
        self.assertEqual(runner.cmds, android_restore_cmds("S"))
        self.assertFalse((self.d / "backup/android-data.tar").exists())
        self.assertEqual(len(list((self.d / "backup").glob("android-data.tar.restored-*"))), 1)


class DryRunTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = Path(self.tmp.name)
        shots = json.loads((HERE / "shots.json").read_text())
        shots["fixtures"]["paperPoints"] = POINTS
        (self.d / "shots.json").write_text(json.dumps(shots))

    def tearDown(self):
        self.tmp.cleanup()

    def dry(self, *args, check=True):
        p = subprocess.run([sys.executable, str(HERE / "record.py"), "--dry-run", "--raw", str(self.d / "raw"),
                            "--fixtures", str(self.d / "fx"), "--room", str(self.d / "room.private"),
                            "--backup-dir", str(self.d / "backup"), "--shots", str(self.d / "shots.json"), *args],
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

    def test_paper_passes_points(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-paper").stdout
        self.assertIn("'TEST_RUNNER_FILM_PAPER_POINTS=676.742,487.37,10SEG 48000 80000;", out)

    def test_paper_refused_without_points(self):
        p = subprocess.run([sys.executable, str(HERE / "record.py"), "--dry-run", "--ios-udid", "UDID",
                            "--only", "ios-paper"], capture_output=True, text=True)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("paperPoints", p.stderr)

    def test_fresh_install_backs_up_first(self):
        out = self.dry("--ios-udid", "UDID", "--only", "ios-night", "--fresh-install").stdout
        self.assertInOrder(out, "+ xcodebuild build-for-testing",
                           "+ xcrun simctl get_app_container UDID com.tacticalmaps.app data",
                           f"+ rsync -a '<data container>/' {self.d}/backup/ios-data.partial/",
                           "then rename it to ios-data",
                           "+ xcrun simctl uninstall UDID com.tacticalmaps.app",
                           "+ xcrun simctl install UDID", "recordVideo")

    def test_existing_backup_is_kept(self):
        (self.d / "backup/ios-data").mkdir(parents=True)
        (self.d / "backup/ios-data/Library").mkdir()
        out = self.dry("--ios-udid", "UDID", "--only", "ios-night", "--fresh-install").stdout
        self.assertNotIn("rsync", out)
        self.assertIn("kept", out)
        self.assertIn("+ xcrun simctl uninstall UDID com.tacticalmaps.app", out)

    def test_android_fresh_install_needs_consent(self):
        p = self.dry("--ios-udid", "UDID", "--android-serial", "S", "--fresh-install", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("Keystore", p.stderr)
        self.assertEqual(p.stdout, "")

    def test_restore(self):
        (self.d / "backup/ios-data/Library").mkdir(parents=True)
        out = self.dry("--ios-udid", "UDID", "--restore").stdout
        self.assertInOrder(out, "+ xcrun simctl get_app_container UDID com.tacticalmaps.app data",
                           "+ xcrun simctl terminate UDID com.tacticalmaps.app",
                           "+ rsync -a --delete --exclude=/.com.apple.mobile_container_manager.metadata.plist "
                           f"{self.d}/backup/ios-data/ '<data container>/'",
                           "restored-")
        self.assertNotIn("recordVideo", out)

    def test_android_restore_validates_then_wipes(self):
        (self.d / "backup").mkdir()
        (self.d / "backup/android-data.tar").write_bytes(tar_bytes())
        out = self.dry("--android-serial", "S", "--restore").stdout
        self.assertInOrder(out, "+ adb -s S shell am force-stop com.tacmap",
                           "+ adb -s S shell -T run-as com.tacmap sh -c ",
                           f"+ adb -s S shell -T run-as com.tacmap tar -xf - < {self.d}/backup/android-data.tar")

    def test_invalid_backups_refused_before_any_wipe(self):
        (self.d / "backup/ios-data").mkdir(parents=True)  # empty
        (self.d / "backup/android-data.tar").write_bytes(b"run-as: package not debuggable: com.tacmap\n")
        for args in (["--ios-udid", "UDID"], ["--android-serial", "S"]):
            p = self.dry(*args, "--restore", check=False)
            self.assertNotEqual(p.returncode, 0)
            self.assertIn("not valid", p.stderr)
            for touched in ("force-stop", "rm -rf", "tar -xf", "terminate", "rsync"):
                self.assertNotIn(touched, p.stdout)

    def test_backup_goes_to_partial_then_renames(self):
        out = self.dry("--ios-udid", "UDID", "--android-serial", "S", "--backup").stdout
        self.assertInOrder(out, f"+ rsync -a '<data container>/' {self.d}/backup/ios-data.partial/",
                           "check rsync exited 0", "then rename it to ios-data",
                           "+ adb -s S shell -T run-as com.tacmap sh -c ",
                           f"> {self.d}/backup/android-data.tar.partial",
                           "check adb exited 0 and the tar lists at least one entry",
                           "then rename it to android-data.tar")

    def test_existing_invalid_backup_is_reported_not_kept(self):
        (self.d / "backup").mkdir()
        (self.d / "backup/android-data.tar").write_bytes(b"")
        p = self.dry("--android-serial", "S", "--backup", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("not a tar with any entries", p.stderr)
        self.assertNotIn("kept", p.stdout)

    def test_team_pair_and_account_companion(self):
        out = self.dry("--ios-udid", "UDID", "--android-serial", "S",
                       "--only", "ios-team", "android-team", "ios-account").stdout
        team, account = out.split("# ios-account\n")
        self.assertIn("recordVideo", team)
        self.assertIn("screenrecord", team)
        self.assertIn("+ adb -s S shell date +%s%N", team)
        self.assertIn("teamCode '<room code>'", team)
        self.assertIn("recordVideo", account)
        self.assertNotIn("screenrecord", account)
        self.assertIn("am instrument", account)
        self.assertInOrder(out, "./gradlew :app:assembleDebug", "+ adb -s S install -r")

    def test_unknown_recording(self):
        p = self.dry("--ios-udid", "UDID", "--only", "ios-nope", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("ios-nope", p.stderr)

    def test_android_recording_needs_serial(self):
        p = self.dry("--ios-udid", "UDID", "--only", "android-team", check=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("--android-serial", p.stderr)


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
