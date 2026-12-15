# M Edition (version 1.2.M, "Smart Fuel Estimation")

A personalised build of the app for one user. It lives only on the branch `feature/version-1.1-m`
(never merged into `main`). The standard app (1.1.0, the `main` branch and the `v1.1.0` release) is
unchanged and both can be installed on the same phone.

| | Standard | M Edition |
|---|---|---|
| Application ID | `com.avgspeed.companion` | `com.avgspeed.companion.m` |
| App name | Average Speed Companion | Waze Average Speed M (Bulgarian: Средна скорост M) |
| Version name / code | 1.1.0 / 2 | 1.2.M / 4 |
| Launcher icon | green background | purple background |
| Fuel estimation | no | yes |
| Internet permission | none | yes, only for the optional vehicle look-up |

The source package inside the code stays `com.avgspeed.companion` (only the installed identity differs).

## What changed from 1.1.M to 1.2.M

- A separate **Vehicle and fuel** screen (opened from the main screen) replaces the small form: make, model,
  production year, engine/variant, fuel type (petrol, diesel, LPG, hybrid, electric), transmission, your own
  average consumption and the fuel price. Everything is optional and editable at any time; nothing is hard-coded.
- **External reference data** from FuelEconomy.gov, only when you press a button (see "Data sources").
- A **baseline** with a visible source and confidence (entered by you, reference, or calibrated).
- **Adaptive calibration** from refuelling entries (optional, with history, edit and delete).
- A better **estimation engine**: speed, acceleration and braking, stop-and-go and an inferred driving
  context (urban / extra-urban / motorway). Fuel used is now summed per distance step instead of
  distance times a fixed average, so "Trip avg" is a result and not an echo of the baseline.
- A separate **trip cost** line on the widget with its own switch.
- Reference data is cached locally with an expiry; the app works fully offline.

## Data sources investigated

This was researched, not guessed. Terms and documentation were read where they could be reached.

| Source | Result | Why |
|---|---|---|
| **Spritmonitor.de** (real-world user consumption) | **Not integrated** | Its terms of use (section 6, German text binding, dated 30 July 2020) allow automated scanning (scraping), integration of content and use of data interfaces (APIs) **only with the site operator's written consent**. I found no public API documentation and no consent exists. Its robots.txt also reserves rights against automated and AI use. Nothing was scraped or called. If you obtain written consent from the operator, a `ReferenceProvider` for it can be added without touching the rest of the app. |
| **FuelEconomy.gov** (US EPA / Department of Energy) | **Integrated** (see caveat) | Official, documented web service, no key needed, data published by a US government agency under the EPA data licence (listed on data.gov; I did not read the licence text in full). |
| **EEA CO2 from passenger cars** (EU type-approval and real-world datasets) | **Not integrated** | Bulk CSV/Excel datasets, not an API; large; new cars only (WLTP era); I did not verify the licence text. Embedding or downloading it was out of scope and could not be justified as reliable per-vehicle lookup. |

### FuelEconomy.gov: what is and is not known

- Used endpoints (read-only GET, documented): the model menu for a year and make, the options menu for a
  model, and one vehicle record by id. They return US fuel economy in MPG (combined, city, highway), which the
  app converts to L/100 km (235.2146 / mpg).
- Limits: no key, no documented rate limit that I found; the app makes at most about 4 requests per look-up,
  only when you press a button, has 8 second timeouts, does not follow redirects, accepts only HTTPS to
  `www.fueleconomy.gov` and caps a response at 1 MB. Results of a search are cached for 24 hours in memory.
- Coverage: mostly vehicles sold in the **United States**. Many European models, engines and older cars are
  missing, and a US variant of a car can differ from the European one. The numbers are **EPA test-cycle
  values, not real-world measurements of your car**. That is why reference data is labelled low confidence.
- **Not verified live:** while this was developed the whole site answered "Site Down for Maintenance"
  (HTTP 503). The parser and the provider were written against the documented structure and tested only
  against sample JSON that I wrote, not against recorded real responses. Whether a real look-up works
  end to end is therefore **unconfirmed**. On any failure the app shows a clear message and changes nothing.
- Privacy: a look-up sends only the make, model and year you typed, to FuelEconomy.gov. No device or
  account data, no location, no key. The standard app has no internet permission at all.
- No paid service is used. No API keys exist anywhere in the code or repository.

## Consumption information and baseline

The screen shows, in separate lines: the external reference, the value you entered, the current baseline,
its source and its confidence. Priority:

1. **A value you entered** always wins. Reference data never silently replaces it (a button copies the
   reference value into your field only when you press it).
2. A usable **reference value** (low confidence) is used only when you entered nothing.
3. **Calibration** then adjusts whichever one was chosen.

Reference data goes FRESH (up to 90 days), STALE (to 365 days, still used, refresh suggested) and EXPIRED (older;
kept for display, no longer used). Electric vehicles are not supported: litre figures are hidden for fuel type
"Electric", and electric or plug-in records from the database are refused.

Measured, entered and estimated are kept apart in the text: "Entered by you", "External reference",
"Calibrated", and the driving figures are marked with "≈".

## Estimation engine

All figures are **estimates** from GPS distance and speed. Nothing is read from the engine, injectors or
an OBD2 device, and the app claims no knowledge of engine load.

Fuel for each distance step = distance x factor, summed over the trip. Used litres = the sum x baseline / 100;
trip average = used / distance (the baseline is shown until 1 km has been driven). Factor inputs:

- **Speed curve** (generic, 60 km/h = 1.00): 5 km/h 1.90, 10 1.70, 20 1.35, 30 1.15, 40 1.05, 60 1.00, 80 0.97,
  100 1.08, 120 1.30, 140 1.65, 160 2.10. If reference city and highway figures exist, the part below 60 km/h
  is scaled by how city-heavy that car is relative to the generic curve (limited to 0.5x to 2x).
- **Acceleration and braking:** acceleration from smoothed speed; values under 0.3 m/s2 are treated as GPS
  noise and ignored; a small surcharge for real acceleration and a small credit for braking.
- **Stop-and-go:** stops (speed from above 10 to below 3 km/h) in the last 2 km add a limited surcharge, in
  urban driving only.
- **Driving context:** a 60 second running average of speed plus the stop rate: urban (under 40 km/h or at
  least 1.5 stops/km), motorway (90 km/h and over), otherwise extra-urban, "not enough data" for the first 30 s.
- **Safeguards:** speed smoothed with a 4 s time constant; speeds above 220 km/h treated as errors; total factor
  limited to 0.6 to 3.0 and smoothed; no fuel counted while standing still (distance does not grow);
  invalid or missing GPS speed gives a neutral factor and a dash for "now".
- Nothing here touches the network. The GPS loop makes no requests.

The factors were chosen from general knowledge of how consumption varies, not fitted to measurements.
**They have not been compared with real fuel data.**

## Calibration (optional)

Enter, after filling the tank to full, the distance since the previous full tank and the litres added.

- Entries need 100 to 3000 km and at most 300 L, and the implied consumption must be 1 to 60 L/100 km;
  others are kept in the list marked "not used".
- The baseline works like a weighted average: your starting value counts as 1000 km of driving, each entry
  counts as its distance, at most 600 km each.
- One entry (or fewer than two) can move the baseline by at most 15 percent; two or more entries by at most 40.
- Medium confidence needs at least two usable entries covering 1000 km or more; otherwise low.
- Entries can be edited and deleted, calibration can be switched off (history is kept), and the screen
  explains what it did, including when the change was limited.
- Everything stays on the phone.

## Offline behaviour and caching

The reference you choose is stored on the phone and keeps working offline. A failed look-up (offline, timeout,
server error, unexpected answer, no match) shows a message and changes nothing. Pressing Refresh asks for the
same record again; if it fails the saved one stays.

## Accuracy limits

- "Now" and the trip average are rough, generic estimates and can be wrong for your car by a wide margin.
- Reference data is US test-cycle data and may not match your European car at all.
- Calibration is only as good as your refuelling entries (fill to the same level each time).
- Real consumption also depends on the engine, load, traffic, gradient, temperature, tyres and driving style.
- Idling and warm-up are not counted.

## Testing (what was and was not done)

Run on a Windows PC with the project's build setup, on `feature/version-1.1-m`:

- **M Edition 1.2.M:** 377 tests, 0 failures, 0 errors (unit tests and Robolectric tests on Android 8, 11,
  13, 14 and 15); lint 0 errors, 6 warnings (the same kinds as the standard app). New tests cover profile
  validation, parsing of sample FuelEconomy.gov JSON (arrays, single items, empty, invalid, electric,
  missing fields), the provider with a fake network (not found, offline, timeout, server error, unsafe ids),
  host and protocol locking, offline fallback, baseline priority, reference freshness, the speed curve,
  noise filtering, acceleration, stop-and-go, driving context, calibration maths, cost, storage of the
  reference and the calibration history, and the screens.
- **Standard app 1.1.0:** unchanged. `main` is still commit 1f08b9f and the published APK has the same SHA-256
  as the baseline build (fde14d4d...). In this phase it was **not rebuilt**; its last full run (before 1.2.M)
  was 239 tests, 0 failures, lint 0 errors / 6 warnings.
- The earlier 1.1.M emulator checks (side-by-side install, widget over a stand-in app) were **not repeated** for
  1.2.M, and the new Vehicle screen was not run on an emulator.

**Not verified:** a physical phone, a real car or real Waze, live GPS movement, a real FuelEconomy.gov
response (the site was down), the accuracy of the speed model against real fuel use, Bulgarian text on a real
screen, battery use.

## Files

- `domain/Fuel.kt`, `FuelEngine.kt`, `Vehicle.kt`, `Calibration.kt`, `Reference.kt`: validation, models, engine,
  calibration and baseline rules
- `data/VehicleLookup.kt` (provider interface, FuelEconomy.gov provider and parser, locked HTTP fetcher),
  `data/VehicleJson.kt` (local storage format)
- `ui/VehicleActivity.kt` and its layouts; `ui/MainActivity.kt`, `ui/Formats.kt`, `overlay/OverlayManager.kt`
- Tests: `FuelTest.kt`, `FuelEngineTest.kt`, `VehicleAndCalibrationTest.kt`, `VehicleLookupTest.kt`,
  `AndroidIntegrationTest.kt`, `DataStoreStatsRepositoryTest.kt`
