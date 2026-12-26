"""Tests for motcap_receiver.py: an in-process server on 127.0.0.1 and a temp folder.

    python3 -m unittest tools/test_motcap_receiver.py
"""

import hashlib
import json
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import motcap_receiver as rx  # noqa: E402

KEY = "a" * 64
OTHER = "b" * 64


class ReceiverTest(unittest.TestCase):
    def start(self, phones: "rx.Phones | None"):
        self.httpd = rx.make_server(self.root, "127.0.0.1", 0, phones)
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.httpd.server_address[1]}"

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.httpd = None

    def tearDown(self):
        if self.httpd:
            self.httpd.shutdown()
            self.httpd.server_close()
        self.tmp.cleanup()

    def call(self, method, path, body=b"", key=KEY, sha=None):
        req = urllib.request.Request(self.base + path, data=body if method == "PUT" else None, method=method)
        if key:
            req.add_header("X-Motcap-Key", key)
            req.add_header("X-Motcap-Phone", "SM-A536E")
        if method == "PUT":
            req.add_header("X-Content-SHA256", sha or hashlib.sha256(body).hexdigest())
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()

    def phones(self, pair=None):
        return rx.Phones(self.root / ".receiver" / "phones.json", pair_as=pair)

    def test_unknown_key_is_refused_and_known_key_accepted(self):
        p = self.phones()
        p.add("a53", KEY)
        self.start(p)
        self.assertEqual(self.call("PUT", "/clips/2026-12-21/20261221_183643.json", b"{}", key=OTHER)[0], 401)
        self.assertEqual(self.call("PUT", "/clips/2026-12-21/20261221_183643.json", b"{}", key=None)[0], 401)
        self.assertEqual(self.call("PUT", "/clips/2026-12-21/20261221_183643.json", b"{}")[0], 201)
        self.assertTrue((self.root / "2026-12-21/raw/20261221_183643.json").exists())
        # Only a hash of the key is stored, readable by the owner only.
        stored = (self.root / ".receiver/phones.json")
        self.assertNotIn(KEY, stored.read_text())
        self.assertEqual(stored.stat().st_mode & 0o777, 0o600)

    def test_ping_reports_pairing(self):
        p = self.phones()
        p.add("a53", KEY)
        self.start(p)
        self.assertEqual(json.loads(self.call("GET", "/ping")[1])["paired"], True)
        self.assertEqual(json.loads(self.call("GET", "/ping", key=OTHER)[1])["paired"], False)
        self.assertIsNone(json.loads(self.call("GET", "/ping", key=None)[1])["paired"])

    def test_pairing_takes_the_first_new_key_only(self):
        self.start(self.phones(pair="a53"))
        self.assertEqual(json.loads(self.call("GET", "/ping")[1])["paired"], True)
        self.assertEqual(json.loads(self.call("GET", "/ping", key=OTHER)[1])["paired"], False)
        self.assertEqual(list(self.phones().phones), ["a53"])

    def test_inbox_clip_gets_ready_marker_after_sidecar(self):
        self.start(None)
        stem = "20261222_101500"
        for name in (f"{stem}.pose.json", f"{stem}.mp4"):
            self.assertEqual(self.call("PUT", f"/inbox/{stem}/{name}", b"x")[0], 201)
        self.assertFalse((self.root / "inbox" / stem / "READY").exists())
        self.assertEqual(self.call("PUT", f"/inbox/{stem}/{stem}.json", b"{}")[0], 201)
        ready = json.loads((self.root / "inbox" / stem / "READY").read_text())
        self.assertEqual(ready["files"], [f"{stem}.json", f"{stem}.mp4", f"{stem}.pose.json"])
        # A file of another clip can't go in this clip's folder; no traversal.
        self.assertEqual(self.call("PUT", f"/inbox/{stem}/20261222_101501.mp4", b"x")[0], 400)
        self.assertEqual(self.call("PUT", f"/inbox/../{stem}.mp4", b"x")[0], 400)

    def test_checksum_mismatch_keeps_nothing(self):
        self.start(None)
        code, _ = self.call("PUT", "/inbox/20261222_101500/20261222_101500.mp4", b"x", sha="0" * 64)
        self.assertEqual(code, 422)
        self.assertEqual([p.name for p in (self.root / "inbox/20261222_101500").iterdir()], [])

    def test_recipes_are_listed_and_served_to_known_phones(self):
        p = self.phones()
        p.add("a53", KEY)
        (self.root / "recipes").mkdir()
        recipe = {"schema": "motcap.form_recipe.v1", "id": "ring_row", "name": "Ring row", "rev": 3}
        (self.root / "recipes/ring_row.form.json").write_text(json.dumps(recipe))
        (self.root / "recipes/misnamed.form.json").write_text(json.dumps(recipe))
        self.start(p)
        code, body = self.call("GET", "/recipes")
        self.assertEqual(code, 200)
        listed = json.loads(body)["recipes"]
        self.assertEqual([(r["id"], r["rev"]) for r in listed], [("ring_row", 3)])
        code, body = self.call("GET", "/recipes/ring_row.form.json")
        self.assertEqual((code, json.loads(body)["name"]), (200, "Ring row"))
        self.assertEqual(hashlib.sha256(body).hexdigest(), listed[0]["sha256"])
        self.assertEqual(self.call("GET", "/recipes", key=OTHER)[0], 401)
        self.assertEqual(self.call("GET", "/recipes/nope.form.json")[0], 404)
        self.assertEqual(self.call("GET", "/recipes/..%2Fphones.form.json")[0], 404)

    def test_results_are_served_to_known_phones_only(self):
        p = self.phones()
        p.add("a53", KEY)
        folder = self.root / "results/20261216_173742"
        folder.mkdir(parents=True)
        (folder / "overlay.json").write_text('{"clip": "20261216_173742"}')
        (folder / "numbers.json").write_text("{}")
        self.start(p)
        url = "/results/20261216_173742/overlay.json"
        self.assertEqual(self.call("GET", url), (200, b'{"clip": "20261216_173742"}'))
        self.assertEqual(self.call("GET", url, key=OTHER)[0], 401)
        self.assertEqual(self.call("GET", url, key=None)[0], 401)
        self.assertEqual(self.call("GET", "/results/20261216_173743/overlay.json")[0], 404)
        self.assertEqual(self.call("GET", "/results/20261216_173742/numbers.json")[0], 404)
        self.assertEqual(self.call("GET", "/results/../.receiver/phones.json")[0], 404)


if __name__ == "__main__":
    unittest.main()
