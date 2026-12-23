#!/usr/bin/env python3
"""Export parity fixtures for the Kotlin analysis module from the desktop pipeline.

Reads (never writes) the desktop pipeline's folder (--movement) and writes JSON under
analysis/src/test/resources/parity/:

  filters.json         scipy/numpy reference vectors (butter, filtfilt, lpf, savgol,
                       find_peaks, gradient, interp fill)
  extrema/<stem>.json  desktop series.json primary + recipe event params + the
                       cycles/trim the desktop wrote to cycles.json
  angle/<stem>.json    RTMPose shoulder/elbow/wrist tracks + the raw elbow angle and
                       chosen side the desktop wrote to series.json
  pose/<stem>.json     SAM3D shoulder/hip tracks of the pull-up clips + the desktop's
                       torso length estimate from them
  ring/<stem>.json     RTMPose wrist/shoulder/hip tracks of the 2026-12-21 ring circles
                       clips + the desktop ring_circles output (separation, circles)

Before writing an extrema or ring fixture the script re-runs the desktop
``periods_from_primary`` on the same input and checks that it reproduces cycles.json,
so a fixture never encodes output from older desktop code.

Run with a Python that has numpy + scipy:
    python3 tools/export_parity_fixtures.py --movement <pipeline folder> [--only ring]
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
from scipy.signal import butter, filtfilt, find_peaks, savgol_filter

REPO = Path(__file__).resolve().parents[1]
OUT = REPO / "analysis" / "src" / "test" / "resources" / "parity"
SESSION = "videos/calisthenics/2026-12-11"

# (analysis subdir, stem, recipe json under videos/.app/recipes, primary has xy=-y?)
EXTREMA_CASES = [
    ("pull-up-analysis", "1000083176", "pull_up"),
    ("pull-up-analysis", "1000083177", "pull_up"),
    ("pull-up-analysis", "1000083178", "pull_up"),
    ("pull-up-analysis", "1000083181", "pull_up"),
    ("push-up-explore", "1000083183", "push_up"),
    ("recipe-analysis", "1000083194", "pike_push_ups"),
    ("recipe-analysis", "1000083195", "pike_push_ups"),
]

# (stem, recipe, analysis subdir holding the series.json written from these poses)
ANGLE_CASES = [
    ("1000083183", "push_up", "push-up-explore"),
    ("1000083194", "pike_push_ups", "recipe-analysis"),
]
ARM = ["left_shoulder", "left_elbow", "left_wrist", "right_shoulder", "right_elbow", "right_wrist"]

# Ring circles: motcap clips the desktop analysed with RTMPose (commit 2cb2cd1).
RING_SESSION = "videos/calisthenics/2026-12-21"
RING_STEMS = ["20261221_175900", "20261221_180210", "20261221_180404"]
RING_LANDMARKS = ["left_wrist", "right_wrist", "left_shoulder", "right_shoulder", "left_hip", "right_hip"]
RING_REP_KEYS = ["i0", "i_peak", "i1", "t0", "t_peak", "t1", "delta_separation_sw", "wrist_maj",
                 "wrist_maj_l", "wrist_maj_r", "hull_area", "set_hull_area", "hull_area_ratio"]


def fnum(v):
    """JSON-safe float: NaN/inf → null."""
    v = float(v)
    return v if np.isfinite(v) else None


def flist(a):
    return [fnum(v) for v in np.asarray(a, float).reshape(-1)]


def write(path: Path, doc) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(doc, separators=(",", ":")) + "\n", encoding="utf-8")
    print(f"wrote {path.relative_to(REPO)} ({path.stat().st_size // 1024} KiB)")


def event_params(recipe: dict) -> dict:
    ev = recipe["events"]
    p = ev["params"]
    ms = ev.get("motion_start") or {}
    gate = (ev.get("trim") or {}).get("working_gate") or {}
    return {
        "min_prominence": float(p["min_prominence_px"]),
        "min_rep_s": float(p["min_rep_s"]),
        "min_ascent_s": float(p["min_ascent_s"]),
        "min_descent_s": float(p["min_descent_s"]),
        "lpf_hz": float(recipe["signal"]["lpf_hz"]),
        "motion_start_enabled": bool(ms.get("enabled", True)),
        "motion_vel_frac": float(ms.get("vel_frac", 0.18)),
        "motion_hold_s": float(ms.get("hold_s", 0.12)),
        "working_min_deg": float(gate["min_deg"]) if gate.get("min_deg") is not None else None,
        "working_gate_metric": str(gate.get("metric") or "concentric.delta_primary"),
        "working_min_frac_torso": float(gate.get("min_frac_torso", 0.65)),
        "working_fallback_px": float(gate.get("fallback_px", 220.0)),
    }


def cycle_view(c: dict) -> dict:
    return {
        "rep": int(c["rep"]),
        "i0": int(c["i0"]),
        "i_hang": int(c["i_hang"]),
        "i_peak": int(c["i_peak"]),
        "i1": int(c["i1"]),
        "role": str(c["role"]),
        "working": bool(c["working"]),
        "eccentric_dropped": bool(c["eccentric_dropped"]),
        "concentric_delta_primary": float(c["concentric"]["delta_primary"]),
        "eccentric_delta_primary": float(c["eccentric"]["delta_primary"]),
        "concentric_delta_y_up_px": float(c["concentric"]["delta_y_up_px"]),
    }


def export_extrema(movement: Path) -> None:
    from motion.strategies.extrema_cycle import periods_from_primary

    for sub, stem, recipe_id in EXTREMA_CASES:
        d = movement / SESSION / "analysis" / sub / stem
        series = json.loads((d / "series.json").read_text())
        cyc_doc = json.loads((d / "cycles.json").read_text())
        recipe = json.loads((movement / "videos/.app/recipes" / recipe_id / "recipe.json").read_text())
        params = event_params(recipe)
        t = np.asarray(series["t"], float)
        y = np.asarray([np.nan if v is None else v for v in series["y"]], float)
        fps = float(series["fps"])
        landmark_axis = series["primary_kind"] == "landmark_axis"
        # landmark_axis y_up: primary = -image_y, so the chosen landmark's image y is -primary.
        # Angle recipes score delta_y_up_px on the elbow track, which series.json does not
        # keep; their gate uses delta_primary, so the placeholder path is equivalent.
        xy = np.column_stack([np.zeros(len(y)), -y]) if landmark_axis else None

        got = periods_from_primary(y, fps, t=t, xy=xy, **params)
        want = [cycle_view(c) for c in cyc_doc["cycles"]]
        have = [cycle_view(c) for c in got["cycles"]]
        keys = ("i0", "i_hang", "i_peak", "i1", "role", "working", "eccentric_dropped")
        same = len(want) == len(have) and all(
            all(a[k] == b[k] for k in keys) for a, b in zip(want, have)
        )
        if not same:
            sys.exit(f"desktop code no longer reproduces {sub}/{stem}/cycles.json; re-run the desktop job first")

        write(OUT / "extrema" / f"{stem}.json", {
            "source": f"{SESSION}/analysis/{sub}/{stem}",
            "recipe_id": recipe_id,
            "label": series["label"],
            "primary_kind": series["primary_kind"],
            "fps": fps,
            "params": params,
            "t": flist(t),
            "primary": flist(y),
            "xy_from_primary": landmark_axis,
            "expected": {
                # As written by the desktop job (computed from unrounded primary values).
                "cycles": want,
                # The desktop code re-run on this fixture's (4-decimal) primary: exact target.
                "rerun_cycles": have,
                "trim": {k: cyc_doc["trim"].get(k) for k in
                         ("n_working", "n_prep", "set_t0", "set_t1", "dy_min_px", "min_value")},
            },
        })


def export_angles(movement: Path) -> None:
    for stem, recipe_id, sub in ANGLE_CASES:
        poses = json.loads((movement / SESSION / "analysis/pose/rtmpose" / stem / f"{stem}_poses.json").read_text())
        series = json.loads((movement / SESSION / "analysis" / sub / stem / "series.json").read_text())
        recipe = json.loads((movement / "videos/.app/recipes" / recipe_id / "recipe.json").read_text())
        frames = poses["frames"]
        tracks = {name: [] for name in ARM}
        t = []
        for fr in frames:
            t.append(float(fr.get("timestamp_sec")))
            kp = {k["name"]: k for k in (fr.get("keypoints") or []) if isinstance(k, dict)}
            for name in ARM:
                k = kp.get(name)
                tracks[name].append([k["x"], k["y"]] if k else None)
        write(OUT / "angle" / f"{stem}.json", {
            "source": f"{SESSION}/analysis/pose/rtmpose/{stem}",
            "recipe_id": recipe_id,
            "signal": recipe["signal"],
            "fps": float(poses["video"]["fps"]),
            "t": t,
            "tracks": tracks,
            "expected": {"label": series["label"], "degrees": series["y"]},
        })


PULL_UP_POSE_STEMS = ["1000083176", "1000083177", "1000083178", "1000083181"]
TORSO = ["left_shoulder", "right_shoulder", "left_hip", "right_hip"]


def export_pullup_poses(movement: Path) -> None:
    """SAM3D shoulder/hip tracks + the torso length the desktop derives from them."""
    from motion.pose_recipe import tracks_from_stem
    from motion.recipe_analysis import _torso_px

    analysis = movement / SESSION / "analysis"
    for stem in PULL_UP_POSE_STEMS:
        tr = tracks_from_stem(analysis, "sam3d", stem)
        xy = tr["xy_by_landmark"]
        series = json.loads((analysis / "pull-up-analysis" / stem / "series.json").read_text())
        write(OUT / "pose" / f"{stem}.json", {
            "source": f"{SESSION}/analysis/pull-up-analysis/sam3d/{stem}",
            "fps": float(tr["fps"]),
            "t": flist(tr["t"]),
            "tracks": {name: [[fnum(p[0]), fnum(p[1])] if np.isfinite(p).all() else None
                              for p in np.asarray(xy[name], float)] for name in TORSO},
            "expected": {"torso_px": float(_torso_px(xy)), "label": series["label"]},
        })


def export_filters() -> None:
    rng = np.random.default_rng(20261220)
    n = 300
    tt = np.arange(n) / 30.0
    noisy = 40 * np.sin(2 * np.pi * 0.4 * tt) + 8 * np.sin(2 * np.pi * 4.0 * tt) + rng.normal(0, 3, n)
    with_nan = noisy.copy()
    with_nan[[0, 1, 50, 51, 52, 199, n - 1]] = np.nan
    short = noisy[:10].copy()
    edge16 = noisy[:16].copy()

    butter_cases = []
    for cutoff, fs in [(1.5, 15.0), (1.5, 30.0), (3.0, 15.0), (3.0, 30.0), (1.5, 29.97040522385495)]:
        b, a = butter(4, min(0.99, cutoff / (0.5 * fs)), btype="low")
        butter_cases.append({"cutoff": cutoff, "fs": fs, "b": flist(b), "a": flist(a),
                             "filtfilt": flist(filtfilt(b, a, noisy)),
                             "filtfilt16": flist(filtfilt(b, a, edge16))})

    # The desktop lpf(): interp NaNs, Butterworth filtfilt, Savitzky-Golay for short input.
    from motion.hip_fe import lpf
    lpf_cases = [
        {"name": "noisy_1.5_30", "x": flist(noisy), "cutoff": 1.5, "fs": 30.0, "y": flist(lpf(noisy, 1.5, fs=30.0))},
        {"name": "nan_3_30", "x": flist(with_nan), "cutoff": 3.0, "fs": 30.0, "y": flist(lpf(with_nan, 3.0, fs=30.0))},
        {"name": "short_10", "x": flist(short), "cutoff": 1.5, "fs": 15.0, "y": flist(lpf(short, 1.5, fs=15.0))},
    ]

    savgol_cases = []
    for w, p, d, delta in [(5, 2, 0, 1.0), (9, 2, 0, 1.0), (9, 3, 3, 1 / 15.0), (9, 3, 3, 1 / 30.0), (21, 3, 3, 1 / 30.0)]:
        savgol_cases.append({"window": w, "polyorder": p, "deriv": d, "delta": delta,
                             "y": flist(savgol_filter(noisy, w, p, deriv=d, delta=delta))})

    peak_signals = {
        "noisy": noisy,
        "plateaus": np.array([0, 1, 1, 1, 0, 2, 2, 0, 3, 3, 3, 3, 1, 5, 0, 0, 4, 4, 4], float),
        "edges": np.array([5, 1, 2, 1, 3, 3, 0, 2, 6], float),
    }
    peak_cases = []
    for name, x in peak_signals.items():
        for distance, prominence in [(1, None), (5, None), (1, 1.5), (12, 10.0), (3, 0.5)]:
            kwargs = {"distance": distance}
            if prominence is not None:
                kwargs["prominence"] = prominence
            peaks, _ = find_peaks(x, **kwargs)
            peak_cases.append({"signal": name, "distance": distance, "prominence": prominence,
                               "peaks": [int(i) for i in peaks]})

    write(OUT / "filters.json", {
        "signals": {k: flist(v) for k, v in peak_signals.items()} | {"with_nan": flist(with_nan), "edge16": flist(edge16)},
        "butter": butter_cases,
        "lpf": lpf_cases,
        "savgol": savgol_cases,
        "find_peaks": peak_cases,
        "gradient": {"x": flist(noisy[:40]), "y": flist(np.gradient(noisy[:40]))},
    })


def export_ring(movement: Path) -> None:
    """Ring circles: desktop RTMPose tracks in, desktop analyze_tracks output out."""
    from motion.pose_recipe import tracks_from_stem
    from motion.recipe_load import load_recipe_params
    from motion.ring_circles import analyze_tracks

    recipe_path = movement / "videos/.app/recipes/ring_circles/recipe.json"
    body = json.loads(recipe_path.read_text())
    params = load_recipe_params(recipe_path)
    root = movement / RING_SESSION
    for stem in RING_STEMS:
        tracks = tracks_from_stem(root / "analysis", params.pose_detector, stem)
        if tracks is None:
            raise SystemExit(f"no {params.pose_detector} pose for {stem}")
        t = np.asarray(tracks["t"], float)
        fps = float(1.0 / np.median(np.diff(t)))
        xy_by = {k: np.asarray(v, float) for k, v in tracks["xy_by_landmark"].items()}
        out = analyze_tracks(
            t=t, xy_by=xy_by, recipe=body, fps=fps,
            lpf_hz=float(params.lpf_hz),
            min_prominence=float(params.min_prominence_px),
            min_rep_s=float(params.min_rep_s),
            min_ascent_s=float(params.min_ascent_s),
            min_descent_s=float(params.min_descent_s),
            motion_start_enabled=bool(params.motion_start_enabled),
            motion_vel_frac=float(params.motion_vel_frac),
            motion_hold_s=float(params.motion_hold_s),
        )
        # The saved summary must be what the current desktop code gives.
        saved = json.loads((root / "analysis" / params.analysis_subdir / stem / "summary.json").read_text())
        got = [{k: r[k] for k in RING_REP_KEYS} for r in out["reps"]]
        want = [{k: r[k] for k in RING_REP_KEYS} for r in saved["reps"]]
        if got != want:
            raise SystemExit(f"desktop ring_circles output for {stem} differs from its summary.json; re-run it first")
        write(OUT / "ring" / f"{stem}.json", {
            "stem": stem,
            "detector": params.pose_detector,
            "fps": fps,
            "t": flist(t),
            "xy": {name: {"x": flist(xy_by[name][:, 0]), "y": flist(xy_by[name][:, 1])} for name in RING_LANDMARKS},
            "torso_px": out["torso_px"],
            "shoulder_px": out["shoulder_px"],
            "set_hull_area": out["set_hull_area"],
            "separation": flist(out["separation"]),
            "reps": got,
        })


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--movement", type=Path, required=True, help="the desktop pipeline's folder")
    ap.add_argument("--only", choices=["ring"], help="export just this group")
    args = ap.parse_args()
    sys.path.insert(0, str(args.movement / "scripts"))
    if args.only == "ring":
        export_ring(args.movement)
        return 0
    export_filters()
    export_extrema(args.movement)
    export_angles(args.movement)
    export_pullup_poses(args.movement)
    export_ring(args.movement)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
