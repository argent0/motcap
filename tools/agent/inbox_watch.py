#!/usr/bin/env python3
"""Watch the receiver's inbox and give each new clip a first look.

    python3 tools/agent/inbox_watch.py --once          # handle what is waiting, then exit
    python3 tools/agent/inbox_watch.py                 # keep watching (every 30 s)
    python3 tools/agent/inbox_watch.py --ask-claude    # also have Claude write questions.md

A clip is ready when the receiver has written inbox/<stem>/READY (after the sidecar, the
last file). For each ready clip without analysis/first_look.json this runs first_look.py,
and with --ask-claude, `claude -p` with prompt.md (read-only tools plus writing
questions.md) to write analysis/questions.md. A failure is logged to analysis/error.txt and
the clip is not retried until that file is removed.

For running as a user service see systemd/motcap-inbox-watch.service (not enabled).
"""

import argparse
import os
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_INBOX = Path(os.environ.get("MOTCAP_DIR", Path.home() / "motcap")) / "inbox"


def log(msg: str) -> None:
    print(f"{datetime.now():%Y-%m-%d %H:%M:%S} {msg}", flush=True)


def pending(inbox: Path, ask: bool) -> list[Path]:
    out = []
    for d in sorted(inbox.glob("*/")):
        a = d / "analysis"
        if not (d / "READY").exists() or (a / "error.txt").exists():
            continue
        if not (a / "first_look.json").exists() or (ask and not (a / "questions.md").exists()):
            out.append(d)
    return out


def handle(clip: Path, ask: bool, claude: str) -> None:
    a = clip / "analysis"
    a.mkdir(exist_ok=True)
    try:
        if not (a / "first_look.json").exists():
            log(f"{clip.name}: first look")
            subprocess.run([sys.executable, str(HERE / "first_look.py"), str(clip)], check=True,
                           capture_output=True, text=True, timeout=600)
        if ask and not (a / "questions.md").exists():
            log(f"{clip.name}: asking Claude for the questions")
            prompt = (HERE / "prompt.md").read_text().replace("{clip}", str(clip))
            subprocess.run(
                [claude, "-p", prompt,
                 "--allowedTools", f"Read,Glob,Grep,Write({a}/questions.md)",
                 "--add-dir", str(clip)],
                check=True, capture_output=True, text=True, timeout=1800, cwd=HERE.parents[1],
            )
            if not (a / "questions.md").exists():
                raise RuntimeError("claude finished without writing questions.md")
        log(f"{clip.name}: done")
    except (subprocess.SubprocessError, OSError, RuntimeError) as e:
        detail = getattr(e, "stderr", "") or ""
        (a / "error.txt").write_text(f"{datetime.now().isoformat()} {e}\n{detail}\n")
        log(f"{clip.name}: failed ({e}); see analysis/error.txt")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--inbox", type=Path, default=DEFAULT_INBOX)
    ap.add_argument("--once", action="store_true")
    ap.add_argument("--every", type=float, default=30.0, help="seconds between looks (default 30)")
    ap.add_argument("--ask-claude", action="store_true", help="have Claude write analysis/questions.md")
    ap.add_argument("--claude", default="claude", help="claude command (default: claude on PATH)")
    args = ap.parse_args()
    inbox = args.inbox.expanduser()
    log(f"watching {inbox}" + (" (with Claude)" if args.ask_claude else ""))
    while True:
        if inbox.is_dir():
            for clip in pending(inbox, args.ask_claude):
                handle(clip, args.ask_claude, args.claude)
        if args.once:
            return
        time.sleep(args.every)


if __name__ == "__main__":
    main()
