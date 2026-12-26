# New exercise → form recipe

How an exercise motcap doesn't know becomes one it checks on the phone, offline.

1. **Phone.** Pick *New exercise* in the camera's drill row (no name needed) and record. Nothing
   is sent on its own: when the skeleton is done, tap **Send** on the clip (results screen or
   the clip list) and video, sidecar and skeleton go over Tailscale to the receiver's inbox
   (mobile data allowed for any clip you send; switch in Clips › Receiver).
   The receiver address is set once in Clips › Receiver, e.g. `homeserver` (a Tailscale name) or an IP address.
2. **Receiver** (`tools/motcap_receiver.py --tailscale`, on the home server). Only paired phones
   get in (pair once with `--pair NAME`, then *Check* on the phone). New clips land in
   `$MOTCAP_DIR/inbox/<stem>/` (`MOTCAP_DIR` defaults to `~/motcap`); `READY` appears when the last file is in.
3. **First look** (`first_look.py <inbox clip>`, or `inbox_watch.py`): joint angles, ranges,
   rhythm, what's hard to see, and frames with the skeleton, in `<clip>/analysis/`. With
   `inbox_watch.py --ask-claude`, Claude reads that with `prompt.md` and writes
   `analysis/questions.md`: what the exercise looks like, its motion pattern, proposed checks,
   and the questions to ask you.
4. **Conversation.** Go through the questions: which joints matter, the positions to hold,
   what to avoid, whether to count reps.
5. **Recipe** (`recipe_tool.py`): `draft` a starting recipe from the first look, fill in the
   limits and cues agreed, `test` it on the clip with the phone's own engine, and `write` it
   to `$MOTCAP_DIR/recipes/` (the revision goes up on each change).
6. **Phone.** Clips › Receiver › *Update recipes*. The exercise appears in the drill row under
   its name; its clips get per-rep form checks and cues, offline.

`systemd/` has unit files for the receiver and the watcher. The receiver's can run on an
always-on server (install and pairing steps are at the top of the file); it only stores clips.
The watcher is not enabled anywhere, so no analysis starts by itself.

## Results back on the phone

A clip's analysis folder (`<stem>/` with `path.jpg` and `numbers.json`) goes to the server with
`tools/add_results.sh <folder>`. `tools/results_page.py` shows it on a page for the browser
(Tailscale only, no password; `systemd/motcap-results.service`). For motcap itself, first make
`overlay.json` in the folder with `tools/clip_overlay.py`; the receiver gives it to paired phones,
and *Get results* on the clip draws the path over the video with its numbers (developer build).

## Form recipe format (`<id>.form.json`, schema `motcap.form_recipe.v1`)

Engine: `analysis/src/main/kotlin/com/motcap/analysis/FormEngine.kt` (the format is documented
on `FormRecipe`). Examples in `examples/`: `pike_push_up` (side view, reps on the elbow, hips
must be above the shoulders) and `ring_leg_raise` (front view, both sides, reps on thigh
height). Both match the coded drills of the same name on the 2026-12-21 clips.

| field | meaning |
|---|---|
| `id`, `name`, `rev` | file name id (`[a-z0-9_]`), name in the picker, revision |
| `view`, `sample_fps` | camera position the limits assume; pose rate on the phone |
| `side` | `near` (better-seen side), `left`, `right`, or `both` (combine per frame) |
| `key_joints` | for people: the joints that matter |
| `measures` | named per-frame quantities (below) |
| `active` | bounds that must hold for the exercise to be in progress, e.g. hips above shoulders |
| `reps` | optional: a dip (`key: min`) or rise (`key: max`) of a measure by `min_range` |
| `checks` | the form checks: a measure, when (`at`), how (`stat`), limits, cue |
| `chart`, `chart_ref`, `notes` | results chart and filming advice |

Measure kinds (`points` are landmark names; `elbow`, `knee`… take the recipe's side,
`mid_hip` is the midpoint, `nose` or `left_knee` are used as given):

- `angle` `[a, vertex, b]`: interior angle, 180 = straight
- `vs_vertical` `[from, to]`: angle of from→to against gravity `ref` (`up`/`down`)
- `elevation` `[from, to]`: raised from hanging (0°) to horizontal (90°); reads the same from
  the front or the side (hip→knee = thigh height)
- `along_gravity` / `across_gravity` `[a, b]`: b below / beside a, in torso lengths

Options: `combine` (with `side: both`: `max`, `min`, `mean`), `lpf_hz` (0 keeps raw values and
gaps), `min_visibility`, `in_frame` (drop points within 3% of the frame edge; the model
guesses those).

Checks: `at` = `key` (±0.2 s around the rep's key frame; the whole span for holds), `rep`,
`after_key` (to 0.4 s past the end: lockout), `top_zone` (within 10 of the key value),
`before_rep`; `stat` = `median`, `min`, `max`, `mean`, `range`, `drop` (median before the rep
minus the least during it), `duration`. `min`/`max` set the target; with neither the check is
information only. `cue` is shown when at least half the measured reps miss.

Without `reps` the whole active span is judged once, as a hold.
