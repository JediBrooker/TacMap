#!/usr/bin/env python3
"""Record the website film's raw takes on the owner's Mac (runbook: README.md).

    python3 scripts/film_capture/record.py --ios-udid <UDID> --android-serial emulator-5560
    python3 scripts/film_capture/record.py --ios-udid <UDID> --only ios-night ios-paper
    python3 scripts/film_capture/record.py --ios-udid <UDID> --only ios-night --dry-run

Per take: start the screen recorder, run the harness test, stop the recorder
with SIGINT, then write <raw>/<rec>.mp4, <rec>.rec.json and <rec>.taps.json in
the shape trim.py reads. ios-team and android-team are recorded together, the
Android take started first (same for ios-v2-team and android-v2-team, with
CHARLIE and DELTA joined first on the --extra-serials emulators, unrecorded);
for ios-account the Android team test runs unrecorded so the room has a
member. During android-signal the emulator goes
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
so the owner's real app is never installed over, uninstalled or run. There is no backup or
restore: nothing the takes touch holds owner data. --fresh-install only reinstalls the film app.
--dry-run prints the command sequence and touches nothing.
"""
import argparse
import contextlib
import json
import queue
import re
import secrets
import shlex
import signal
import subprocess
import sys
import tempfile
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
FILM_SIM_NAME = "TacMap Film"  # the only simulator takes run on; it is erased every session
# The takes' app: android/app/build.gradle.kts gives the debug build this id when built with the property.
# Uninstalling it (and its Keystore key) leaves the owner's real app and its data alone.
ANDROID_FILM_PACKAGE = "com.tacmap.film"
ANDROID_FILM_PROPERTY = "-PtacmapFilmCapture=true"
ANDROID_TEST_CLASS = "com.tacmap.film.FilmCaptureTest"
ANDROID_RUNNER = f"{ANDROID_FILM_PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"
ANDROID_APK = "android/app/build/outputs/apk/debug/app-debug.apk"
ANDROID_TEST_APK = "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
ANDROID_TAPS_DIR = "files/film-capture"
ANDROID_FIXTURES_DIR = "files/film-fixtures"
SCREENRECORD_LIMIT = 180  # seconds; the most older Android versions accept. FilmCaptureTest keeps takes shorter.
# (a take can ask for more with shots.json "screenrecordLimit": the API 36 film AVDs take any length)
RELAY_PORT = 8794  # the pinned local relay (README.md, Relay and room)
GEOPDF = "USGS_SF_North.pdf"
PAPER_PDF = "USGS_SF_North_paper.pdf"
# Android first, with a head start (it selects satellite imagery and joins): its test is then waiting in the room
# before the iPhone places the symbol, about 45-55 s after the iOS test starts.
# Same for the v2 team pair: BRAVO is in the room and watching before ALPHA joins.
TOGETHER = [("android-team", "ios-team"), ("android-v2-team", "ios-v2-team")]
HEAD_START = 20  # seconds
COMPANION = {"ios-account": "android-team"}  # unrecorded second member, so the room lists someone
ROOM_TAKES = {"ios-team", "ios-account", "android-team", "ios-v2-room", "ios-v2-team", "android-v2-team"}
# The extra emulators (--extra-serials) are CHARLIE and DELTA, in that order. They join as unrecorded
# members through the same companion path as ios-account's: filmTeamAndroid with filmCompanion and a
# filmCallsign, which holds 10 min, so it outlasts the takes; record.py stops them afterwards.
EXTRA_CALLSIGNS = ("CHARLIE", "DELTA")
COMPANION_TEST = "android-team"
# a take's shots.json "companions" get this long to launch, pick satellite and join before the recorders
# start, so they're already on the map when the recorded phones look (40-120 s on the 4 GB film AVDs)
COMPANION_HEAD_START = 90  # seconds
FILM_AVDS = ("TacMap_Film_API_36", "TacMap_Film_API_36_B", "TacMap_Film_API_36_C")
AIRPLANE_TAKES = {"android-signal"}
# Imported-map demos are the only takes that need the GeoPDF fixture.
IOS_GEOPDF_TAKES = {"ios-offline"}
# v2 imports go through the real Files picker, so both fixtures get dropped into the film sim's
# On My iPhone first (Files' local storage group). Nothing else is ever put there.
IOS_FILES_TAKES = {"ios-v2-paper", "ios-v2-geopdf"}
IOS_PAPER_TAKES = {"ios-paper", "ios-v2-paper"}
FILES_APP = "com.apple.DocumentsApp"
FILES_LOCAL_GROUP = "group.com.apple.FileProvider.LocalStorage"
FILES_LOCAL_DIR = "File Provider Storage"  # what Files shows as On My iPhone
ROOM_ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ"  # SyncCrypto.generateJoinCode
ROOM_PLACEHOLDER = "<room code>"
# anything shaped like a v3 join code, for scrubbing logs (codes from older sessions included)
ROOM_CODE_RE = re.compile(r"3:[" + ROOM_ALPHABET + r"]{16}")
STARTED = re.compile(r"recording started", re.I)
# FilmCaptureTests logs a tap right before XCUITest synthesises it, and the touch reaches the screen
# about this much later. Measured 2026-11-29 on the 7 ios-v2 takes: first visible reaction 0.13-0.41 s
# after the logged time, median 0.22 s, over 83 taps (README, Timing). The video clock itself is fine.
IOS_TAP_LATENCY = 0.2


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


def ios_location_cmd(udid, lat, lon):
    """A stationary Core Location fix, so FROM ME and the user dot have something to read."""
    return ["xcrun", "simctl", "location", udid, "set", f"{_num(lat)},{_num(lon)}"]


def ios_route_cmd(udid, points, speed_mps):
    """Walk the waypoints at speed_mps (simctl interpolates, one update a second by default)."""
    if len(points) < 2:
        raise ValueError("a route needs two waypoints at least (simctl location start)")
    return (["xcrun", "simctl", "location", udid, "start", f"--speed={_num(speed_mps)}"]
            + [f"{_num(lat)},{_num(lon)}" for lat, lon in points])


def ios_packets_cmd(path):
    return ["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "packet=pts_time,dts_time",
            "-of", "csv=p=0", str(path)]


def ios_normalise_cmd(src, dst):
    """A CFR 30 fps copy timed by pts. simctl's dts trail its pts by up to several seconds (4.1 s in the
    2026-11-29 ios-v2-team), and anything that times frames by dts (ffmpeg without +igndts, some players)
    then shows every event that much early. The copy reads the same whichever way it's timed."""
    return ["ffmpeg", "-v", "error", "-y", "-fflags", "+igndts", "-i", str(src), "-vf", "fps=30",
            "-c:v", "h264_videotoolbox", "-b:v", "24M", "-an", str(dst)]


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


def ios_files_dir_cmd(udid):
    """Lists the Files app's group containers on the sim, one "<group>\t<path>" per line."""
    return ["xcrun", "simctl", "get_app_container", udid, FILES_APP, "groups"]


def files_storage_dir(text, udid):
    """On My iPhone, from ios_files_dir_cmd's output. Refuses a path that isn't under this simulator's
    own device folder, so the fixtures can only ever land on the film sim."""
    for line in (text or "").splitlines():
        group, _, path = line.partition("\t")
        if group.strip() != FILES_LOCAL_GROUP:
            continue
        path = path.strip()
        if f"/Devices/{udid}/" not in path:
            raise ValueError(f"{FILES_LOCAL_GROUP} is at {path}, which isn't simulator {udid}'s")
        return Path(path) / FILES_LOCAL_DIR
    raise ValueError(f"no {FILES_LOCAL_GROUP} container on simulator {udid} (is it booted?)")


def ios_keyboard_tip_cmds(udid):
    """Marks the keyboard's "Speed up your typing by sliding your finger" first-run tip as seen, so it
    never covers the bottom of a take that types. Setup, like the status bar override. iOS has kept
    the flag under both domains over the years, so both get it."""
    return [["xcrun", "simctl", "spawn", udid, "defaults", "write", domain,
             "DidShowContinuousPathIntroduction", "-bool", "true"]
            for domain in ("com.apple.keyboard.preferences", "com.apple.Preferences")]


def ios_fresh_install_cmds(udid, app):
    return [["xcrun", "simctl", "uninstall", udid, IOS_BUNDLE], ios_install_cmd(udid, app)]


def android_record_cmd(serial, remote, limit=SCREENRECORD_LIMIT):
    return ["adb", "-s", serial, "shell", "screenrecord", "--bit-rate", "12000000",
            "--time-limit", str(limit), remote]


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
    """Uninstall (fresh only), install both APKs, then compile the film app ahead of time, so a fresh
    install's first launch isn't JIT-only (three of them ANR'd at once on starved AVDs, 2026-11-29)."""
    first = [["adb", "-s", serial, "uninstall", ANDROID_FILM_PACKAGE]] if fresh else []
    return first + [["adb", "-s", serial, "install", "-r", ANDROID_APK],
                    ["adb", "-s", serial, "install", "-r", ANDROID_TEST_APK],
                    ["adb", "-s", serial, "shell", "cmd", "package", "compile", "-m", "speed", "-f",
                     ANDROID_FILM_PACKAGE]]


def android_push_fixture_cmd(serial):
    """Reads the GeoPDF on stdin into the film app's own files: the app can't read /data/local/tmp
    (docs/DEBUG_HOOKS.md)."""
    return ["adb", "-s", serial, "shell", "-T", "run-as", ANDROID_FILM_PACKAGE, "sh", "-c",
            f"'mkdir -p {ANDROID_FIXTURES_DIR} && cat > {ANDROID_FIXTURES_DIR}/{GEOPDF}'"]


def android_geo_cmd(serial, lat, lon):
    """Moves the emulator's GPS. adb wants longitude first, the other way round from shots.json."""
    return ["adb", "-s", serial, "emu", "geo", "fix", _num(lon), _num(lat)]


def android_reverse_cmd(serial):
    """The emulator's 127.0.0.1:8794 reaches the relay on the Mac."""
    return ["adb", "-s", serial, "reverse", f"tcp:{RELAY_PORT}", f"tcp:{RELAY_PORT}"]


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
    if rec in IOS_PAPER_TAKES:
        env["FILM_PAPER_POINTS"] = paper_points_env(shots["fixtures"]["paperPoints"])
    return env


def android_args(rec, team_code, companion=False):
    """Only the imported-map demo receives an import fixture."""
    args = {"filmOutput": ANDROID_TAPS_DIR, "filmRecording": rec}
    if rec == "android-signal":
        args["filmGeoPdf"] = f"{ANDROID_FIXTURES_DIR}/{GEOPDF}"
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


def walk_fixes(points, per_leg):
    """Evenly spaced (lat, lon) fixes along the waypoints, per_leg to a leg counting both ends (each
    corner once). A companion's walk sends one of these at a time."""
    if len(points) < 2 or per_leg < 2:
        raise ValueError("a walk needs two waypoints at least and two fixes a leg")
    fixes = []
    for (lat0, lon0), (lat1, lon1) in zip(points, points[1:]):
        for k in range(per_leg - 1):
            t = k / (per_leg - 1)
            fixes.append((lat0 + (lat1 - lat0) * t, lon0 + (lon1 - lon0) * t))
    fixes.append(tuple(points[-1]))
    return fixes


def team_companions(shots, recs):
    """The shots.json "companions" of these takes (CHARLIE, DELTA), in order."""
    return [c for rec in recs for c in shots["recordings"][rec].get("companions", [])]


def dts_lag(packets_csv):
    """Median pts minus dts, in seconds, from ios_packets_cmd's output; 0.0 with nothing to go on."""
    gaps = []
    for line in (packets_csv or "").splitlines():
        try:
            pts, dts = (float(v) for v in line.split(",")[:2])
        except ValueError:
            continue  # N/A
        gaps.append(pts - dts)
    if not gaps:
        return 0.0
    gaps.sort()
    return gaps[len(gaps) // 2]


def scrub_room_codes(text, codes=()):
    """text with the given codes, and anything else shaped like a join code, replaced by the placeholder.
    Returns (text, how many it replaced)."""
    n = 0
    for code in codes:
        if code:
            n += text.count(code)
            text = text.replace(code, ROOM_PLACEHOLDER)
    text, m = ROOM_CODE_RE.subn(ROOM_PLACEHOLDER, text)
    return text, n + m


def scrub_logs(logs, codes=()):
    """Scrubs each log in place. Returns the ones that held a code (names only, never the code)."""
    leaked = []
    for log in logs:
        text = log.read_text(errors="replace")
        clean, n = scrub_room_codes(text, codes)
        if n:
            log.write_text(clean)
            leaked.append(log)
    return leaked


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


def shift_taps(log, seconds):
    """The tap log with every tap `seconds` later. Marks stay put: the harness logs them once the
    result is already on screen."""
    if not isinstance(log, dict) or not isinstance(log.get("taps"), list):
        return log
    return {**log, "taps": [{**t, "wall": round(t["wall"] + seconds, 6)} for t in log["taps"]]}


def instrument_passed(text):
    return "OK (" in text and "FAILURES!!!" not in text and "INSTRUMENTATION_FAILED" not in text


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

    def run(self, cmd, cwd=ROOT, check=True, stdin_path=None, stdout_path=None, timeout=None):
        """With check=False a command that runs past `timeout` is given up on (None, and a warning)."""
        suffix = (f" < {stdin_path}" if stdin_path else "") + (f" > {stdout_path}" if stdout_path else "")
        self.show(cmd, cwd, suffix)
        if self.dry:
            return None
        fin = open(stdin_path, "rb") if stdin_path else None
        fout = open(stdout_path, "wb") if stdout_path else None
        try:
            return subprocess.run(cmd, cwd=cwd, check=check, stdin=fin, stdout=fout, timeout=timeout)
        except subprocess.TimeoutExpired:
            if check:
                raise
            print(f"warning: gave up after {timeout:g} s: {shlex.join(masked(cmd, self.hidden))}", file=sys.stderr)
            return None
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
        """False if the take has no taps.json: a skipped or crashed harness is a failed take, not a pass."""
        normalised, lag = normalise_ios_take(self.runner, self.raw, self.rec)
        self.runner.note(f"write {self.raw / self.rec}.rec.json (startWall, device, size, tapLatency, dtsLag)")
        self.runner.note(f"move the taps in {self.rec}.taps.json {IOS_TAP_LATENCY:g} s later, to the touch")
        if self.runner.dry:
            return True
        write_rec_json(self.raw, self.rec, self.start_wall, "ios", tapLatency=IOS_TAP_LATENCY,
                       **normalised_meta(self.rec, lag))
        taps = self.raw / f"{self.rec}.taps.json"
        if not taps.exists():
            print(f"FAILED: {self.rec}: the harness wrote no {self.rec}.taps.json", file=sys.stderr)
            return False
        # a fresh file every take (record_group deletes the old one first), so this never applies twice
        taps.write_text(json.dumps(shift_taps(json.loads(taps.read_text()), IOS_TAP_LATENCY), indent=2) + "\n")
        return normalised


def normalise_ios_take(runner, raw, rec):
    """Swaps <rec>.mp4 for its CFR copy (ios_normalise_cmd), keeping simctl's file as <rec>.orig.mp4.
    Video time doesn't move: trim.py already read the raw take by pts (+igndts), and the copy is
    timed by those pts. Returns (ok, lag): lag is the original's dts lag, None if there's nothing new to
    say (already done, or it failed). A failed copy puts simctl's file back as <rec>.mp4."""
    mp4, orig = raw / f"{rec}.mp4", raw / f"{rec}.orig.mp4"
    if orig.exists() and not runner.dry:
        if mp4.exists():
            runner.note(f"{rec}: already normalised ({orig.name} is there)")
            return True, None
        runner.run(["mv", str(orig), str(mp4)])  # an interrupted run: start again from simctl's file
    lag = dts_lag(runner.capture(ios_packets_cmd(mp4), ""))
    runner.run(["mv", str(mp4), str(orig)])
    done = runner.run(ios_normalise_cmd(orig, mp4), check=False)
    if done is not None and done.returncode != 0:
        print(f"FAILED: {rec}: couldn't make the CFR copy (ffmpeg exit {done.returncode}); "
              f"{rec}.mp4 is simctl's file again", file=sys.stderr)
        runner.run(["rm", "-f", str(mp4)])
        runner.run(["mv", str(orig), str(mp4)])
        return False, None
    return True, lag


def normalised_meta(rec, lag):
    """rec.json fields saying what normalise_ios_take did (nothing if it didn't run)."""
    if lag is None:
        return {}
    return {"dtsLag": round(lag, 3), "timebase": f"cfr30, pts of {rec}.orig.mp4"}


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
        result = self.runner.run(airplane_cmd(self.serial, False), check=False)
        if result is not None and result.returncode != 0:
            print(f"WARNING: airplane mode may still be ON on {self.serial}: the disable command failed. "
                  "Turn it off by hand before the next take.", file=sys.stderr)


class RouteCue:
    """Starts a take's simulated walk `after` s past startWall, from a timer while the test runs. The test
    itself waits for the walk to finish, so a late start only means a longer (trimmed) wait."""

    def __init__(self, runner, udid, route):
        self.runner, self.udid, self.route = runner, udid, route
        self.cmd = ios_route_cmd(udid, route["points"], route["speed"])
        self.timer, self.fired = None, False

    def start(self, start_wall):
        self.runner.note(f"at startWall + {self.route['after']:g} s, while the test runs:")
        if self.runner.dry:
            self.runner.show(self.cmd)
            return
        self.timer = threading.Timer(airplane_delay(start_wall, self.route["after"], time.time()), self._go)
        self.timer.daemon = True
        self.timer.start()

    def _go(self):
        self.fired = True
        if self.runner.run(self.cmd, check=False).returncode != 0:
            print("warning: the simulated walk did not start (see the simctl output above)", file=sys.stderr)

    def cancel(self):
        """After the test: an unfired walk never fires, and a running one stops where it is."""
        if self.timer:
            self.timer.cancel()
            self.timer.join()
        if self.fired or self.runner.dry:
            self.runner.run(["xcrun", "simctl", "location", self.udid, "clear"], check=False)


class GeoWalk:
    """An emulator's GPS during the team takes: one `adb emu geo fix` every `every` s along `fixes`, there
    and back, from a thread, until stop(). A single fix just gets sent again and again, so an app that
    only starts listening later still hears where it is. Quiet: it'd print a line a second otherwise."""

    def __init__(self, runner, serial, callsign, fixes, every):
        self.runner, self.serial, self.callsign = runner, serial, callsign
        self.fixes, self.every = fixes, float(every)
        self.done, self.thread = threading.Event(), None

    @classmethod
    def walking(cls, runner, serial, callsign, walk):
        return cls(runner, serial, callsign, walk_fixes(walk["points"], int(walk.get("steps", 40))),
                   walk.get("every", 1.0))

    def start(self):
        if len(self.fixes) > 1:
            self.runner.note(f"{self.callsign} walks {len(self.fixes)} fixes there and back, one every "
                             f"{self.every:g} s, until the takes end, e.g.:")
        else:
            self.runner.note(f"{self.callsign} stays put: the same fix again every {self.every:g} s:")
        self.runner.show(android_geo_cmd(self.serial, *self.fixes[min(1, len(self.fixes) - 1)]))
        if self.runner.dry:
            return
        self.thread = threading.Thread(target=self._walk, daemon=True)
        self.thread.start()

    def _walk(self):
        path = self.fixes + self.fixes[-2:0:-1]
        i = min(1, len(path) - 1)
        while not self.done.wait(self.every):
            subprocess.run(android_geo_cmd(self.serial, *path[i % len(path)]), capture_output=True)
            i += 1

    def stop(self):
        self.done.set()
        if self.thread:
            self.thread.join(timeout=10)


class AndroidRecorder:
    def __init__(self, runner, serial, rec, raw, airplane_at=None, limit=SCREENRECORD_LIMIT):
        self.runner, self.serial, self.rec, self.raw, self.limit = runner, serial, rec, raw, limit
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
        cmd = android_record_cmd(self.serial, self.remote, self.limit)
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
            return True
        marks = []
        log = parse_device_taps(text)
        got_taps = log is not None
        if got_taps:
            marks = convert_taps(log.get("marks", []), self.delta)
            (self.raw / f"{self.rec}.taps.json").write_text(
                json.dumps({"taps": convert_taps(log["taps"], self.delta), "marks": marks}, indent=2) + "\n")
        else:
            print(f"FAILED: {self.rec}: no {ANDROID_TAPS_DIR}/{self.rec}.taps.json on the device", file=sys.stderr)
        extra = {"clockDelta": round(self.delta, 3)}
        if self.cue:
            extra["airplaneWall"] = round(self.cue.wall, 3) if self.cue.wall else None
            warning = airplane_check(self.start_wall, self.cue.wall, marks)
            if warning:
                print(f"warning: {self.rec}: {warning}", file=sys.stderr)
        write_rec_json(self.raw, self.rec, self.start_wall, "android", **extra)
        return got_taps


def start_test(runner, args, shots, rec, recorded, team_code, *, serial=None, callsign=None):
    r = shots["recordings"][rec]
    if r["device"] == "ios":
        env = ios_extra_env(rec, shots, args.fixtures, args.room)
        cmd = xcodebuild_cmd(r["test"], args.ios_udid, args.raw, rec, env)
        log = args.raw / f"{rec}.xcodebuild.log"
    else:
        options = android_args(rec, team_code, companion=not recorded)
        if callsign:
            options["filmCallsign"] = callsign
        cmd = adb_instrument_cmd(serial or args.android_serial, r["test"], options)
        suffix = f".{callsign}" if callsign else ("" if recorded else ".companion")
        log = args.raw / f"{rec}{suffix}.instrument.log"
    runner.show(cmd, suffix=f" > {log}")
    if runner.dry:
        return None
    out = open(log, "w")
    return rec, r["device"], log, out, subprocess.Popen(cmd, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT)


def start_companions(runner, args, shots, companions, team_code):
    """Puts CHARLIE and DELTA (args.extra_serials) at their spots and starts them joining the room,
    unrecorded. Returns [(serial, started test)] for stop_companions."""
    started = []
    for c, serial in zip(companions, args.extra_serials or []):
        lat, lon = c["location"]
        runner.run(android_geo_cmd(serial, lat, lon))
        started.append((serial, start_test(runner, args, shots, COMPANION_TEST, False, team_code,
                                           serial=serial, callsign=c["callsign"])))
    return started


def stop_companions(runner, guests):
    """Film app closed on each guest emulator, then its instrument process reaped."""
    for serial, guest in guests:
        # a starved emulator can sit on this for minutes (2026-11-29, host load ~900), so don't wait forever
        runner.run(["adb", "-s", serial, "shell", "am", "force-stop", ANDROID_FILM_PACKAGE], check=False, timeout=30)
        if guest is not None:
            if guest[-1].poll() is None:
                guest[-1].terminate()
            guest[-1].wait()
            guest[-2].close()


def capture_arrivals(runner, args, shots):
    # A new room and cue directory prevent a previous session from appearing
    # before the opening shot. Each guest joins through the ordinary app UI.
    room_dir = (contextlib.nullcontext(str(args.raw / "arrival-cues")) if runner.dry
                else tempfile.TemporaryDirectory(prefix="arrivals-", dir=args.raw))
    with room_dir as directory:
        stage = argparse.Namespace(**vars(args))
        stage.room = Path(directory) / "room.private"
        code = new_room_code()
        runner.hidden.append(code)
        if not runner.dry:
            stage.room.write_text(code)
        host = start_test(runner, stage, shots, "ios-room-arrivals", True, code)
        guests = []
        try:
            for name, serial in zip(("BRAVO", *EXTRA_CALLSIGNS), [args.android_serial, *args.extra_serials]):
                cue = stage.room.parent / ("admit-" + name)
                runner.note(f"wait for ALPHA's roster cue before {name} joins")
                if not runner.dry:
                    deadline = time.monotonic() + 240
                    while not cue.exists():
                        if host[-1].poll() is not None or time.monotonic() >= deadline:
                            raise RuntimeError(f"iOS capture stopped before {name}'s cue (see {host[2]})")
                        time.sleep(.25)
                guest = start_test(runner, stage, shots, "android-team", False, code,
                                   serial=serial, callsign=name)
                guests.append((serial, guest))
            if host is None or host[-1].wait(timeout=210) == 0:
                return []
            return ["ios-room-arrivals"]
        finally:
            if host is not None:
                if host[-1].poll() is None:
                    host[-1].terminate()
                    host[-1].wait()
                host[-2].close()
            stop_companions(runner, guests)


def record_group(runner, args, shots, group, team_code):
    """Runs one group of takes at the same time. Returns the takes whose test failed."""
    for rec, _ in group:
        take = shots["recordings"][rec]
        if "location" not in take:
            continue
        lat, lon = take["location"]
        if take["device"] == "ios":
            runner.run(["xcrun", "simctl", "privacy", args.ios_udid, "grant", "location", IOS_BUNDLE])
            runner.run(ios_location_cmd(args.ios_udid, lat, lon))
        else:
            runner.run(android_geo_cmd(args.android_serial, lat, lon))
    # CHARLIE and DELTA go first and get a head start, so they're on the map when the recorders start
    companions = team_companions(shots, [rec for rec, _ in group])
    guests, walks = [], []
    try:
        if companions:
            runner.note(f"{' and '.join(c['callsign'] for c in companions)} join unrecorded, on "
                        f"{', '.join(args.extra_serials or [])}")
            guests = start_companions(runner, args, shots, companions, team_code)
            runner.note(f"give them a {COMPANION_HEAD_START} s head start, so they're in the room and on the "
                        "map before the recorders start")
            if not runner.dry:
                time.sleep(COMPANION_HEAD_START)
            # everyone else's GPS keeps getting its fix, so a marker never waits on a change of position
            still = [(rec, args.android_serial, "BRAVO") for rec, _ in group
                     if shots["recordings"][rec]["device"] == "android" and "location" in shots["recordings"][rec]]
            for rec, serial, name in still:
                walks.append(GeoWalk(runner, serial, name, [tuple(shots["recordings"][rec]["location"])], 3))
            for c, serial in zip(companions, args.extra_serials or []):
                walks.append(GeoWalk.walking(runner, serial, c["callsign"], c["walk"]) if "walk" in c
                             else GeoWalk(runner, serial, c["callsign"], [tuple(c["location"])], 3))
            for walk in walks:
                walk.start()
        return _record_takes(runner, args, shots, group, team_code)
    finally:
        for walk in walks:
            walk.stop()
        stop_companions(runner, guests)


def _record_takes(runner, args, shots, group, team_code):
    recorders = []
    for rec, recorded in group:
        runner.note(rec if recorded else f"{rec}: runs unrecorded, as the second member of the room")
        if recorded:
            r = shots["recordings"][rec]
            recorder = (IOSRecorder(runner, args.ios_udid, rec, args.raw) if r["device"] == "ios"
                        else AndroidRecorder(runner, args.android_serial, rec, args.raw,
                                             airplane_at=r["airplaneAt"] if rec in AIRPLANE_TAKES else None,
                                             limit=r.get("screenrecordLimit", SCREENRECORD_LIMIT)))
            if not runner.dry:
                for stale in (f"{rec}.rec.json", f"{rec}.taps.json", f"{rec}.orig.mp4"):  # orig: see normalise_ios_take
                    (args.raw / stale).unlink(missing_ok=True)
            recorder.start()
            recorders.append(recorder)
    # a take with a route walks it while the test runs (the fix above is where the walk starts)
    walks = []
    for rec, recorded in group:
        take = shots["recordings"][rec]
        if recorded and take["device"] == "ios" and "route" in take:
            walk = RouteCue(runner, args.ios_udid, take["route"])
            ios_rec = next(r for r in recorders if r.rec == rec)
            walk.start(0.0 if runner.dry else ios_rec.start_wall)
            walks.append(walk)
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
            if rec == "ios-room-arrivals":
                failed.extend(capture_arrivals(runner, args, shots))
            else:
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
        for walk in walks:
            walk.cancel()
        for recorder in recorders:
            recorder.stop()
    for recorder in recorders:
        if not recorder.finish() and recorder.rec not in failed:
            failed.append(recorder.rec)
    failed += check_take_logs(runner, args.raw, runner.hidden, expected_code_logs(group))
    return failed


def expected_code_logs(group):
    """The logs a join code is allowed to turn up in: an iOS room take's xcodebuild log, where XCUITest
    prints the one typeText that enters it."""
    return {f"{rec}.xcodebuild.log" for rec, recorded in group
            if rec.startswith("ios-") and (rec in ROOM_TAKES or rec == "ios-room-arrivals")}


def check_take_logs(runner, raw, codes, expected=()):
    """Scrubs every log in raw/ of join codes, in place. Failures (names only, never the code): a code in
    a log it shouldn't be in, or one still there after the scrub. The expected typeText line in a room
    take's xcodebuild log just gets scrubbed."""
    runner.note("scrub the room code out of the take's logs")
    if runner.dry:
        return []
    logs = sorted(raw.glob("*.log"))
    failed = []
    for log in scrub_logs(logs, codes):
        if log.name not in expected:
            print(f"FAILED: {log.name} had the room code in it (scrubbed now): it shouldn't be there at all",
                  file=sys.stderr)
            failed.append(f"{log.name} (room code)")
    for log in logs:
        if log.exists() and scrub_room_codes(log.read_text(errors="replace"), codes)[1]:
            print(f"FAILED: {log.name} still has the room code in it after scrubbing", file=sys.stderr)
            failed.append(f"{log.name} (room code still there)")
    return failed


def seed_files(runner, args):
    """Copies both fixtures into the film sim's On My iPhone, after the erase and install. --ios-udid has
    already been checked to be the film sim, and files_storage_dir only accepts that sim's own folder."""
    udid = args.ios_udid
    placeholder = (f"{FILES_LOCAL_GROUP}\t<CoreSimulator>/Devices/{udid}/data/Containers/Shared/AppGroup/"
                   "<LocalStorage>")
    text = runner.capture(ios_files_dir_cmd(udid), placeholder)
    try:
        storage = files_storage_dir(text, udid)
    except ValueError as e:
        sys.exit(f"can't seed On My iPhone: {e}")
    runner.run(["mkdir", "-p", str(storage)])
    for name in (GEOPDF, PAPER_PDF):
        runner.run(["cp", str(args.fixtures / name), str(storage / name)])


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
                  if r != "ios-room-arrivals" and ((v["device"] == "ios" and args.ios_udid) or (v["device"] == "android" and args.android_serial))]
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
    if takes & IOS_PAPER_TAKES:
        try:
            paper_points_env(shots["fixtures"]["paperPoints"])
        except ValueError as e:
            sys.exit(str(e))
    if args.dry_run:
        return
    need = []
    if takes & (IOS_GEOPDF_TAKES | IOS_FILES_TAKES) or "android-signal" in takes:
        need.append(args.fixtures / GEOPDF)
    if takes & ({"ios-paper"} | IOS_FILES_TAKES):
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
    ap.add_argument("--extra-serials", "--room-guest-serial", nargs=2, metavar=("CHARLIE", "DELTA"),
                    help="two more dedicated film emulators (TacMap_Film_API_36_B, _C): they join after BRAVO "
                         "in ios-room-arrivals, and as unrecorded members for the v2 team takes")
    ap.add_argument("--only", nargs="+", metavar="REC",
                    help="recordings from shots.json (default: all for the given devices)")
    ap.add_argument("--fresh-install", action="store_true",
                    help="Android: reinstall the separate com.tacmap.film first (iOS takes always start "
                         "from an erased film simulator)")
    ap.add_argument("--new-room", action="store_true", help="write a fresh room code to --room")
    ap.add_argument("--normalise-ios", nargs="+", metavar="REC",
                    help="offline: give these existing iOS takes the CFR copy new takes get (keeps <rec>.orig.mp4, "
                         "adds dtsLag to rec.json), then stop")
    ap.add_argument("--scrub-logs", action="store_true",
                    help="offline: replace any join code in the capture folder's logs with a placeholder, then stop")
    ap.add_argument("--dry-run", action="store_true", help="print the command sequence, run nothing")
    ap.add_argument("--raw", type=Path, default=FILM / "raw")
    ap.add_argument("--fixtures", type=Path, default=FILM / "fixtures")
    ap.add_argument("--room", type=Path, default=FILM / "room.private")
    ap.add_argument("--shots", type=Path, default=HERE / "shots.json")
    args = ap.parse_args(argv)
    for name in ("raw", "fixtures", "room"):
        setattr(args, name, getattr(args, name).resolve())
    if args.simctl_devices_json and not args.dry_run:
        ap.error("--simctl-devices-json is only for --dry-run: a real run must ask simctl, never a saved file")
    runner = Runner(args.dry_run)

    if args.scrub_logs:
        codes = [args.room.read_text().strip()] if args.room.exists() else []
        logs = sorted(p for d in args.raw.parent.glob("raw*") if d.is_dir() for p in d.glob("*.log"))
        leaked = [] if args.dry_run else scrub_logs(logs, codes)
        print(f"scrubbed {len(leaked)} of {len(logs)} logs" + "".join(f"\n  {p}" for p in leaked))
        return 0
    if args.normalise_ios:
        bad = []
        for rec in args.normalise_ios:
            ok, lag = normalise_ios_take(runner, args.raw, rec)
            if not ok:
                bad.append(rec)
            meta_path = args.raw / f"{rec}.rec.json"
            runner.note(f"add dtsLag and timebase to {meta_path}")
            if not args.dry_run and lag is not None:
                meta = {**json.loads(meta_path.read_text()), **normalised_meta(rec, lag)}
                meta_path.write_text(json.dumps(meta, indent=2) + "\n")
                print(f"{rec}: dts trailed pts by {lag:.3f} s; {rec}.mp4 is now CFR 30 fps timed by pts")
        if bad:
            sys.exit("couldn't normalise: " + ", ".join(bad))
        return 0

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
    shots = json.loads(args.shots.read_text())
    chosen = selection(ap, args, shots)
    arrivals = "ios-room-arrivals" in chosen
    # CHARLIE and DELTA: the arrivals roster, or a team take's shots.json "companions"
    extras = arrivals or bool(team_companions(shots, chosen))
    if extras and (not args.android_serial or not args.extra_serials
                   or len({args.android_serial, *args.extra_serials}) != 3):
        ap.error("ios-room-arrivals and the v2 team takes need three distinct film emulator serials via "
                 "--android-serial and --extra-serials (CHARLIE, DELTA)")
    if args.extra_serials and not extras:
        ap.error("--extra-serials is only for ios-room-arrivals and the v2 team takes")
    groups = plan_groups(chosen, android=bool(args.android_serial))
    preflight(args, shots, groups)
    takes = [(rec, recorded) for g in groups for rec, recorded in g]
    ios = any(shots["recordings"][r]["device"] == "ios" for r, _ in takes)
    android = any(shots["recordings"][r]["device"] == "android" for r, _ in takes)
    located_devices = {shots["recordings"][r]["device"] for r, _ in takes if "location" in shots["recordings"][r]}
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
    android_serials = [args.android_serial, *args.extra_serials] if extras else ([args.android_serial] if android else [])
    for serial, expected in zip(android_serials, FILM_AVDS):
        if extras or "android" in located_devices:
            avd = runner.capture(["adb", "-s", serial, "emu", "avd", "name"], expected)
            if not avd or avd.splitlines()[0].strip() != expected:
                sys.exit(f"The team take requires {expected} on {serial}")
    if android_serials:
        runner.run(android_build_cmd(), cwd=ROOT / "android")
    if ios:
        for cmd in film_prepare_cmds(args.ios_udid):
            runner.run(cmd, check="shutdown" not in cmd)  # already shut down is fine
        runner.run(ios_install_cmd(args.ios_udid, ios_app))  # the erase removed the app: a genuine new trial
        for cmd in ios_keyboard_tip_cmds(args.ios_udid):
            runner.run(cmd, check=False)  # only cosmetic: a take with the tip on screen gets trimmed
        if any(r in IOS_FILES_TAKES for r, _ in takes):
            seed_files(runner, args)
    fixes = [(37.774, -122.445), (37.775, -122.443), (37.773, -122.447)]  # arrivals: BRAVO, CHARLIE, DELTA
    for serial, (lat, lon) in zip(android_serials, fixes):
        for cmd in android_install_cmds(serial, fresh=args.fresh_install):
            # only the installs must work: the film app may not be there to uninstall, and the compile only
            # makes the first launch quicker
            runner.run(cmd, check=cmd[3] == "install")
        if serial == args.android_serial and "android-signal" in chosen:
            runner.run(android_push_fixture_cmd(serial), stdin_path=args.fixtures / GEOPDF)
        if arrivals or any(r in ROOM_TAKES and shots["recordings"][r]["device"] == "android" for r, _ in takes):
            runner.run(android_reverse_cmd(serial))
        if arrivals:
            runner.run(android_geo_cmd(serial, lat, lon))

    failed = []
    try:
        if ios:
            runner.run(ios_status_bar_cmd(args.ios_udid))
        for group in groups:
            failed += record_group(runner, args, shots, group, team_code)
    finally:
        if ios:
            if "ios" in located_devices:
                runner.run(["xcrun", "simctl", "location", args.ios_udid, "clear"], check=False)
            runner.run(ios_status_bar_clear_cmd(args.ios_udid), check=False)
    if failed:
        sys.exit("failed takes: " + ", ".join(failed))
    return 0


if __name__ == "__main__":
    sys.exit(main())
