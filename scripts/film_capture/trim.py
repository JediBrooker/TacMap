#!/usr/bin/env python3
"""Trim raw screen recordings into film clips and write the clip manifest.

    python3 scripts/film_capture/trim.py --app-version "3.1 (42)"

Inputs per recording in --raw: <rec>.mp4, <rec>.rec.json, <rec>.taps.json.
Segments inside a clip are joined with 0.2 s crossfades (xfade), so a clip is shorter than its segments summed. Cuts come from shots.json. A clip with alignWith names its own "recording" and
takes the other clip's segments, shifted by the recordings' start difference. Output: <out>/<clipId>.mp4 and <out>/manifest.json.
A recording's start is its startWall plus shots.json "startLag" (default 0): how long after startWall the
recorder's first frame really was. Taps and alignWith both use that start.

--only CLIP ... re-cuts just those clips and keeps every other entry of the existing manifest.json as it is
(handy when one new take lands and the other clips' raw takes, or their manifest commits, shouldn't move).
"""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
FPS = 30


XFADE_FRAMES = 6  # 0.2 s at 30 fps
# Remotion re-encodes for the final renders anyway, so 23 is plenty and keeps the repo clips small
CRF = 23


def _seg_len(s):
    return (s["to"] - s["from"]) / s["speed"]


def _fade(xfade_frames):
    return xfade_frames / FPS


def output_duration(segments, xfade_frames=XFADE_FRAMES):
    """Total clip length: every join eats one crossfade's worth of overlap."""
    return sum(_seg_len(s) for s in segments) - (len(segments) - 1) * _fade(xfade_frames)


def to_output_time(t_rec, recording, segments, xfade_frames=XFADE_FRAMES):
    """Clip time of a recording time, or None if that moment was cut."""
    base = 0.0
    for k, s in enumerate(segments):
        if s["recording"] == recording and s["from"] <= t_rec < s["to"]:
            # segment k starts k fades early because each join overlaps the one before it
            return base + (t_rec - s["from"]) / s["speed"] - k * _fade(xfade_frames)
        base += _seg_len(s)
    return None


def cut_times(segments, xfade_frames=XFADE_FRAMES):
    """Middle of each crossfade, in clip time."""
    d = _fade(xfade_frames)
    out, base = [], 0.0
    for k, s in enumerate(segments[:-1], start=1):
        base += _seg_len(s)
        out.append(base - k * d + d / 2)
    return out


def clip_taps(taps, start_wall, tap_offset, recording, segments):
    out = []
    for tap in taps:
        t = to_output_time(tap["wall"] - start_wall + tap_offset, recording, segments)
        if t is not None:
            out.append({"t": round(t, 3), "x": tap["x"], "y": tap["y"]})
    return out


def video_start(meta, recording_cfg):
    """Host time of the video's t=0: startWall plus the recording's startLag."""
    return meta["startWall"] + recording_cfg.get("startLag", 0.0)


def aligned_segments(segments, primary_start_wall, secondary_start_wall, secondary_recording):
    shift = primary_start_wall - secondary_start_wall
    return [{"recording": secondary_recording, "from": s["from"] + shift, "to": s["to"] + shift,
             "speed": s["speed"]} for s in segments]


def _num(x):
    return format(x, ".6f").rstrip("0").rstrip(".")


def ffmpeg_filter(segments, input_index, width=1080, xfade_frames=XFADE_FRAMES):
    d = _fade(xfade_frames)
    if len(segments) > 1:
        for i, s in enumerate(segments):
            if _seg_len(s) <= d:
                raise ValueError(f"segment {i} is {_seg_len(s):.3f}s, too short to crossfade ({d:.3f}s)")
    chains = [
        f"[{input_index[s['recording']]}:v]fps={FPS},trim=start={_num(s['from'])}:end={_num(s['to'])},"
        f"setpts=(PTS-STARTPTS)/{_num(s['speed'])},fps={FPS},scale={width}:-2,setsar=1[v{i}]"
        for i, s in enumerate(segments)]
    if len(segments) == 1:
        chains[0] = chains[0][:-len("[v0]")] + "[out]"
        return ";".join(chains)
    # chain the fades: each one starts d before the end of everything stacked so far
    acc, last = 0.0, "v0"
    for k in range(1, len(segments)):
        acc += _seg_len(segments[k - 1])
        offset = acc - k * d
        out = "out" if k == len(segments) - 1 else f"x{k}"
        chains.append(f"[{last}][v{k}]xfade=transition=fade:duration={_num(d)}:offset={_num(offset)}[{out}]")
        last = out
    return ";".join(chains)


def input_args(path):
    # simctl recordings can carry junk dts plus the odd duplicate pts. One dup is enough for ffmpeg's
    # decoder to give up on pts and time frames by dts instead, which put ios-team ~16 s off its
    # taps and marks. Dropping dts on the way in keeps every frame on its real pts.
    return ["-fflags", "+igndts", "-i", str(path)]


def validate_shots(shots, storyboard_clip_ids):
    recs, clips = shots.get("recordings", {}), shots.get("clips", {})
    for rec, r in recs.items():
        if r.get("device") not in ("ios", "android"):
            raise ValueError(f"recording {rec}: device must be ios or android")
        lag = r.get("startLag", 0.0)
        if isinstance(lag, bool) or not isinstance(lag, (int, float)) or not 0 <= lag < 5:
            raise ValueError(f"recording {rec}: startLag must be a number of seconds in [0, 5)")
    for cid, c in clips.items():
        if cid not in storyboard_clip_ids:
            raise ValueError(f"clip {cid} is not in the storyboard")
        align = c.get("alignWith")
        if align:
            if align not in clips:
                raise ValueError(f"clip {cid}: alignWith {align} is not a clip in shots.json")
            if align == cid or clips[align].get("alignWith"):
                raise ValueError(f"clip {cid}: alignWith must name a clip with its own segments")
            if c.get("recording") not in recs:
                raise ValueError(f"clip {cid}: alignWith needs 'recording' naming a known recording")
        for i, s in enumerate(c.get("segments", [])):
            where = f"clip {cid} segment {i}"
            if s["recording"] not in recs:
                raise ValueError(f"{where}: unknown recording {s['recording']}")
            if s["to"] <= s["from"]:
                raise ValueError(f"{where}: to <= from ({s['to']} <= {s['from']})")
            if s["speed"] <= 0:
                raise ValueError(f"{where}: speed must be > 0")
        if not align and not c.get("segments"):
            raise ValueError(f"clip {cid}: no segments and no alignWith")


def clips_to_resolve(clips, only):
    """Clip ids whose segments are needed: the chosen ones plus the primaries they alignWith."""
    if only is None:
        return set(clips)
    unknown = [c for c in only if c not in clips]
    if unknown:
        raise ValueError(f"--only: not a clip in shots.json: {', '.join(unknown)}")
    return set(only) | {clips[c]["alignWith"] for c in only if clips[c].get("alignWith")}


def merge_manifest(existing, cut, order):
    """Clip entries in shots.json order: freshly cut ones win, the rest come from the old manifest.
    Old entries for clips no longer in shots.json are dropped."""
    return {cid: cut[cid] if cid in cut else existing[cid] for cid in order if cid in cut or cid in existing}


def check_bounds(segments, durations, clip="?"):
    """Messages for segments reaching outside [0, recording length]."""
    errs = []
    for i, s in enumerate(segments):
        rec = s["recording"]
        if s["from"] < 0:
            errs.append(f"clip {clip} segment {i}: recording {rec} from={s['from']:g} is before the start")
        if s["to"] > durations[rec] + 1e-6:
            errs.append(f"clip {clip} segment {i}: recording {rec} to={s['to']:g} is past its "
                        f"length {durations[rec]:.3f}")
    return errs


def _probe_duration(path, stream=None):
    cmd = ["ffprobe", "-v", "error"] + (["-select_streams", stream] if stream else []) + [
        "-show_entries", "stream=duration" if stream else "format=duration", "-of", "csv=p=0", str(path)]
    return float(subprocess.run(cmd, capture_output=True, text=True, check=True).stdout.split()[0])


def _storyboard_ids(paths):
    """Union of the clip ids used by every storyboard given (the teaser reuses the full cut's clips)."""
    if isinstance(paths, (str, Path)):
        paths = [paths]
    ids = set()
    for path in paths:
        sb = json.loads(Path(path).read_text())
        ids |= {c for s in sb["shots"] for c in s["clips"]}
    return ids


def _git_commit():
    try:
        return subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True,
                              check=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def _probe_size(path):
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                          "stream=width,height", "-of", "csv=p=0", str(path)],
                         capture_output=True, text=True, check=True).stdout.strip()
    w, h = out.split(",")
    return [int(w), int(h)]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--raw", default=str(ROOT / "ios/build/film-captures/raw"))
    ap.add_argument("--out", default=str(ROOT / "video/website-film/public/clips"))
    ap.add_argument("--shots", default=str(HERE / "shots.json"))
    ap.add_argument("--storyboard", nargs="+", default=[
        str(ROOT / "video/website-film/src/data/storyboard-full.json"),
        str(ROOT / "video/website-film/src/data/storyboard-teaser.json")],
                    help="storyboard files; clip ids are the union of all of them")
    ap.add_argument("--app-version", required=True, help='e.g. "3.1 (42)", recorded in the manifest')
    ap.add_argument("--only", nargs="+", metavar="CLIP",
                    help="cut just these clips; keep the other entries of the existing manifest.json")
    args = ap.parse_args(argv)

    raw, out = Path(args.raw), Path(args.out)
    shots = json.loads(Path(args.shots).read_text())
    try:
        validate_shots(shots, _storyboard_ids(args.storyboard))
    except ValueError as e:
        sys.exit(f"shots.json: {e}")
    recs = shots["recordings"]
    try:
        wanted = clips_to_resolve(shots["clips"], args.only)
    except ValueError as e:
        sys.exit(str(e))
    existing = {}
    if args.only:
        old = out / "manifest.json"
        if not old.exists():
            sys.exit(f"--only keeps the other clips from {old}, which doesn't exist: run without --only first")
        existing = json.loads(old.read_text())["clips"]
    out.mkdir(parents=True, exist_ok=True)
    commit = _git_commit()
    meta, taps_by_rec = {}, {}

    def load(rec):
        if rec not in meta:
            m = raw / f"{rec}.rec.json"
            t = raw / f"{rec}.taps.json"
            for p in (raw / f"{rec}.mp4", m, t):
                if not p.exists():
                    sys.exit(f"missing raw file: {p}")
            meta[rec] = json.loads(m.read_text())
            taps_by_rec[rec] = json.loads(t.read_text())["taps"]
        return meta[rec]

    clips = shots["clips"]
    ordered = sorted(clips, key=lambda c: bool(clips[c].get("alignWith")))  # primaries first
    resolved = {}
    for cid in ordered:
        if cid not in wanted:
            continue
        c = clips[cid]
        if c.get("alignWith"):
            prim = resolved[c["alignWith"]]
            sec = c["recording"]
            segs = aligned_segments(prim["segments"], video_start(load(prim["rec"]), recs[prim["rec"]]),
                                    video_start(load(sec), recs[sec]), sec)
        else:
            segs = c["segments"]
        rec = segs[0]["recording"]
        resolved[cid] = {"segments": segs, "rec": rec}

    # an aligned clip's primary is resolved for its segments, but only the chosen clips get cut
    to_cut = [cid for cid in resolved if args.only is None or cid in args.only]
    durations = {}
    for cid in to_cut:
        for sg in resolved[cid]["segments"]:
            if sg["recording"] not in durations:
                load(sg["recording"])
                durations[sg["recording"]] = _probe_duration(raw / f"{sg['recording']}.mp4")
    errs = [e for cid in to_cut for e in check_bounds(resolved[cid]["segments"], durations, cid)]
    if errs:
        sys.exit("segments out of bounds:\n  " + "\n  ".join(errs))

    manifest = {"version": 1, "fps": FPS, "clips": {}}
    for cid in to_cut:
        r = resolved[cid]
        segs = r["segments"]
        used = list(dict.fromkeys(s["recording"] for s in segs))
        for u in used:
            load(u)
        idx = {u: i for i, u in enumerate(used)}
        dest = out / f"{cid}.mp4"
        cmd = ["ffmpeg", "-v", "error", "-y"]
        for u in used:
            cmd += input_args(raw / f"{u}.mp4")
        cmd += ["-filter_complex", ffmpeg_filter(segs, idx), "-map", "[out]", "-an", "-r", str(FPS),
                "-fps_mode", "cfr", "-c:v", "libx264", "-crf", str(CRF), "-pix_fmt", "yuv420p",
                "-movflags", "+faststart", str(dest)]
        subprocess.run(cmd, check=True)
        expected, probed = output_duration(segs), _probe_duration(dest, "v:0")
        if abs(probed - expected) >= 1 / FPS:
            sys.exit(f"clip {cid}: encoded duration {probed:.3f}s differs from expected {expected:.3f}s")
        rec = r["rec"]
        taps = clip_taps(taps_by_rec[rec], video_start(meta[rec], recs[rec]), recs[rec].get("tapOffset", 0.0), rec, segs)
        manifest["clips"][cid] = {
            "file": f"clips/{cid}.mp4", "device": recs[rec]["device"], "size": _probe_size(dest),
            "duration": round(probed, 3), "placeholder": False,
            "cuts": [round(t, 3) for t in cut_times(segs)], "taps": taps,
            "source": {"recordedAt": datetime.fromtimestamp(meta[rec]["startWall"], timezone.utc)
                       .strftime("%Y-%m-%dT%H:%M:%SZ"),
                       "appVersion": args.app_version, "commit": commit}}
        print(f"{cid}: {manifest['clips'][cid]['duration']}s, {len(taps)} taps")
    if args.only:
        manifest["clips"] = merge_manifest(existing, manifest["clips"], ordered)
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")


if __name__ == "__main__":
    main()
