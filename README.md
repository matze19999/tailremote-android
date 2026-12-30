# TailRemote für Android

Android-Viewer für [TailRemote](https://github.com/LewisOrton/tailremote). Er unterstützt Android 8.0 und neuer auf ARM64 und x86_64. Die Geräteübersicht ist deutsch und englisch verfügbar.


[APK herunterladen](https://github.com/matze19999/tailremote-android/releases/latest) · [Vorschau](docs/TailRemote-Android-Vorschau.png) · [Prüfbericht](docs/Pruefbericht.md) · [Umsetzungsplan](docs/Umsetzungsplan.md)

## Installation und Verbindung

1. Installiere `TailRemote-Android.apk` auf deinem Android-Gerät. Über ADB geht das mit `adb install -r TailRemote-Android.apk`.
2. Starte TailRemote auf Windows, macOS oder Linux. Für eine Tailscale-Verbindung müssen Host und Android-Gerät dasselbe Tailnet erreichen können. Kopiere die angezeigte HTTPS-Adresse aus TailRemote.
3. Öffne in der App **Verbinden** oder **QR-Code scannen**. QR-Codes lassen sich auch aus Bildern lesen. Android kann TailRemote-Links über das Teilen-Menü an die App übergeben.
4. In der oberen Sitzungsleiste blendet das **Maus-Symbol** die virtuelle Maus ein oder aus. Die App merkt sich die Auswahl. Über das **Tastatur-Symbol** öffnest und schließt du die Bildschirmtastatur für den Host. **⋯** führt zu Vollbild, Dateien und Zwischenablage. **Zurück** beendet zuerst den Vollbildmodus und dann die Sitzung. Der Pfeil in der Sitzungsleiste trennt direkt.

Im LAN-/VPN-Direktmodus zeigt TailRemote eine `http://`-Adresse mit privater IP an. Die App bittet bei jeder HTTP-Verbindung um Bestätigung, weil der eingebaute Direktmodus Anmeldung und Signalisierung im Klartext überträgt. Nutze HTTPS, ein vertrauenswürdiges privates Netz oder deinen verschlüsselten VPN-Tunnel. [TailRemote-Sicherheitsmodell](https://github.com/LewisOrton/tailremote/blob/main/SECURITY.md)

## Funktionsumfang

| Bereich | Funktionen |
| --- | --- |
| Geräte | Speichern, suchen, umbenennen, favorisieren und entfernen |
| Anmeldung | Host-Adresse, TailRemote-QR-Codes per Kamera oder Bilddatei, geteilte Links und Passcode-Eingabe im Viewer |
| Fernsteuerung | TailRemote-Touchpad und Mausdock, Tippen, Ziehen, dreifach verstärktes Zwei-Finger-Scrollen, Zoom, Android-Tastatur und Sondertasten des Viewers |
| Stream | WebRTC für Bild und Ton, Monitorwahl, Leistungs- und Datensparprofile, Stream-Statistik und Wiederverbindung nach Netzunterbrechungen |
| Dateien | Android-Dateiauswahl für Uploads in den Downloads-Ordner des Hosts, freigegebene Host-Dateien über Android speichern |
| Zwischenablage | Expliziter Textaustausch in beide Richtungen über das Sitzungsmenü |

Die Sitzung übernimmt Auflösungs-, HDR- und Eingabeoptionen aus dem Viewer des verbundenen Hosts. Der Codec wird automatisch ausgehandelt, auf Android-Emulatoren startet die App mit H.264. Im Sitzungsmenü lässt sich zwischen H.264-Kompatibilitätsmodus und automatischer Codec-Wahl wechseln. HEVC, hardwarebeschleunigte Decodierung und HDR hängen von Host, Android System WebView und Gerät ab. Eine Tailscale-Verbindung verwendet die separat eingerichtete Tailscale-App oder eine vorhandene Route ins Tailnet.

## Aufbau und Verbindungsregeln

`src/lib.rs` implementiert URL- und Origin-Prüfung, erlaubte Direktadressen, Geräteverwaltung, lokale QR-Erkennung und sichere Dateinamen aus Download-Headern. Unter `android/` bindet eine Java-Schicht native Android-Ansichten, Kamera, Dateiauswahl und das System-WebView über JNI an. Der Host liefert seinen TailRemote-Webviewer und steuert das WebRTC-Protokoll. Die App bündelt keine weitere Browser- oder Streaming-Engine.

Der Rust-Kern verstärkt die Scrollbewegung und den Nachlauf der Zwei-Finger-Geste im Host-Viewer. Kann die App die beiden Gestenpfade in einer Viewer-Version nicht erkennen, verwendet sie das Originalskript des Hosts.

Android validiert HTTPS-Zertifikate gegen seine System-Vertrauensanker. Die App beschränkt die Hauptnavigation auf den vom Nutzer gewählten Host. Der Viewer bekommt keine allgemeine JavaScript-Schnittstelle zu Android. Uploads und Downloads verwenden den Android-Dateidialog. Android-Kamera, Mikrofon und Standort stehen der Webseite nicht zur Verfügung. Beim Verlassen der App wird die Sitzung beendet, außer während eines laufenden Android-Dateidialogs.

In der Geräteliste stehen Name, Origin, Favoritenstatus und Zeitpunkt der letzten Verwendung. Anmeldelinks werden dort ohne Token gespeichert. Die WebView-Cookies bleiben für spätere Anmeldungen im App-Speicher. Unter **Einstellungen** lassen sie sich zusammen mit den Viewer-Einstellungen löschen. Sitzungsansichten werden vor Android-Screenshots und App-Vorschaubildern geschützt.

## Build unter Windows

- Rust mit Cargo und den Zielen `aarch64-linux-android` und `x86_64-linux-android`
- Android SDK Platform 36, Build-Tools 36.1.0, NDK `29.0.14206865`
- JDK 17 oder neuer, Python 3 und PowerShell
- Eigener Android-Signaturschlüssel im PKCS#12- oder JKS-Format

```powershell
rustup target add aarch64-linux-android x86_64-linux-android
cargo test --locked
cargo clippy --locked --all-targets -- -D warnings

# Das Passwort als TAILREMOTE_KEYSTORE_PASSWORD im Prozess bereitstellen.
./build.ps1 -Sdk 'C:/Android/Sdk' -Jdk 'C:/Java/jdk' -Keystore 'C:/private/release.p12'
```

Der Build liegt standardmäßig unter `build/TailRemote.apk`. Mit `-BuildDir` und `-Apk` sind die Pfade konfigurierbar. `-KeyAlias` überschreibt den Standardalias `tailremote`. Die APK im Lieferumfang ist für die lokale Installation signiert. Android verlangt denselben Signaturschlüssel für spätere Updates dieses Pakets.

## Lizenz und Referenz

Der eigenständige Android-Client und sein App-Symbol stehen ab Version 1.0.3 unter der [MIT-Lizenz](LICENSE). Die Lizenzen der eingebundenen Rust-Abhängigkeiten stehen in den [Drittlizenzhinweisen](android/assets/THIRD_PARTY_NOTICES.txt).

Der TailRemote-Host, der von ihm gelieferte Web-Viewer und dessen Übersetzungen stammen von Lewis Orton und den Upstream-Mitwirkenden und stehen weiterhin unter GNU AGPL-3.0. Der Client lädt Viewer-Übersetzungen bei Bedarf vom offiziellen TailRemote-CDN. Referenz für die Host-Kompatibilität. [TailRemote `aeb64bb`](https://github.com/LewisOrton/tailremote/commit/aeb64bb4d9c464598ba08d858b5579ca5a609117)

Das historische Release `v1.0.2` enthält noch Upstream-Ressourcen und behält seinen bisherigen AGPL-3.0-Lizenzstand.
