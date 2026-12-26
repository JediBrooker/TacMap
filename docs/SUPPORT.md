# TacMap — Help

[Deutsch](/de/support) · [Privacy](/privacy) · [TacMap](/)

## What's new in 3.3.0

**Easier to read grid.** The MGRS grid has bolder lines and larger numbers. Eastings and northings are shown on both sides and at the top and bottom of the map.

**100 m grid.** Zoom in and 100 m lines appear between the 1 km lines. To turn them off, open **Layers and Labels** and switch off **100 m Grid**. The 1 km grid stays.

**Nearest 1 km lines.** When the nearest 1 km lines are off the screen, small markers on the crosshair lines show their numbers, the direction and how far away they are.

**Elevation in feet.** Tap the elevation in the map header to switch between metres and feet. TacMap remembers your choice.

## What's new in 3.2.0

**Saved Tracks.** Every recording is kept. Open the map menu and **Saved Tracks** to see each one with its date, duration, distance and point count, export it as GPX or delete it. A recording that was cut short is listed as **Recovered**. Your route is drawn on the map as you record.

**Offline readiness.** Pan to where you are going, then open the map menu and **Offline readiness**. It checks the crosshair against your offline map's bounds and shows your last GPS fix, free storage, recording status and which online services are on. A map can have gaps inside its bounds, so check your route with the network off too.

**Search.** What you type stays on your device. With Online lookups on, a place name is sent only when you tap **Search online places**. Text shaped like a coordinate is never sent.

## What's new in 3.1.4

**Compass units.** Open the map menu and **Settings, Privacy & OPSEC**. Under **Compass units**, choose **Mils (6400)** or **Degrees (360°)**. The one setting changes the compass, the measure tool bearing and the grid-magnetic (G-M) angle together, so they always agree. Mils is the default. Tapping the G-M angle in the map header switches the same setting. If you had set the G-M angle to degrees in an earlier version, the whole app now starts in degrees. Requires 3.1.4 or later.

## Change language

Open the map menu and **Settings, Privacy & OPSEC**. Under **Language**, choose **English**, **Deutsch** or **Device language**. The choice survives relaunch. Unsupported device languages fall back to English. Your own names, notes and messages, and external map/place names, remain unchanged.

System prompts, file pickers, keyboards and purchase dialogs follow the platform or store language rules. On Android, use TacMap's in-app picker; an explicit app choice overrides Device language. Changing language does not change measurement units, coordinate format or time zone.

## Start offline

Online basemaps and lookups are off on a fresh installation. Use **Add a map**, the first row of the menu, to import a GeoPDF, PDF or MBTiles map. Calibrate PDFs without georeferencing using known control points and check the reported residual. Choose your map and overlays in **Layers and Labels**.

Coordinate and mission-object search works locally. Place search, weather, elevation and online maps need the relevant online settings and a connection.

## Import custom symbol packs

Follow the [custom symbol pack guide](/custom-symbols) to create a layer, import on Android or iPhone/iPad, and search offline. It includes a ready-to-import German emergency services pack with 894 symbols. Requires 2.0.2 build 68 or later with custom symbol support; see the guide for availability.

## Add and export field data

Move the crosshair to your target and use **Symbology** or the add control. Use **Drawings** for lines, areas and freehand work; organise objects into layers. Your saved names are not renamed when you switch languages.

Decimal fields accept the selected language's decimal separator and a decimal point. Avoid ambiguous thousands separators. Follow each coordinate field's format guidance.

Start track recording explicitly from the map menu and grant precise location access. The app shows recording status; Android also uses an ongoing notification. Export a track as GPX from **Saved Tracks**. An export made while recording holds the points recorded so far, and recording carries on. **Export All Mission Objects** produces GeoJSON for symbols, waypoints, drawings and layers. Tracks export separately as GPX. Exported files may contain precise positions, notes and timestamps. You choose the destination in the system interface.

## Unit Sync and Chat

Use a strong join code beginning with `3:` and share it only with intended participants. TacMap manages the relay address; there is no user-editable relay field. Location sharing and background location sharing are separate controls; joining a v3 room may ask for consent to enable them.

In Chat, **Entire room** addresses every currently chat-ready unit; **Selected unit** addresses the selected live session. Check the scope before sending. “Routed” confirms relay acceptance, not delivery or reading. The relay does not keep an offline Chat mailbox. Background update intervals are best-effort and depend on the operating system, location reception and connection. Relay-reported online status is not proof of a person's presence.

## Purchases and recovery

Opening GeoPDF, PDF and MBTiles maps, OpenTopoMap and your live position are free with no time limit. The tools (symbols, drawings, measuring, elevation, weather, tracks, GPX/KML/GeoJSON, TacMap Chat, Unit Sync and the Esri basemaps) are free for three days and then need a one-time permanent unlock, with no subscription. Use **Restore Purchases** in the purchase screen if entitlement is missing, with the same store account used to purchase. The store supplies local prices and payment options. A purchase in one store does not imply cross-platform entitlement.

For storage failures, keep your data and source file, check free storage and follow the retry guidance. Partial-import errors identify what was already saved. Do not delete app data to fix a translation or entitlement problem; doing so can remove local mission data. Unlock the device or the relevant protection setting when mission data is locked.

## Contact

Email: [christianbrooker@gmail.com](mailto:christianbrooker@gmail.com)

Report problems: [GitHub Issues](https://github.com/JediBrooker/TacMap/issues)

Include platform, app version, selected language and reproduction steps. Do not send join codes, keys, private mission content or unredacted locations. Crash reports are sent only when you export and share them yourself.
