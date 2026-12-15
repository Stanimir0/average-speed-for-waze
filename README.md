# Average Speed Companion (unofficial Waze companion)

An Android app that measures your average driving speed with the phone's GPS and shows it in a
small floating window that appears by itself while Waze is on screen. It does **not** modify Waze
or read its data.
Not affiliated with or endorsed by Waze.

- Version 1.1.0, package `com.avgspeed.companion`

> **This branch (`feature/version-1.1-m`) is the personal "M Edition", version 1.2.M (Smart Fuel Estimation)**, package
> `com.avgspeed.companion.m`. It installs next to the standard app and adds an estimated fuel
> consumption feature with a vehicle profile, optional FuelEconomy.gov reference data and calibration. See [docs/M_EDITION.md](docs/M_EDITION.md). The standard 1.1.0 release and
> the `main` branch are unchanged.
>
> **[Download AverageSpeedCompanion-M-1.2.M-debug.apk](https://github.com/Stanimir0/average-speed-for-waze/releases/download/v1.2.M/AverageSpeedCompanion-M-1.2.M-debug.apk)**
> ([release notes](https://github.com/Stanimir0/average-speed-for-waze/releases/tag/v1.2.M)).
> A debug-signed test build; it works once the `v1.2.M` release is published with this file attached.

- Android 8.0 (API 26) or newer, with Google Play services
- English and Bulgarian
- Offline: no internet permission, no accounts, no route history

> Built from TRD v1.0. The author has tried version 1.1.0 on a physical Android phone and reports that
> it works. That check was informal: no measurement accuracy figures were recorded, and the
> [test report](docs/TEST_REPORT.md) and [device checklist](docs/DEVICE_CHECKLIST.md) still describe
> only the automated and emulator testing. Treat the speed as an estimate, not proof of legal speed.

## Install the APK

**[Download AverageSpeedCompanion-1.1.0.apk](https://github.com/Stanimir0/average-speed-for-waze/releases/download/v1.1.0/AverageSpeedCompanion-1.1.0.apk)**
([release notes](https://github.com/Stanimir0/average-speed-for-waze/releases/tag/v1.1.0))

It is a test build (a debug build, not a store release). You can also build it yourself, see
"Build from source".

**Without a computer:** copy the file to the phone, open it in the Files app, and allow
"Install unknown apps" for that app when Android asks.

**With a computer:** turn on Developer options > USB debugging on the phone, connect it, then:

```
adb install -r AverageSpeedCompanion-1.1.0.apk
```

The debug build is signed with the build computer's debug key. A build signed on another
computer cannot update it in place; uninstall first (this erases the saved totals).

## Set up once

1. Open the app and read the introduction.
2. Allow **precise** location. Approximate location is not enough.
3. Under "Permissions and access" allow:
   - **Display over other apps** – needed for the floating widget.
   - **Usage access** – needed for the widget to follow Waze.
   - **Notifications** (Android 13+) – gives Reset and Stop buttons while driving.
4. Press **Start tracking** once.

From then on just open Waze. Tracking and GPS stay on in the background, the widget appears
whenever Waze is in front and disappears when you leave it. This lasts until you press **Stop**,
reboot the phone, force-stop the app or Android kills it; then press Start again.

**This uses GPS and battery the whole time, not only while Waze is open.** Press Stop when you
finish driving.

On Android 13+ a side-loaded app may show "Restricted setting" when you try to enable Usage access
or the overlay. Open the phone's Settings > Apps > Average Speed Companion > ⋮ >
"Allow restricted settings", then try again.

On Xiaomi/HyperOS, Huawei, Oppo and similar phones, also set the app's battery mode to
"No restrictions" and allow autostart/pop-up windows if offered; otherwise the system may stop
tracking.

## Using it

| Action | How |
|---|---|
| Shrink the widget to a small icon | Tap it |
| Open it again | Tap the icon |
| Move the widget or the icon | Drag it; each remembers its own place |
| Widget menu (Hide, Reset, Lock, Settings) | Press and hold the widget |
| Hide until Waze is next opened | Widget menu or notification > Hide |
| Reset totals (asks first) | App screen, notification, widget menu |
| Total / Moving average, size, opacity, theme, language | App screen |
| Stop tracking | App screen or notification |

- Every visit to Waze starts with the full widget, even if you left it minimized.
- Without Usage access (or with the automatic switch off) the app cannot tell when Waze is in
  front. The widget then appears only when you press **Show**, and stays over whatever is on screen
  until you press **Hide**.
- **Total average** = distance / all time measured since you started moving, including stops.
- **Moving average** = distance / time spent moving.
- Totals are kept through Stop, app closure and reboot. Only **Reset** (or uninstalling/clearing
  app data) removes them.
- Parking with tracking on lowers the total average.
- "GPS paused" means the last value is being held. Missed stretches (for example tunnels) are not
  estimated, and the app says that coverage was partial.

Set things up while parked. The figure is an estimate, not proof of legal speed.

## How it works

- A foreground service of type "location" holds one GPS subscription and shows the required
  notification. It is independent of the app's screen, so closing the app does not stop it.
- While the screen is on, the service asks Android's `UsageStatsManager` about once a second which
  app's screen was last resumed. Only "is it `com.waze`" is kept. No Accessibility Service is used.
- Waze in front shows the overlay; two checks in a row without it (about 2 seconds) hide it.
  Hiding removes the window only; measuring never depends on it.
- If Android kills the app, it restarts the service just long enough to post "Speed tracking
  stopped". It does not resume by itself: Android does not reliably allow location access to be
  restarted from the background.

## Build from source

Requirements: JDK 17 or newer (built with JDK 23), Android SDK platform 35 and build-tools 35.0.0.
Set the SDK location in `local.properties` (`sdk.dir=...`) or `ANDROID_HOME`.

```
gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

(`./gradlew` on macOS/Linux.) The APK is written to `app/build/outputs/apk/debug/`.
With a phone or emulator connected: `gradlew.bat connectedDebugAndroidTest`.

Windows notes:

- If the project sits in a very long path, or on another drive than you want the outputs on, add
  `ascBuildRoot=C:/short/path` to `%USERPROFILE%\.gradle\gradle.properties`. It must be on the
  same drive as the project, or the unit tests fail to configure.
- If tests fail with `Could not find or load main class`, look for a stray `"` in your `PATH`.

Pinned versions are in `gradle/libs.versions.toml` (Gradle 8.14.3, AGP 8.9.3, Kotlin 2.1.21).

## Release signing

No signing key is included. `gradlew.bat assembleRelease` produces an unsigned APK. To sign it,
create your own keystore once and keep it (and its password) private and backed up:

```
keytool -genkeypair -v -keystore my-release.jks -alias avgspeed -keyalg RSA -keysize 2048 -validity 10000
zipalign -p 4 app-release-unsigned.apk app-aligned.apk
apksigner sign --ks my-release.jks --out app-release.apk app-aligned.apk
```

`zipalign` and `apksigner` are in the SDK's `build-tools/35.0.0` folder. A Play Store release is a
separate step: check the current target-SDK requirement (likely higher than 35), the foreground
service and Usage Access declarations, a privacy policy and branding rules first.

## Code layout

| Package | Contents |
|---|---|
| `domain` | Pure Kotlin: measurement engine, distance estimator, visibility and geometry rules |
| `tracking` | `TrackingController` (single source of truth) and the location foreground service |
| `data` | DataStore persistence of totals and settings |
| `location`, `integration` | Fused location, Waze foreground detection, permissions and intents |
| `overlay`, `notification`, `ui` | Floating widget, notification, screens |

Thresholds are in `EngineConfig` (`domain/Models.kt`). They are starting values that still need
tuning against real drives.

## Documents

- [Test report](docs/TEST_REPORT.md)
- [Physical-device checklist](docs/DEVICE_CHECKLIST.md)
- [Known limitations and deviations from the TRD](docs/LIMITATIONS_AND_DEVIATIONS.md)
