#!/usr/bin/env python3
"""Make, test and publish form recipes (motcap.form_recipe.v1) for the phone.

    # a starting recipe from a clip's first look (fill in limits and cues after talking it through)
    python3 tools/agent/recipe_tool.py draft INBOX/20261222_101500 --id ring_row --name "Ring row" > ring_row.form.json

    # run it with the phone's own engine on one or more clips: per-rep checks, cues, notes
    python3 tools/agent/recipe_tool.py test ring_row.form.json INBOX/20261222_101500 [more clips…]

    # validate and publish to the receiver's recipes folder (the phone fetches it with
    # Clips › Receiver › Update recipes); the revision goes up when the content changed
    python3 tools/agent/recipe_tool.py write ring_row.form.json [--test CLIP …]

A clip is an inbox folder (inbox/<stem>/), a raw folder file stem (…/raw/<stem>) or a
<stem>.pose.json. Tests run analysis/…/FormEngine through `./gradlew :analysis:formRecipe`,
so what you see here is what the phone will say. Format: tools/agent/README.md.
"""

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
DEFAULT_RECIPES = Path(os.environ.get("MOTCAP_DIR", Path.home() / "motcap")) / "recipes"
SIDED = {"shoulder", "elbow", "wrist", "hip", "knee", "ankle", "foot_index", "heel"}

# first_look series name -> recipe measure (sided names drop their side).
ANGLE_POINTS = {
    "elbow": ["shoulder", "elbow", "wrist"], "shoulder": ["elbow", "shoulder", "hip"],
    "hip": ["shoulder", "hip", "knee"], "knee": ["hip", "knee", "ankle"], "ankle": ["knee", "ankle", "foot_index"],
}
SEGMENT_POINTS = {"upper_arm": ["shoulder", "elbow"], "forearm": ["elbow", "wrist"], "thigh": ["hip", "knee"], "shin": ["knee", "ankle"]}


def clip_files(clip: str) -> tuple[Path, Path | None]:
    """(pose, sidecar) for an inbox folder, a stem path or a pose file."""
    p = Path(clip).expanduser().resolve()
    if p.is_dir():
        pose = p / f"{p.name}.pose.json"
    elif p.name.endswith(".pose.json"):
        pose = p
    else:
        pose = p.parent / f"{p.name}.pose.json"
    if not pose.exists():
        sys.exit(f"no pose file for {clip} (looked for {pose})")
    side = pose.with_name(pose.name.replace(".pose.json", ".json"))
    return pose, side if side.exists() else None


def gradle(*args: str) -> subprocess.CompletedProcess:
    joined = " ".join(args)
    if any(" " in a for a in args):
        sys.exit("paths with spaces are not supported by gradle --args; move or link the files")
    return subprocess.run([str(REPO / "gradlew"), "-q", ":analysis:formRecipe", f"--args={joined}"],
                          cwd=REPO, capture_output=True, text=True)


def validate(recipe: Path) -> str:
    r = gradle("--validate", str(recipe.resolve()))
    if r.returncode != 0:
        sys.exit((r.stderr.strip() or r.stdout.strip() or "validation failed").splitlines()[-1])
    return r.stdout.strip()


def run(recipe: Path, clip: str) -> dict:
    pose, side = clip_files(clip)
    args = [str(recipe.resolve()), str(pose)] + ([str(side)] if side else [])
    r = gradle(*args)
    if r.returncode != 0:
        sys.exit(f"{clip}: " + (r.stderr.strip().splitlines() or ["engine failed"])[-1])
    return json.loads(r.stdout)


def show(clip: str, m: dict) -> None:
    print(f"== {Path(clip).name}: {len(m['reps'])} rep(s), side {m['side']}")
    for rep in m["reps"]:
        cells = []
        for c in rep["checks"]:
            v = "—" if c.get("value") is None else f"{c['value']:g}{c.get('unit', '')}"
            flag = {True: " ok", False: " FAULT", None: ""}[c.get("ok")]
            cells.append(f"{c['id']} {v}{flag}")
        print(f"  rep {rep['rep']}  {rep['t0']:.1f}–{rep['t1']:.1f} s (key {rep['t_key']:.1f}): " + "; ".join(cells))
    for s in m["summary"]:
        if s.get("target"):
            print(f"  {s['label']}: {s['n_ok']}/{s['n_measured']} within {s['target']} (mean {s.get('mean')})")
    for c in m["cues"]:
        print(f"  cue: {c}")
    for n in m.get("notes", []):
        print(f"  note: {n}")


def measure_for(series: str, side_mode: str) -> tuple[str, dict] | None:
    """A recipe measure equivalent to a first_look series, or None."""
    parts = series.split("_")
    if parts[0] in ("left", "right"):
        base = "_".join(parts[1:])
        if base.endswith("_angle") and base[:-6] in ANGLE_POINTS:
            return base[:-6], {"kind": "angle", "points": ANGLE_POINTS[base[:-6]], "lpf_hz": 3.0}
        if base.endswith("_vs_up") and base[:-6] in SEGMENT_POINTS:
            return base[:-6], {"kind": "vs_vertical", "points": SEGMENT_POINTS[base[:-6]], "ref": "up"}
        return None
    if series == "torso_vs_down":
        return "torso", {"kind": "vs_vertical", "points": ["mid_shoulder", "mid_hip"], "ref": "down"}
    if series == "hips_below_shoulders_torso":
        return "hips_below", {"kind": "along_gravity", "points": ["mid_shoulder", "mid_hip"], "lpf_hz": 3.0}
    if series == "wrists_below_shoulders_torso":
        return "hands_below", {"kind": "along_gravity", "points": ["mid_shoulder", "mid_wrist"], "lpf_hz": 3.0}
    return None


def draft(args) -> None:
    clip = Path(args.clip).expanduser().resolve()
    fl = clip / "analysis" / "first_look.json"
    if not fl.exists():
        sys.exit(f"run first_look.py on {clip} first")
    look = json.loads(fl.read_text())
    side_mode = "near" if look.get("camera_view") == "side" else "both"
    measures, order = {}, []
    for s in look["moves_most"]:
        got = measure_for(s, side_mode)
        if got and got[0] not in measures:
            if side_mode == "both" and got[1]["kind"] == "angle":
                got[1]["combine"] = "min"
            measures[got[0]] = got[1]
            order.append((s, got[0]))
        if len(measures) >= 5:
            break
    if not measures:
        sys.exit("no measurable joint moved: nothing to draft from")
    main = look.get("main_movement") or {}
    main_m = next((m for s, m in order if s == main.get("measure")), order[0][1])
    st = look["series"].get(main.get("measure", ""), {}) or look["series"][order[0][0]]
    recipe = {
        "schema": "motcap.form_recipe.v1", "id": args.id, "name": args.name, "rev": 1,
        "view": look.get("camera_view") or "side", "sample_fps": 15.0, "side": side_mode,
        "key_joints": sorted({p.removeprefix("mid_") for m in measures.values() for p in m["points"]}),
        "measures": measures,
    }
    if main.get("count_guess", 0) >= 2:
        # Which end is the work (the key) is for the conversation; lows first is a guess.
        recipe["reps"] = {
            "measure": main_m, "key": "min", "min_range": round(0.5 * st.get("range", 30), 1),
            "lpf_hz": 1.5, "bound_ref": "local", "bound_margin": round(0.15 * st.get("range", 60), 1),
            "tempo_labels": ["Into the rep", "Out of the rep"],
        }
    recipe["checks"] = [
        {"id": m, "label": m.replace("_", " ").capitalize(), "measure": m, "at": "key" if "reps" in recipe else "rep",
         "stat": "median"} for m in measures
    ]
    recipe["notes"] = [f"Draft from {look['clip']}: limits and cues still to be agreed"]
    json.dump(recipe, sys.stdout, indent=2, ensure_ascii=False)
    print()
    print("draft: every check is information only until it gets a min/max and a cue; "
          "check reps.key (min or max) and min_range", file=sys.stderr)


def test(args) -> None:
    recipe = Path(args.recipe)
    print(validate(recipe))
    bad = 0
    for clip in args.clips:
        m = run(recipe, clip)
        show(clip, m)
        if args.expect_reps is not None and len(m["reps"]) != args.expect_reps:
            print(f"  ! expected {args.expect_reps} reps, found {len(m['reps'])}")
            bad += 1
    sys.exit(1 if bad else 0)


def write(args) -> None:
    src = Path(args.recipe)
    data = json.loads(src.read_text())
    dest_dir = Path(args.recipes).expanduser()
    dest = dest_dir / f"{data.get('id')}.form.json"
    if dest.exists():
        old = json.loads(dest.read_text())
        same = {k: v for k, v in old.items() if k != "rev"} == {k: v for k, v in data.items() if k != "rev"}
        if same:
            print(f"{dest} already has this recipe (rev {old.get('rev')})")
            return
        data["rev"] = max(int(old.get("rev", 1)) + 1, int(data.get("rev", 1)))
    text = json.dumps(data, indent=2, ensure_ascii=False) + "\n"
    with tempfile.NamedTemporaryFile("w", suffix=".form.json", delete=False) as f:
        f.write(text)
        tmp = Path(f.name)
    try:
        print(validate(tmp))
        for clip in args.test or []:
            show(clip, run(tmp, clip))
        dest_dir.mkdir(parents=True, exist_ok=True)
        os.chmod(tmp, 0o644)
        shutil.move(str(tmp), dest)  # across file systems too
    finally:
        tmp.unlink(missing_ok=True)
    print(f"wrote {dest} (rev {data.get('rev', 1)}); on the phone: Clips › Receiver › Update recipes")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    d = sub.add_parser("draft", help="starting recipe from a clip's first look")
    d.add_argument("clip")
    d.add_argument("--id", required=True)
    d.add_argument("--name", required=True)
    d.set_defaults(fn=draft)
    t = sub.add_parser("test", help="run a recipe on clips with the phone's engine")
    t.add_argument("recipe")
    t.add_argument("clips", nargs="+")
    t.add_argument("--expect-reps", type=int)
    t.set_defaults(fn=test)
    w = sub.add_parser("write", help="validate and publish to the receiver's recipes folder")
    w.add_argument("recipe")
    w.add_argument("--recipes", default=str(DEFAULT_RECIPES))
    w.add_argument("--test", nargs="*", help="clips to run it on first")
    w.set_defaults(fn=write)
    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
