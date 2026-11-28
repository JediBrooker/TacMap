#!/usr/bin/env python3
"""Record the website film's raw takes on the owner's Mac (runbook: README.md).

    python3 scripts/film_capture/record.py --ios-udid <UDID> --android-serial emulator-5560
    python3 scripts/film_capture/record.py --ios-udid <UDID> --only ios-night ios-paper
    python3 scripts/film_capture/record.py --ios-udid <UDID> --only ios-night --dry-run

Per take: start the screen recorder, run the harness test, stop the recorder
with SIGINT, then write <raw>/<rec>.mp4, <rec>.rec.json and <rec>.taps.json in
the shape trim.py reads. ios-team and android-team are recorded together; for
ios-account the Android team test runs unrecorded so the room has a member.
startWall is host time: iOS when simctl says recording started, Android when
screenrecord is launched. Android taps are moved from the device clock to the
host clock with the delta measured by `adb shell date +%s%N`.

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
IOS_DERIVED = "ios/build/simulator"  # same as ios/scripts/install_simulator.sh
IOS_APP = f"{IOS_DERIVED}/Build/Products/Debug-iphonesimulator/TacticalMaps.app"
# names the container it sits in: restoring the old one over a fresh install would point at the old UUID
IOS_CONTAINER_METADATA = ".com.apple.mobile_container_manager.metadata.plist"
ANDROID_PACKAGE = "com.tacmap"
ANDROID_TEST_CLASS = "com.tacmap.film.FilmCaptureTest"
ANDROID_RUNNER = "com.tacmap.test/androidx.test.runner.AndroidJUnitRunner"
ANDROID_APK = "android/app/build/outputs/apk/debug/app-debug.apk"
ANDROID_TEST_APK = "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
ANDROID_DATA = "files shared_prefs databases no_backup"
ANDROID_TAPS_DIR = "files/film-capture"
GEOPDF = "USGS_SF_North.pdf"
PAPER_PDF = "USGS_SF_North_paper.pdf"
TOGETHER = [("ios-team", "android-team")]
COMPANION = {"ios-account": "android-team"}  # unrecorded second member, so the room lists someone
ROOM_TAKES = {"ios-team", "ios-account", "android-team"}
ROOM_ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ"  # SyncCrypto.generateJoinCode
ROOM_PLACEHOLDER = "<room code>"
STARTED = re.compile(r"recording started", re.I)
ANDROID_KEY_WARNING = (
    "--fresh-install would uninstall com.tacmap on the Android emulator. Android deletes the app's "
    "Keystore key on uninstall, so the tar backup cannot bring its encrypted mission data back. "
    "Ask the owner first; re-run with --android-uninstall-ok only if they agree.")


# ---- command builders --------------------------------------------------------

def ios_record_cmd(udid, path):
    return ["xcrun", "simctl", "io", udid, "recordVideo", "--codec=h264", "--force", str(path)]


def _xcode_common(udid):
    return ["-project", "ios/TacticalMaps.xcodeproj", "-scheme", "TacticalMaps", "-configuration", "Debug",
            "-destination", f"platform=iOS Simulator,id={udid}", "-derivedDataPath", IOS_DERIVED]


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


def ios_container_cmd(udid):
    return ["xcrun", "simctl", "get_app_container", udid, IOS_BUNDLE, "data"]


def ios_backup_cmd(container, dest):
    return ["rsync", "-a", f"{container}/", f"{dest}/"]


def ios_restore_cmds(udid, container, src):
    return [["xcrun", "simctl", "terminate", udid, IOS_BUNDLE],
            ["rsync", "-a", "--delete", f"--exclude=/{IOS_CONTAINER_METADATA}", f"{src}/", f"{container}/"]]


def ios_fresh_install_cmds(udid):
    return [["xcrun", "simctl", "uninstall", udid, IOS_BUNDLE], ["xcrun", "simctl", "install", udid, IOS_APP]]


def android_record_cmd(serial, remote):
    return ["adb", "-s", serial, "shell", "screenrecord", "--bit-rate", "12000000", remote]


def adb_instrument_cmd(serial, test, args):
    cmd = ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-e", "class", f"{ANDROID_TEST_CLASS}#{test}"]
    for k in sorted(args):
        cmd += ["-e", k, shlex.quote(str(args[k]))]  # adb shell hands the line to the device's sh
    return cmd + [ANDROID_RUNNER]


def android_stop_cmd(serial):
    return ["adb", "-s", serial, "shell", "pkill", "-INT", "screenrecord"]


def android_clock_cmd(serial):
    return ["adb", "-s", serial, "shell", "date", "+%s%N"]


def android_build_cmd():
    return ["./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest"]


def android_install_cmds(serial, fresh):
    first = [["adb", "-s", serial, "uninstall", ANDROID_PACKAGE]] if fresh else []
    return first + [["adb", "-s", serial, "install", "-r", ANDROID_APK],
                    ["adb", "-s", serial, "install", "-r", ANDROID_TEST_APK]]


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


def android_args(rec, team_code):
    args = {"filmOutput": ANDROID_TAPS_DIR, "filmRecording": rec}
    if rec in ROOM_TAKES:
        args["teamCode"] = team_code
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
            group.append((COMPANION[rec], False))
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
    return [{**t, "wall": round(t["wall"] - delta, 6)} for t in taps]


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


class AndroidRecorder:
    def __init__(self, runner, serial, rec, raw):
        self.runner, self.serial, self.rec, self.raw = runner, serial, rec, raw
        self.remote = f"/data/local/tmp/film-{rec}.mp4"

    def start(self):
        self.runner.run(["adb", "-s", self.serial, "shell", "run-as", ANDROID_PACKAGE, "rm", "-f",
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

    def stop(self):
        self.runner.run(android_stop_cmd(self.serial), check=False)
        self.runner.note(f"{self.rec}: wait for screenrecord to exit before pulling")
        if not self.runner.dry:
            self.proc.wait(timeout=60)

    def finish(self):
        local = self.raw / f"{self.rec}.mp4"
        self.runner.run(["adb", "-s", self.serial, "pull", self.remote, str(local)])
        self.runner.run(["adb", "-s", self.serial, "shell", "rm", "-f", self.remote], check=False)
        taps_cmd = ["adb", "-s", self.serial, "exec-out", "run-as", ANDROID_PACKAGE, "cat",
                    f"{ANDROID_TAPS_DIR}/{self.rec}.taps.json"]
        text = self.runner.capture(taps_cmd, "")
        self.runner.note(f"write {self.raw / self.rec}.taps.json (device clock -> host clock) and .rec.json")
        if self.runner.dry:
            return
        if text:
            taps = json.loads(text)["taps"]
            (self.raw / f"{self.rec}.taps.json").write_text(
                json.dumps({"taps": convert_taps(taps, self.delta)}, indent=2) + "\n")
        else:
            print(f"warning: no {ANDROID_TAPS_DIR}/{self.rec}.taps.json on the device", file=sys.stderr)
        write_rec_json(self.raw, self.rec, self.start_wall, "android", clockDelta=round(self.delta, 3))


def start_test(runner, args, shots, rec, recorded, team_code):
    r = shots["recordings"][rec]
    if r["device"] == "ios":
        env = ios_extra_env(rec, shots, args.fixtures, args.room)
        cmd = xcodebuild_cmd(r["test"], args.ios_udid, args.raw, rec, env)
        log = args.raw / f"{rec}.xcodebuild.log"
    else:
        cmd = adb_instrument_cmd(args.android_serial, r["test"], android_args(rec, team_code))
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
            device = shots["recordings"][rec]["device"]
            recorder = (IOSRecorder(runner, args.ios_udid, rec, args.raw) if device == "ios"
                        else AndroidRecorder(runner, args.android_serial, rec, args.raw))
            if not runner.dry:
                for stale in (f"{rec}.rec.json", f"{rec}.taps.json"):
                    (args.raw / stale).unlink(missing_ok=True)
            recorder.start()
            recorders.append(recorder)
    failed = []
    try:
        if len(group) > 1:
            runner.note("these tests run at the same time:")
        running = [start_test(runner, args, shots, rec, recorded, team_code) for rec, recorded in group]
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


def backup(runner, args):
    """Copies the existing app data once. It goes to a .partial name and is renamed into place only after it
    validates. A valid backup is kept and never overwritten; an invalid one stops the run before anything changes."""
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
    if args.android_serial:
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
    if takes & {"ios-offline", "ios-symbols", "ios-night"}:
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
    ap.add_argument("--ios-udid", help="the existing, pinned iPhone simulator")
    ap.add_argument("--android-serial", help="the existing emulator, e.g. emulator-5560")
    ap.add_argument("--only", nargs="+", metavar="REC",
                    help="recordings from shots.json (default: all for the given devices)")
    ap.add_argument("--fresh-install", action="store_true",
                    help="back up (once), uninstall and install before recording")
    ap.add_argument("--android-uninstall-ok", action="store_true", help="the owner agreed to uninstall the Android app")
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
    runner = Runner(args.dry_run)

    if args.new_room:
        runner.note(f"write a fresh room code to {args.room}")
        if not args.dry_run:
            args.room.parent.mkdir(parents=True, exist_ok=True)
            args.room.write_text(new_room_code() + "\n")
            args.room.chmod(0o600)
        if not (args.ios_udid or args.android_serial):
            return 0
    if not (args.ios_udid or args.android_serial):
        ap.error("give --ios-udid and/or --android-serial")
    if args.restore:
        restore(runner, args)
        return 0
    if args.backup:
        backup(runner, args)
        return 0
    if args.fresh_install and args.android_serial and not args.android_uninstall_ok:
        sys.exit(ANDROID_KEY_WARNING)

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
        runner.run(["xcodegen", "generate", "--quiet"], cwd=ROOT / "ios")
        runner.run(xcodebuild_build_cmd(args.ios_udid))
    if android:
        runner.run(android_build_cmd(), cwd=ROOT / "android")
    if args.fresh_install:
        backup(runner, args)
    if ios and args.fresh_install:
        for cmd in ios_fresh_install_cmds(args.ios_udid):
            runner.run(cmd)
    if android:
        for cmd in android_install_cmds(args.android_serial, fresh=args.fresh_install):
            runner.run(cmd)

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
