#!/usr/bin/env python3
"""Receives clips sent from the motcap app, and serves it form recipes.

Run on the home server or desktop:

    python3 tools/motcap_receiver.py --tailscale        # only on the Tailscale address
    python3 tools/motcap_receiver.py                    # every interface (home Wi-Fi too)
    python3 tools/motcap_receiver.py --pair a53         # accept the next new phone as "a53"

then type the address it prints (e.g. homeserver:8765) into the app's Send dialog.

Phones and keys: each phone makes its own random key and sends it with every request
(X-Motcap-Key, plus X-Motcap-Phone, a label). The receiver keeps only a SHA-256 of each key,
in <dir>/.receiver/phones.json, and refuses unknown keys (401). To add a phone, start with
--pair NAME and send anything (or press "Check" in the Send dialog): the first unknown key is
saved as NAME and pairing closes. --add-key NAME KEY adds one by hand, --list-phones and
--remove-phone NAME manage them. --no-auth turns keys off (trusted network only).

Protocol (plain HTTP; Tailscale encrypts the link):
    GET  /ping                         -> {"app": "motcap-receiver", "version": 2, "paired": bool|null}
    PUT  /clips/<yyyy-mm-dd>/<file>    -> <dir>/<yyyy-mm-dd>/raw/<file>
    PUT  /inbox/<stem>/<file>          -> <dir>/inbox/<stem>/<file>  ("New exercise" clips)
         201 written, 200 already had identical bytes
         header X-Content-SHA256: hex digest of the body (checked before the file is kept)
    GET  /recipes                      -> {"recipes": [{"id", "name", "rev", "sha256"}]}
    GET  /recipes/<id>.form.json       -> the recipe file
    GET  /results/<stem>/overlay.json  -> <results dir>/<stem>/overlay.json: a clip's analysis to
         draw on the phone (tools/clip_overlay.py makes it); 404 until there is one

An inbox clip is complete when its sidecar (<stem>.json, sent last) arrives: the receiver then
writes <dir>/inbox/<stem>/READY, which tools/agent/inbox_watch.py looks for.

Only motcap names are accepted (<yyyymmdd_hhmmss>[_n] + .mp4/.json/.pose.json/.results.json,
recipe ids [a-z0-9_]), so a request cannot read or write anywhere else.
"""

import argparse
import hashlib
import hmac
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

NAME = r"(?P<name>(?P<stem>\d{8}_\d{6}(?:_\d+)?)(?:\.mp4|\.json|\.pose\.json|\.results\.json))"
CLIP_RE = re.compile(r"^/clips/(?P<date>\d{4}-\d{2}-\d{2})/" + NAME + "$")
INBOX_RE = re.compile(r"^/inbox/(?P<dir>\d{8}_\d{6}(?:_\d+)?)/" + NAME + "$")
RECIPE_RE = re.compile(r"^/recipes/(?P<id>[a-z][a-z0-9_]{0,63})\.form\.json$")
RESULT_RE = re.compile(r"^/results/(?P<stem>\d{8}_\d{6}(?:_\d+)?)/overlay\.json$")
KEY_RE = re.compile(r"^[0-9a-f]{32,128}$")
PHONE_RE = re.compile(r"^[A-Za-z0-9 ._-]{1,40}$")
MAX_BYTES = 4 * 1024**3
CHUNK = 1 << 20
VERSION = 2


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(CHUNK), b""):
            h.update(block)
    return h.hexdigest()


class Phones:
    """Paired phones: name -> SHA-256 of its key, in a JSON file only the owner can read."""

    def __init__(self, path: Path, pair_as: str | None = None):
        self.path = path
        self.pair_as = pair_as
        self.lock = threading.Lock()
        self.phones: dict[str, dict] = {}
        if path.exists():
            self.phones = json.loads(path.read_text()).get("phones", {})

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps({"phones": self.phones}, indent=2) + "\n")
        os.chmod(tmp, 0o600)
        os.replace(tmp, self.path)

    @staticmethod
    def digest(key: str) -> str:
        return hashlib.sha256(key.encode()).hexdigest()

    def who(self, key: str) -> str | None:
        d = self.digest(key)
        for name, p in self.phones.items():
            if hmac.compare_digest(p["sha256"], d):
                return name
        return None

    def add(self, name: str, key: str) -> None:
        if not KEY_RE.match(key):
            raise ValueError("a key is 32-128 lowercase hex characters")
        self.phones[name] = {"sha256": self.digest(key), "added": datetime.now().astimezone().isoformat(timespec="seconds")}
        self.save()

    def check(self, key: str | None, label: str | None) -> str | None:
        """The phone's name, pairing it first if pairing is open; None if refused."""
        if not key or not KEY_RE.match(key):
            return None
        with self.lock:
            name = self.who(key)
            if name is None and self.pair_as:
                name, self.pair_as = self.pair_as, None
                self.add(name, key)
                sys.stderr.write(f"paired phone '{name}' ({label or 'no label'}); pairing closed\n")
            return name


class Handler(BaseHTTPRequestHandler):
    root: Path = Path()
    recipes: Path = Path()
    results: Path = Path()
    phones: Phones | None = None  # None: no keys needed
    server_version = f"motcap-receiver/{VERSION}"

    def _reply(self, code: int, body: dict | bytes, ctype: str = "application/json") -> None:
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _label(self) -> str | None:
        label = self.headers.get("X-Motcap-Phone")
        return label if label and PHONE_RE.match(label) else None

    def _phone(self) -> str | None:
        """Name of the calling phone; replies 401 and returns None when it is not let in."""
        if self.phones is None:
            return "any"
        name = self.phones.check(self.headers.get("X-Motcap-Key"), self._label())
        if name is None:
            self._reply(401, {"error": "unknown phone key: pair it with --pair NAME"})
        return name

    def do_GET(self) -> None:  # noqa: N802
        if self.path == "/ping":
            paired = None
            if self.phones is None:
                paired = True
            elif self.headers.get("X-Motcap-Key"):
                paired = self.phones.check(self.headers["X-Motcap-Key"], self._label()) is not None
            self._reply(200, {"app": "motcap-receiver", "version": VERSION, "paired": paired})
            return
        if self.path == "/recipes":
            if self._phone() is None:
                return
            out = []
            for f in sorted(self.recipes.glob("*.form.json")):
                try:
                    r = json.loads(f.read_text())
                except (OSError, ValueError):
                    continue
                if not isinstance(r, dict) or f.name != f"{r.get('id')}.form.json":
                    continue
                out.append({"id": r["id"], "name": r.get("name", r["id"]), "rev": r.get("rev", 1), "sha256": sha256_of(f)})
            self._reply(200, {"recipes": out})
            return
        m = RECIPE_RE.match(self.path)
        if m:
            if self._phone() is None:
                return
            f = self.recipes / f"{m['id']}.form.json"
            if f.is_file():
                self._reply(200, f.read_bytes())
            else:
                self._reply(404, {"error": "no such recipe"})
            return
        m = RESULT_RE.match(self.path)
        if m:
            if self._phone() is None:
                return
            f = self.results / m["stem"] / "overlay.json"
            if f.is_file():
                self._reply(200, f.read_bytes())
            else:
                self._reply(404, {"error": "no results for this clip yet"})
            return
        self._reply(404, {"error": "not found"})

    def do_PUT(self) -> None:  # noqa: N802
        m = CLIP_RE.match(self.path)
        inbox = None
        if m:
            dest_dir = self.root / m["date"] / "raw"
        else:
            m = INBOX_RE.match(self.path)
            if not m or m["stem"] != m["dir"]:
                self._reply(400, {"error": "bad path"})
                return
            inbox = m["dir"]
            dest_dir = self.root / "inbox" / inbox
        phone = self._phone()
        if phone is None:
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
                status, code = "unchanged", 200
            else:
                os.chmod(tmp, 0o644)  # mkstemp makes it 0600; match the rest of videos/
                os.replace(tmp, dest)
                status, code = "written", 201
            if inbox and m["name"] == f"{inbox}.json":
                (dest_dir / "READY").write_text(json.dumps({
                    "phone": phone, "at": datetime.now().astimezone().isoformat(timespec="seconds"),
                    "files": sorted(p.name for p in dest_dir.iterdir() if not p.name.startswith(".") and p.name != "READY"),
                }, indent=2) + "\n")
            self._reply(code, {"status": status, "path": str(dest), "bytes": length})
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


def tailscale_ipv4() -> str:
    """This machine's Tailscale IPv4 (`tailscale ip -4`); exits when Tailscale is not up."""
    try:
        out = subprocess.run(["tailscale", "ip", "-4"], capture_output=True, text=True, timeout=10, check=True).stdout
    except (OSError, subprocess.SubprocessError) as e:
        sys.exit(f"--tailscale: could not get the Tailscale address ({e})")
    addr = out.split()[0] if out.split() else ""
    if not re.fullmatch(r"100\.\d+\.\d+\.\d+", addr):
        sys.exit(f"--tailscale: unexpected address {addr!r}")
    return addr


def make_server(root: Path, host: str, port: int, phones: Phones | None, recipes: Path | None = None,
                results: Path | None = None) -> ThreadingHTTPServer:
    handler = type("BoundHandler", (Handler,), {
        "root": root, "recipes": recipes or root / "recipes", "phones": phones,
        "results": results or root / "results",
    })
    return ThreadingHTTPServer((host, port), handler)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--dir", type=Path, default=Path(os.environ.get("MOTCAP_DIR", Path.home() / "motcap")),
                    help="data folder (default $MOTCAP_DIR or ~/motcap)")
    ap.add_argument("--recipes", type=Path, help="form recipes to serve (default <dir>/recipes)")
    ap.add_argument("--results", type=Path, default=Path.home() / "motcap-results",
                    help="analysed clips to serve (default ~/motcap-results)")
    where = ap.add_mutually_exclusive_group()
    where.add_argument("--tailscale", action="store_true", help="listen only on this machine's Tailscale address")
    where.add_argument("--host", default="0.0.0.0", help="address to listen on (default every interface)")
    ap.add_argument("--no-auth", action="store_true", help="accept any phone (no keys)")
    ap.add_argument("--pair", metavar="NAME", help="save the next unknown phone key as NAME")
    ap.add_argument("--add-key", nargs=2, metavar=("NAME", "KEY"), help="add a phone key and exit")
    ap.add_argument("--remove-phone", metavar="NAME", help="forget a phone and exit")
    ap.add_argument("--list-phones", action="store_true", help="list paired phones and exit")
    args = ap.parse_args()

    root = args.dir.expanduser().resolve()
    phones = Phones(root / ".receiver" / "phones.json", pair_as=args.pair)
    if args.add_key:
        phones.add(args.add_key[0], args.add_key[1].lower())
        print(f"added phone '{args.add_key[0]}'")
        return
    if args.remove_phone:
        if phones.phones.pop(args.remove_phone, None) is None:
            sys.exit(f"no phone '{args.remove_phone}'")
        phones.save()
        print(f"removed phone '{args.remove_phone}'")
        return
    if args.list_phones:
        for name, p in sorted(phones.phones.items()):
            print(f"{name}\tadded {p.get('added', '?')}")
        return

    root.mkdir(parents=True, exist_ok=True)
    host = tailscale_ipv4() if args.tailscale else args.host
    recipes = args.recipes.expanduser().resolve() if args.recipes else root / "recipes"
    httpd = make_server(root, host, args.port, None if args.no_auth else phones, recipes,
                        args.results.expanduser().resolve())
    print(f"motcap receiver: saving to {root}, inbox {root / 'inbox'}, recipes from {recipes}")
    if args.tailscale:
        print(f"in the app's Send dialog, use  {socket.gethostname()}:{args.port}  (or {host}:{args.port})")
    else:
        print(f"in the app's Send dialog, use  {host if host != '0.0.0.0' else lan_address()}:{args.port}")
    if args.no_auth:
        print("keys: off (--no-auth)")
    else:
        print(f"keys: {len(phones.phones)} phone(s) paired" + (f"; pairing the next new phone as '{args.pair}'" if args.pair else ""))
        if not phones.phones and not args.pair:
            print("no phone paired yet: restart with --pair NAME, then press Check in the app")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
