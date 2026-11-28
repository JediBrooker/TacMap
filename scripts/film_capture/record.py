#!/usr/bin/env python3
"""Record the website film's raw takes on the owner's Mac (runbook: README.md).

    python3 scripts/film_capture/record.py --ios-udid <UDID> --android-serial emulator-5560
    python3 scripts/film_capture/record.py --ios-udid <UDID> --only ios-night ios-paper
    python3 scripts/film_capture/record.py --ios-udid <UDID> --only ios-night --dry-run

Per take: start the screen recorder, run the harness test, stop the recorder
with SIGINT, then write <raw>/<rec>.mp4, <rec>.rec.json and <rec>.taps.json in
the shape trim.py reads. ios-team and android-team are recorded together, the
Android take started first; for ios-account the Android team test runs
unrecorded so the room has a member. During android-signal the emulator goes
into airplane mode at airplaneAt s after startWall, and comes out of it after
the take. startWall is host time: iOS when simctl says recording started,
Android when screenrecord is launched. Android taps are moved from the device
clock to the host clock with the delta measured by `adb shell date +%s%N`.

iOS takes run only on a dedicated simulator named "TacMap Film" (create it once with
--setup-film-simulator --device-type <id> --runtime <id>). Every session shuts it down,
erases it, boots it and installs the app, so the app gets a genuine new free trial and
no other simulator is ever touched; --ios-udid must resolve to that name or the run
refuses. Its status bar override (time and battery) is unchanged.

Android takes run a separate debug build, com.tacmap.film (-PtacmapFilmCapture),
so the owner's com.tacmap is never installed over, uninstalled or run.
--backup, --fresh-install and --restore look after the existing app data.
--dry-run prints the command sequence and touches nothing.
"""
import argparse
from datetime import datetime
import json
import queue
import re
import secrets
import shlex
import shutil
import signal
import subprocess
import sys
import tarfile
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE))
from trim import _num, _probe_size  # noqa: E402

FILM = ROOT / "ios/build/film-captures"
IOS_BUNDLE = "com.tacticalmaps.app"
IOS_APP_TARGET = "TacticalMaps"  # app path comes from -showBuildSettings (default DerivedData)
# names the container it sits in: restoring the old one over a fresh install would point at the old UUID
IOS_CONTAINER_METADATA = ".com.apple.mobile_container_manager.metadata.plist"
FILM_SIM_NAME = "TacMap Film"  # the only simulator takes run on; it is erased every session
ANDROID_PACKAGE = "com.tacmap"  # the owner's app: only --backup and --restore touch it
# The takes' app: android/app/build.gradle.kts gives the debug build this id when built with the property.
# Uninstalling it (and its Keystore key) leaves com.tacmap's data alone.
ANDROID_FILM_PACKAGE = "com.tacmap.film"
ANDROID_FILM_PROPERTY = "-PtacmapFilmCapture=true"
ANDROID_TEST_CLASS = "com.tacmap.film.FilmCaptureTest"
ANDROID_RUNNER = f"{ANDROID_FILM_PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"
ANDROID_APK = "android/app/build/outputs/apk/debug/app-debug.apk"
ANDROID_TEST_APK = "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
ANDROID_DATA = "files shared_prefs databases no_backup"
ANDROID_TAPS_DIR = "files/film-capture"
ANDROID_FIXTURES_DIR = "files/film-fixtures"
SCREENRECORD_LIMIT = 180  # seconds; the most older Android versions accept. FilmCaptureTest keeps takes shorter.
RELAY_PORT = 8794  # the pinned local relay (README.md, Relay and room)
GEOPDF = "USGS_SF_North.pdf"
PAPER_PDF = "USGS_SF_North_paper.pdf"
# Android first, with a head start (it imports the GeoPDF and joins): its test is then waiting in the room
# before the iPhone places the symbol, about 45-55 s after the iOS test starts.
TOGETHER = [("android-team", "ios-team")]
HEAD_START = 20  # seconds
COMPANION = {"ios-account": "android-team"}  # unrecorded second member, so the room lists someone
ROOM_TAKES = {"ios-team", "ios-account", "android-team"}
AIRPLANE_TAKES = {"android-signal"}
# iOS takes that import the GeoPDF fixture (FilmCaptureTests calls geoPDF()); every Android take does too
IOS_GEOPDF_TAKES = {"ios-offline", "ios-symbols", "ios-rescue", "ios-night", "ios-team"}
ROOM_ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ"  # SyncCrypto.generateJoinCode
ROOM_PLACEHOLDER = "<room code>"
STARTED = re.compile(r"recording started", re.I)


# ---- command builders --------------------------------------------------------

def ios_record_cmd(udid, path):
    return ["xcrun", "simctl", "io", udid, "recordVideo", "--codec=h264", "--force", str(path)]


def _xcode_common(udid):
    return ["-project", "ios/TacticalMaps.xcodeproj", "-scheme", "TacticalMaps", "-configuration", "Debug",
            "-destination", f"platform=iOS Simulator,id={udid}"]  # Xcode's default DerivedData, not the repo


def xcodebuild_build_cmd(udid):
    return ["xcodebuild", "build-for-testing"] + _xcode_common(udid)


def xcodebuild_cmd(test, udid, film_output, recording, extra_env):
    env = [f"TEST_RUNNER_FILM_OUTPUT={film_output}", f"TEST_RUNNER_FILM_RECORDING={recording}"]
    env += [f"TEST_RUNNER_{k}={extra_env[k]}" for k in sorted(extra_env)]
    return (["env"] + env + ["xcodebuild", "test-without-building"] + _xcode_common(udid)
            + ["-parallel-testing-enabled", "NO", f"-only-testing:TacticalMapsUITests/FilmCaptureTests/{test}"])


def ios_status_bar_cmd(udid):
    return ["xcrun", "simctl", "status_bar", udid, "override", "--time", "9:41",
            "--batteryState", "charged", "--batteryLevel", "100"]


def ios_status_bar_clear_cmd(udid):
    return ["xcrun", "simctl", "status_bar", udid, "clear"]


def film_simulator_cmds(device_type, runtime):
    return [["xcrun", "simctl", "create", FILM_SIM_NAME, device_type, runtime]]


def film_prepare_cmds(udid):
    """Shut down, erase, boot: every session starts from a fresh device. Only ever for the film simulator."""
    return [["xcrun", "simctl", "shutdown", udid], ["xcrun", "simctl", "erase", udid],
            ["xcrun", "simctl", "boot", udid], ["xcrun", "simctl", "bootstatus", udid, "-b"]]


def ios_build_settings_cmd(udid):
    return ["xcodebuild", "-showBuildSettings", "-json"] + _xcode_common(udid)


def app_path_from_build_settings(text):
    """The built app in `xcodebuild -showBuildSettings -json` output: TARGET_BUILD_DIR/FULL_PRODUCT_NAME
    of the app target. Raises ValueError if it isn't there."""
    for entry in json.loads(text):
        bs = entry.get("buildSettings", {})
        if entry.get("target") == IOS_APP_TARGET and bs.get("WRAPPER_EXTENSION") == "app":
            return f"{bs['TARGET_BUILD_DIR']}/{bs['FULL_PRODUCT_NAME']}"
    raise ValueError(f"no {IOS_APP_TARGET} app in xcodebuild -showBuildSettings output")


def ios_install_cmd(udid, app):
    return ["xcrun", "simctl", "install", udid, app]


def _sim_entries(devices_json):
    for devs in (devices_json.get("devices") or {}).values():
        for d in devs:
            yield d


def find_film_simulator(devices_json):
    """UDID of the simulator named exactly "TacMap Film" in `simctl list devices --json`, else None."""
    for d in _sim_entries(devices_json):
        if d.get("name") == FILM_SIM_NAME and d.get("isAvailable", True):
            return d.get("udid")
    return None


def simulator_name(devices_json, udid):
    for d in _sim_entries(devices_json):
        if d.get("udid") == udid:
            return d.get("name")
    return None


def ios_container_cmd(udid):
    return ["xcrun", "simctl", "get_app_container", udid, IOS_BUNDLE, "data"]


def ios_backup_cmd(container, dest):
    return ["rsync", "-a", f"{container}/", f"{dest}/"]


def ios_restore_cmds(udid, container, src):
    return [["xcrun", "simctl", "terminate", udid, IOS_BUNDLE],
            ["rsync", "-a", "--delete", f"--exclude=/{IOS_CONTAINER_METADATA}", f"{src}/", f"{container}/"]]


def ios_fresh_install_cmds(udid, app):
    return [["xcrun", "simctl", "uninstall", udid, IOS_BUNDLE], ios_install_cmd(udid, app)]


def android_record_cmd(serial, remote):
    return ["adb", "-s", serial, "shell", "screenrecord", "--bit-rate", "12000000",
            "--time-limit", str(SCREENRECORD_LIMIT), remote]


def adb_instrument_cmd(serial, test, args):
    cmd = ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-e", "class", f"{ANDROID_TEST_CLASS}#{test}"]
    for k in sorted(args):
        cmd += ["-e", k, shlex.quote(str(args[k]))]  # adb shell hands the line to the device's sh
    return cmd + [ANDROID_RUNNER]


def android_stop_cmd(serial):
    return ["adb", "-s", serial, "shell", "pkill", "-INT", "screenrecord"]


def android_clock_cmd(serial):
    return ["adb", "-s", serial, "shell", "date", "+%s%N"]


def airplane_cmd(serial, on):
    """A real radio change: the emulator's own status bar shows the airplane icon (no demo mode)."""
    return ["adb", "-s", serial, "shell", "cmd", "connectivity", "airplane-mode", "enable" if on else "disable"]


def android_build_cmd():
    return ["./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest", ANDROID_FILM_PROPERTY]


def android_install_cmds(serial, fresh):
    first = [["adb", "-s", serial, "uninstall", ANDROID_FILM_PACKAGE]] if fresh else []
    return first + [["adb", "-s", serial, "install", "-r", ANDROID_APK],
                    ["adb", "-s", serial, "install", "-r", ANDROID_TEST_APK]]


def android_push_fixture_cmd(serial):
    """Reads the GeoPDF on stdin into the film app's own files: the app can't read /data/local/tmp
    (docs/DEBUG_HOOKS.md)."""
    return ["adb", "-s", serial, "shell", "-T", "run-as", ANDROID_FILM_PACKAGE, "sh", "-c",
            f"'mkdir -p {ANDROID_FIXTURES_DIR} && cat > {ANDROID_FIXTURES_DIR}/{GEOPDF}'"]


def android_reverse_cmd(serial):
    """The emulator's 127.0.0.1:8794 reaches the relay on the Mac."""
    return ["adb", "-s", serial, "reverse", f"tcp:{RELAY_PORT}", f"tcp:{RELAY_PORT}"]


def android_backup_cmd(serial):
    """Writes a tar of the app's data to stdout. `shell -T` uses the shell protocol (no pty): stdout stays
    binary-clean, stderr stays out of the tar and the exit status comes back (`exec-out` gives neither)."""
    return ["adb", "-s", serial, "shell", "-T", "run-as", ANDROID_PACKAGE, "sh", "-c",
            f"'tar -cf - $(ls -d {ANDROID_DATA} 2>/dev/null)'"]


def android_restore_cmds(serial):
    """The last command reads the backup tar on stdin. Validate the tar before running any of them."""
    return [["adb", "-s", serial, "shell", "am", "force-stop", ANDROID_PACKAGE],
            ["adb", "-s", serial, "shell", "-T", "run-as", ANDROID_PACKAGE, "sh", "-c", f"'rm -rf {ANDROID_DATA}'"],
            ["adb", "-s", serial, "shell", "-T", "run-as", ANDROID_PACKAGE, "tar", "-xf", "-"]]


# ---- pure helpers --------------------------------------------------------------

def paper_points_env(points):
    """shots.json fixtures.paperPoints as FILM_PAPER_POINTS, "x,y,MGRS;x,y,MGRS;..."."""
    ok = len(points) == 4 and all(
        len(p.get("page", [])) == 2 and str(p.get("mgrs", "")).strip() and not re.search(r"[;,]", str(p["mgrs"]))
        for p in points)
    if not ok:
        raise ValueError("shots.json fixtures.paperPoints needs four points, each with page [x, y] and an MGRS "
                         "string without ',' or ';' (README.md, Paper points)")
    return ";".join(f"{_num(p['page'][0])},{_num(p['page'][1])},{p['mgrs'].strip()}" for p in points)


def ios_extra_env(rec, shots, fixtures, room_file):
    env = {"FILM_GEOPDF": str(Path(fixtures) / GEOPDF), "FILM_PAPER_PDF": str(Path(fixtures) / PAPER_PDF),
           "FILM_ROOM_FILE": str(room_file)}
    if rec == "ios-paper":
        env["FILM_PAPER_POINTS"] = paper_points_env(shots["fixtures"]["paperPoints"])
    return env


def android_args(rec, team_code, companion=False):
    """Instrumentation arguments; paths are relative to the film app's data directory. Every Android take
    imports the GeoPDF: in the team take, with it active, a GPS fix off the sheet leaves the camera alone."""
    args = {"filmOutput": ANDROID_TAPS_DIR, "filmRecording": rec, "filmGeoPdf": f"{ANDROID_FIXTURES_DIR}/{GEOPDF}"}
    if rec in ROOM_TAKES:
        args["teamCode"] = team_code
    if companion:
        args["filmCompanion"] = "true"  # stays in the room for a while instead of waiting for a symbol
    return args


def plan_groups(selected, android):
    """Takes that run at the same time, as lists of (recording, recorded?)."""
    groups, done = [], set()
    for rec in selected:
        if rec in done:
            continue
        pair = next((p for p in TOGETHER if rec in p and all(r in selected for r in p)), None)
        if pair:
            groups.append([(r, True) for r in pair])
            done.update(pair)
            continue
        group = [(rec, True)]
        if rec in COMPANION and android:
            group.insert(0, (COMPANION[rec], False))  # first: it's in the room before the iPhone looks
        groups.append(group)
        done.add(rec)
    return groups


def parse_device_time(text):
    """`date +%s%N` output in seconds (plain seconds if the device's date has no %N)."""
    m = re.match(r"\s*(\d+)", text)
    if not m:
        raise ValueError(f"unexpected device time: {text!r}")
    digits = m.group(1)
    return int(digits) / 1e9 if len(digits) > 12 else float(digits)


def clock_delta(host_before, device_seconds, host_after):
    """Device clock minus host clock, with the host time taken mid-way through the adb call."""
    return device_seconds - (host_before + host_after) / 2


def convert_taps(taps, delta):
    """Taps or marks, from the device clock to the host clock."""
    return [{**t, "wall": round(t["wall"] - delta, 6)} for t in taps]


def airplane_delay(start_wall, airplane_at, now):
    """Seconds from now until airplane_at s after start_wall; 0 once that moment has passed."""
    return max(0.0, start_wall + airplane_at - now)


def airplane_check(start_wall, airplane_wall, marks):
    """A warning unless airplane mode came on with the map up for 2 s before and 4 s after (host-clock
    marks map-ready and hold-end from FilmCaptureTest.filmSignal); None when the take is fine."""
    if airplane_wall is None:
        return "airplane mode never came on: airplaneAt is past the end of the take, or the adb command failed"
    at = {m["name"]: m["wall"] for m in marks}
    if "map-ready" not in at or "hold-end" not in at:
        return "no map-ready/hold-end marks in the tap log: check the airplane icon in the recording by eye"
    if at["map-ready"] + 2 <= airplane_wall <= at["hold-end"] - 4:
        return None
    return (f"airplane mode came on {airplane_wall - at['map-ready']:+.1f} s from map-ready (want +2 to "
            f"+{at['hold-end'] - at['map-ready'] - 4:.0f}): set shots.json airplaneAt to about "
            f"{at['map-ready'] - start_wall + 4:.1f} and retake")


def recording_started(line):
    return bool(STARTED.search(line))


def new_room_code():
    return "3:" + "".join(secrets.choice(ROOM_ALPHABET) for _ in range(16))


def masked(cmd, hidden):
    out = []
    for arg in cmd:
        for h in hidden:
            if h:
                arg = arg.replace(h, ROOM_PLACEHOLDER)
        out.append(arg)
    return out


def parse_device_taps(text):
    """The device's tap log, or None when it's missing or not JSON (a crashed take leaves run-as's
    'No such file' message on stdout)."""
    try:
        log = json.loads(text) if text else None
    except json.JSONDecodeError:
        return None
    return log if isinstance(log, dict) and isinstance(log.get("taps"), list) else None


def instrument_passed(text):
    return "OK (" in text and "FAILURES!!!" not in text and "INSTRUMENTATION_FAILED" not in text


def ios_backup_valid(path):
    """A copied data container: a folder with something in it."""
    path = Path(path)
    return path.is_dir() and any(path.iterdir())


def tar_entries(path):
    """Entry names of the tar at path, read on the host like `tar -tf`; [] if missing or not a tar."""
    try:
        with tarfile.open(path) as t:
            return t.getnames()
    except (OSError, tarfile.TarError):
        return []


# ---- running -------------------------------------------------------------------

class Runner:
    """Prints every command; runs it unless this is a dry run. Room codes are never printed."""

    def __init__(self, dry):
        self.dry, self.hidden = dry, []

    def show(self, cmd, cwd=ROOT, suffix=""):
        where = "" if Path(cwd) == ROOT else f"cd {Path(cwd).relative_to(ROOT)} && "
        print(f"+ {where}{shlex.join(masked(cmd, self.hidden))}{suffix}", flush=True)

    def note(self, text):
        print(f"# {text}", flush=True)

    def run(self, cmd, cwd=ROOT, check=True, stdin_path=None, stdout_path=None):
        suffix = (f" < {stdin_path}" if stdin_path else "") + (f" > {stdout_path}" if stdout_path else "")
        self.show(cmd, cwd, suffix)
        if self.dry:
            return None
        fin = open(stdin_path, "rb") if stdin_path else None
        fout = open(stdout_path, "wb") if stdout_path else None
        try:
            return subprocess.run(cmd, cwd=cwd, check=check, stdin=fin, stdout=fout)
        finally:
            for f in (fin, fout):
                if f:
                    f.close()

    def capture(self, cmd, placeholder):
        """stdout of cmd, stripped, or None if it fails. A dry run returns the placeholder."""
        self.show(cmd)
        if self.dry:
            return placeholder
        p = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
        return p.stdout.strip() if p.returncode == 0 else None


def _pump(stream, lines):
    for line in stream:
        lines.put((time.time(), line))
    lines.put(None)


def write_rec_json(raw, rec, start_wall, device, **extra):
    meta = {"startWall": round(start_wall, 3), "device": device, "size": _probe_size(raw / f"{rec}.mp4"), **extra}
    (raw / f"{rec}.rec.json").write_text(json.dumps(meta, indent=2) + "\n")


class IOSRecorder:
    def __init__(self, runner, udid, rec, raw):
        self.runner, self.udid, self.rec, self.raw = runner, udid, rec, raw

    def start(self):
        cmd = ios_record_cmd(self.udid, self.raw / f"{self.rec}.mp4")
        self.runner.show(cmd, suffix=" &")
        self.runner.note('startWall = host time when the recorder prints "Recording started"')
        if self.runner.dry:
            return
        self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        lines = queue.Queue()
        threading.Thread(target=_pump, args=(self.proc.stdout, lines), daemon=True).start()
        seen, deadline = [], time.time() + 30
        while True:
            remaining = deadline - time.time()
            try:
                item = lines.get(timeout=remaining) if remaining > 0 else None
            except queue.Empty:
                item = None
            if item is None:  # timed out, or the recorder exited
                self.proc.send_signal(signal.SIGINT)
                sys.exit(f"{self.rec}: simctl recordVideo never said it started: {''.join(seen)!r}")
            seen.append(item[1])
            if recording_started(item[1]):
                self.start_wall = item[0]
                return

    def stop(self):
        self.runner.note(f"{self.rec}: SIGINT the recorder and wait for it to write the file")
        if not self.runner.dry:
            self.proc.send_signal(signal.SIGINT)
            self.proc.wait(timeout=60)

    def finish(self):
        self.runner.note(f"write {self.raw / self.rec}.rec.json (startWall, device, size)")
        if not self.runner.dry:
            write_rec_json(self.raw, self.rec, self.start_wall, "ios")
            if not (self.raw / f"{self.rec}.taps.json").exists():
                print(f"warning: the harness wrote no {self.rec}.taps.json", file=sys.stderr)


class AirplaneCue:
    """Airplane mode on at `at` s after startWall, from a timer while the test runs; off after the take."""

    def __init__(self, runner, serial, at):
        self.runner, self.serial, self.at = runner, serial, at
        self.wall, self.timer = None, None  # wall: host time the enable command went out, if it worked

    def start(self, start_wall):
        self.runner.note(f"at startWall + {self.at:g} s, while the test runs:")
        if self.runner.dry:
            self.runner.show(airplane_cmd(self.serial, True))
            return
        self.timer = threading.Timer(airplane_delay(start_wall, self.at, time.time()), self._on)
        self.timer.daemon = True
        self.timer.start()

    def _on(self):
        wall = time.time()
        if self.runner.run(airplane_cmd(self.serial, True), check=False).returncode == 0:
            self.wall = wall
        else:
            print("warning: airplane mode did not come on (see the adb output above)", file=sys.stderr)

    def cancel(self):
        """Before the recorder stops: a cue that hasn't fired by the end of the test no longer fires."""
        if self.timer:
            self.timer.cancel()
            self.timer.join()

    def off(self):
        self.runner.run(airplane_cmd(self.serial, False), check=False)


class AndroidRecorder:
    def __init__(self, runner, serial, rec, raw, airplane_at=None):
        self.runner, self.serial, self.rec, self.raw = runner, serial, rec, raw
        self.remote = f"/data/local/tmp/film-{rec}.mp4"
        self.cue = AirplaneCue(runner, serial, airplane_at) if airplane_at is not None else None

    def start(self):
        self.runner.run(["adb", "-s", self.serial, "shell", "run-as", ANDROID_FILM_PACKAGE, "rm", "-f",
                         f"{ANDROID_TAPS_DIR}/{self.rec}.taps.json"], check=False)
        clock = android_clock_cmd(self.serial)
        self.runner.show(clock)
        self.runner.note("clock delta = device time - host time (host time taken mid-call)")
        if not self.runner.dry:
            before = time.time()
            out = subprocess.run(clock, capture_output=True, text=True, check=True).stdout
            self.delta = clock_delta(before, parse_device_time(out), time.time())
        cmd = android_record_cmd(self.serial, self.remote)
        self.runner.show(cmd, suffix=" &")
        self.runner.note("startWall = host time when screenrecord is launched")
        if not self.runner.dry:
            self.start_wall = time.time()
            self.proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if self.cue:
            self.cue.start(0.0 if self.runner.dry else self.start_wall)

    def stop(self):
        if self.cue:
            self.cue.cancel()
        try:
            self.runner.run(android_stop_cmd(self.serial), check=False)
            self.runner.note(f"{self.rec}: wait for screenrecord to exit before pulling")
            if not self.runner.dry:
                self.proc.wait(timeout=60)
        finally:
            if self.cue:
                self.cue.off()  # after the recorder stops, so the clip never shows the radio coming back

    def finish(self):
        local = self.raw / f"{self.rec}.mp4"
        self.runner.run(["adb", "-s", self.serial, "pull", self.remote, str(local)])
        self.runner.run(["adb", "-s", self.serial, "shell", "rm", "-f", self.remote], check=False)
        taps_cmd = ["adb", "-s", self.serial, "exec-out", "run-as", ANDROID_FILM_PACKAGE, "cat",
                    f"{ANDROID_TAPS_DIR}/{self.rec}.taps.json"]
        text = self.runner.capture(taps_cmd, "")
        self.runner.note(f"write {self.raw / self.rec}.taps.json (device clock -> host clock) and .rec.json")
        if self.runner.dry:
            return
        marks = []
        log = parse_device_taps(text)
        if log is not None:
            marks = convert_taps(log.get("marks", []), self.delta)
            (self.raw / f"{self.rec}.taps.json").write_text(
                json.dumps({"taps": convert_taps(log["taps"], self.delta), "marks": marks}, indent=2) + "\n")
        else:
            print(f"warning: no {ANDROID_TAPS_DIR}/{self.rec}.taps.json on the device", file=sys.stderr)
        extra = {"clockDelta": round(self.delta, 3)}
        if self.cue:
            extra["airplaneWall"] = round(self.cue.wall, 3) if self.cue.wall else None
            warning = airplane_check(self.start_wall, self.cue.wall, marks)
            if warning:
                print(f"warning: {self.rec}: {warning}", file=sys.stderr)
        write_rec_json(self.raw, self.rec, self.start_wall, "android", **extra)


def start_test(runner, args, shots, rec, recorded, team_code):
    r = shots["recordings"][rec]
    if r["device"] == "ios":
        env = ios_extra_env(rec, shots, args.fixtures, args.room)
        cmd = xcodebuild_cmd(r["test"], args.ios_udid, args.raw, rec, env)
        log = args.raw / f"{rec}.xcodebuild.log"
    else:
        cmd = adb_instrument_cmd(args.android_serial, r["test"], android_args(rec, team_code, companion=not recorded))
        log = args.raw / f"{rec}{'' if recorded else '.companion'}.instrument.log"
    runner.show(cmd, suffix=f" > {log}")
    if runner.dry:
        return None
    out = open(log, "w")
    return rec, r["device"], log, out, subprocess.Popen(cmd, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT)


def record_group(runner, args, shots, group, team_code):
    """Runs one group of takes at the same time. Returns the takes whose test failed."""
    recorders = []
    for rec, recorded in group:
        runner.note(rec if recorded else f"{rec}: runs unrecorded, as the second member of the room")
        if recorded:
            r = shots["recordings"][rec]
            recorder = (IOSRecorder(runner, args.ios_udid, rec, args.raw) if r["device"] == "ios"
                        else AndroidRecorder(runner, args.android_serial, rec, args.raw,
                                             airplane_at=r["airplaneAt"] if rec in AIRPLANE_TAKES else None))
            if not runner.dry:
                for stale in (f"{rec}.rec.json", f"{rec}.taps.json"):
                    (args.raw / stale).unlink(missing_ok=True)
            recorder.start()
            recorders.append(recorder)
    failed = []
    try:
        if len(group) > 1:
            runner.note("these tests run at the same time:")
        paired = any({r for r, _ in group} == set(p) for p in TOGETHER)
        companion = len(group) > 1 and not group[0][1]
        running = []
        for i, (rec, recorded) in enumerate(group):
            if i == 1 and (paired or companion):
                why = "adds the symbol" if paired else "looks for members"
                runner.note(f"give {group[0][0]} a {HEAD_START} s head start, so it is in the room when {rec} {why}")
                if not runner.dry:
                    time.sleep(HEAD_START)
            running.append(start_test(runner, args, shots, rec, recorded, team_code))
        for item in running:
            if item is None:
                continue
            rec, device, log, out, proc = item
            code = proc.wait()
            out.close()
            ok = code == 0 if device == "ios" else instrument_passed(log.read_text(errors="replace"))
            if not ok:
                failed.append(rec)
                print(f"FAILED: {rec} (see {log})", file=sys.stderr)
    finally:
        for recorder in recorders:
            recorder.stop()
    for recorder in recorders:
        recorder.finish()
    return failed


def _clear_partial(runner, tmp):
    """A .partial is only ever a backup that failed validation: drop it before trying again."""
    if tmp.exists():
        runner.note(f"remove the failed earlier attempt {tmp}")
        if runner.dry:
            return
        if tmp.is_dir():
            shutil.rmtree(tmp)
        else:
            tmp.unlink()


def backup(runner, args, include_android=True):
    """Copies the existing app data once. It goes to a .partial name and is renamed into place only after it
    validates. A valid backup is kept and never overwritten; an invalid one stops the run before anything changes.
    Android is the owner's com.tacmap, which the takes never touch (they run com.tacmap.film), so a fresh install
    leaves it out; --backup still takes it."""
    if args.ios_udid:
        dest = args.backup_dir / "ios-data"
        if dest.exists():
            if not ios_backup_valid(dest):
                sys.exit(f"iOS backup {dest} is not valid (not a folder, or empty). Nothing was changed. "
                         "Look at it, move it away, then back up again.")
            runner.note(f"iOS backup kept (valid, already there): {dest}")
        else:
            container = runner.capture(ios_container_cmd(args.ios_udid), "<data container>")
            if container is None:
                runner.note("TacMap is not installed on the simulator: nothing to back up")
            else:
                tmp = dest.with_name(dest.name + ".partial")
                _clear_partial(runner, tmp)
                if not runner.dry:
                    tmp.mkdir(parents=True)
                result = runner.run(ios_backup_cmd(container, tmp), check=False)
                runner.note(f"check rsync exited 0 and {tmp.name} is not empty, then rename it to {dest.name}")
                if not runner.dry:
                    if result.returncode != 0 or not ios_backup_valid(tmp):
                        sys.exit(f"iOS backup failed (rsync exit {result.returncode}, or nothing copied). "
                                 f"Nothing was changed; {tmp} is left for a look.")
                    tmp.rename(dest)
    if args.android_serial and include_android:
        dest = args.backup_dir / "android-data.tar"
        if dest.exists():
            if not tar_entries(dest):
                sys.exit(f"Android backup {dest} is not a tar with any entries. Nothing was changed. "
                         "Look at it, move it away, then back up again.")
            runner.note(f"Android backup kept (valid, already there): {dest}")
        else:
            tmp = dest.with_name(dest.name + ".partial")
            _clear_partial(runner, tmp)
            if not runner.dry:
                tmp.parent.mkdir(parents=True, exist_ok=True)
            result = runner.run(android_backup_cmd(args.android_serial), check=False, stdout_path=tmp)
            runner.note(f"check adb exited 0 and the tar lists at least one entry, then rename it to {dest.name}")
            if not runner.dry:
                if result.returncode != 0 or not tar_entries(tmp):
                    sys.exit(f"Android backup failed (adb exit {result.returncode}, or not a tar with entries). "
                             f"Nothing was changed; {tmp} is left for a look.")
                tmp.rename(dest)


def restore(runner, args):
    """Checks every backup first, then puts the data back and renames each backup so a later session takes a
    new one. An invalid backup stops the run before any app data is touched."""
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    ios_src = args.backup_dir / "ios-data" if args.ios_udid else None
    android_src = args.backup_dir / "android-data.tar" if args.android_serial else None
    for src, valid in ((ios_src, ios_backup_valid), (android_src, tar_entries)):
        if src is not None and src.exists() and not valid(src):
            sys.exit(f"backup {src} is not valid, so nothing was restored or wiped. Look at it before going on.")
    if ios_src is not None:
        if not ios_src.exists():
            runner.note(f"no iOS backup at {ios_src}")
        else:
            container = runner.capture(ios_container_cmd(args.ios_udid), "<data container>")
            if container is None:
                sys.exit("TacMap is not installed on the simulator: install it (ios/scripts/install_simulator.sh), "
                         "then run --restore again")
            terminate, sync = ios_restore_cmds(args.ios_udid, container, ios_src)
            runner.run(terminate, check=False)
            runner.run(sync)
            runner.note(f"move {ios_src} to {ios_src.name}.restored-{stamp}")
            if not runner.dry:
                ios_src.rename(ios_src.with_name(f"{ios_src.name}.restored-{stamp}"))
    if android_src is not None:
        if not android_src.exists():
            runner.note(f"no Android backup at {android_src}")
        else:
            stop, wipe, extract = android_restore_cmds(args.android_serial)
            runner.run(stop, check=False)
            runner.run(wipe)
            runner.run(extract, stdin_path=android_src)
            runner.note(f"move {android_src} to {android_src.name}.restored-{stamp}")
            if not runner.dry:
                android_src.rename(android_src.with_name(f"{android_src.name}.restored-{stamp}"))


def devices_json(runner, args):
    """Parsed `simctl list devices --json`, or None for a dry run with nothing to read."""
    if args.simctl_devices_json:
        return json.loads(args.simctl_devices_json.read_text())
    cmd = ["xcrun", "simctl", "list", "devices", "--json"]
    out = runner.capture(cmd, "")
    if not out:
        if runner.dry:
            return None
        sys.exit("could not list simulators: `xcrun simctl list devices --json` failed")
    return json.loads(out)


def require_film_simulator(runner, args):
    """Exit unless --ios-udid is the simulator named "TacMap Film": nothing else is ever erased."""
    if not args.ios_udid:
        sys.exit(f'iOS takes need --ios-udid (the "{FILM_SIM_NAME}" simulator)')
    devs = devices_json(runner, args)
    if devs is None:
        runner.note(f'dry run: --ios-udid must be the simulator named "{FILM_SIM_NAME}" (checked when run)')
        return
    name = simulator_name(devs, args.ios_udid)
    if name != FILM_SIM_NAME:
        sys.exit(f'refusing iOS takes: {args.ios_udid} is {name!r}, not "{FILM_SIM_NAME}". Takes erase the '
                 f"simulator, so they only run on the dedicated one (create it with --setup-film-simulator).")


def setup_film_simulator(runner, args):
    devs = devices_json(runner, args)
    udid = find_film_simulator(devs) if devs else None
    if udid:
        runner.note(f'"{FILM_SIM_NAME}" already exists')
    else:
        for cmd in film_simulator_cmds(args.device_type, args.runtime):
            udid = runner.capture(cmd, "<new udid>")
        if not udid:
            sys.exit(f'could not create "{FILM_SIM_NAME}" (check the device type and runtime ids)')
    print(udid)


def selection(ap, args, shots):
    recs = shots["recordings"]
    if args.only:
        chosen = [r for item in args.only for r in item.split(",") if r]
    else:
        chosen = [r for r, v in recs.items()
                  if (v["device"] == "ios" and args.ios_udid) or (v["device"] == "android" and args.android_serial)]
    for rec in chosen:
        if rec not in recs:
            ap.error(f"unknown recording {rec} (shots.json has: {', '.join(recs)})")
        if recs[rec]["device"] == "ios" and not args.ios_udid:
            ap.error(f"{rec} needs --ios-udid")
        if recs[rec]["device"] == "android" and not args.android_serial:
            ap.error(f"{rec} needs --android-serial")
    return chosen


def preflight(args, shots, groups):
    """Problems that would only show up half way through a run."""
    takes = {rec for g in groups for rec, _ in g}
    if "ios-paper" in takes:
        try:
            paper_points_env(shots["fixtures"]["paperPoints"])
        except ValueError as e:
            sys.exit(str(e))
    if args.dry_run:
        return
    need = []
    android = any(shots["recordings"][r]["device"] == "android" for r in takes)
    if takes & IOS_GEOPDF_TAKES or android:
        need.append(args.fixtures / GEOPDF)
    if "ios-paper" in takes:
        need.append(args.fixtures / PAPER_PDF)
    if takes & ROOM_TAKES:
        need.append(args.room)
    missing = [str(p) for p in need if not p.exists()]
    if missing:
        sys.exit("missing (see README.md): " + ", ".join(missing))


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--ios-udid", help=f'UDID of the "{FILM_SIM_NAME}" simulator (--setup-film-simulator); '
                                          "iOS takes refuse any other simulator")
    ap.add_argument("--setup-film-simulator", action="store_true",
                    help=f'create the simulator "{FILM_SIM_NAME}" if missing, print its UDID and stop')
    ap.add_argument("--device-type", help="with --setup-film-simulator: simctl device type id")
    ap.add_argument("--runtime", help="with --setup-film-simulator: simctl runtime id")
    ap.add_argument("--simctl-devices-json", type=Path,
                    help="read this `simctl list devices --json` file instead of asking simctl "
                         "(offline --dry-run only; refused on real runs)")
    ap.add_argument("--android-serial", help="the existing emulator, e.g. emulator-5560")
    ap.add_argument("--only", nargs="+", metavar="REC",
                    help="recordings from shots.json (default: all for the given devices)")
    ap.add_argument("--fresh-install", action="store_true",
                    help="Android: reinstall the separate com.tacmap.film first (iOS takes always start "
                         "from an erased film simulator)")
    ap.add_argument("--backup", action="store_true", help="back up the app data and stop")
    ap.add_argument("--restore", action="store_true", help="put the backed-up app data back and stop")
    ap.add_argument("--new-room", action="store_true", help="write a fresh room code to --room")
    ap.add_argument("--dry-run", action="store_true", help="print the command sequence, run nothing")
    ap.add_argument("--raw", type=Path, default=FILM / "raw")
    ap.add_argument("--fixtures", type=Path, default=FILM / "fixtures")
    ap.add_argument("--room", type=Path, default=FILM / "room.private")
    ap.add_argument("--backup-dir", type=Path, default=FILM / "backup")
    ap.add_argument("--shots", type=Path, default=HERE / "shots.json")
    args = ap.parse_args(argv)
    for name in ("raw", "fixtures", "room", "backup_dir"):
        setattr(args, name, getattr(args, name).resolve())
    if args.simctl_devices_json and not args.dry_run:
        ap.error("--simctl-devices-json is only for --dry-run: a real run must ask simctl, never a saved file")
    runner = Runner(args.dry_run)

    if args.new_room:
        runner.note(f"write a fresh room code to {args.room}")
        if not args.dry_run:
            args.room.parent.mkdir(parents=True, exist_ok=True)
            args.room.write_text(new_room_code() + "\n")
            args.room.chmod(0o600)
        if not (args.ios_udid or args.android_serial):
            return 0
    if args.setup_film_simulator:
        if not (args.device_type and args.runtime):
            ap.error("--setup-film-simulator needs --device-type and --runtime")
        setup_film_simulator(runner, args)
        return 0
    if not (args.ios_udid or args.android_serial):
        ap.error("give --ios-udid and/or --android-serial")
    if args.restore:
        restore(runner, args)
        return 0
    if args.backup:
        backup(runner, args)
        return 0
    shots = json.loads(args.shots.read_text())
    chosen = selection(ap, args, shots)
    groups = plan_groups(chosen, android=bool(args.android_serial))
    preflight(args, shots, groups)
    takes = [(rec, recorded) for g in groups for rec, recorded in g]
    ios = any(shots["recordings"][r]["device"] == "ios" for r, _ in takes)
    android = any(shots["recordings"][r]["device"] == "android" for r, _ in takes)
    if "ios-account" in chosen and not args.android_serial:
        print("warning: ios-account without --android-serial: nobody else will be in the room", file=sys.stderr)
    team_code = new_room_code()  # a dry run shows a throwaway, masked like the real one
    if not args.dry_run and any(r in ROOM_TAKES for r, _ in takes):
        team_code = args.room.read_text().strip()
    runner.hidden.append(team_code)
    if not args.dry_run:
        args.raw.mkdir(parents=True, exist_ok=True)

    if ios:
        require_film_simulator(runner, args)  # before anything is built, erased or recorded
        runner.run(["xcodegen", "generate", "--quiet"], cwd=ROOT / "ios")
        runner.run(xcodebuild_build_cmd(args.ios_udid))
        settings = runner.capture(ios_build_settings_cmd(args.ios_udid), None)
        if args.dry_run:
            ios_app = "<app from -showBuildSettings>"
        elif settings is None:
            sys.exit("xcodebuild -showBuildSettings failed: can't find the built app")
        else:
            ios_app = app_path_from_build_settings(settings)
    if android:
        runner.run(android_build_cmd(), cwd=ROOT / "android")
    if ios:
        for cmd in film_prepare_cmds(args.ios_udid):
            runner.run(cmd, check="shutdown" not in cmd)  # already shut down is fine
        runner.run(ios_install_cmd(args.ios_udid, ios_app))  # the erase removed the app: a genuine new trial
    if android:
        for cmd in android_install_cmds(args.android_serial, fresh=args.fresh_install):
            runner.run(cmd, check="uninstall" not in cmd)  # the film app may not be installed yet
        runner.run(android_push_fixture_cmd(args.android_serial), stdin_path=args.fixtures / GEOPDF)
        if any(r in ROOM_TAKES and shots["recordings"][r]["device"] == "android" for r, _ in takes):
            runner.run(android_reverse_cmd(args.android_serial))

    failed = []
    try:
        if ios:
            runner.run(ios_status_bar_cmd(args.ios_udid))
        for group in groups:
            failed += record_group(runner, args, shots, group, team_code)
    finally:
        if ios:
            runner.run(ios_status_bar_clear_cmd(args.ios_udid), check=False)
    if failed:
        sys.exit("failed takes: " + ", ".join(failed))
    return 0


if __name__ == "__main__":
    sys.exit(main())
