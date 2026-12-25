# TacMap physical phone checks

Status · Pending on hardware. Use this sheet for an iPhone and an Android phone. Record a separate result for each build and handset.

## Set up a repeatable run

- Use dedicated test devices with no operational data, a passcode, and enough storage. Start with a small supported phone on each platform, then repeat the interaction checks on a large phone and an older supported OS if available.
- Compare the same locally signed, optimised build configuration at `dfa338fe` and at the reviewed change. Use a separate test app identity from the installed production app. For upgrade tests only, use the same test identity, signing key, and data container on both versions. Install the older build first. Keep a fresh copy of each synthetic fixture.
- Use fictitious waypoints, a local GeoPDF, a calibrated PDF, and an MBTiles pack with known bounds and a known gap. Leave Unit Sync disconnected and both online switches off for the baseline. Keep actual route coordinates, GPX files, device identifiers, and credentials out of the report. Use a private local relay and a new test room for any optional paired run.
- Record the model, OS, build, battery health, charge, free storage, display refresh rate, brightness, network, permissions, power mode, and ambient conditions. Match these settings and the route between runs. Cool the device between runs. Alternate build order on the repeat.
- For battery runs, unplug, disable automatic brightness, start at comparable charge, and keep the debugger and profilers detached. For performance traces, use separate runs with Instruments (Time Profiler, Hangs, Allocations, and Core Animation) or Perfetto (FrameTimeline, scheduling, CPU, and memory) and Android Studio. Record battery use separately with the system battery report.

## Endurance and energy

1. Start a control with location enabled and recording off. Repeat each phase with recording on. Use a safe repeatable route, with someone else operating the phone if travelling in a vehicle. Keep the app foregrounded with the map visible for 30 minutes, then background it with the screen locked for 60 minutes. Return to the map every 15 minutes for the same 30 seconds on each run.
2. Check the first accepted fix before locking. At each interval record elapsed time, point count, battery percentage, temperature or thermal state, and any permission, location, or service changes. Check the iOS location indicator and the Android foreground notification. Stop, wait for saving to finish, and confirm those indicators clear when no other location service is active.
3. On each phone, run a separate six-hour recording with at least one two-hour uninterrupted lock. Repeat with Low Power Mode or Battery Saver. Note Android vendor restrictions, approximate location, and gaps in sky visibility. Check for unexplained gaps, missing turns, duplicate fixes, and out-of-order timestamps. Stationary time alone need not add points.
4. Calculate battery percentage points per hour as charge lost divided by elapsed hours. Subtract the matching control rate. Compare that difference with the older build on the same phone. Repeat each comparison at least twice before interpreting a small difference. Investigate any reproducible increase beyond run-to-run variation, background termination, thermal throttling, or unexplained recording gap.

## Long tracks, recovery, and exports

| Check | Method | Expected result |
| --- | --- | --- |
| 20,000 fixes | Replay a synthetic route with increasing timestamps and about 10 m between fixes using a development location feed. At one accepted fix per second allow at least 5 h 33 min 20 s. Keep replay and real GPS results separate. | Count the fixes TacMap accepts. An eligible 20,000-fix fixture yields 20,000 ordered GPX points. At 1,000, 10,000, and 20,000 points pan, rotate, and zoom for 60 s. Record median and 95th percentile frame time, missed frames, peak memory, and time to save and restart. |
| Disk delay | In a test build, delay the writer while moving. Stop, immediately request another outing, and cancel a pending start. Separately use a constrained test volume or injected write error. | No false REC indicator, no published uncommitted fix, no stalled pan, and no replacement of an unreadable log. A failure is visible and the last good data survives. |
| Upgrade | On the older build record and stop A. Upgrade in place. Create B, stop, and reopen. Repeat with a copy of a legacy log that lacks a completion record. | A remains available when B starts. A log with no evidence of a clean stop is marked recovered. Date, duration, distance, count, and the selected GPX agree. |
| Interrupt | While moving on B, press Home, lock, unlock, revoke permission, and restore it. In separate runs force-quit, restart the phone, and relaunch after unlocking. Try starting while recovery is busy. | Background recording continues while authorised. A forced termination may end recording. Relaunch recovers durable fixes without silently resuming or overwriting A. A cancelled start stays cancelled. |
| Protection | Enable App Lock and protected mission storage. Lock during recovery, recording, export preparation, and the share sheet. Check the app switcher, then unlock. | No track details visible through the lock. An authorised active writer can keep working. A new reader or export cannot open protected data while locked. A retry after unlock works. Verify iOS file protection on hardware. |
| Selection and removal | Export A, B, and a live prefix individually through Saved Tracks and Import / Export. Save only to a private local test folder. Cancel deletion, then confirm removal of exactly one disposable test outing. Reopen. | Only the selected outing is present in each GPX. A live preview keeps the same count while recording continues. Cancelling and exporting preserve both originals. Confirmed removal affects only the named outing. |
| Mission export | Try 2,500 synthetic waypoints with hidden layers, notes, custom symbols, and drawings. Test GeoJSON preview options, Export All, KML, and KMZ. Pan during preparation, cancel, relock, and repeat. | Compare counts, visibility, notes, symbol images, and geometry after reimport. Capture main-thread stalls, time to share, and peak memory. Check private temporary files are cleaned up on dismissal or failure. |

## Offline use and accessibility

- From a fresh install, dismiss the tour, cancel the one-tap picker, and reopen it. Try the online settings shortcut without enabling either switch. The prompt must leave the crosshair usable and clear during measurement, drawing, or recording.
- Check near the map edge, outside the map, over a tile gap, and with a hidden, uncalibrated, or failed map. Compare available space with the OS. Deny location, restore it, and wait for a stale fix. Open each readiness row. With a local network trace, compare an idle map with opening readiness. Expect no new request or permission prompt caused by opening the sheet.
- Test portrait and landscape with standard and maximum text sizes in English and German. With VoiceOver and TalkBack, navigate and activate coordinate copy, pin placement, format, bearing units, map import, readiness rows, and the correct outing’s export and removal actions. Listen for distinct names, counts, and dates. Confirm locked graphics prevent pin placement. Try both hands, night mode, and reduced motion.

## Record and clean up

| Phone and build | Scenario and repeat | Duration | Accepted / GPX | Charge lost / h | Frame p95 and missed frames | Peak memory | Result and redacted evidence |
| --- | --- | --- | --- | --- | --- | --- | --- |
| iOS | | | | | | | Pending |
| Android | | | | | | | Pending |

Record the first unexpected event and reproduction steps. Investigate any data loss, disclosure, crash, inaccessible action, or repeatable regression before approving rollout. Remove only test exports, test rooms, and test builds. Restore permissions, location simulation, network, accessibility, and power settings.
