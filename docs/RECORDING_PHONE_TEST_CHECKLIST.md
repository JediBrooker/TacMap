# Track recording: real-phone test checklist

For a build of the saved-tracks work (pull request 78), including the follow-up fixes to the smaller review items. It covers what the emulator and CI cannot: a sleeping phone, a real GPS, battery managers, a full disk and an update over the store version.

Allow about three hours, including one walk outdoors with both phones.

Tick a box when the result matches **Expect**. Anything else is a finding, even if nothing crashed.

## Before you start

- **Phones.** One iPhone and one Android phone. A Samsung is the best Android choice, because its battery manager is the strictest.
- **Do part A first.** It needs the store version (3.1.4) on the phone *before* the test build goes on.
- **Full version.** Recording and export are paid tools, so each phone needs the unlock. TestFlight and a Play internal testing release keep the purchase and install over the store version. Whether a sideloaded build sees the purchase has not been checked.
- **Build number.** A build for TestFlight or Play needs build 87 or higher. The tree still says 85.
- **Map.** Import an offline map of the area you will walk, and leave online maps off (the default).
- **Settings.** Leave battery settings at the phone's defaults. Don't exempt TacMap from battery optimisation: the point is to see what a normal user gets.

If something fails, keep: a screenshot, the time, and which step. On Android also run `adb bugreport` before reopening the app.

## A. Update over the store version

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| A1 | On 3.1.4, record for two minutes and stop. Don't export. Install the test build over it and open it. | No alert on launch. The old track is on the map and listed in Saved Tracks with the same number of points. Its label may be Recovered. GPX export works. | ☐ | ☐ |
| A2 | Put 3.1.4 back (or use a second phone). Start a recording and leave it running. Install the test build over it and open it. | No crash. Recording is not running. The points recorded before the update are kept and can be exported. | ☐ | ☐ |
| A3 | After A1 or A2, tap Start Track Recording. | It starts with no demand to export or discard. The old track moves to Saved Tracks. | ☐ | ☐ |

## B. A normal outing

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| B1 | Menu, Start Track Recording. Wait for REC. | REC appears within a couple of seconds. Android shows the "Recording patrol track" notification. | ☐ | ☐ |
| B2 | Lock the phone, pocket it and walk for 20 minutes. Leave it untouched for at least 10 of them. Unlock. | REC is still on. The trail is continuous, with no straight jumps across ground you walked around. | ☐ | ☐ |
| B3 | Stand still for 10 minutes with the phone locked, then walk again. | The trail picks up again without you opening the app. | ☐ | ☐ |
| B4 | Tap the REC pill to stop. | "Saving track…" shows briefly. The track stays on the map and is listed in Saved Tracks as Saved, with a believable duration and distance. | ☐ | ☐ |
| B5 | Export GPX from Saved Tracks and open the file as text. | Every latitude, longitude and elevation is a plain decimal (no `E-`). The track name has no date or time in it. | ☐ | ☐ |
| B6 | Start a second recording. | It starts at once. The first outing is now in Saved Tracks and only the new trail is drawn. | ☐ | ☐ |
| B7 | The long one: record for 60 minutes or more with the screen off. Export and look at the time stamps. | No gap much longer than the normal spacing between points. Write down the largest gap. | ☐ | ☐ |

B7 on the Samsung is the single most useful test here.

## C. Starting

Do these on Android first. C1 and C3 measure a known weak spot: the app locks its key whenever it leaves the screen, and a start that is still preparing is cancelled. Android says so with a "Track recording did not start" notification.

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| C1 | Tap Start Track Recording and press the power button at once. Wait 30 seconds and unlock. Do it five times. | One of two outcomes only: REC is on and counting, or the start was cancelled. A cancelled start on Android puts a "Track recording did not start" notification on the lock screen with a sound or vibration, and after you unlock a message says recording stopped, with no REC and no "Recording patrol track" notification. Opening TacMap clears the notification; with App Lock on it stays until you have entered the PIN. Write down how many times each happened. | ☐ | ☐ |
| C2 | Tap Start, then Stop as fast as you can. Five times. | No crash. No notification left behind. Start works afterwards. | ☐ | ☐ |
| C3 | Tap Start and press Home (or switch app) at once. Five times. | Same two outcomes as C1. | ☐ | ☐ |
| C4 | Android 13 or later: turn TacMap's notifications off, then Start. | "Recording notification is off" explains it and offers Continue recording. Recording then works. | n/a | ☐ |
| C5 | Android: set Location to Approximate, then Start. | "Allow Precise location, then retry." No recording, no crash. | n/a | ☐ |
| C6 | While recording, turn the phone's GPS (Location) off. Do it once with TacMap on screen and once from the lock screen or quick settings with TacMap off screen. | Recording stops with a message. The track so far is kept. Off screen, Android also shows a "Track recording stopped" notification, which goes when you open TacMap. On screen there is no notification. | ☐ | ☐ |
| C7 | While recording, remove TacMap's Location permission in Settings. Return to TacMap. | Recording has stopped with a message. The track so far is kept. Android normally ends the app when a permission is removed, so expect no notification here; note it if one appears. | ☐ | ☐ |

Never acceptable in this part: a crash, REC showing while no points arrive, a "Recording patrol track" notification with no recording behind it, or on Android a cancelled start with no "Track recording did not start" notification (as long as TacMap's notifications are allowed).

## D. Being interrupted

Record for at least two minutes before each of these, so there is something to lose.

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| D1 | Swipe TacMap away from the recent apps list. Wait a minute and reopen it. | Either it is still recording with the whole trail, or it has stopped and the track is kept. Note which. No points from before the swipe are missing. | ☐ | ☐ |
| D2 | Android: Settings, Apps, TacMap, Force stop. Reopen. | No crash. The trail is there, labelled Recovered, and exports. Start works and moves it to Saved Tracks. | n/a | ☐ |
| D3 | Restart the phone while recording. Unlock and open TacMap. | Same as D2. | ☐ | ☐ |
| D4 | Turn on Battery saver (Low Power Mode) and record for 15 minutes with the screen off. | Points keep arriving. | ☐ | ☐ |
| D5 | Take a phone call, or use the camera, for a few minutes while recording. | Recording carries on. | ☐ | ☐ |

## E. Locks

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| E1 | Turn App Lock on. Record, lock the phone for five minutes while walking, unlock. | Recording carried on behind the lock. The whole trail shows after you unlock. | ☐ | ☐ |
| E2 | Turn on the stronger key protection (the setting whose description mentions background track recording). Repeat E1. | Same as E1 while the app stays alive. | ☐ | ☐ |
| E3 | With E2's setting on, force-stop or swipe away the app while recording. Reopen it. | No "could not read" alert before you unlock. After you unlock, the track is there. | ☐ | ☐ |
| E4 | iPhone, App Lock on: open Saved Tracks, go to the Home screen, come back and unlock. | Saved Tracks is still open. The same holds for Offline readiness. | ☐ | n/a |
| E5 | iPhone, App Lock on: export a track so the share sheet is up, go to the Home screen, come back and unlock. | The prepared export is still there. | ☐ | n/a |
| E6 | Android: discard a saved track, confirm, and lock the phone at once. Unlock. | The track is gone and stays gone. | n/a | ☐ |

## F. Full storage

Fill the phone until it refuses more (recording video is the quickest way).

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| F1 | Start a recording, lock the phone and walk for a few minutes. | Either a message that recording could not start, or recording stops with a message and the part already saved is kept and exports. If it stopped while the phone was locked, Android shows a "Track recording stopped" notification. Never a track that can neither be opened nor discarded. | ☐ | ☐ |
| F2 | Record first, then fill the storage, then stop. | The track is kept. You may be told its summary could not be written. | ☐ | ☐ |
| F3 | Free some space and start a new recording. | It starts. The earlier track is in Saved Tracks. | ☐ | ☐ |

## G. Saved Tracks

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| G1 | With five or more saved tracks, including the long one from B7, open Saved Tracks. | It opens at once. Every row has a status, duration, distance and point count. | ☐ | ☐ |
| G2 | Export an older track. | The GPX holds that outing, not the current one. | ☐ | ☐ |
| G3 | Delete a saved track and confirm. Close and reopen the app. | It is gone and stays gone. | ☐ | ☐ |
| G4 | While recording, open Saved Tracks and export the track in progress. | A GPX of the points so far. Recording carries on. | ☐ | ☐ |

## H. Map screen

| | Steps | Expect | iPhone | Android |
|---|---|---|---|---|
| H1 | Android: tap and drag on the header card at the top of the map. | The map does not move and no long-press menu opens. | n/a | ☐ |
| H2 | Android: use landscape, split screen, or the largest font and display size. | The side button rails scroll and nothing is cut off. The notice and the REC pill sit between the rails. | n/a | ☐ |
| H3 | iPhone: set the largest text size. | Notices sit below the header and the REC pill, with no overlap. | ☐ | n/a |
| H4 | With no offline map selected and online maps off, look at the header. | It says "No basemap". | ☐ | ☐ |
| H5 | Android: dismiss the offline map suggestion, then rotate the phone. | It stays dismissed. | n/a | ☐ |
| H6 | Open Offline readiness. | Map coverage, Last GPS fix, Free storage and Saved Tracks all show sensible values. | ☐ | ☐ |
| H7 | In Offline readiness, pan the map away from yourself first, then tap the Last GPS fix row while it shows a fix. | Nothing happens and the map stays where you put it. With no fix, the same row takes you to sort out location. | ☐ | ☐ |
| H8 | Leave the phone indoors for a few minutes so the fix goes old, then open Offline readiness. | The age reads in minutes ("12 min ago"), not hundreds of seconds. | ☐ | ☐ |

## When it is good enough

- A, B, C2, D and G pass on both phones.
- B7 shows no long gaps on the Android phone.
- You have the C1 and C3 counts, and have decided whether a cancelled start in those cases is acceptable for release.

F is hard to set up. If you skip it, say so in the release notes for testers rather than leaving it unticked.
