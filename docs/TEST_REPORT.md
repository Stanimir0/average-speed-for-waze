# Test report - version 1.1.0, 2026-12-14

Build PC: Windows 10, JDK 23, Gradle 8.14.3, AGP 8.9.3, Kotlin 2.1.21, compile/target SDK 35.

## Summary

| Check | Result |
|---|---|
| `assembleDebug` | Passed |
| `testDebugUnitTest` | 239 run, all passed |
| `lintDebug` | 0 errors, 6 warnings (cosmetic/informational) |
| On-device test, Android 13 (API 33) emulator, fed-in positions | 1 passed; the opt-in live GPS test was skipped |
| Manual run on the emulator with a stand-in `com.waze` app | Passed (details below) |
| Measuring from the emulator's location provider | **Not verified**: it delivers one fixed point, so no distance |
| Physical phone, informal check by the author | Reported to work. Phone model, Android version and what was checked were **not recorded** |
| Recorded checklist results, accuracy against a trip meter, the real Waze, a moving car | **No results recorded** |

## Automated tests

Raw result files are not published, because they name the build computer.

| Suite | Tests | What it runs on |
|---|---|---|
| `AverageSpeedCalculatorTest` | 20 | Plain JVM, synthetic fixes |
| `TrackingControllerTest` | 14 | Plain JVM, fake clock and storage |
| `PoliciesTest` (visibility, Waze events, widget geometry) | 10 | Plain JVM |
| `TouchGestureTest` (tap, hold, drag) | 7 | Plain JVM |
| `DataStoreStatsRepositoryTest` | 3 | Robolectric, real DataStore files |
| `AndroidIntegrationTest` (37 cases on API 26, 30, 33, 34, 35) | 185 | Robolectric with fake GPS, Play services and Waze detector |

The integration cases cover: showing and hiding with Waze, measuring while hidden, minimize and
expand, separate saved positions, drag versus tap, late long-press timer, one window only, Hide
until the next visit, missing or revoked Usage access, notification buttons, and the "tracking
stopped" notice after a process kill.

## Emulator run

An x86_64 Android 13 image with **software emulation** (the PC has virtualization disabled), so it
was very slow. The stand-in was a tiny test app with the package name `com.waze`, so the app's
**real** `UsageStatsManager` detector and real overlay window were exercised. It is not Waze.

Seen in screenshots and window dumps:

- Start once, leave the app: no widget on the home screen; full widget over the stand-in; gone on
  the home screen; back, expanded, on return. One overlay window.
- Tap shrinks to the icon; the icon drags; tap expands. Press and hold opens the menu.
- The widget drags, and comes back to the same place after leaving and returning. The icon's place
  survived reinstalling and restarting the app.
- After a forced crash Android restarted the service, which posted the "stopped" notification.
- On-device test (`followWazeMeasureResetStop`, fake detector and positions, real service, window
  and storage): hidden outside "Waze", shown inside, distance still grew while hidden, reset, stop.

Two problems showed up here and were fixed: a drag ended short of where the finger lifted, and a
press-and-hold counted as a tap when the phone was busy.

## Not verified - no recorded results

The author has since tried version 1.1.0 on a physical phone and reports that it works. Nothing
from that check was written down, so the items below remain unverified on paper until the
checklist is filled in.

The real Waze (including its picture-in-picture and permission screens), GPS measurement from a
real receiver, the 5 % distance target, long drives with the screen off, manufacturer battery
managers, battery use, memory use over hours (no profiler was run), rotation and cutouts, dark
theme and Bulgarian layout on screen, side-loading permission restrictions. See
[DEVICE_CHECKLIST.md](DEVICE_CHECKLIST.md).

## Reproduce

```
gradlew.bat testDebugUnitTest lintDebug assembleDebug
gradlew.bat connectedDebugAndroidTest
```

For the opt-in live location test add `-Pandroid.testInstrumentationRunnerArguments.liveGps=true`
and move the phone, or feed an emulator with `adb emu geo fix`.
