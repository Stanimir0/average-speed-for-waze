# Known limitations and deviations

## Deviations from the TRD

| TRD | Deviation | Reason |
|---|---|---|
| §13, §9 | All milestones were built in one pass; the M0 overlay/service feasibility check on a phone was **not** done first, and milestones were not committed separately (no Git repository was created). | The project owner asked for a single uninterrupted workflow. |
| §8, §10 | Integration tests run on the JVM with Robolectric. The instrumentation suite is a single smoke test. | No physical phone was available while building; this PC has no hardware virtualization. An informal phone check followed (see the test report). |
| §8 device matrix | No recorded field checks, one informal phone check, no API 26 emulator. | Not available while building. |
| §1.2 | compileSdk/targetSdk 35. | Newest platform installed on the build PC. Check Play's current requirement before publishing. |
| §3.3 | With automatic mode working, **Show** only takes back a **Hide**; it no longer puts the widget over other apps. **Hide** lasts until Waze is next opened, not for the whole session. | Version 1.1 requirement: the widget is completely hidden outside Waze and returns without any action. |
| widget gestures | A tap minimizes (it used to open the menu), the menu moved to press-and-hold, and dragging no longer needs a long press. | Version 1.1 requirement. |
| §10 | The release APK is unsigned. | Distribution is not agreed; signing keys are deliberately not generated. |

## Interpretation choices (the TRD left these open)

- Native speed is ignored when its reported uncertainty exceeds the larger of 2 m/s and half the
  speed; displacement is used instead.
- Without a usable native speed, displacement counts as movement only when it exceeds the combined
  accuracy of the two fixes. An unknown speed neither starts nor ends the moving state.
- A fix older than 5 s is ignored without discarding the current baseline.
- A fix with poor accuracy or an implausible jump discards the baseline, so about two seconds are
  left unmeasured and the partial-coverage warning appears.
- Movement of more than about 10 dp is a drag; anything less is a tap or, if held, a long press.
- The minimized icon keeps its own position. Until it is first dragged it appears where the widget
  is.
- "Minimized" survives a screen lock during the same visit to Waze, and is cleared by leaving Waze.
- Only the latest Waze screens are remembered for detection; other apps are reduced to "not Waze".

## Known limitations

- **Accuracy is unvalidated.** Thresholds are the TRD's proposed values and need real drives.
  Poor GPS can over- or under-estimate distance; without native speed, curves are cut short.
- Time and distance inside GPS gaps are excluded, so averages describe the measured part only.
- The first seconds of a trip are not counted (movement needs two consecutive samples).
- Android or the manufacturer's battery manager may stop tracking. No wake lock or battery
  exemption is requested. Screen-off reliability has not been measured.
- Waze detection is a heuristic. The widget appears within about a second and leaves after about
  two; it can be wrong in split screen or picture-in-picture (picture-in-picture Waze counts as not
  in front). The notification shade does not count as leaving Waze, but opening another screen
  from it does.
- **Battery:** GPS runs in high-accuracy mode from Start to Stop, also when Waze is closed. There
  is no automatic pause when parked, and battery use has not been measured.
- Because tracking now tends to run longer, a car parked with GPS reception keeps lowering the
  total average. Use the Moving average, or Stop and Reset.
- After a reboot or a force-stop nothing starts until you press Start. A force-stop (and some
  manufacturers' battery managers, which do the same) gives no "tracking stopped" notice.
- Some system screens hide overlay windows by design.
- If location permission is revoked, Android normally kills the app; reopen it and press Start.
- If overlay or notification access is missing, the matching feature is simply absent.
- With notifications off on Android 13+, use the in-app controls.
- Without Google Play services the app explains this and does not track.
- On Android 8–10 the widget's safe area is derived from system bar sizes and may be a little off
  on phones with unusual cutouts.
- The settings screen has no live widget preview; with automatic mode on, open Waze to see it.
- No mph, trip history or export (P2).
- Uninstalling or clearing app data erases totals; there is no backup (deliberate, for privacy).
