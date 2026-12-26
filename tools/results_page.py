#!/usr/bin/env python3
"""A page with the results of analysed clips, to read on the phone over Tailscale.

    python3 tools/results_page.py            # http://<this machine's Tailscale address>:8766

It listens on the Tailscale address only and has no password: anyone on the tailnet can read it.
It is read-only and serves nothing but <dir>/<stem>/path.jpg and numbers.json (default dir
~/motcap-results), so the clips and the phone keys in ~/motcap are out of its reach.
tools/add_results.sh copies a clip's results there. Newest recording first.
"""

import argparse
import json
import re
import sys
from datetime import datetime
from html import escape
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from motcap_receiver import tailscale_ipv4

STEM = r"\d{8}_\d{6}(?:_\d+)?"
IMAGE_RE = re.compile(rf"^/({STEM})/path\.jpg$")

CSS = """
:root{color-scheme:light dark;--line:#8884;--soft:#8882}
body{font:17px/1.45 system-ui,sans-serif;margin:0 auto;padding:16px;max-width:640px}
h1{font-size:1.4em;margin:0 0 16px} h2{font-size:1.15em;margin:0 0 10px} h3{font-size:1em;margin:20px 0 4px}
article{padding:0 0 28px;margin:0 0 28px;border-bottom:1px solid var(--line)}
img{width:100%;height:auto;border-radius:10px;display:block}
table{border-collapse:collapse;width:100%;font-variant-numeric:tabular-nums}
th,td{padding:7px 4px;text-align:right;border-top:1px solid var(--line)} th:first-child{text-align:left}
thead th{font-size:.8em;font-weight:500;border:0;vertical-align:bottom} tbody th{font-weight:500}
td:nth-child(2){font-weight:700}
p,summary{font-size:.88em} details{margin-top:14px} summary{padding:8px 0;cursor:pointer}
"""


def num(v, unit: str = "", signed: bool = False) -> str:
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return "–"
    return f"{v:+.1f}{unit}" if signed else f"{v:.1f}{unit}"


def tables(legs: dict, line: str) -> str:
    out = []
    for part in ("shoulders", "hips"):
        rows = []
        for name, leg in legs.items():
            m = leg.get(f"{part} {line}")
            if m:
                rows.append(f"<tr><th>{escape(str(name)).capitalize()}</th><td>{num(m.get('area_pct_torso2'))}</td>"
                            f"<td>{num(m.get('mean_off_pct'), '%')}</td><td>{num(m.get('max_off_pct'), '%', True)}</td></tr>")
        if rows:
            out.append(f"<h3>{part.capitalize()}</h3><table><thead><tr><th></th><th>Area under<br>the curve</th>"
                       f"<th>Average<br>off the line</th><th>Furthest<br>off the line</th></tr></thead><tbody>{''.join(rows)}</tbody></table>")
    return "".join(out)


def article(folder: Path) -> str:
    stem = folder.name
    when = datetime.strptime(stem[:15], "%Y%m%d_%H%M%S")
    title = f"{when:%B} {when.day}, {when.year}, {when:%H:%M}"
    image = folder / "path.jpg"
    pic = f'<img src="/{stem}/path.jpg?v={int(image.stat().st_mtime)}" alt="Path of the shoulders and hips drawn over the clip" loading="lazy">' if image.is_file() else ""
    try:
        legs = json.loads((folder / "numbers.json").read_text())["legs"]
        times = " · ".join(f"{escape(str(n))} {num(l.get('seconds'), ' s')}" for n, l in legs.items())
        body = (f"<h3>Against a straight line from bottom to top</h3>{tables(legs, 'chord')}<p>Time: {times}</p>"
                f"<details><summary>Against a vertical line</summary>{tables(legs, 'vertical')}</details>")
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as e:
        sys.stderr.write(f"{stem}: numbers not readable: {e!r}\n")
        body = "<p>The numbers for this clip can't be read.</p>"
    return f'<article id="{stem}"><h2>{title}</h2>{pic}{body}</article>'


def page(root: Path) -> bytes:
    folders = [d for d in root.iterdir() if d.is_dir() and re.fullmatch(STEM, d.name)] if root.is_dir() else []
    clips = "".join(article(d) for d in sorted(folders, key=lambda d: d.name, reverse=True)) or "<p>No results yet.</p>"
    help_ = ("<p>The area is between your body's path and the line, in hundredths of your torso length squared. "
             "Distances are a percentage of your torso length; plus is to the right in the picture, minus to the left. "
             "Lower means closer to the line.</p>")
    return (f'<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
            f"<title>Motcap results</title><style>{CSS}</style></head><body><h1>Motcap results</h1>{clips}{help_}</body></html>").encode()


class Handler(BaseHTTPRequestHandler):
    root = Path()

    def _reply(self, code: int, body: bytes, ctype: str, cache: str = "no-store") -> None:
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", cache)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:  # noqa: N802
        path = self.path.split("?")[0]
        if path == "/":
            return self._reply(200, page(self.root), "text/html; charset=utf-8")
        m = IMAGE_RE.match(path)
        if m and (self.root / m[1] / "path.jpg").is_file():
            return self._reply(200, (self.root / m[1] / "path.jpg").read_bytes(), "image/jpeg", "private, max-age=86400")
        self._reply(404, b"not found\n", "text/plain")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--port", type=int, default=8766)
    ap.add_argument("--dir", type=Path, default=Path.home() / "motcap-results")
    args = ap.parse_args()
    Handler.root = args.dir.expanduser().resolve()
    host = tailscale_ipv4()
    print(f"motcap results from {Handler.root} on http://{host}:{args.port}", flush=True)
    ThreadingHTTPServer((host, args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
