# Physical-device testing checklist

The author reports an informal check of version 1.1.0 on a phone that worked, but none of these
items has a recorded result yet. Fill in the result column; do not mark untried items as passed.
Never operate the phone while driving: a passenger does that, or check the values after stopping.

**Device:** ____________  **Android / skin:** ____________  **APK:** 1.1.0 debug  **Date:** ______

## A. Feasibility (do these first, parked, about 10 minutes)

| # | Check | Expected | Result |
|---|---|---|---|
| A1 | Install the APK and open it | Introduction appears, no crash | |
| A2 | Grant precise location, overlay, Usage access, notifications | Each row shows "Allowed"; no warnings at the top | |
| A3 | Press Start tracking once, then close the app | Ongoing notification; no widget on the home screen | |
| A4 | Open the real Waze | Full widget appears within about 2 s | |
| A5 | Tap Waze outside the widget | Waze reacts normally | |
| A6 | Tap the widget, then tap the small icon | Shrinks to an icon, then opens again | |
| A7 | Switch Waze ↔ home screen ↔ another app several times | Widget and icon vanish outside Waze; full widget each time you return | |
| A8 | Drive with the widget hidden (passenger checks) | Distance in the app keeps growing | |

## B. Widget and controls

| # | Check | Expected | Result |
|---|---|---|---|
| B1 | Drag the widget to each edge, leave Waze, return | Stays on screen; same place afterwards | |
| B2 | Drag the small icon elsewhere; expand; minimize again | Icon and widget each keep their own place | |
| B3 | Drag with a slightly shaky finger; tap with one | A drag never minimizes; a tap never moves | |
| B4 | Press and hold the widget | Menu: Hide, Reset, Lock, Settings; closes by itself after 8 s | |
| B5 | Menu > Lock, then drag and tap | Does not move; still minimizes and expands | |
| B6 | Menu > Hide, leave Waze, return | Gone until you return, then shown again | |
| B7 | Menu: Reset > Cancel, then Reset > Yes | Cancel keeps totals; Yes zeroes them | |
| B8 | Rotate the phone in Waze (portrait ↔ landscape) | Widget stays visible; each orientation remembers its position | |
| B9 | Small / medium / large, opacity 50 % and 100 %, light and dark | Readable, icon easy to hit; totals unchanged | |
| B10 | Lock the screen for 5 min in Waze, unlock | Nothing on the lock screen; returns after unlocking; tracking continued | |
| B11 | Revoke Usage access while tracking | Widget gone; app and notification say why; tracking continues | |
| B12 | Notification: Reset (dialog), Stop | All work; Stop removes widget and notification | |
| B13 | Waze picture-in-picture, split screen, keyboard | No crash; note what the widget does | |
| B14 | Switch language to Български and back | All texts change, including widget and notification | |

## C. Measurement (driving)

Record the app's distance and moving/total time against a trip meter or a known route.

| # | Scenario | Expected | App | Reference | Result |
|---|---|---|---|---|---|
| C1 | Highway, at least 10 km, open sky | Average within 5 % of reference | | | |
| C2 | City with traffic lights | Total average drops at stops; Moving does not | | | |
| C3 | Slow crawling traffic (5–10 km/h) | Distance keeps increasing | | | |
| C4 | Parked 10 min, tracking on | Distance does not grow from GPS noise | | | |
| C5 | Tunnel or underground car park | Value held, "GPS paused", coverage warning, no jump afterwards | | | |
| C6 | Curvy road | Distance within 5 % of reference | | | |
| C7 | Turn location off and on while tracking | Pauses with a message, then resumes | | | |
| C8 | Flight mode with location on (offline) | Works the same | | | |
| C9 | Route arrival and new route in Waze | No automatic reset | | | |

## D. Persistence and interruptions

| # | Check | Expected | Result |
|---|---|---|---|
| D1 | Stop, wait, drive, Start | Totals continue; stopped time not counted | |
| D2 | Swipe the app from Recents while tracking | Tracking and widget continue | |
| D3 | Force-stop, reopen | Totals restored (within ~5 s), interruption warning, not tracking | |
| D4 | Reboot | Totals and settings restored; nothing starts by itself | |
| D5 | Revoke location or overlay permission while tracking | No crash; clear state after reopening | |
| D6 | 45 min drive with screen off part of the time | Not killed by the system; note battery used: ____ % | |
| D7 | Phone call, navigation voice, Bluetooth, power saver | Tracking continues | |
