#!/usr/bin/env python3
"""First form look at a "New exercise" clip in the receiver's inbox.

    python3 tools/agent/first_look.py $MOTCAP_DIR/inbox/20261222_101500

Reads <stem>.pose.json (the phone's skeleton), <stem>.json (sidecar: camera view, gravity) and
<stem>.mp4, and writes into <clip>/analysis/:

    first_look.json   every number below, for tools and agents
    first_look.md     the same for people: what moves, ranges, rhythm, what is hard to see
    angles.png        the joint angles that move most, over time
    frames/*.jpg      a few frames with the skeleton drawn: start, middle, end and the
                      extremes of the main movement (named <t>s_<why>.jpg)
    sheet.jpg         those frames side by side

No judgement of form is made here: it is the material for the conversation (see prompt.md)
that turns the clip into a form recipe (recipe_tool.py).
"""

import argparse
import json
import math
import sys
from pathlib import Path

import numpy as np

SIDES = ("left", "right")
# Hinge angles (a, vertex, b) per side.
ANGLES = {
    "elbow": ("shoulder", "elbow", "wrist"),
    "shoulder": ("elbow", "shoulder", "hip"),
    "hip": ("shoulder", "hip", "knee"),
    "knee": ("hip", "knee", "ankle"),
    "ankle": ("knee", "ankle", "foot_index"),
}
# Segments against gravity-up (0° = pointing up, 180° = down) per side.
SEGMENTS = {
    "upper_arm": ("shoulder", "elbow"),
    "forearm": ("elbow", "wrist"),
    "thigh": ("hip", "knee"),
    "shin": ("knee", "ankle"),
}
BONES = [("left_shoulder", "right_shoulder"), ("left_hip", "right_hip")] + [
    (f"{s}_{a}", f"{s}_{b}") for s in SIDES for a, b in
    [("shoulder", "elbow"), ("elbow", "wrist"), ("shoulder", "hip"), ("hip", "knee"), ("knee", "ankle"),
     ("ankle", "foot_index"), ("ankle", "heel")]
]
MIN_VIS = 0.5
EDGE = 0.03


def load(clip: Path):
    stem = clip.name
    pose = json.loads((clip / f"{stem}.pose.json").read_text())
    side = json.loads((clip / f"{stem}.json").read_text()) if (clip / f"{stem}.json").exists() else {}
    names = pose["landmark_names"]
    n = len(pose["frames"])
    t = np.array([f["t"] for f in pose["frames"]])
    xyv = np.full((n, len(names), 3), np.nan)
    for i, f in enumerate(pose["frames"]):
        if f.get("xy"):
            xyv[i] = np.array(f["xy"], dtype=float).reshape(-1, 3)
    return stem, pose, side, names, t, xyv


def gravity_down(side: dict) -> np.ndarray:
    d = ((side.get("gravity") or {}).get("summary") or {}).get("image_down")
    if d and len(d) == 2 and math.hypot(*d) > 0.5:
        return np.array(d) / math.hypot(*d)
    return np.array([0.0, 1.0])


def angle(a, v, b):
    v1, v2 = a - v, b - v
    c = (v1 * v2).sum(1) / (np.linalg.norm(v1, axis=1) * np.linalg.norm(v2, axis=1))
    return np.degrees(np.arccos(np.clip(c, -1, 1)))


def lpf(x: np.ndarray, fs: float, hz: float = 3.0) -> np.ndarray:
    """Gap-filled zero-phase low-pass (scipy when present, else a moving average)."""
    x = x.copy()
    ok = np.isfinite(x)
    if ok.sum() < 8:
        return np.full_like(x, np.nan)
    x[~ok] = np.interp(np.flatnonzero(~ok), np.flatnonzero(ok), x[ok])
    try:
        from scipy.signal import butter, filtfilt
        b, a = butter(4, min(hz / (fs / 2), 0.95))
        return filtfilt(b, a, x)
    except Exception:
        k = max(1, int(fs / hz / 2))
        return np.convolve(np.pad(x, k, mode="edge"), np.ones(2 * k + 1) / (2 * k + 1), mode="valid")


def peaks(x: np.ndarray, prominence: float, distance: int) -> list[int]:
    try:
        from scipy.signal import find_peaks
        return list(find_peaks(x, prominence=prominence, distance=max(1, distance))[0])
    except Exception:
        out = [i for i in range(1, len(x) - 1) if x[i] > x[i - 1] and x[i] >= x[i + 1]]
        return [i for i in out if x[i] - min(x[max(0, i - distance):i + distance + 1]) >= prominence]


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("clip", type=Path, help="inbox/<stem> folder (or any folder with <stem>.pose.json)")
    ap.add_argument("--frames", type=int, default=7, help="frames to render (default 7)")
    args = ap.parse_args()
    clip = args.clip.expanduser().resolve()
    stem, pose, side, names, t, xyv = load(clip)
    idx = {nm: j for j, nm in enumerate(names)}
    n = len(t)
    fs = (n - 1) / (t[-1] - t[0]) if n > 1 and t[-1] > t[0] else pose.get("sample_fps", 15.0)
    W, H = pose["width"], pose["height"]
    down = gravity_down(side)
    out = clip / "analysis"
    (out / "frames").mkdir(parents=True, exist_ok=True)

    def P(name):  # (n, 2), NaN where unseen or out of frame
        p = xyv[:, idx[name], :2].copy()
        v = xyv[:, idx[name], 2]
        bad = ~(v >= MIN_VIS) | (p[:, 0] < EDGE * W) | (p[:, 0] > (1 - EDGE) * W) | (p[:, 1] < EDGE * H) | (p[:, 1] > (1 - EDGE) * H)
        p[bad] = np.nan
        return p

    # Visibility: how often each joint is usable, per side.
    seen = {}
    for nm in names:
        p = P(nm)
        seen[nm] = float(np.isfinite(p[:, 0]).mean())
    side_score = {s: np.mean([seen[f"{s}_{j}"] for j in ("shoulder", "elbow", "wrist", "hip", "knee", "ankle")]) for s in SIDES}

    sh = (xyv[:, idx["left_shoulder"], :2] + xyv[:, idx["right_shoulder"], :2]) / 2
    hp = (xyv[:, idx["left_hip"], :2] + xyv[:, idx["right_hip"], :2]) / 2
    torso_px = float(np.nanmedian(np.linalg.norm(sh - hp, axis=1)))
    up = -down

    series: dict[str, np.ndarray] = {}
    for s in SIDES:
        for key, (a, v, b) in ANGLES.items():
            series[f"{s}_{key}_angle"] = angle(P(f"{s}_{a}"), P(f"{s}_{v}"), P(f"{s}_{b}"))
        for key, (a, b) in SEGMENTS.items():
            d = P(f"{s}_{b}") - P(f"{s}_{a}")
            c = (d @ up) / np.linalg.norm(d, axis=1)
            series[f"{s}_{key}_vs_up"] = np.degrees(np.arccos(np.clip(c, -1, 1)))
    d = hp - sh
    series["torso_vs_down"] = np.degrees(np.arccos(np.clip((d @ down) / np.linalg.norm(d, axis=1), -1, 1)))
    series["hips_below_shoulders_torso"] = (d @ down) / torso_px
    lw, rw = xyv[:, idx["left_wrist"], :2], xyv[:, idx["right_wrist"], :2]
    ls, rs = xyv[:, idx["left_shoulder"], :2], xyv[:, idx["right_shoulder"], :2]
    if side.get("camera_view") != "side":  # left-right spacing means nothing side-on
        series["wrist_separation_sw"] = np.linalg.norm(lw - rw, axis=1) / np.nanmedian(np.linalg.norm(ls - rs, axis=1))
    series["wrists_below_shoulders_torso"] = (((lw + rw) / 2 - sh) @ down) / torso_px

    # The core: the middle 70% of the span with pose, so walking in, setting up and stepping
    # away don't count as the exercise's range.
    with_pose = np.flatnonzero(np.isfinite(xyv[:, idx["left_shoulder"], 0]))
    c0, c1 = (with_pose[0], with_pose[-1]) if len(with_pose) else (0, n - 1)
    core = slice(int(c0 + 0.15 * (c1 - c0)), int(c1 - 0.15 * (c1 - c0)) + 1)

    # Motion per series over the core: robust range, smoothed; periodicity from autocorrelation.
    stats = {}
    smooth = {}
    for k, x in series.items():
        ok = np.isfinite(x)
        if ok.mean() < 0.4 or np.isfinite(x[core]).sum() < 10:
            stats[k] = {"seen": round(float(ok.mean()), 2)}
            continue
        xs = lpf(x, fs)
        smooth[k] = xs
        p5, p50, p95 = np.nanpercentile(x[core], [5, 50, 95])
        st = {"seen": round(float(ok.mean()), 2), "p5": round(float(p5), 2), "median": round(float(p50), 2),
              "p95": round(float(p95), 2), "range": round(float(p95 - p5), 2)}
        z = xs[core] - xs[core].mean()
        ac = np.correlate(z, z, "full")[len(z) - 1:]
        if ac[0] > 0:
            ac = ac / ac[0]
            # The rhythm: the highest autocorrelation peak after it first drops below zero.
            neg = np.flatnonzero(ac < 0)
            lo, hi = (int(neg[0]) if len(neg) else len(ac)), min(len(ac) - 1, int(15 * fs))
            cand = [j for j in range(max(lo, 1), hi) if ac[j] >= ac[j - 1] and ac[j] >= ac[j + 1]]
            if cand:
                j = max(cand, key=lambda j: ac[j])
                st["period_s"] = round(float(j / fs), 2)
                st["periodicity"] = round(float(ac[j]), 2)
        stats[k] = st

    def score(k):
        """Range on a common footing (90° ~ 1 torso length ~ 2 shoulder widths), times how
        rhythmic and how well seen it is: the main movement moves a lot, repeats and is seen."""
        st = stats[k]
        unit = 90.0 if not k.endswith(("_torso", "_sw")) else (1.0 if k.endswith("_torso") else 2.0)
        return st["range"] / unit * max(st.get("periodicity", 0.0), 0.15) ** 2 * st["seen"]

    ranked = sorted((k for k in smooth), key=lambda k: -score(k))
    main_k = ranked[0] if ranked else None
    reps = []
    if main_k:
        x = smooth[main_k]
        prom = 0.4 * stats[main_k]["range"]
        dist = int(0.8 * fs)
        inside = lambda i: core.start <= i < core.stop
        hi_i = [i for i in peaks(x, prom, dist) if inside(i)]
        lo_i = [i for i in peaks(-x, prom, dist) if inside(i)]
        reps = {"measure": main_k, "highs_t": [round(float(t[i]), 2) for i in hi_i], "lows_t": [round(float(t[i]), 2) for i in lo_i]}
        n_cyc = max(len(hi_i), len(lo_i))
        if n_cyc >= 2:
            ks = sorted(hi_i if len(hi_i) >= len(lo_i) else lo_i)
            reps["count_guess"] = n_cyc
            reps["mean_period_s"] = round(float(np.mean(np.diff(t[ks]))), 2)

    # Active span: where the main measure moves (smoothed speed above 15% of its 95th pct).
    active = None
    if main_k:
        sp = np.abs(np.gradient(smooth[main_k])) * fs
        thr = 0.15 * np.nanpercentile(sp, 95)
        mv = np.flatnonzero(sp > thr)
        if len(mv):
            active = [round(float(t[mv[0]]), 2), round(float(t[mv[-1]]), 2)]

    # Frames: start/middle/end of the active span plus the main measure's extremes.
    picks: list[tuple[float, str]] = []
    a0, a1 = float(t[core.start]), float(t[min(core.stop, n) - 1])
    picks += [(a0, "core_start"), (a1, "core_end")]
    if not (isinstance(reps, dict) and reps.get("highs_t")):
        picks.append(((a0 + a1) / 2, "middle"))
    if isinstance(reps, dict):
        for tt in reps.get("highs_t", [])[:3]:
            picks.append((tt, "high"))
        for tt in reps.get("lows_t", [])[:3]:
            picks.append((tt, "low"))
    if not picks:
        picks = [(float(t[int(n * q)]), "q") for q in (0.2, 0.5, 0.8)]
    picks = sorted(picks)[: args.frames + 1]
    frames = render(clip / f"{stem}.mp4", t, xyv, names, picks, out / "frames", series, main_k)
    if frames:
        sheet(frames, out / "sheet.jpg")
    plot(t, series, ranked[:6], out / "angles.png", stats)

    report = {
        "clip": stem,
        "drill": side.get("drill"), "camera_view": side.get("camera_view"), "lens": side.get("lens"),
        "duration_s": round(float(t[-1]), 2), "fps": round(float(fs), 1), "frames_with_pose": int(np.isfinite(xyv[:, 0, 0]).sum()),
        "gravity_down_image": [round(float(v), 4) for v in down], "gravity_from_sidecar": bool(((side.get("gravity") or {}).get("summary"))),
        "torso_px": round(torso_px, 1),
        "near_side": max(side_score, key=side_score.get), "side_visibility": {k: round(float(v), 2) for k, v in side_score.items()},
        "joints_seen": {k: round(v, 2) for k, v in seen.items() if not k.startswith(("left_eye", "right_eye", "mouth", "left_pinky", "right_pinky", "left_thumb", "right_thumb", "left_index", "right_index"))},
        "active_s": active,
        "core_s": [round(float(t[core.start]), 2), round(float(t[min(core.stop, n) - 1]), 2)],
        "moves_most": ranked[:8],
        "main_movement": reps,
        "series": stats,
        "frames": [str(f.relative_to(clip)) for f in frames],
    }
    (out / "first_look.json").write_text(json.dumps(report, indent=2) + "\n")
    (out / "first_look.md").write_text(markdown(report))
    print(out / "first_look.md")


def render(video: Path, t, xyv, names, picks, outdir: Path, series, main_k) -> list[Path]:
    try:
        import cv2
    except ImportError:
        print("cv2 missing: no frames", file=sys.stderr)
        return []
    cap = cv2.VideoCapture(str(video))
    if not cap.isOpened():
        print(f"cannot open {video}", file=sys.stderr)
        return []
    idx = {nm: j for j, nm in enumerate(names)}
    files = []
    for tt, why in picks:
        cap.set(cv2.CAP_PROP_POS_MSEC, tt * 1000)
        ok, img = cap.read()
        if not ok:
            continue
        i = int(np.argmin(np.abs(t - tt)))
        pts = xyv[i]
        # The pose is in the upright frame; OpenCV applies the stored rotation by default.
        for a, b in BONES:
            pa, pb = pts[idx[a]], pts[idx[b]]
            if np.all(np.isfinite(pa[:2])) and np.all(np.isfinite(pb[:2])):
                col = (0, 255, 0) if min(pa[2], pb[2]) >= MIN_VIS else (0, 165, 255)
                cv2.line(img, (int(pa[0]), int(pa[1])), (int(pb[0]), int(pb[1])), col, 4)
        for nm in idx:
            p = pts[idx[nm]]
            if np.all(np.isfinite(p[:2])) and not nm.startswith(("left_eye", "right_eye", "mouth")):
                cv2.circle(img, (int(p[0]), int(p[1])), 7, (255, 255, 255), -1)
        label = f"{tt:.1f}s {why}"
        if main_k:
            v = series[main_k][i]
            if np.isfinite(v):
                label += f"  {main_k} {v:.0f}"
        cv2.rectangle(img, (0, 0), (img.shape[1], 60), (0, 0, 0), -1)
        cv2.putText(img, label, (12, 44), cv2.FONT_HERSHEY_SIMPLEX, 1.3, (0, 255, 255), 3)
        f = outdir / f"{tt:06.2f}s_{why}.jpg"
        h = 960
        img = cv2.resize(img, (int(img.shape[1] * h / img.shape[0]), h))
        cv2.imwrite(str(f), img, [cv2.IMWRITE_JPEG_QUALITY, 85])
        files.append(f)
    cap.release()
    return files


def sheet(frames: list[Path], dest: Path) -> None:
    import cv2
    imgs = [cv2.imread(str(f)) for f in frames]
    h = 480
    imgs = [cv2.resize(im, (int(im.shape[1] * h / im.shape[0]), h)) for im in imgs if im is not None]
    if imgs:
        cv2.imwrite(str(dest), np.hstack(imgs), [cv2.IMWRITE_JPEG_QUALITY, 85])


def plot(t, series, keys, dest: Path, stats) -> None:
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        return
    fig, axes = plt.subplots(len(keys) or 1, 1, figsize=(10, 1.8 * max(1, len(keys))), sharex=True)
    axes = np.atleast_1d(axes)
    for ax, k in zip(axes, keys):
        ax.plot(t, series[k], lw=1)
        ax.set_ylabel(k.replace("_", " "), fontsize=7)
        st = stats[k]
        ax.set_title(f"{k}: {st.get('p5')}–{st.get('p95')}" + (f", period {st['period_s']} s" if "period_s" in st else ""), fontsize=8, loc="left")
    axes[-1].set_xlabel("s")
    fig.tight_layout()
    fig.savefig(dest, dpi=110)
    plt.close(fig)


def markdown(r: dict) -> str:
    L = [f"# First look: {r['clip']}", ""]
    L.append(f"- {r['duration_s']} s at {r['fps']} fps, pose in {r['frames_with_pose']} frames; "
             f"camera view tagged `{r['camera_view']}`, {r['lens']} lens")
    L.append(f"- gravity: {'from the sidecar' if r['gravity_from_sidecar'] else 'not recorded (assumed level)'}; "
             f"torso {r['torso_px']} px")
    L.append(f"- near side: {r['near_side']} (usable joints: left {r['side_visibility']['left']:.0%}, right {r['side_visibility']['right']:.0%})")
    if r["active_s"]:
        L.append(f"- moving from {r['active_s'][0]} s to {r['active_s'][1]} s")
    poor = [k for k, v in r["joints_seen"].items() if v < 0.5 and not k.startswith(("left_ear", "right_ear", "nose"))]
    if poor:
        L.append(f"- hard to see (usable in < 50% of frames): {', '.join(sorted(poor))}")
    L.append(f"- ranges and rhythm below are over the core, {r['core_s'][0]}–{r['core_s'][1]} s (middle 70%)")
    L += ["", "## What moves most", "", "| measure | seen | p5 | median | p95 | range | period s | periodicity |", "|---|---|---|---|---|---|---|---|"]
    for k in r["moves_most"]:
        s = r["series"][k]
        L.append(f"| {k} | {s['seen']:.0%} | {s.get('p5')} | {s.get('median')} | {s.get('p95')} | {s.get('range')} | {s.get('period_s', '')} | {s.get('periodicity', '')} |")
    m = r["main_movement"]
    if m:
        L += ["", "## Main movement", "", f"- measure: `{m['measure']}`",
              f"- highs at {m['highs_t']} s", f"- lows at {m['lows_t']} s"]
        if "count_guess" in m:
            L.append(f"- about {m['count_guess']} cycles, one every {m['mean_period_s']} s")
        else:
            L.append("- no clear repetition: a hold, a single movement or a flow")
    L += ["", "## Frames", ""] + [f"- {f}" for f in r["frames"]]
    L += ["", "Angles: hinge angles are interior (180 = straight). `*_vs_up`: segment from its upper joint, 0 = pointing up, "
          "180 = hanging down. Torso units: shoulder-to-hip length.", ""]
    return "\n".join(L)


if __name__ == "__main__":
    main()
