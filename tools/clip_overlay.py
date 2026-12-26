#!/usr/bin/env python3
"""Make overlay.json, the small file motcap draws over a clip already on the phone.

    python3 tools/clip_overlay.py CLIP.pose.json RESULTS_DIR \\
        --leg "rep 1 up=30.20" --leg "rep 1 down=32.47" --leg "rep 2 up=35.75"

RESULTS_DIR is the clip's analysis folder (numbers.json in it). Each --leg gives the second a
part of a rep starts; its name and length are those in numbers.json. The paths are the mean of
both shoulders and of both hips, smoothed over 5 frames, in upright video pixels. Every number is
measured again from the path and must agree with numbers.json, so the line the phone draws is the
one the numbers describe. Then tools/add_results.sh sends the folder to the server.
"""

import argparse
import json
import math
import re
import sys
from pathlib import Path

PARTS = {"shoulders": (11, 12), "hips": (23, 24)}
LEG_RE = re.compile(r"^rep (\d+) (up|down)$")


def tracks(pose: dict, half: int = 2) -> tuple[list, dict]:
    frames = pose["frames"]
    if any(not f.get("xy") for f in frames):
        sys.exit("some frames have no pose; this tool needs every frame")
    def smooth(a, b, k):
        v = [(f["xy"][3 * a + k] + f["xy"][3 * b + k]) / 2 for f in frames]
        return [sum(w) / len(w) for w in (v[max(0, i - half):i + half + 1] for i in range(len(v)))]
    return [f["t"] for f in frames], {p: (smooth(a, b, 0), smooth(a, b, 1)) for p, (a, b) in PARTS.items()}


def measure(x: list, y: list, a: int, b: int, torso: float) -> dict:
    """Area and distances between the path and the straight line joining its lowest and highest end."""
    lo, hi = (a, b) if y[a] > y[b] else (b, a)
    slope = (x[hi] - x[lo]) / (y[hi] - y[lo])
    off = [x[i] - (x[lo] + slope * (y[i] - y[lo])) for i in range(a, b + 1)]
    area = sum((abs(off[k]) + abs(off[k + 1])) / 2 * abs(y[a + k + 1] - y[a + k]) for k in range(b - a))
    return {"area_pct_torso2": area / torso**2 * 100, "mean_off_pct": area / abs(y[hi] - y[lo]) / torso * 100,
            "max_off_pct": max(off, key=abs) / torso * 100}


def build(stem: str, pose: dict, numbers: dict, starts: dict[str, float]) -> dict:
    t, paths = tracks(pose)
    near = lambda s: min(range(len(t)), key=lambda i: abs(t[i] - s))  # noqa: E731
    if set(starts) != set(numbers["legs"]):
        sys.exit(f"legs in numbers.json: {', '.join(numbers['legs'])}; given: {', '.join(starts)}")
    legs = []
    for name, start in sorted(starts.items(), key=lambda s: s[1]):
        m = LEG_RE.match(name)
        if not m:
            sys.exit(f"not a leg name like 'rep 1 up': {name}")
        want = numbers["legs"][name]
        a = near(start)
        b = near(t[a] + want["seconds"])
        leg = {"rep": int(m[1]), "dir": m[2], "t0": t[a], "t1": t[b]}
        for part, (x, y) in paths.items():
            nums = want[f"{part} chord"]
            got = measure(x, y, a, b, numbers["torso_px"])
            for k, v in got.items():
                if not math.isclose(v, nums[k], abs_tol=0.06 if k != "area_pct_torso2" else 0.02):
                    sys.exit(f"{name}, {part}: {k} is {v:.2f} on this path but {nums[k]} in numbers.json; check the start time")
            leg[part] = {**{k: nums[k] for k in got},
                         "path": [[round(t[i], 3), round(x[i], 1), round(y[i], 1)] for i in range(a, b + 1)]}
        legs.append(leg)
    return {"schema": "motcap.overlay.v1", "clip": stem, "width": pose["width"], "height": pose["height"], "legs": legs}


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("pose", type=Path)
    ap.add_argument("results", type=Path)
    ap.add_argument("--leg", action="append", required=True, metavar="NAME=START")
    args = ap.parse_args()
    starts = {n: float(s) for n, s in (leg.rsplit("=", 1) for leg in args.leg)}
    stem = args.results.resolve().name
    if args.pose.name != f"{stem}.pose.json":
        sys.exit(f"{args.pose.name} is not the pose of {stem}")
    out = build(stem, json.loads(args.pose.read_text()), json.loads((args.results / "numbers.json").read_text()), starts)
    dest = args.results / "overlay.json"
    dest.write_text(json.dumps(out, separators=(",", ":")) + "\n")
    print(f"{dest}: {len(out['legs'])} legs, {dest.stat().st_size / 1000:.1f} kB")


if __name__ == "__main__":
    main()
