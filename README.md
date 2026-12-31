# Form Check

The app was called motcap before. The package names, file names and tools keep that name, so that updates keep your clips.

An Android camera that films an exercise and checks its form on the phone, using MediaPipe pose.
Android 10 (API 29) or newer.

## Two builds

| Build | Package | Network |
|---|---|---|
| User build | `com.motcap.user` | None: no INTERNET permission, works on the phone alone |
| Developer build | `com.motcap.test` | INTERNET, only to send a clip to your own receiver when you tap Send |

Releases offer the **user build** only, as `motcap-<version>.apk`. The developer build is for
building yourself from source (see Build from source below).

## Install

1. Download the APK from the [Releases](../../releases) page, on the phone or on a computer.
2. On the phone, open the file. Android asks to allow installs from that app (the browser or
   Files): allow it, then tap **Install**.
3. Or, from a computer with USB debugging on: `adb install motcap-<version>.apk`.

Updates install over the previous version and keep your clips. Clips are stored in the app's own
folder (`Android/data/<package>/files`), so **uninstalling the app deletes them**: copy them
off first if you want to keep them.

**Version 0.1.0 can't be updated**: the key that signed it is lost. To move to 0.2.0 or newer, copy your
clips off the phone, uninstall 0.1.0, then install the new version. Later versions update normally.

Release APKs from 0.2.0 on are signed with this certificate (SHA-256):

```
41:E6:60:75:3D:D4:8F:EB:50:B0:78:81:A3:F9:2D:F0:38:E9:A6:59:2A:9D:49:23:33:91:81:84:45:C0:38:10
```

Check it with `apksigner verify --print-certs motcap-<version>.apk`.

## Build from source

You need JDK 17 and the Android SDK (platform 35), with `sdk.dir` in `local.properties` or
`ANDROID_HOME` set. Then:

```
./gradlew :app:assembleUserDebug     # user build   -> app/build/outputs/apk/user/debug/
./gradlew :app:assembleDevDebug      # developer build -> app/build/outputs/apk/dev/debug/
./gradlew check                      # tests, and the check that the user build has no INTERNET
adb install -r app/build/outputs/apk/dev/debug/app-dev-debug.apk
```

Debug builds are signed with your own debug key, so they can't update an APK from Releases (or
the other way round) without uninstalling first, which deletes the app's clips.

The pose model is downloaded on the first build. Release signing reads a properties file with
`storeFile`, `storePassword`, `keyAlias` and `keyPassword`, named by `motcap.signing` in
`~/.gradle/gradle.properties` or by `-Pmotcap.signing=<file>`; without one the release APKs are
unsigned.
