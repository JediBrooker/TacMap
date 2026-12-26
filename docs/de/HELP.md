# TacMap — Hilfe

[English](/support) · [Datenschutz](/de/privacy) · [TacMap](/de)

## Neu in 3.3.0

**Besser lesbares Gitter.** Das MGRS-Gitter hat kräftigere Linien und größere Zahlen. Rechts- und Hochwerte stehen an beiden Seiten sowie am oberen und unteren Kartenrand.

**100-m-Gitter.** Beim Hineinzoomen erscheinen 100-m-Linien zwischen den 1-km-Linien. Zum Ausschalten öffne **Ebenen und Beschriftungen** und schalte **100-m-Gitter** aus. Das 1-km-Gitter bleibt.

**Nächste 1-km-Linien.** Liegen die nächsten 1-km-Linien außerhalb des Bildschirms, zeigen kleine Markierungen an den Linien des Fadenkreuzes ihre Zahlen, die Richtung und die Entfernung.

**Höhe in Fuß.** Tippe oben auf der Karte auf die Höhe, um zwischen Metern und Fuß zu wechseln. TacMap merkt sich deine Auswahl.

## Neu in 3.2.0

**Gespeicherte Tracks.** Jede Aufzeichnung bleibt erhalten. Öffne das Kartenmenü und **Gespeicherte Tracks**: Dort steht jeder Track mit Datum, Dauer, Entfernung und Punktzahl, und du kannst ihn als GPX exportieren oder löschen. Eine abgebrochene Aufzeichnung erscheint als **Wiederhergestellt**. Deine Route wird während der Aufzeichnung auf der Karte gezeichnet.

**Offline-Check.** Bewege die Karte zu deinem Ziel und öffne im Kartenmenü den **Offline-Check**. Er vergleicht das Fadenkreuz mit dem Kartenbereich deiner Offlinekarte und zeigt die letzte GPS-Position, den freien Speicher, den Stand der Aufzeichnung und welche Online-Dienste eingeschaltet sind. Innerhalb des Kartenbereichs kann es Lücken geben; prüfe deine Route deshalb auch ohne Netz.

**Suche.** Was du eintippst, bleibt auf dem Gerät. Sind Onlineabfragen eingeschaltet, wird ein Ortsname erst gesendet, wenn du **Orte online suchen** antippst. Text in Koordinatenform wird nie gesendet.

## Neu in 3.1.4

**Kompasseinheiten.** Öffne das Kartenmenü und **Einstellungen, Datenschutz und OPSEC**. Unter **Kompasseinheiten** wählst du **Strich (6400)** oder **Grad (360°)**. Die eine Einstellung gilt gemeinsam für Kompass, Peilung im Messwerkzeug und den Gitter-magnetischen Winkel (G-M), sodass alle drei übereinstimmen. Standard ist Strich. Ein Tipp auf den G-M-Winkel in der Kopfzeile schaltet dieselbe Einstellung um. Hattest du den G-M-Winkel in einer früheren Version auf Grad gestellt, zeigt die ganze App jetzt Grad. Erfordert 3.1.4 oder neuer.

## Sprache ändern

Öffne das Kartenmenü und **Einstellungen, Datenschutz und OPSEC**. Unter **Sprache** stehen **Deutsch**, **English** und **Gerätesprache** zur Auswahl. Die Wahl bleibt nach einem Neustart erhalten. Nicht unterstützte Gerätesprachen verwenden Englisch. Eigene Namen, Notizen, Nachrichten sowie Ortsnamen und Kartenbeschriftungen externer Anbieter werden nicht übersetzt.

Der Sprachwechsel betrifft die App-Texte. Systemdialoge, Dateiauswahl, Tastatur und Store-Kaufansichten richten sich nach den Sprachregeln von iOS, Android und dem jeweiligen Store. Nutze auf Android den Sprachschalter in TacMap; eine explizite App-Auswahl hat Vorrang vor der Gerätesprache. Einheitensystem, Koordinatenformat und Zeitzone werden durch die Sprachauswahl nicht geändert.

## Ohne Internet starten

Online-Grundkarten und Online-Abfragen sind bei einer Neuinstallation ausgeschaltet. Importiere über **Karte hinzufügen**, die erste Zeile im Menü, eine GeoPDF-, PDF- oder MBTiles-Karte. Eine PDF ohne Georeferenzierung muss mit bekannten Passpunkten kalibriert werden. Prüfe anschließend die Ausrichtung und die angezeigte Abweichung. Über **Ebenen und Beschriftungen** wählst du die Karte und sichtbaren Überlagerungen.

Koordinaten und eigene Einsatzobjekte kannst du lokal suchen. Ortssuche, Wetter, Geländehöhen und Online-Karten benötigen die jeweils passenden Online-Schalter und eine Verbindung.

## Eigene Symbolpakete importieren

Die [Anleitung für eigene Symbolpakete](/de/custom-symbols) zeigt, wie du eine Ebene erstellst, auf Android oder iPhone/iPad importierst und offline suchst. Sie enthält ein fertiges Paket mit 894 deutschen BOS-Symbolen. Benötigt wird 2.0.2 Build 68 oder neuer mit Unterstützung für eigene Symbole; Hinweise zur Verfügbarkeit stehen in der Anleitung.

## Wegpunkte, Symbole und Zeichnungen

Verschiebe das Fadenkreuz zum gewünschten Ort und nutze **Symbole** oder das Hinzufügen-Steuerelement. Über **Zeichnungen** kannst du Linien, Flächen und Freihandzeichnungen erstellen. Ebenen helfen bei der Organisation. Eigene Namen bleiben in der eingegebenen Sprache. Gespeicherte Einsatzdaten werden beim Sprachwechsel nicht umbenannt.

In Dezimalfeldern wird das Dezimalzeichen der gewählten Sprache unterstützt; ein Punkt bleibt ebenfalls möglich. Verwende keine mehrdeutigen Tausendertrennzeichen. Koordinateneingaben folgen dem im Feld beschriebenen Format.

## Aufzeichnen und exportieren

Starte eine Trackaufzeichnung ausdrücklich im Kartenmenü. Dafür ist genauer Standortzugriff erforderlich. Die Aufzeichnung zeigt einen aktiven Status; Android verwendet zusätzlich eine dauerhafte Benachrichtigung. Exportiere einen Track unter **Gespeicherte Tracks** als GPX. Ein Export während der Aufzeichnung enthält die bis dahin aufgezeichneten Punkte, und die Aufzeichnung läuft weiter.

**Alle Einsatzobjekte exportieren** erstellt GeoJSON für Symbole, Wegpunkte, Zeichnungen und Ebenen. Tracks werden separat als GPX exportiert. Exportierte Dateien können genaue Positionen, Notizen und Zeitangaben enthalten. Du bestimmst das Ziel über den Systemdialog.

## Einheitensynchronisierung und Chat

Öffne **Einheitensynchronisierung** und verwende einen sicheren Beitrittscode mit dem Präfix `3:`. Gib ihn nur an vorgesehene Teilnehmer weiter. Die Relay-Adresse wird von TacMap verwaltet und ist kein Benutzereingabefeld.

Standortfreigabe und Hintergrund-Standortfreigabe sind getrennte Einstellungen. Vor einem v3-Beitritt fragt TacMap gegebenenfalls nach deiner Zustimmung. **Gesamter Raum** im Chat richtet sich an alle aktuell Chat-bereiten Einheiten; **Ausgewählte Einheit** an die gewählte aktive Sitzung. Prüfe den Empfängerkreis vor dem Senden. „Weitergeleitet“ bestätigt die Annahme durch den Relay, nicht die Zustellung oder das Lesen. Nachrichten werden nicht für offline befindliche Empfänger am Relay aufgehoben.

Lange Abstände zwischen Hintergrundaktualisierungen sind keine genaue Zeitgarantie. Betriebssystem, Standortempfang und Verbindung beeinflussen die Übertragung. Der Online-Mitgliedsstatus stammt vom Relay und ist kein verlässlicher Anwesenheitsnachweis.

## Käufe wiederherstellen

GeoPDF-, PDF- und MBTiles-Karten öffnen, OpenTopoMap und deine Live-Position sind ohne Zeitlimit kostenlos. Die Werkzeuge (Symbole, Zeichnungen, Messen, Höhenprofil, Wetter, Tracks, GPX/KML/GeoJSON, TacMap Chat, Unit Sync und die Esri-Basiskarten) sind drei Tage lang frei und brauchen danach eine einmalige dauerhafte Freischaltung, kein Abo. Öffne die Kaufansicht und nutze **Käufe wiederherstellen**, wenn deine Berechtigung fehlt. Verwende dasselbe Store-Konto wie beim Kauf. Preis, Zahlungsdialog und verfügbare Kaufoptionen werden vom Store bereitgestellt. Eine Freischaltung in einem Store ist keine Zusage einer plattformübergreifenden Kaufberechtigung.

## Wenn etwas nicht funktioniert

Bei Speicherfehlern behalte die Daten und die Ausgangsdatei, prüfe freien Gerätespeicher und folge der angezeigten Wiederholungsanweisung. Bei teilweise erfolgreichen Importen erklärt die Meldung, welche Daten bereits gespeichert wurden. Lösche keine App-Daten, um eine Übersetzung oder Berechtigung zu reparieren: Dadurch können lokale Einsatzdaten verloren gehen.

Bei gesperrten Einsatzdaten entsperre das Gerät bzw. die betreffende Schutzfunktion. Aktiviere Online-Funktionen nur, wenn du die in der [Datenschutzerklärung](/de/privacy) beschriebenen Anfragen erlauben möchtest.

## Kontakt

E-Mail: [christianbrooker@gmail.com](mailto:christianbrooker@gmail.com)

Fehlermeldungen: [GitHub Issues](https://github.com/JediBrooker/TacMap/issues)

Nenne Plattform, App-Version, gewählte Sprache und die Schritte bis zum Problem. Teile keine Beitrittscodes, Schlüssel, privaten Einsatzinhalte oder ungeschwärzten Positionsdaten. Absturzberichte werden nur übertragen, wenn du sie selbst exportierst und weitergibst.
