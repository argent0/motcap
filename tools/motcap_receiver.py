#!/usr/bin/env python3
"""Receives clips sent from the motcap app over the home Wi-Fi.

Run on the desktop:

    python3 tools/motcap_receiver.py            # files go to $MOTCAP_DIR
    python3 tools/motcap_receiver.py --port 8765 --dir /some/where

then type the address it prints (e.g. 192.168.1.20:8765) into the app's Send dialog.

Protocol (plain HTTP, home network only, no auth):
    GET  /ping                      -> {"app": "motcap-receiver", "version": 1}
    PUT  /clips/<yyyy-mm-dd>/<file> -> 201 written, 200 already had identical bytes
         header X-Content-SHA256: hex digest of the body (checked before the file is kept)

Files land in <dir>/<yyyy-mm-dd>/raw/, the desktop's videos/<domain>/<session>/raw layout.
Only motcap names are accepted (<yyyymmdd_hhmmss>[_n] + .mp4/.json/.pose.json/.results.json),
so a request cannot write anywhere else.
"""

import argparse
import hashlib
import json
import os
import re
import socket
import sys
import tempfile
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PATH_RE = re.compile(
    r"^/clips/(?P<date>\d{4}-\d{2}-\d{2})/"
    r"(?P<name>\d{8}_\d{6}(?:_\d+)?(?:\.mp4|\.json|\.pose\.json|\.results\.json))$"
)
MAX_BYTES = 4 * 1024**3
CHUNK = 1 << 20


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(CHUNK), b""):
            h.update(block)
    return h.hexdigest()


class Handler(BaseHTTPRequestHandler):
    root: Path = Path()
    server_version = "motcap-receiver/1"

    def _reply(self, code: int, body: dict) -> None:
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:  # noqa: N802
        if self.path == "/ping":
            self._reply(200, {"app": "motcap-receiver", "version": 1})
        else:
            self._reply(404, {"error": "not found"})

    def do_PUT(self) -> None:  # noqa: N802
        m = PATH_RE.match(self.path)
        if not m:
            self._reply(400, {"error": "bad path"})
            return
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            self._reply(411, {"error": "Content-Length required"})
            return
        if not 0 <= length <= MAX_BYTES:
            self._reply(413, {"error": "too large"})
            return
        want = (self.headers.get("X-Content-SHA256") or "").lower()
        if not re.fullmatch(r"[0-9a-f]{64}", want):
            self._reply(400, {"error": "X-Content-SHA256 required"})
            return

        dest_dir = self.root / m["date"] / "raw"
        dest = dest_dir / m["name"]
        dest_dir.mkdir(parents=True, exist_ok=True)

        fd, tmp_name = tempfile.mkstemp(prefix=f".{m['name']}.", suffix=".part", dir=dest_dir)
        tmp = Path(tmp_name)
        try:
            h = hashlib.sha256()
            left = length
            with os.fdopen(fd, "wb") as out:
                while left > 0:
                    block = self.rfile.read(min(CHUNK, left))
                    if not block:
                        break
                    out.write(block)
                    h.update(block)
                    left -= len(block)
            if left:
                self._reply(400, {"error": f"body ended {left} bytes early"})
                return
            got = h.hexdigest()
            if got != want:
                self._reply(422, {"error": "checksum mismatch", "sha256": got})
                return
            if dest.exists() and dest.stat().st_size == length and sha256_of(dest) == got:
                self._reply(200, {"status": "unchanged", "path": str(dest)})
                return
            os.chmod(tmp, 0o644)  # mkstemp makes it 0600; match the rest of videos/
            os.replace(tmp, dest)
            self._reply(201, {"status": "written", "path": str(dest), "bytes": length})
        finally:
            tmp.unlink(missing_ok=True)

    def log_message(self, fmt: str, *args) -> None:
        sys.stderr.write(f"{datetime.now():%H:%M:%S} {self.client_address[0]} {fmt % args}\n")


def lan_address() -> str:
    """The address other devices on the LAN reach this machine at (best guess)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.168.0.1", 9))  # no packet is sent for UDP connect
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--dir", type=Path, default=Path.home() / "motcap")
    args = ap.parse_args()
    Handler.root = args.dir.expanduser().resolve()
    Handler.root.mkdir(parents=True, exist_ok=True)
    httpd = ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    print(f"motcap receiver: saving to {Handler.root}")
    print(f"in the app's Send dialog, use  {lan_address()}:{args.port}")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
