# motcap: implementation plan

An Android camera app for recording calisthenics and tango practice and analysing the movement afterwards. Motion analysis is the core and the camera comes second.

Sources: the agreed spec (below) and a study of the footage and desktop pipeline (the separate `movement` repo).

## Agreed spec

- Analysis runs **after recording stops**, never live.
- What it measures first:
  - **Calisthenics:** reps and joint angles.
  - **Tango:** walking path and posture alignment.
- Capture covers photo and video. The grid is **only a framing guide**: no measurement, no calibration.
- Built for portrait 30 fps footage, a phone on the ground, side-on and toward-camera views, and strong backlight.

## What the footage requires

| Fact from the desktop pipeline | Consequence for the app |
|---|---|
| Portrait 1080×1920, ~30 fps. The newer Samsung files are HEVC stored landscape with a 90° rotation tag and a variable frame rate | Time everything by presentation timestamp, not frame index. Apply the rotation tag before pose estimation |
| Phone on the ground, mostly fixed (a few handheld) | Assume a static camera. Record the gravity vector so "vertical" means true vertical, and flag shaky clips instead of stabilising them in v1 |
| Bright sky and window backlight make dark silhouettes | Meter exposure on the subject while recording. Boost contrast (CLAHE/gamma) only on the frames fed to the pose model |
| Clips run 5–300 s and include setup before and dismount after | Split each clip into prep, working reps and dismount (the existing `extrema_cycle` trim already does this) |
| No markers in shot; the grid carries no scale | Report distances in **body units** (torso length or body height), angles in degrees, times in seconds |
| Tango needs the feet; pull-ups often crop the hands at the top | Use a pose model with foot points. Treat missing points as gaps and interpolate short ones |

## Architecture

- **Language and UI:** Kotlin, Jetpack Compose, single activity. Minimum SDK 29; the target device is a Samsung on Android 16.
- **Camera:** CameraX with `Preview`, `ImageCapture` and `VideoCapture` (Recorder), locked to portrait at 1080p30. The grid is a Compose `Canvas` over the preview (thirds, centre cross, or a horizon line), drawn on screen only and never burned into the file.
- **Capture sidecar:** with each clip, save a JSON file with the drill type, camera view, device gravity vector (sampled), exposure settings and timestamps.
- **Analysis runs as a `WorkManager` job** after recording stops, on clips recorded in the app only (no import of existing videos). It survives the app going to the background and shows progress.
  1. Decode with `MediaExtractor` + `MediaCodec` into an `ImageReader`, rotation applied. The sample rate is set per recipe: tango recipes use every frame (30 fps); pull-up and push-up recipes use 15 fps, as the desktop recipes do.
  2. Pre-process: crop around last frame's person box, then contrast boost.
  3. Pose: **MediaPipe Pose Landmarker (heavy model) in VIDEO mode** (agreed; heavy for accuracy, decision 8). It gives 33 points including heels and toes, tracks across frames and runs on the GPU. It sits behind a `PoseEstimator` interface so the desktop models (RTMPose or MoveNet over ONNX Runtime Mobile) could be swapped in later, but no fallback ships in v1.
  4. Signals → events → metrics, driven by a **recipe** (below).
  5. Write the results JSON and overlay data next to the clip.
- **Storage:** Room for sessions, clips and results. Media stays in app storage, with export to the gallery.
- **Results screen:** video playback with a skeleton and path overlay, a timeline with rep stripes, and per-rep metric cards.

### Modules

```
app/           Compose UI, navigation
capture/       CameraX, grid overlay, sidecar writer, gravity sampler
decode/        MediaCodec frame source (rotation, timestamps, sampling)
pose/          PoseEstimator interface; MediaPipe implementation
analysis/      pure Kotlin/JVM: filters, angles, rep detection, tango metrics, recipes
data/          Room, results JSON
```

`analysis/` has no Android dependencies, so it runs in plain JVM unit tests against pose JSON exported from the desktop pipeline.

## Recipes

Port the desktop recipe idea (`scripts/motion/recipes/*.yaml`) as JSON assets so adding a drill means writing data, not code:

- **Signal:** a landmark axis (e.g. shoulder `y_up`) or a joint angle (e.g. elbow), choosing the most confident side, low-pass filtered at 1.5 Hz.
- **Events:** the `extrema_cycle` strategy (peaks and valleys, minimum prominence, minimum rep and phase durations, motion start).
- **Trim:** a working-rep gate, either a torso fraction or a minimum number of degrees.
- **Metrics:** which angles and paths to report.

Recipes in v1: `pull_up` (shoulder y_up), `push_up` (elbow angle, gate 55°), `tango_walk_side`, `tango_walk_toward` (both with the hip FE + jerk signals, no rep cycles; like the desktop `hip_fe.yaml`). No other calisthenics drills for now. The user picks the drill before recording; this also chooses the recipe.

## Metrics in v1

### Calisthenics (pull-up and push-up only, for now)
- Rep count, keeping prep and dismount reps separate from working reps.
- Per rep: duration of the concentric (lifting) and eccentric (lowering) phases, and the pause at the top and bottom.
- Joint angles per rep: elbow minimum and maximum (range of motion, lockout), hip angle (kipping or piking), body-line angle (shoulder–hip–ankle) for push-ups.
- Rep-to-rep consistency: range of motion and tempo spread across the set.
- Later: path-chord AUC and jerk (MAJ), ported from `phase_metrics.py`.

### Tango walk (body units)
- **Hip flexion/extension (FE), left and right separately:** the signed angle of the thigh (hip → knee) from **gravity-down vertical**: + is flexion (thigh forward), − is extension. This is the same definition as the desktop `motion.hip_fe` and `recipes/hip_fe.yaml`. It is filtered with a 4th-order Butterworth low-pass at 3 Hz (zero-phase). Tango analyses **all 30 fps** (decided), so jerk sees quicker changes than the desktop's 15 fps. Savitzky–Golay windows are set in seconds, not samples, so they cover the same time span at either rate.
  - Side-on view only: computed from the 2D image thigh vector, rotated to gravity using the sidecar. "Forward" is the walking direction, taken from the hip path.
  - Toward-camera and back views: no FE (decision 9). The thigh swings in depth there, and MediaPipe's 3D world landmarks were not good enough.
  - Per step and per clip: peak flexion, peak extension, range, and the left/right difference.
- **Jerk:**
  - FE jerk per leg (deg/s³): the third derivative of filtered FE by Savitzky–Golay (order 3), as `hip_fe.jerk_of` does. It is also split into flexion and extension phases.
  - Hip-centre jerk magnitude (body units/s³) from the hip path. Summarised as RMS and 95th percentile, as `walk_metrics` does.
  - Shown as time series under the video, with the high-jerk stretches marked on the timeline.
- **Side-on view:** hip and foot paths along the walking direction; step length (in leg lengths) and step timing; up-and-down hip bob.
- **Toward-camera view:** sideways drift of the hips and feet from the walking line (do the steps track one line?); step timing. Depth comes only from change in apparent size, so v1 reports that as a trend, not a distance.
- **Posture alignment (both views):** angles of the head-over-shoulders, shoulders-over-hips and hips-over-ankle segments against **gravity vertical** (from the sidecar), per frame and per step.
- Weight transfer onset: when the moving ankle stops (ported from `walk_metrics.weight_transfer_onsets`).
- Not in v1: hip rotation relative to the shoulders. The desktop needed 3D models (SAM3D) for it, and 2D from one view is unreliable.

## Validation

The desktop pipeline already has ground truth for this footage, so motcap is checked against it:

1. **Analysis parity (JVM tests):** export desktop pose tracks for the 2026-12-11 pull-ups and push-ups and the tango 2026-12-02/03 walks. Run the Kotlin analysis on them and compare against `scorecard.json` / `walk_metrics` / `hip_fe_series.csv`: rep counts must match exactly, phase times within 1 sample, angles within 3°. For the same input series, the Kotlin filter and jerk code must match scipy (`filtfilt`, `savgol_filter`) to within 1%. The desktop data is 15 fps, so these parity tests run the tango recipe at 15 fps; the app itself runs it at 30 fps.
2. **Pose parity (on device):** this also compares MediaPipe 2D/3D hip FE against the desktop SAM3D FE for the same walks.
    an instrumented test (not a user-facing feature) pushes desktop clips to the phone with `adb` and runs MediaPipe on them. Compare its keypoints with RTMPose, focusing on backlit clips (tango hallway, calisthenics against the sky).
3. **Golden set:** about 10 clips per drill recorded with motcap itself, rep counts labelled by hand, kept outside git.

## Milestones

| # | Deliverable | Done when |
|---|---|---|
| 1 | Project skeleton, CameraX preview, grid overlay, photo + video capture to portrait 1080p30, sidecar with gravity | Recording on the phone works with a grid on screen and a sidecar beside each clip |
| 2 | `analysis/` JVM module: filters, angles, `extrema_cycle`, trim, recipe loader + pull-up/push-up recipes | Parity tests pass on exported desktop pose data |
| 3 | Decode + MediaPipe pose in a WorkManager job, triggered when recording stops | Pose runs on its own after a recording stops and writes `<stem>.pose.json` beside the clip. No speed target for now (decision 8) |
| 4 | Results screen: playback, skeleton overlay, rep stripes, rep cards | A recorded pull-up set shows correct reps and elbow angles |
| 5 | Tango walk recipes: hip FE (left/right) and jerk (side-on only, decision 9), paths, posture alignment against gravity, steps | Side-on FE checked against a reference on real side-on walks (none exist yet: every desktop walk is filmed toward the camera) |
| 6 | Backlight handling: subject metering while recording and contrast pre-processing; a warning when pose confidence is low | Backlit golden clips reach pose coverage comparable to front-lit ones |
| 7 | Export (wanted, lowest priority): results JSON + video in the desktop `videos/<domain>/<session>/{raw,analysis}/` layout, shared as a zip via the Android share sheet | A session from the phone opens in the desktop app |

## Progress

- **Milestone 1: built, not yet tested on a phone (2026-12-20).** Unit tests pass (gravity maths, grid geometry, sidecar format, file naming). Build: `./gradlew :app:assembleDebug`; install: `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Captures go to `/sdcard/Android/data/com.motcap/files/Movies/sessions/<yyyy-MM-dd>/<yyyyMMdd_HHmmss>.{mp4,jpg,json}`.
  - Drill choices: pull-up, push-up, tango walk. View choices: side-on, toward, back. Grid modes: off, thirds, fine, level (follows gravity, turns green within 1° of level).
  - Sidecar: drill, view, grid mode, start time, duration, device, stored size and rotation, target fps, gravity samples at 10 Hz, and a summary (true-down vector in the image, roll, camera tilt, spread).

- **Milestone 2: done (2026-12-20).** `analysis/` is a plain Kotlin/JVM module (no Android), linked into the app.
  - Ported from the desktop: the Butterworth design and `filtfilt`, the desktop `lpf`, Savitzky–Golay (`interp` edges), `find_peaks` (distance + prominence), `np.gradient`/NaN fill, elbow angle and left/right choice by confidence (`joint_chain` and `angle_roles`), `extrema_cycle` (peaks, bottoms, motion start), the working-rep gate (degrees or px), and the recipe loader (desktop recipe JSON schema).
  - Built-in recipes: `analysis/src/main/resources/recipes/{pull_up,push_up}.json`, with the same event settings as the desktop.
  - Parity: `tools/export_parity_fixtures.py` exports fixtures from the desktop pipeline (it re-runs the desktop code first to confirm its saved output is current). The Kotlin results match scipy/numpy to 1e-9 (filters to 1e-8). They give the same reps, roles and set times on 7 clips from 2026-12-11 (4 pull-up, 1 push-up, 2 pike push-up), and the same elbow angle (within 0.001°) and chosen arm from raw RTMPose keypoints.
  - Two desktop behaviours changed for the app (decision 7). The desktop behaviour stays available as `RecipeRunner.Mode.DESKTOP_PARITY`, which the parity tests use:
    1. **Smoothing:** the primary is low-passed at the recipe's `lpf_hz` (1.5 Hz) before reps are found (`ExtremaParams.smoothPrimary`).
    2. **Pull-up gate:** a working rep must rise at least 65% of the torso length (median shoulder-to-hip distance, `Body.torsoPx`). The fixed 220 px is now only a fallback for when the hips or the hands aren't tracked. Since 2026-12-25 pull-ups count only while the hands hold the bar (`BarHang`), so the walk-in, the jump and the drop are left out, and a working rep must rise at least 60% of the way from the hang to the bar. Torso length made a poor gate: with the camera low and close, full pulls came out at 60 to 65% of it.
  - Checked on the same real clips: torso lengths match the desktop's estimate exactly (326–333 px, so the gate is 212–217 px). With motcap's changes every clip keeps exactly the desktop's working reps. In long lockout holds, smoothing can mark the top at a different point of the hold (push-up 1000083183, rep 1: about 1 s later).

- **Milestone 3: done (2026-12-21).** After a recording stops, a WorkManager job decodes the clip (MediaCodec, rotation applied), runs MediaPipe Pose Landmarker heavy on the GPU at the drill's rate (15 fps reps, 30 fps tango) and writes `<stem>.pose.json`. On a Galaxy A53 it runs at about 1.5–3.7× the clip length (no target, decision 8). Also added: Bluetooth shutter remotes (volume-up/Enter etc.; tested with an "AB Shutter3"), front/back camera switch (`lens` in the sidecar; front video saved unmirrored).

- **Milestone 4: done (2026-12-21).** The job also writes `<stem>.results.json` (`ClipAnalysis`: reps from the drill's recipe, elbow angle of the better-tracked arm, per-rep up/down time and elbow range). A "Clips" button opens the recording list; each clip opens a results screen: playback (Media3) with the skeleton drawn on it, the elbow-angle chart with rep stripes and a playhead (tap to seek), and rep cards (tap to seek). Tango clips show the skeleton only until milestone 5. Clips analysed before this compute their results when first opened.
  - Not yet checked against a real push-up or pull-up set recorded on the phone. In a synthetic test, a set that starts and ends on a perfectly flat lockout counts one rep fewer than it has, because the recipe (like the desktop's) needs a top on each side of a rep.

- **Milestone 5: done (2026-12-21), committed.** Tango walk clips get walk results (`TangoWalk`, in `<stem>.results.json` as `walk`; results schema v3, older files are recomputed on open).
  - **Side-on:** hip FE per leg from the 2D thigh against gravity-down (the sidecar's roll), 3 Hz low-pass; FE jerk (Savitzky–Golay, 0.6 s window); peak flexion/extension and left/right difference; steps from flexion peaks; step length in leg lengths; trunk, head and hips-over-ankles lean (+ forward).
  - **Toward / back:** side tilt of the trunk and head, steps from the feet (the front foot sits lower in the image), sideways wander of the hips. No FE or forward lean (decision 9).
  - **All views:** hip-centre jerk in torso lengths/s³ with the top 10% marked on the timeline, a fading hip path on the video, and a warning when hips and knees are clearly visible in under 60% of frames (their low-visibility frames are left out).
  - Results screen: FE chart (side-on) or side-tilt chart, lean chart, and a list of measures.
  - Checked: synthetic side-on and toward walks (tests), and the phone's two tango clips (toward, front camera). In the 20 s one the knees were in shot in only 42% of frames.
  - Toward-camera FE was tried and dropped: MediaPipe world landmarks against the desktop SAM3D FE on the seven 12-02/03 walks gave 8.4° RMS (target 5°), with under half the thigh swing on the 12-02 walks. MediaPipe's world axes also ignore the camera's pitch (a 20° phone tilt left the world trunk within 7° of image vertical).
  - Also added: a Share button on the results screen that sends the clip's video through Android's share sheet (WhatsApp etc.), via a FileProvider.
  - Not yet checked: side-on FE on a real walk (no side-on reference exists), and foot-based steps on a full toward-camera walk.

- **Field log (2026-12-21), committed.** For field trips the app keeps a diagnostic log on the phone (`diag/FieldLog`): one file per day in `Android/data/com.motcap/files/logs/motcap-<date>.log`, kept 30 days. It records app start (version, device, free storage, battery), how earlier runs ended (crash, ANR, killed for memory; Android 11+), screens, camera binding and lens switches, remote shutter presses, each photo and recording (settings, length, size, finalize errors), pose jobs (start, timing, result summary, failures with stack traces), results opening and playback errors, shares, uncaught crashes, and the app's own logcat warnings and errors (copied when the app goes to the background and after each pose job). Read it with `adb pull /sdcard/Android/data/com.motcap/files/logs`, or send it with the **Logs** button on the Recordings screen.
- **Send for analysis (2026-12-21), uncommitted.** A **Send** button on each clip's results screen sends the clip to the desktop for further analysis (for captures that the phone's drills don't cover). It uploads the video, sidecar, `<stem>.pose.json` and `<stem>.results.json` to `tools/motcap_receiver.py` (plain HTTP on the home Wi-Fi, port 8765, SHA-256 checked, no auth). The receiver files them in `$MOTCAP_DIR/<date>/raw/`. The upload is a WorkManager job that waits for Wi-Fi and retries; `<stem>.sent.json` marks a finished send, and the Recordings list shows "sent". The receiver address is typed once in the Send dialog. The Recordings screen's **Send** button sends several clips at once: today's clips with tick boxes (unsent ones ticked, All/None). Each Send press is one batch with one progress notification ("Sending 5 of 18 · 18:35:06 45%", then "Sent 18 clips to the desktop" or how many failed). On 2026-12-21, 18 clips (1.57 GB) went over home Wi-Fi in about 2.5 minutes, four at a time; one connection reset was retried, and every file matched by SHA-256. Send is in the developer build only; see "Builds: user and developer" below.

- **Pull-up form checks (2026-12-31).** Pull-ups get form checks like the pike push-up's (`PullUpForm`; results schema v8, older files are recomputed on open).
  - **Arms straight before the pull:** elbow at least 160° in the second before the pull or during it, on the better-seen arm.
  - **Height:** each rep's top at least 85% of the clip's highest, measured from the hang (at 90%, three complete-looking reps missed it by a point). It compares reps with each other, so it can't tell that a whole set was low. One rep alone gets no height check.
  - Half reps (under 60% of the way to the bar) are listed and miss the height check. Rises under 20% are still left out as sway.
  - A rep now starts when the pull starts and ends when the lowering ends (`ExtremaCycle.moveEnd`), so hanging after the mount or between reps is in no rep. The old start search began at the top, where the body is slow too, and always fell back to the lowest point of the hang.
  - When the hand the camera sees finds more reps than both hands do, that one is used. From the side the hidden hand used to lose reps.
  - Checked on the pull-up clips of 2026-12-16 and 2026-12-29: 3, 2, 3, 3, 2 and 4 reps, as counted by eye (before: 3, 2, 2, 3, 1 and 1). The four clips of 2026-12-21 with a bar keep their counts.
  - Drawn on the video in the Skeleton view (`PullUpMarks`, schema v8): the measured arm and its angle before each pull, a line at the highest rep's shoulders, the 85% limit, and the height at each top. A verdict appears when the rep earns it. Side-on pull-ups now open on Skeleton instead of Path. The arm is marked only while it is straight. The shared "with skeleton" video has the same drawings (`PullUpDrawing`).

## Builds: user and developer (2026-12-22, built)

Two builds from one codebase, as Android product flavors (`user`, `dev`). The user build is a strict subset of the developer build. They replace the old `-Pmotcap.send` switch: flavor code lives in `app/src/dev` and `app/src/user`, flavor tests in `app/src/testDev` and `app/src/testUser`.

- **Gradle.** `assembleDevDebug` is the one for my phone (`app/build/outputs/apk/dev/debug/app-dev-debug.apk`, id `com.motcap.test` since 2026-12-25, so it updates the installed app and keeps its clips when signed with the same debug key). `assembleUserRelease` is the release (id `com.motcap.user` for now, so both can sit on one phone; unsigned until a signing key exists). `checkUserBuildOffline` (part of `check`) fails if a user merged manifest has INTERNET.
- **Size.** The user APK is only about 0.2 MB smaller: the MediaPipe model and libraries are almost all of it.

- **User build (release).** Works on the phone alone: record, Analyze and Capture modes, on-phone pose and form checks, the built-in drills, Clips (thumbnails, photos, playback), Analyze as…, Share through Android's share sheet, and the field log. The picker has no New exercise and no receiver recipes (bundling recipes in the app is later). It never talks to the Tailscale network or home machines. **Network:** no INTERNET permission (removed in the merged manifest); ACCESS_NETWORK_STATE stays, from WorkManager, and only reads connectivity; no cleartext config.
- **Developer build (mine).** Everything in the user build, plus the parts that talk to my machines: the receiver and Send (one clip or today's clips), pairing and the phone key, Clips › Receiver, the New exercise flow (inbox, first look, agent loop, recipes fetched back), and recipe sync. **Network:** INTERNET and ACCESS_NETWORK_STATE, cleartext only to the receiver.
- **Where it sends.** The receiver moves to an always-on home server, which calls a GPU desktop (usually off) only for heavy GPU work, when it is on. The developer build has no built-in receiver address: it is set once in Clips › Receiver.
- **Feature map.** Receiver, Send, pairing, New exercise: developer only. New exercise needs the agent loop, so the user build doesn't offer it.
- **Checks.** Flavor tests: the user build has no upload classes and removes INTERNET; the developer build has Send, the receiver dialog and no built-in receiver address. Both flavors build and test before each commit.
- **Later, not V1.** Letting end users run their own experiments or add features (their own recipes, say).

- **Keys (2026-12-31).** The two builds have different keys, both outside the repo.
  - Developer build: the shared key of my apps (`~/.config/android-app-key`). `tools/install_dev.sh` builds, signs and updates the phone. `signing/lineage` proves that the shared key replaces the debug key the app had before, so the clips stay. Keep that file.
  - User build: its own key in `~/.config/form-check-release-key`, found through `~/.android/motcap-release.properties`. The key of 0.1.0 is lost, so 0.1.0 can't be updated. Back this one up: without it no release can be updated.

## Decisions (2026-12-20)

1. Pose model: MediaPipe Pose Landmarker.
2. No import of existing gallery videos; the app analyses only what it records.
3. Export to the desktop project: wanted, as the last milestone.
4. Calisthenics drills: pull-ups and push-ups only for now.
5. Tango stays in v1. Its walk metrics include hip flexion/extension and jerk.
6. Tango analysis uses all 30 fps.
7. Rep detection low-passes the primary signal first, and the pull-up working-rep gate is 65% of torso length (fixed px only when hips are missing).
8. (2026-12-21) Precision over speed: analysis runs offline after recording, so there is no speed target for now, and pose uses the heavy (more accurate) MediaPipe model rather than the lighter full one.
9. (2026-12-21) Hip flexion/extension is measured on side-on clips only. A toward-camera view isn't suited to it (the thigh swings in depth). Correct form matters more than rep counts.

## Open questions

None right now.
