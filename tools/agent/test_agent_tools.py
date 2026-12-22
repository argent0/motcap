"""Tests for the agent tools on a field-trip clip (leg raises, 2026-12-21 18:19:33).

    python3 -m unittest tools/agent/test_agent_tools.py

Uses the analysis test fixture (pose plus gravity), without the video: no frames are drawn.
"""

import gzip
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
FIXTURE = REPO / "analysis/src/test/resources/form/20261221_181933.json.gz"
sys.path.insert(0, str(HERE))
import inbox_watch  # noqa: E402
import recipe_tool  # noqa: E402


def make_clip(root: Path) -> Path:
    data = json.loads(gzip.open(FIXTURE).read())
    stem = "20261221_181933"
    clip = root / "inbox" / stem
    clip.mkdir(parents=True)
    (clip / f"{stem}.pose.json").write_text(json.dumps(data["pose"]))
    (clip / f"{stem}.json").write_text(json.dumps({
        "drill": "new_exercise", "camera_view": "toward", "lens": "back",
        "gravity": {"summary": data["gravity_summary"]},
    }))
    return clip


class AgentToolsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.clip = make_clip(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def first_look(self):
        subprocess.run([sys.executable, str(HERE / "first_look.py"), str(self.clip)], check=True, capture_output=True)
        return json.loads((self.clip / "analysis/first_look.json").read_text())

    def test_first_look_finds_the_leg_raises(self):
        r = self.first_look()
        main = r["main_movement"]
        self.assertIn("thigh", main["measure"])
        self.assertGreaterEqual(main["count_guess"], 3)
        self.assertAlmostEqual(r["series"][main["measure"]]["period_s"], 2.8, delta=0.5)
        self.assertTrue(r["gravity_from_sidecar"])
        md = (self.clip / "analysis/first_look.md").read_text()
        self.assertIn("## Main movement", md)

    def test_draft_is_a_valid_recipe_with_reps_on_the_thigh(self):
        self.first_look()
        out = subprocess.run([sys.executable, str(HERE / "recipe_tool.py"), "draft", str(self.clip),
                              "--id", "leg_raise", "--name", "Leg raise"], check=True, capture_output=True, text=True)
        recipe = json.loads(out.stdout)
        self.assertEqual(recipe["reps"]["measure"], "thigh")
        self.assertEqual(recipe["side"], "both")
        path = Path(self.tmp.name) / "leg_raise.form.json"
        path.write_text(out.stdout)
        self.assertTrue(recipe_tool.validate(path).startswith("ok leg_raise rev 1"))
        m = recipe_tool.run(path, str(self.clip))
        self.assertEqual(len(m["reps"]), 4)

    def test_watcher_waits_for_ready_and_skips_failed_clips(self):
        inbox = self.clip.parent
        self.assertEqual(inbox_watch.pending(inbox, ask=False), [])
        (self.clip / "READY").write_text("{}")
        self.assertEqual(inbox_watch.pending(inbox, ask=False), [self.clip])
        inbox_watch.handle(self.clip, ask=False, claude="claude")
        self.assertEqual(inbox_watch.pending(inbox, ask=False), [])
        # Asking Claude is still to do; a recorded failure stops retries.
        self.assertEqual(inbox_watch.pending(inbox, ask=True), [self.clip])
        (self.clip / "analysis/error.txt").write_text("x")
        self.assertEqual(inbox_watch.pending(inbox, ask=True), [])


if __name__ == "__main__":
    unittest.main()
