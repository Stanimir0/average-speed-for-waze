# M Edition (version 1.1.M)

A personalised build of the app for one user. It lives only on the branch `feature/version-1.1-m`.
The standard app (1.1.0, the `main` branch and the `v1.1.0` release) is unchanged and both can be
installed on the same phone.

| | Standard | M Edition |
|---|---|---|
| Application ID | `com.avgspeed.companion` | `com.avgspeed.companion.m` |
| App name | Average Speed Companion | Waze Average Speed M (Bulgarian: Средна скорост M) |
| Version name / code | 1.1.0 / 2 | 1.1.M / 3 |
| Launcher icon | green background | purple background |
| Fuel estimation | no | yes |

The source package inside the code stays `com.avgspeed.companion` (it is only the installed identity
that changes), so the two editions share one code base and nothing else was renamed.

## What was checked for conflicts between the two apps

- **Application ID, data and settings:** each app has its own data folder and its own settings file.
  Checked on an emulator: after saving a vehicle in the M Edition, only the M Edition's settings file
  contains it; the standard app's file does not.
- **Manifest:** there is no content provider (so no authority), no file provider, no deep link and no
  custom permission with a fixed name. The only intent filter is the launcher one. Service and
  activity intents are explicit and sent to the app's own package.
- **Notifications:** notification and channel ids only exist inside one app, so the same numbers do
  not collide.
- **Intent action strings** (such as `com.avgspeed.companion.START`) are the same text in both apps. They
  are always sent to the app's own service by class name, so they cannot reach the other app.

**Run only one edition at a time.** Both apps would start their own GPS tracking, and both would draw a
widget at the same default place while Waze is open. They do not interfere in storage, but using both at
once doubles the GPS and battery use and stacks two widgets. Press Stop in the one you are not using.

## Fuel estimation

Everything here is an **estimate** calculated from GPS distance and speed and from one number you
type in. Nothing is measured from the engine, no OBD2 device is needed, and there is no internet use.

### Vehicle settings (bottom of the main screen)

- Make and model (free text, up to 40 characters, optional)
- Average consumption in L/100 km (required to show any fuel figure)
- Fuel price per litre (optional)

Nothing is built in: no vehicle or consumption is hard-coded. You can edit or clear them at any time
(clear every field and press Save to remove the vehicle). Rules, enforced on save:

- Consumption must be a number greater than zero and at most 100 L/100 km. Zero, negative values,
  text, several decimal points, exponents (`1e3`), `NaN` and `Infinity` are rejected with a message.
- Price is optional (blank means none); if entered it must be greater than zero and at most 1000.
- A comma or a point is accepted as the decimal sign (`8,5` and `8.5`).
- Nothing is saved unless every field is valid.

### Calculations

| Value | How |
|---|---|
| Estimated fuel used | distance x average consumption / 100. Example: 50 km at 8.5 L/100 km = 4.25 L |
| Configured average consumption | the number you entered (the baseline). Fuel used divided by distance always gives exactly this value, so the figures stay consistent |
| Estimated cost | fuel used x price per litre. Hidden when no price is set |
| Estimated current consumption | the baseline multiplied by a speed factor (below) |

The distance is the same distance the app already measures; there is no second GPS subscription. Because
that distance only grows while the car is judged to be moving, **no fuel is counted while stationary**
(the app cannot know whether the engine is running).

### Speed-dependent estimate ("Now")

A single average does not tell the app how your car really behaves at different speeds. So "Now" uses one
generic, documented curve, **not** data about your vehicle:

| km/h | 5 | 10 | 20 | 30 | 40 | 60 | 80 | 100 | 120 | 140 | 160 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| factor | 1.90 | 1.70 | 1.35 | 1.15 | 1.05 | 1.00 | 0.97 | 1.08 | 1.30 | 1.65 | 2.10 |

Current consumption = your average x factor (linear between the points, held flat beyond them). The shape
is the usual one: worse when crawling, best at moderate speed, rising quickly at high speed. The values
are in `FuelModelConfig` in `domain/Fuel.kt` and can be changed in one place.

Safeguards:

- The GPS speed is smoothed with a 4 second time constant, so one bad fix cannot make the number jump.
- GPS speeds above 220 km/h are treated as errors and clamped.
- The factor is limited to 0.8 to 2.2, so the result stays between 0.8 and 2.2 times your average.
- Below 5 km/h, or with no reliable speed, "Now" shows a dash instead of a number.

### On the widget

Four extra small lines under the speed, each of which can be switched on or off in the settings (and a
master switch for all of them): GPS speed, "Now ≈ ... L/100", "Avg ... L/100", and "Used ≈ ... L" (with the
cost after it when a price is set). With no vehicle saved, none of them appear and the widget looks as
in the standard app. The main screen shows the same figures in the "Measured so far" list.

All existing behaviour is kept: automatic show and hide with Waze, expanded and minimised states,
dragging, saved positions, Total and Moving averages, reset, and tracking that continues when the widget
is hidden.

## Accuracy limits

- "Now" is a rough, generic estimate. It can be wrong for your car by a wide margin, in either direction.
- The average-based figures (fuel used, cost, "Avg") are only as good as the average you entered and as
  the GPS distance. If your real average differs, so will they.
- Real consumption also depends on the engine, load, traffic, gradient, temperature, tyres and driving
  style. None of that is known to the app.
- Fuel used counts only distance travelled. Idling, warm-up and time stopped with the engine on are not
  counted.
- The speed model has not been compared with real consumption measurements.

## Testing (what was and was not done)

Run on a Windows PC with the project's existing build setup (see the README), on the `feature/version-1.1-m`
branch:

- The standard app (from `main`, unchanged) was built first: 239 unit and simulated-device tests passed,
  lint 0 errors and 6 warnings.
- The M Edition: 309 tests passed with 0 failures (the 239 existing tests plus 70 new ones); lint 0 errors,
  the same 6 warnings. The new tests cover the formulas for several distances and consumptions, input
  validation (valid, empty, zero, negative, text, too large, comma and point, names), the speed curve and
  its limits, smoothing, storage of the vehicle, the widget lines (with and without a vehicle or price,
  standing still, switching lines off), the form (rejecting bad input, saving, editing, clearing, Bulgarian
  text) and the application identity (ID and version).
- On an emulator (Android 13, software-emulated, with a stand-in app named `com.waze`, not real Waze): both
  editions installed together with different user ids and data folders; the vehicle was entered through
  the real form and saved only in the M Edition; the widget appeared by itself over the stand-in Waze with
  the fuel lines, minimised to the bubble on a tap, disappeared on the home screen and came back expanded.
  The existing on-device smoke test (`DeviceSmokeTest`, fed positions, fake Waze detector) also passed
  against the M Edition: widget hidden outside Waze, shown inside, distance still growing while hidden,
  then reset and stop (1 test, OK).

**Not verified:**

- No test was done on a physical phone, in a real car, or with real Waze.
- Live fuel numbers while driving were not seen: the emulator could not produce a moving GPS. The fuel
  numbers were verified with fed positions in the automated tests, not with a real GPS.
- The accuracy of the speed curve and of any figure compared with a real fuel measurement.
- Bulgarian text on a real screen (checked only in automated tests), rotation, and battery use.

## Files

- `app/src/main/java/com/avgspeed/companion/domain/Fuel.kt`: validation, formulas, the speed model and the smoother
- `app/src/test/java/com/avgspeed/companion/FuelTest.kt`: 18 unit tests of the above
- Display and storage changes in `Formats.kt`, `OverlayManager.kt`, `MainActivity.kt`, `AppSettings.kt`,
  `DataStoreStatsRepository.kt`, `AverageSpeedCalculator.kt` (exposes the current speed), `TrackingController.kt`
  (keeps the smoothed speed), the layout and the two string files
