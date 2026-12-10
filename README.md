# Hörbrücke

Kleine Android-App: nimmt das Mikrofon der Bluetooth-Kopfhörer (z. B. AirPods) oder des Handys auf, verstärkt es und gibt es sofort auf den Kopfhörern wieder aus. Gedacht, damit eine schwerhörige Person den Gesprächspartner direkt im Ohr hört.

## Installieren

1. Am Android-Handy im Browser bei GitHub anmelden und dieses Repository öffnen.
2. Rechts bzw. unten auf **Releases** tippen und beim neuesten Eintrag `Hoerbruecke.apk` herunterladen.
3. Datei öffnen und die Installation aus dieser Quelle einmalig erlauben.

## Benutzen

1. Kopfhörer per Bluetooth verbinden und einsetzen.
2. App öffnen, **Start** antippen, Mikrofonzugriff erlauben.
3. Verstärkung mit dem Regler einstellen.

Bei „Kopfhörer-Mikrofon“ läuft der Ton über den Telefonie-Kanal von Bluetooth: Telefonqualität, leichte Verzögerung. Welcher der beiden AirPods aufnimmt, entscheiden die AirPods selbst.

## Technik

- Android 12 oder neuer, reines Java ohne Zusatzbibliotheken.
- GitHub Actions baut bei jedem Push auf `main` eine APK und legt sie als Release ab.
