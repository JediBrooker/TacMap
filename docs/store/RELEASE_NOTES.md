# Shipped store release notes

What each release told users in the App Store (What's New) and on Google Play
(release notes), English and German, exactly as committed in the release commit.
`docs/store/localizations/*.json` only holds the release being prepared, so copy
its `appStore.whatsNew` and `googlePlay.releaseNotes` here, newest first, once a
version ships. Counts are Unicode characters (App Store limit 4,000, Google Play
500). App Store Connect's English locale is `en-AU` and Play's is `en-AU` too;
both take the `en-US` text. Releases before 3.0.1 are in
[`../STORE_LISTING.md`](../STORE_LISTING.md).

## 3.3.0 (build 89)

Text on `fix/grid-legibility` (`docs/store/localizations/*.json`). Grid legibility, the 100 m grid with its own switch, markers for off-screen 1 km lines, elevation in metres or feet and a shorter header. Both platforms, same changes on each. The descriptions are unchanged from 3.2.0. The German has not had a native read.

### 3.3.0: App Store, English (651 / 4,000)

```
TacMap 3.3.0

• The MGRS grid is easier to read: bolder lines and larger numbers, with eastings and northings on both sides and at the top and bottom of the map.
• New 100 m grid when you zoom in. It is on by default. To turn it off, open Layers and switch off 100 m Grid; the 1 km grid stays.
• When the nearest 1 km lines are off the screen, small markers at the crosshair lines show their numbers, the direction and how far away they are.
• Tap the elevation in the header to switch between metres and feet. TacMap remembers your choice.
• The header takes up less of the map, and the distance from you to the crosshair now sits on its bottom line.
```

### 3.3.0: Google Play, English (370 / 500)

```
TacMap 3.3.0
• Easier to read MGRS grid: bolder lines, larger numbers, and eastings and northings on every edge of the map.
• New 100 m grid when you zoom in. Turn it off in Layers; the 1 km grid stays.
• Small markers show the nearest 1 km lines when they are off the screen.
• Tap the elevation to switch between metres and feet.
• The header takes up less of the map.
```

### 3.3.0: App Store, German (726 / 4,000)

```
TacMap 3.3.0

• Das MGRS-Gitter ist besser lesbar: kräftigere Linien und größere Zahlen, mit Rechts- und Hochwerten an beiden Seiten sowie am oberen und unteren Kartenrand.
• Neues 100-m-Gitter beim Hineinzoomen. Es ist standardmäßig eingeschaltet. Zum Ausschalten öffne die Ebenen und schalte „100-m-Gitter“ aus; das 1-km-Gitter bleibt.
• Liegen die nächsten 1-km-Linien außerhalb des Bildschirms, zeigen kleine Markierungen an den Linien des Fadenkreuzes ihre Zahlen, die Richtung und die Entfernung.
• Tippe oben auf die Höhe, um zwischen Metern und Fuß zu wechseln. TacMap merkt sich deine Auswahl.
• Die Kopfzeile verdeckt weniger von der Karte. Die Entfernung von dir zum Fadenkreuz steht jetzt in ihrer untersten Zeile.
```

### 3.3.0: Google Play, German (422 / 500)

```
TacMap 3.3.0
• Besser lesbares MGRS-Gitter: kräftigere Linien, größere Zahlen, Rechts- und Hochwerte an allen Kartenrändern.
• Neues 100-m-Gitter beim Hineinzoomen. Ausschalten unter Ebenen; das 1-km-Gitter bleibt.
• Kleine Markierungen zeigen die nächsten 1-km-Linien, wenn sie außerhalb des Bildschirms liegen.
• Tippe auf die Höhe, um zwischen Metern und Fuß zu wechseln.
• Die Kopfzeile verdeckt weniger von der Karte.
```

## 3.2.0 (build 87)

Text on `release/3-2-0` (`docs/store/localizations/*.json`). Saved Tracks keeps every recording and recovers an interrupted one, the route is drawn live, Offline readiness is new, search keeps typing on the device, and a newly joined Unit Sync room gets its own signing key. Both platforms; the recording alert is Android only, so only the Play notes carry it. The German was written with the app's own terms and has not had a native read.

### 3.2.0: App Store, English (1,632 / 4,000)

```
TacMap 3.2.0

• Saved Tracks: every recording is now kept. Stop one outing, start another and both stay in the map menu under Saved Tracks, with date, duration, distance and point count. Export any of them as GPX, or delete it.
• If TacMap stops while you are recording, the track up to that point is kept and listed as Recovered.
• Your route is drawn on the map as you record.
• Offline readiness, in the map menu: pan to where you are going and it checks the crosshair against your offline map's bounds, shows the age and accuracy of your last GPS fix, free storage and recording status, and lists which online services are on. A map can have gaps inside its bounds, so still look over your route with the network off.
• On a blank map, Add offline map is one tap away.
• Search: what you type stays on your device. A place name is sent only when you tap Search online places, and text shaped like a coordinate is never sent. A UTM coordinate whose S could mean the latitude band or the southern hemisphere now lists both readings.
• GeoJSON sharing: the preview starts with visible layers and no notes. Switch to All layers or turn on Include notes before you share.
• Unit Sync: a room with a current room code (starting 3:) that you join for the first time on a device now gets its own signing key. Rooms you already use keep your existing key, so your edits and messages keep their author.
• Weather: missing readings, and readings older than 30 minutes, no longer give a positive rating.
• Lock graphics now also blocks pin drops, edits, undo and redo until you unlock. Measuring follows the short path across the date line.
```

### 3.2.0: Google Play, English (491 / 500)

```
TacMap 3.2.0
• Saved Tracks: every recording is kept, with duration and distance, and exports as GPX. A recording that was cut short is recovered.
• Your route is drawn on the map as you record.
• New alert when a recording could not start, or stopped on its own, while TacMap was off screen.
• Offline readiness in the map menu checks map bounds, last GPS fix, storage and online settings.
• Search: typing stays on your device.
• Unit Sync: newly joined 3: rooms get their own signing key.
```

### 3.2.0: App Store, German (1,985 / 4,000)

```
TacMap 3.2.0

• Gespeicherte Tracks: Jede Aufzeichnung bleibt jetzt erhalten. Beende eine Tour, starte die nächste, und beide stehen im Kartenmenü unter „Gespeicherte Tracks“, mit Datum, Dauer, Entfernung und Punktzahl. Exportiere jeden Track als GPX oder lösche ihn.
• Wird TacMap während einer Aufzeichnung beendet, bleibt der Track bis dahin erhalten und erscheint als „Wiederhergestellt“.
• Deine Route wird während der Aufzeichnung auf der Karte gezeichnet.
• Offline-Check im Kartenmenü: Bewege die Karte zu deinem Ziel. Der Check vergleicht das Fadenkreuz mit dem Kartenbereich deiner Offlinekarte, zeigt Alter und Genauigkeit der letzten GPS-Position, freien Speicher und den Stand der Aufzeichnung und listet, welche Online-Dienste eingeschaltet sind. Innerhalb des Kartenbereichs kann es Lücken geben; sieh dir deine Route deshalb zusätzlich ohne Netz an.
• Auf einer leeren Karte ist „Offlinekarte hinzufügen“ nur einen Tipp entfernt.
• Suche: Was du eintippst, bleibt auf dem Gerät. Ein Ortsname wird erst gesendet, wenn du „Orte online suchen“ antippst; Text in Koordinatenform wird nie gesendet. Eine UTM-Koordinate, deren S das Breitenband oder die Südhalbkugel meinen kann, zeigt jetzt beide Lesarten.
• GeoJSON teilen: Die Vorschau beginnt mit den sichtbaren Ebenen und ohne Notizen. Wechsle vor dem Teilen zu „Alle Ebenen“ oder schalte „Notizen einschließen“ ein.
• Einheitensynchronisierung: Ein Raum mit aktuellem Raumcode (beginnt mit 3:), dem du auf einem Gerät zum ersten Mal beitrittst, erhält jetzt einen eigenen Signaturschlüssel. Für bereits genutzte Räume bleibt dein bisheriger Schlüssel, damit deine Änderungen und Nachrichten ihren Autor behalten.
• Wetter: Fehlende Messwerte und Messwerte, die älter als 30 Minuten sind, ergeben keine positive Bewertung mehr.
• „Grafiken fixieren“ sperrt jetzt auch das Setzen von Markern, das Bearbeiten sowie Rückgängig und Wiederholen, bis du entsperrst. Das Messwerkzeug nimmt über die Datumsgrenze den kurzen Weg.
```

### 3.2.0: Google Play, German (459 / 500)

```
TacMap 3.2.0
• Gespeicherte Tracks: Jede Aufzeichnung bleibt erhalten, mit Dauer und Entfernung, und lässt sich als GPX exportieren. Abgebrochene Aufzeichnungen werden wiederhergestellt.
• Deine Route wird beim Aufzeichnen auf der Karte gezeichnet.
• Neuer Hinweis, wenn eine Aufzeichnung im Hintergrund nicht startet oder von selbst stoppt.
• Offline-Check im Kartenmenü: Kartenbereich, GPS, Speicher, Online-Dienste.
• Suche: Eingaben bleiben auf dem Gerät.
```

## 3.1.4 (build 85, iOS build 86)

Text on `release/3-1-4` (`docs/store/localizations/*.json`). iOS shipped as build 86: 85 was pulled from review to add the one fix for the Settings pickers keeping English labels after a live switch to Deutsch (no change to the notes). Adds the Compass units setting (mils or degrees for the compass, the measure bearing and the grid-magnetic angle), requested by a user. Both platforms; the App Store text follows on from iOS 3.1.2, since 3.1.3 was Android only.

### 3.1.4: App Store, English (597 / 4,000)

```
TacMap 3.1.4

• New Compass units setting: show bearings in mils (6400) or degrees (360°). Find it in Settings, Privacy & OPSEC, just below Coordinate display. It changes the compass, the measure tool bearing and the grid-magnetic angle together. Mils stays the default.
• Tapping the grid-magnetic angle in the header now switches the same setting, so the three readouts always agree. If you had set that angle to degrees, the whole app now starts in degrees.
• From 3.1: opening maps and seeing your position is free with no time limit; the tools are a one-time unlock after the three-day trial.
```

### 3.1.4: Google Play, English (378 / 500)

```
TacMap 3.1.4
• New Compass units setting in Settings, Privacy & OPSEC: mils (6400) or degrees (360°) for the compass, the measure bearing and the grid-magnetic angle. Mils stays the default; if you had set the grid-magnetic angle to degrees, the whole app now starts in degrees.
• From 3.1.3: the welcome tour waits for the location prompt, and a tap outside its card closes it.
```

### 3.1.4: App Store, German (680 / 4,000)

```
TacMap 3.1.4

• Neue Einstellung „Kompasseinheiten“: Peilungen in Strich (6400) oder Grad (360°). Du findest sie unter „Einstellungen, Datenschutz und OPSEC“ direkt unter „Koordinatenanzeige“. Sie gilt gemeinsam für Kompass, Peilung im Messwerkzeug und Gitter-magnetischen Winkel. Standard bleibt Strich.
• Ein Tipp auf den Gitter-magnetischen Winkel in der Kopfzeile schaltet jetzt dieselbe Einstellung um, sodass alle drei Anzeigen übereinstimmen. Hattest du diesen Winkel auf Grad gestellt, zeigt die ganze App jetzt Grad.
• Seit 3.1: Karten öffnen und deine Position sehen ist ohne Zeitlimit kostenlos; die Werkzeuge sind nach dem dreitägigen Testzeitraum ein einmaliger Kauf.
```

### 3.1.4: Google Play, German (406 / 500)

```
TacMap 3.1.4
• Neue Einstellung „Kompasseinheiten“ unter „Einstellungen, Datenschutz und OPSEC“: Strich (6400) oder Grad (360°) für Kompass, Peilung im Messwerkzeug und Gitter-magnetischen Winkel. Standard bleibt Strich; hattest du den Winkel auf Grad gestellt, zeigt die ganze App jetzt Grad.
• Seit 3.1.3: Die Willkommenstour wartet auf die Standortabfrage, und ein Tipp außerhalb der Karte schließt sie.
```

## 3.1.3 (build 84, Android only)

Text on `fix/tour-safeguards` (`docs/store/localizations/*.json`), published 18 November 2026. Safeguards for the first-run tour after a Galaxy S24 / One UI 9 report of dead Next and Skip buttons that no emulator reproduces: the tour waits for the location prompt, and a tap outside the card closes it. iOS 3.1.2 (83) is unaffected; its App Store text is unchanged.

### 3.1.3: Google Play, English (377 / 500)

```
TacMap 3.1.3
• The welcome tour now waits until the location prompt has been answered, and a tap anywhere outside its card closes it. It only ever shows once; replay it from About & Credits.
• From 3.1.2: Add a map is the first row of the menu, the format chip under the coordinates switches MGRS / USNG, latitude / longitude and UTM, and the import row says GeoPDF or PDF map.
```

### 3.1.3: Google Play, German (396 / 500)

```
TacMap 3.1.3
• Die Willkommenstour wartet jetzt, bis die Standortabfrage beantwortet ist, und ein Tipp außerhalb der Karte schließt sie. Sie erscheint nur einmal; wiederholen über „Über TacMap“.
• Seit 3.1.2: „Karte hinzufügen“ ist die erste Menüzeile, der Formatchip unter den Koordinaten wechselt zwischen MGRS / USNG, Breite / Länge und UTM, und die Importzeile heißt „GeoPDF- oder PDF-Karte“.
```

## 3.1.2 (build 83)

Text on `feature/3-1-2-plain-language` (`docs/store/localizations/*.json`), submitted 11 November 2026. Plain-language changes from Minnesota DNR's first look: Add a map as the first menu row, a coordinate format chip, GeoPDF wording, a pin-shaped add-symbol button, and the NSW Spatial Services attribution.

### 3.1.2: App Store, English (615 / 4,000)

```
TacMap 3.1.2

• Add a map is now the first row of the menu and takes a GeoPDF, PDF or MBTiles file in one step.
• Tap the new format chip under the coordinate readout to switch between MGRS / USNG, latitude / longitude and UTM. The setting now says Latitude / Longitude instead of WGS84.
• The import row says GeoPDF or PDF map, and the add-symbol button looks like a map pin, not a plus.
• About & Credits names the NSW topographic series with its Spatial Services attribution.
• From 3.1: opening maps and seeing your position is free with no time limit; the tools are a one-time unlock after the three-day trial.
```

### 3.1.2: Google Play, English (401 / 500)

```
TacMap 3.1.2
• Add a map is now the first row of the menu and takes a GeoPDF, PDF or MBTiles file in one step.
• Tap the new format chip under the coordinate readout to switch between MGRS / USNG, latitude / longitude and UTM.
• The import row says GeoPDF or PDF map; the add-symbol button looks like a map pin.
• About & Credits names the NSW topographic series with its Spatial Services attribution.
```

### 3.1.2: App Store, German (707 / 4,000)

```
TacMap 3.1.2

• „Karte hinzufügen“ ist jetzt die erste Zeile im Menü und nimmt GeoPDF-, PDF- oder MBTiles-Dateien in einem Schritt entgegen.
• Tippe auf den neuen Formatchip unter der Koordinatenanzeige, um zwischen MGRS / USNG, Breite / Länge und UTM zu wechseln. Die Einstellung heißt jetzt Breite / Länge statt WGS84.
• Die Importzeile heißt „GeoPDF- oder PDF-Karte“, und die Symbol-hinzufügen-Taste sieht wie eine Kartennadel aus, nicht wie ein Plus.
• „Über TacMap“ nennt die topografische Kartenserie von NSW mit dem Hinweis von Spatial Services.
• Seit 3.1: Karten öffnen und deine Position sehen ist ohne Zeitlimit kostenlos; die Werkzeuge sind nach dem dreitägigen Testzeitraum ein einmaliger Kauf.
```

### 3.1.2: Google Play, German (442 / 500)

```
TacMap 3.1.2
• „Karte hinzufügen“ ist jetzt die erste Zeile im Menü und nimmt GeoPDF-, PDF- oder MBTiles-Dateien in einem Schritt entgegen.
• Tippe auf den neuen Formatchip unter der Koordinatenanzeige, um zwischen MGRS / USNG, Breite / Länge und UTM zu wechseln.
• Die Importzeile heißt „GeoPDF- oder PDF-Karte“; die Symbol-Taste sieht wie eine Kartennadel aus.
• „Über TacMap“ nennt die NSW-Kartenserie mit dem Hinweis von Spatial Services.
```

## 3.1.1 (build 82, Android only)

Text on `fix/android-3-1-1-launch-crash` (`docs/store/localizations/*.json`), published 10 November 2026. Hotfix for 3.1.0 (81), which crashed at launch on every Android device: R8's optimised `MapScreen` was rejected by ART's bytecode verifier (`VerifyError: type Float unexpected as arg to if-eqz`). iOS 3.1.0 (81) is unaffected and stays in review; its App Store text is unchanged.

### 3.1.1: Google Play, English (376 / 500)

```
TacMap 3.1.1
• Fixes a crash at launch in 3.1.0 on Android. Nothing else changes.
• From 3.1.0: opening GeoPDF, PDF and MBTiles maps and seeing your position is free, with no time limit. The three-day trial still has every tool; after it, a one-time unlock keeps symbols, drawings, measuring, elevation, weather, tracks, GPX/KML/GeoJSON, Chat, Unit Sync and the Esri basemaps.
```

### 3.1.1: Google Play, German (397 / 500)

```
TacMap 3.1.1
• Behebt einen Absturz beim Start von 3.1.0 auf Android. Sonst ändert sich nichts.
• Seit 3.1.0: GeoPDF-, PDF- und MBTiles-Karten öffnen und deine Position sehen ist kostenlos, ohne Zeitlimit. Der Testzeitraum enthält weiterhin alle Werkzeuge; danach behält ein einmaliger Kauf Symbole, Zeichnungen, Messen, Höhen, Wetter, Tracks, GPX/KML/GeoJSON, Chat, Unit Sync und die Esri-Karten.
```

## 3.1.0 (build 81)

Text on `feature/free-viewer-tier` (`docs/store/localizations/*.json`), submitted 9 November 2026. The free viewer: opening maps and seeing your position no longer needs the unlock; the tools do.

### 3.1.0: App Store, English (547 / 4,000)

```
TacMap 3.1.0

• Opening GeoPDF, PDF and MBTiles maps and seeing your position on them is now free, with no time limit and no account. The app no longer locks when the trial ends.
• The three-day trial still gives you every tool. After it, a one-time unlock keeps symbols, drawings, measuring, elevation, weather, track recording, GPX/KML/GeoJSON, TacMap Chat, Unit Sync and the Esri basemaps. OpenTopoMap stays free.
• Locked tools show a small lock in the menu and open the unlock screen when tapped. Nothing you made during the trial is removed.
```

### 3.1.0: Google Play, English (468 / 500)

```
TacMap 3.1.0
• Opening GeoPDF, PDF and MBTiles maps and seeing your position on them is now free, with no time limit and no account. The app no longer locks when the trial ends.
• The three-day trial still has every tool. After it, a one-time unlock keeps symbols, drawings, measuring, elevation, weather, tracks, GPX/KML/GeoJSON, Chat, Unit Sync and the Esri basemaps. OpenTopoMap stays free.
• Locked tools show a lock in the menu. Nothing from the trial is removed.
```

### 3.1.0: App Store, German (626 / 4,000)

```
TacMap 3.1.0

• GeoPDF-, PDF- und MBTiles-Karten öffnen und deine Position darauf sehen ist jetzt kostenlos, ohne Zeitlimit und ohne Konto. Die App sperrt sich nach dem Testzeitraum nicht mehr.
• Der dreitägige Testzeitraum enthält weiterhin alle Werkzeuge. Danach behält ein einmaliger Kauf Symbole, Zeichnungen, Messen, Höhenprofil, Wetter, Trackaufzeichnung, GPX/KML/GeoJSON, TacMap Chat, Unit Sync und die Esri-Basiskarten. OpenTopoMap bleibt kostenlos.
• Gesperrte Werkzeuge zeigen im Menü ein kleines Schloss und öffnen beim Antippen den Freischaltbildschirm. Nichts, was du im Testzeitraum erstellt hast, wird entfernt.
```

### 3.1.0: Google Play, German (493 / 500)

```
TacMap 3.1.0
• GeoPDF-, PDF- und MBTiles-Karten öffnen und deine Position darauf sehen ist jetzt kostenlos, ohne Zeitlimit und ohne Konto. Die App sperrt sich nach dem Testzeitraum nicht mehr.
• Der Testzeitraum enthält weiterhin alle Werkzeuge. Danach behält ein einmaliger Kauf Symbole, Zeichnungen, Messen, Höhen, Wetter, Tracks, GPX/KML/GeoJSON, Chat, Unit Sync und die Esri-Karten. OpenTopoMap bleibt kostenlos.
• Gesperrte Werkzeuge zeigen ein Schloss. Nichts aus dem Test wird entfernt.
```

## 3.0.7 (build 80)

Text on `fix/elevation-model-resolution` (`docs/store/localizations/*.json`), submitted 6 November 2026. Both stores get the same single change: the elevation text now says the terrain model is about 90 m, not 30 m.

### 3.0.7: App Store, English (199 / 4,000)

```
TacMap 3.0.7

• The elevation profile and About & Credits now state the terrain model's real spacing: about 90 m, not 30 m. Narrow peaks and cliffs can read lower than the height printed on your map.
```

### 3.0.7: Google Play, English (198 / 500)

```
TacMap 3.0.7
• The elevation profile and About & Credits now state the terrain model's real spacing: about 90 m, not 30 m. Narrow peaks and cliffs can read lower than the height printed on your map.
```

### 3.0.7: App Store, German (248 / 4,000)

```
TacMap 3.0.7

• Das Höhenprofil und „Über TacMap und Mitwirkende“ nennen jetzt den tatsächlichen Abstand des Höhenmodells: etwa 90 m statt 30 m. Schmale Gipfel und Felswände können niedriger angezeigt werden als die auf deiner Karte gedruckte Höhe.
```

### 3.0.7: Google Play, German (247 / 500)

```
TacMap 3.0.7
• Das Höhenprofil und „Über TacMap und Mitwirkende“ nennen jetzt den tatsächlichen Abstand des Höhenmodells: etwa 90 m statt 30 m. Schmale Gipfel und Felswände können niedriger angezeigt werden als die auf deiner Karte gedruckte Höhe.
```

## 3.0.6 (build 79)

Text on `feature/growth-review-prompt-and-pages` (`docs/store/localizations/*.json`), submitted 4 November 2026. Both stores get the same single in-app change, the once-only review prompt. The website guides are not mentioned in the App Store notes because the Android one would name another platform (guideline 2.3.10).

### 3.0.6: App Store, English (256 / 4,000)

```
TacMap 3.0.6

• TacMap may ask once for an App Store rating after you have imported a map, finished offline tiles or exported a mission, and used the app on a few different days. It never asks twice, and the request runs through Apple, not a TacMap server.
```

### 3.0.6: Google Play, English (262 / 500)

```
TacMap 3.0.6
• TacMap may ask once for a Google Play rating after you have imported a map, finished offline tiles or exported a mission, and used the app on a few different days. It never asks twice, and the request runs through Google Play, not a TacMap server.
```

### 3.0.6: App Store, German (302 / 4,000)

```
TacMap 3.0.6

• TacMap fragt einmal nach einer App-Store-Bewertung, nachdem du eine Karte importiert, Offline-Kacheln erstellt oder einen Einsatz exportiert und die App an ein paar verschiedenen Tagen genutzt hast. Es fragt nie zweimal, und die Anfrage läuft über Apple, nicht über einen TacMap-Server.
```

### 3.0.6: Google Play, German (309 / 500)

```
TacMap 3.0.6
• TacMap fragt einmal nach einer Google-Play-Bewertung, nachdem du eine Karte importiert, Offline-Kacheln erstellt oder einen Einsatz exportiert und die App an ein paar verschiedenen Tagen genutzt hast. Es fragt nie zweimal, und die Anfrage läuft über Google Play, nicht über einen TacMap-Server.
```

## 3.0.5 (build 78)

Text on `made-in-australia` (`docs/store/localizations/*.json`), submitted 13 October 2026. Both stores get the same single change.

### 3.0.5: App Store, English (76 / 4,000)

```
TacMap 3.0.5

• The About screen now notes that TacMap is made in Australia.
```

### 3.0.5: Google Play, English (75 / 500)

```
TacMap 3.0.5
• The About screen now notes that TacMap is made in Australia.
```

### 3.0.5: App Store, German (101 / 4,000)

```
TacMap 3.0.5

• Der Bildschirm „Über TacMap“ zeigt jetzt, dass TacMap in Australien hergestellt wird.
```

### 3.0.5: Google Play, German (100 / 500)

```
TacMap 3.0.5
• Der Bildschirm „Über TacMap“ zeigt jetzt, dass TacMap in Australien hergestellt wird.
```

## 3.0.4 (build 77)

Text on `release/3.0.4` (`docs/store/localizations/*.json`), not released yet: put the release commit and dates here when it ships. Both stores get 3.0.4 changes only: the App Store notes list the iOS fixes, the Google Play notes the Android ones. iOS 3.0.3 was still in App Review when these were written, so if 3.0.4 replaces it there, its notes need the 3.0.3 list back.

iOS: 3.0.3 was still in App Review when 3.0.4 was ready, so 3.0.4 replaced it there. iOS users go from 3.0.0 straight to 3.0.4, so the App Store notes carry the whole 3.0.1 to 3.0.4 iOS list; the two 3.0.4 items that only fixed 3.0.3 behaviour (packs refused by mistake, the leftover-import notice) are left out of them.

### 3.0.4: App Store, English (1,988 / 4,000)

```
TacMap 3.0.4: fixes and hardening

• App Lock and the privacy screen now also cover open panels. After the privacy screen briefly covers the app, for example when you open Control Center, the keyboard and VoiceOver come back where you were.
• Sturdier PDF reading, so a damaged PDF can't stop TacMap from opening.
• Fixed rare cases where updating from TacMap 2.x could hide or remove imported maps. If TacMap was closed while recovering your map library, maps are no longer listed twice afterwards.
• MBTiles packs that store their tiles as a view (for example from TileMill, MapTiler or tippecanoe) now open, and large packs open in the background.
• Sturdier MBTiles reading: a damaged or crafted pack can no longer make TacMap close at every launch, and more packs built to use too much memory are refused before they are opened.
• TacMap now tells you when an MBTiles map pack can't be opened. If your saved pack is missing, has changed or won't open, the map stays blank with a notice instead of loading an online map in its place. In Layers you can delete it, or try again if it just won't open.
• Choosing a map in Layers and deleting it before it opened no longer leaves the map blank.
• If the saved map library is missing, TacMap now says so instead of mentioning a recovery copy that doesn't exist. No map files are deleted.
• With mission data protected by Face ID or your passcode, work that finishes after you leave the app no longer asks for Face ID or stops Unit Sync. Map imports and offline tiles that finish while TacMap is locked are saved once you unlock, and unlocking while a map is still importing no longer removes it.
• Unit Sync: Undo no longer overwrites a teammate's newer change.
• Unit Sync: in older-style rooms (join codes starting with 2:), objects no longer disappear when a teammate on iPhone still uses TacMap 2, and the room now explains that members on different app versions can see different objects.
• Security hardening for the Unit Sync relay.
```

### 3.0.4: Google Play, English (401 / 500)

```
TacMap 3.0.4
• More MBTiles packs built to use too much memory are refused.
• A few valid MBTiles packs that were refused by mistake now open.
• If the saved map library is missing, TacMap now says so and tells you when map names and calibrations can be brought back.
• Choosing your saved MBTiles pack in Layers while it is still loading no longer shows the same notice twice when it can't be opened.
```

### 3.0.4: App Store, German (2,530 / 4,000)

```
TacMap 3.0.4: Korrekturen und mehr Sicherheit

• App-Sperre und Sichtschutz verdecken jetzt auch geöffnete Fenster. Hat der Sichtschutz die App kurz verdeckt, etwa beim Öffnen des Kontrollzentrums, kehren Tastatur und VoiceOver an die alte Stelle zurück.
• PDFs werden robuster gelesen, damit eine beschädigte PDF TacMap nicht mehr am Starten hindert.
• Seltene Fälle behoben, in denen ein Update von TacMap 2.x importierte Karten ausblenden oder entfernen konnte. Wurde TacMap beendet, während die Kartenbibliothek wiederhergestellt wurde, erscheinen Karten danach nicht mehr doppelt.
• MBTiles-Kartensätze, die ihre Kacheln als Ansicht (View) speichern, etwa aus TileMill, MapTiler oder tippecanoe, öffnen sich jetzt, und große Kartensätze öffnen sich im Hintergrund.
• MBTiles werden robuster gelesen: Ein beschädigter oder manipulierter Kartensatz kann TacMap nicht mehr bei jedem Start beenden, und weitere Kartensätze, die so gebaut sind, dass sie zu viel Speicher belegen, werden abgelehnt, bevor sie geöffnet werden.
• TacMap sagt dir jetzt, wenn sich ein MBTiles-Kartensatz nicht öffnen lässt. Fehlt dein gespeicherter Kartensatz, wurde er geändert oder öffnet er sich nicht, bleibt die Karte mit einem Hinweis leer, statt dass an seiner Stelle eine Onlinekarte geladen wird. Unter „Ebenen“ kannst du ihn löschen oder es erneut versuchen, wenn er sich nur nicht öffnen lässt.
• Wählst du unter „Ebenen“ eine Karte und löschst sie, bevor sie geöffnet ist, bleibt die Karte nicht mehr leer.
• Fehlt die gespeicherte Kartenbibliothek, sagt TacMap das jetzt, statt eine Wiederherstellungskopie zu erwähnen, die es nicht gibt. Es werden keine Kartendateien gelöscht.
• Sind Einsatzdaten mit Face ID oder deinem Code geschützt, fragen Vorgänge, die nach dem Verlassen der App enden, nicht mehr nach Face ID und stoppen die Einheitensynchronisierung nicht mehr. Kartenimporte und Offline-Kacheln, die fertig werden, während die App gesperrt ist, speichert TacMap nach dem Entsperren, und eine Karte, die beim Entsperren noch importiert wird, wird nicht mehr entfernt.
• Einheitensynchronisierung: „Rückgängig“ überschreibt keine neuere Änderung eines Teammitglieds mehr.
• Einheitensynchronisierung: In Räumen im alten Format (Beitrittscode beginnt mit 2:) verschwinden keine Objekte mehr, wenn ein Teammitglied auf dem iPhone noch TacMap 2 nutzt, und der Raum weist darauf hin, dass Mitglieder mit unterschiedlichen App-Versionen verschiedene Objekte sehen können.
• Mehr Sicherheit für das Relay der Einheitensynchronisierung.
```

### 3.0.4: Google Play, German (484 / 500)

```
TacMap 3.0.4
• Weitere MBTiles-Kartensätze, die so gebaut sind, dass sie zu viel Speicher belegen, werden abgelehnt.
• Einige irrtümlich abgelehnte MBTiles-Kartensätze öffnen sich jetzt.
• Fehlt die gespeicherte Kartenbibliothek, sagt TacMap das jetzt und nennt, wann sich Namen und Kalibrierungen zurückholen lassen.
• Wählst du unter „Ebenen“ deinen gespeicherten MBTiles-Kartensatz, während er noch geladen wird, kommt der Hinweis, dass er sich nicht öffnen lässt, nur noch einmal.
```

## 3.0.3 (build 76)

Text at `1960785f` (`docs/store/localizations/*.json`). Google Play released it on 2026-10-07 (the Play notes are 3.0.3 only). The App Store build was submitted for review the same day. iOS: App Review rejected 3.0.2 (75) on 2026-10-06 under guideline 2.3.10 because the App Store description mentioned Android, so iOS never shipped 3.0.1 or 3.0.2: the App Store notes below cover every iOS change since 3.0.0, and the App Store description no longer names other platforms (the Play description gets its cross-platform line back through `descriptionReplacements`).

### 3.0.3: App Store, English (1,846 / 4,000)

```
TacMap 3.0.3: fixes and hardening

• App Lock and the privacy screen now also cover open panels. After the privacy screen briefly covers the app, for example when you open Control Center, the keyboard and VoiceOver come back where you were.
• Sturdier PDF reading, so a damaged PDF can't stop TacMap from opening.
• Fixed rare cases where updating from TacMap 2.x could hide or remove imported maps. If TacMap was closed while recovering your map library, maps are no longer listed twice afterwards.
• MBTiles packs that store their tiles as a view (for example from TileMill, MapTiler or tippecanoe) now open, and large packs open in the background.
• Sturdier MBTiles reading: a damaged or crafted pack can no longer make TacMap close at every launch, and more packs built to use too much memory are refused before they are opened.
• TacMap now tells you when an MBTiles map pack can't be opened. If your saved pack is missing, has changed or won't open, the map stays blank with a notice instead of loading an online map in its place. In Layers you can delete it, or try again if it just won't open.
• Choosing a map in Layers and deleting it before it opened no longer leaves the map blank.
• With mission data protected by Face ID or your passcode, work that finishes after you leave the app no longer asks for Face ID or stops Unit Sync. Map imports and offline tiles that finish while TacMap is locked are saved once you unlock, and unlocking while a map is still importing no longer removes it.
• Unit Sync: Undo no longer overwrites a teammate's newer change.
• Unit Sync: in older-style rooms (join codes starting with 2:), objects no longer disappear when a teammate on iPhone still uses TacMap 2, and the room now explains that members on different app versions can see different objects.
• Security hardening for the Unit Sync relay.
```

### 3.0.3: Google Play, English (383 / 500)

```
TacMap 3.0.3
• TacMap now tells you when an MBTiles pack can't be opened, and no longer loads an online map in its place.
• More MBTiles packs built to use too much memory are refused.
• An MBTiles import interrupted by leaving the app now carries on.
• Recovering the map library works in more cases.
• Unit Sync: reconnecting no longer deletes an object a teammate has just edited.
```

### 3.0.3: App Store, German (2,357 / 4,000)

```
TacMap 3.0.3: Korrekturen und mehr Sicherheit

• App-Sperre und Sichtschutz verdecken jetzt auch geöffnete Fenster. Hat der Sichtschutz die App kurz verdeckt, etwa beim Öffnen des Kontrollzentrums, kehren Tastatur und VoiceOver an die alte Stelle zurück.
• PDFs werden robuster gelesen, damit eine beschädigte PDF TacMap nicht mehr am Starten hindert.
• Seltene Fälle behoben, in denen ein Update von TacMap 2.x importierte Karten ausblenden oder entfernen konnte. Wurde TacMap beendet, während die Kartenbibliothek wiederhergestellt wurde, erscheinen Karten danach nicht mehr doppelt.
• MBTiles-Kartensätze, die ihre Kacheln als Ansicht (View) speichern, etwa aus TileMill, MapTiler oder tippecanoe, öffnen sich jetzt, und große Kartensätze öffnen sich im Hintergrund.
• MBTiles werden robuster gelesen: Ein beschädigter oder manipulierter Kartensatz kann TacMap nicht mehr bei jedem Start beenden, und weitere Kartensätze, die so gebaut sind, dass sie zu viel Speicher belegen, werden abgelehnt, bevor sie geöffnet werden.
• TacMap sagt dir jetzt, wenn sich ein MBTiles-Kartensatz nicht öffnen lässt. Fehlt dein gespeicherter Kartensatz, wurde er geändert oder öffnet er sich nicht, bleibt die Karte mit einem Hinweis leer, statt dass an seiner Stelle eine Onlinekarte geladen wird. Unter „Ebenen“ kannst du ihn löschen oder es erneut versuchen, wenn er sich nur nicht öffnen lässt.
• Wählst du unter „Ebenen“ eine Karte und löschst sie, bevor sie geöffnet ist, bleibt die Karte nicht mehr leer.
• Sind Einsatzdaten mit Face ID oder deinem Code geschützt, fragen Vorgänge, die nach dem Verlassen der App enden, nicht mehr nach Face ID und stoppen die Einheitensynchronisierung nicht mehr. Kartenimporte und Offline-Kacheln, die fertig werden, während die App gesperrt ist, speichert TacMap nach dem Entsperren, und eine Karte, die beim Entsperren noch importiert wird, wird nicht mehr entfernt.
• Einheitensynchronisierung: „Rückgängig“ überschreibt keine neuere Änderung eines Teammitglieds mehr.
• Einheitensynchronisierung: In Räumen im alten Format (Beitrittscode beginnt mit 2:) verschwinden keine Objekte mehr, wenn ein Teammitglied auf dem iPhone noch TacMap 2 nutzt, und der Raum weist darauf hin, dass Mitglieder mit unterschiedlichen App-Versionen verschiedene Objekte sehen können.
• Mehr Sicherheit für das Relay der Einheitensynchronisierung.
```

### 3.0.3: Google Play, German (472 / 500)

```
TacMap 3.0.3
• TacMap meldet jetzt, wenn sich ein MBTiles-Kartensatz nicht öffnen lässt, und lädt an seiner Stelle keine Onlinekarte mehr.
• Weitere MBTiles-Kartensätze, die so gebaut sind, dass sie zu viel Speicher belegen, werden abgelehnt.
• Beim Verlassen der App unterbrochene MBTiles-Importe laufen weiter.
• Die Kartenbibliothek lässt sich in mehr Fällen wiederherstellen.
• Einheitensynchronisierung: Erneutes Verbinden löscht kein gerade bearbeitetes Objekt mehr.
```

## 3.0.2 (build 75)

Text at `828d342f` (`docs/store/localizations/*.json`). Google Play released it on 2026-10-06 (Android already had 3.0.1, so the Play notes are 3.0.2 only). The App Store build was submitted for review the same day and replaced the 3.0.1 build still in review, so iOS goes from 3.0.0 straight to 3.0.2 and its What's New repeats the 3.0.1 iOS fixes.

### 3.0.2: App Store, English (1,069 / 4,000)

```
TacMap 3.0.2: fixes and hardening

• App Lock and the privacy screen now also cover open panels.
• Sturdier PDF reading, so a damaged PDF can't stop TacMap from opening.
• Fixed rare cases where updating from TacMap 2.x could hide or remove imported maps.
• MBTiles packs that store their tiles as a view (for example from TileMill, MapTiler or tippecanoe) now open, and large packs open in the background.
• Sturdier MBTiles reading: a damaged or crafted pack can no longer make TacMap close at every launch. It is held back at the next start, and you can try it again later.
• With mission data protected by Face ID or your passcode, work that finishes after you leave the app no longer asks for Face ID or stops Unit Sync.
• Unit Sync: Undo no longer overwrites a teammate's newer change.
• Unit Sync: in older-style rooms (join codes starting with 2:), objects no longer disappear when a teammate on iPhone still uses TacMap 2, and the room now explains that members on different app versions can see different objects.
• Security hardening for the Unit Sync relay.
```

### 3.0.2: Google Play, English (464 / 500)

```
TacMap 3.0.2
• The Open button in Google Play no longer opens a second map screen.
• If storage runs out while updating from 2.x, your map names and calibrations are kept.
• Sturdier MBTiles reading: a pack that makes TacMap close is held back at the next start. Large packs open in the background.
• Older-style Unit Sync rooms (2: codes): your changes to objects you create reach teammates still on TacMap 2 for Android again, and a note explains mixed versions.
```

### 3.0.2: App Store, German (1,379 / 4,000)

```
TacMap 3.0.2: Korrekturen und mehr Sicherheit

• App-Sperre und Sichtschutz verdecken jetzt auch geöffnete Fenster.
• PDFs werden robuster gelesen, damit eine beschädigte PDF TacMap nicht mehr am Starten hindert.
• Seltene Fälle behoben, in denen ein Update von TacMap 2.x importierte Karten ausblenden oder entfernen konnte.
• MBTiles-Kartensätze, die ihre Kacheln als Ansicht (View) speichern, etwa aus TileMill, MapTiler oder tippecanoe, öffnen sich jetzt, und große Kartensätze öffnen sich im Hintergrund.
• MBTiles werden robuster gelesen: Ein beschädigter oder manipulierter Kartensatz kann TacMap nicht mehr bei jedem Start beenden. Er wird beim nächsten Start zurückgehalten, und du kannst es später erneut versuchen.
• Sind Einsatzdaten mit Face ID oder deinem Code geschützt, fragen Vorgänge, die nach dem Verlassen der App enden, nicht mehr nach Face ID und stoppen die Einheitensynchronisierung nicht mehr.
• Einheitensynchronisierung: „Rückgängig“ überschreibt keine neuere Änderung eines Teammitglieds mehr.
• Einheitensynchronisierung: In Räumen im alten Format (Beitrittscode beginnt mit 2:) verschwinden keine Objekte mehr, wenn ein Teammitglied auf dem iPhone noch TacMap 2 nutzt, und der Raum weist darauf hin, dass Mitglieder mit unterschiedlichen App-Versionen verschiedene Objekte sehen können.
• Mehr Sicherheit für das Relay der Einheitensynchronisierung.
```

### 3.0.2: Google Play, German (499 / 500)

```
TacMap 3.0.2
• „Öffnen“ in Google Play öffnet keinen zweiten Kartenbildschirm mehr.
• Geht bei einem Update von 2.x der Speicher aus, bleiben Kartennamen und Kalibrierungen erhalten.
• MBTiles werden robuster gelesen: Ein Kartensatz, der TacMap beendet, wird beim nächsten Start zurückgehalten. Große Kartensätze öffnen sich im Hintergrund.
• Räume im alten Format (2:): Änderungen an deinen Objekten erreichen Teammitglieder mit TacMap 2 für Android wieder, ein Hinweis erklärt gemischte Versionen.
```

## 3.0.1 (build 74)

Text at `ff25878` (`docs/store/localizations/*.json`). Released on Google Play. The iOS 3.0.1 build was replaced in review by 3.0.2 and never reached users, so the App Store text below was never shown; it is kept because it was submitted.

### 3.0.1: App Store, English (606 / 4,000)

```
TacMap 3.0.1: fixes and hardening

• App Lock and the privacy screen now also cover open panels.
• Sturdier PDF reading, so a damaged PDF can't stop TacMap from opening.
• MBTiles packs that store their tiles as a view (for example from TileMill or MapTiler) now open.
• Fixed rare cases where updating from TacMap 2.x could hide or remove imported maps.
• Unit Sync: Undo no longer overwrites a teammate's newer change.
• Unit Sync: in older-style rooms (join codes starting with 2:), objects no longer disappear when a teammate on iPhone still uses TacMap 2.
• Security hardening for the Unit Sync relay.
```

### 3.0.1: Google Play, English (355 / 500)

```
TacMap 3.0.1
• Opening TacMap from the Unit Sync notification could remove a recently imported map. Fixed.
• Fixed rare cases where updating from 2.x could hide or remove imported maps.
• MBTiles packs made with MapTiler or TileMill open again.
• Unit Sync no longer stops when it receives a malformed record.
• Security hardening for the Unit Sync relay.
```

### 3.0.1: App Store, German (790 / 4,000)

```
TacMap 3.0.1: Korrekturen und mehr Sicherheit

• App-Sperre und Sichtschutz verdecken jetzt auch geöffnete Fenster.
• PDFs werden robuster gelesen, damit eine beschädigte PDF TacMap nicht mehr am Starten hindert.
• MBTiles-Kartensätze, die ihre Kacheln als Ansicht (View) speichern, etwa aus TileMill oder MapTiler, öffnen sich jetzt.
• Seltene Fälle behoben, in denen ein Update von TacMap 2.x importierte Karten ausblenden oder entfernen konnte.
• Einheitensynchronisierung: „Rückgängig“ überschreibt keine neuere Änderung eines Teammitglieds mehr.
• Einheitensynchronisierung: In Räumen im alten Format (Beitrittscode beginnt mit 2:) verschwinden keine Objekte mehr, wenn ein Teammitglied auf dem iPhone noch TacMap 2 nutzt.
• Mehr Sicherheit für das Relay der Einheitensynchronisierung.
```

### 3.0.1: Google Play, German (453 / 500)

```
TacMap 3.0.1
• Das Öffnen über die Benachrichtigung der Einheitensynchronisierung konnte eine kürzlich importierte Karte entfernen. Behoben.
• Seltene Fälle behoben, in denen ein Update von 2.x importierte Karten ausblenden oder entfernen konnte.
• MBTiles-Kartensätze aus MapTiler oder TileMill öffnen sich wieder.
• Die Einheitensynchronisierung stoppt nicht mehr bei einem fehlerhaften Datensatz.
• Mehr Sicherheit für das Relay der Synchronisierung.
```
