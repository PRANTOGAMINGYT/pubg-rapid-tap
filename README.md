# Rapid Tap

Native Android (Kotlin + Jetpack Compose). One floating button: **hold = rapid taps at the button centre, release = stop.**

## Get the APK
- **Releases:** Download `app-release.apk` (recommended) or `app-debug.apk` from the repository's **Releases** tab.
- **Actions:** Push to `main` (or trigger manually) -> Actions tab -> **Android Build & Release** -> download `RapidTap-release-apk` or `RapidTap-debug-apk`.
  Tagging a commit `v*` (e.g. `v1.0.0`) automatically publishes a GitHub Release with both APKs attached.
- **Locally:** `./gradlew assembleDebug assembleRelease` -> `app/build/outputs/apk/{debug,release}/app-{debug,release}.apk`.

## First run
Open the app, grant "Display over other apps", enable the Rapid Tap accessibility service
(Android 13+ sideloads: App info -> three dots -> Allow restricted settings), then Start.
Tap the small edit icon for settings. "Move button" enters edit mode, the icon becomes a check mark = Done/Lock.

## How hold-to-fire works (and its limits)
- Finger goes DOWN on the button, so Android binds that touch stream to the overlay window.
- The overlay then becomes touch-transparent (FLAG_NOT_TOUCHABLE, window alpha 0.75 for the untrusted-overlay rule),
  so generated taps at the button centre reach the game underneath, while the real finger's UP/CANCEL still reach us.
- `dispatchGesture()` cancels a running gesture when a new one starts, so the Accessibility Engine keeps exactly one tap
  in flight and waits for its callback before scheduling the next. Effective rate is limited by gesture latency
  (usually well below 50 taps/s); the interval slider is a target, not a guarantee.
- Accessibility taps come from a different input source than the real finger. Older AOSP versions may reset or drop the
  physical finger's stream when a second source touches down. If that happens the release could be lost.
  Safety nets: the "Safety auto-stop" timer (Advanced settings), screen-off, session-off and service-stop all force a release.
  If Android cancels the touch right as clicking starts, the app tells you instead of pretending it works.
- Root Engine injects through the touchscreen's own evdev node, so the extra finger is a 2nd pointer of the same device
  (no source conflict). It uses the panel's highest MT slot and fixed `su -c` commands only (`id`, `getevent -lp`,
  `test -w <validated path>`, `tee <validated path>`). No scripts, nothing written to disk or partitions.
  /dev/uinput was investigated but needs ioctl() calls, i.e. a native root helper binary, so it is not used.
- Root caveats: assumes `struct input_event` is 24 bytes (64-bit userland) or 16 bytes (32-bit); some panel drivers
  drop slots they did not report themselves; if the device reports one contact only, it is reported unsupported.

## Status
Audited, fixed for Android 12–15 compatibility, lint-checked (`lintDebug`), and compiled cleanly into both debug and release APKs. It has not yet been tested on a physical Android device, so report any device quirk or logcat output.
