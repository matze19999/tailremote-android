# TailRemote für Android

1. **Kompatibilität klären.** Den öffentlichen TailRemote-Stand `aeb64bb` als Referenz verwenden. Host-URLs, QR-Anmeldung, Sitzung und Dateiübertragung am vorhandenen Viewer prüfen.
2. **Build-Umgebung einrichten.** Das vorhandene Android SDK und NDK nutzen. Rust samt Android-Zielen installieren. Den APK-Build einschließlich Signatur und 16-KiB-Ausrichtung reproduzierbar machen.
3. **Rust-Kern bauen.** Host-Adressen normalisieren, QR-Codes lokal lesen, Geräte verwalten, Verbindungszustände prüfen und Sitzungsnavigation auf den gewählten Host begrenzen. Anmeldetoken nur für den aktuellen Verbindungsaufbau verwenden.
4. **Android-Oberfläche bauen.** Eine Geräteübersicht mit Favoriten, Suche und QR-Scanner in TailRemotes dunkler Farbpalette umsetzen. Android-Systemfunktionen für Kamera, Tastatur, Dateiauswahl und Vollbild anbinden.
5. **Viewer integrieren.** TailRemotes Host-Viewer im Android-System-WebView ausführen. Dadurch bleiben WebRTC, Codec-Aushandlung, Touch-Gesten, Tastatur, Zoom, Monitorwahl und Stream-Profile mit dem Host kompatibel. Dateidownloads und die Zwischenablage gezielt mit Android verbinden.
6. **Sicherheit als Standard umsetzen.** HTTPS mit Android-Zertifikatsprüfung verwenden. Den HTTP-Direktmodus für private IP-Adressen nur nach ausdrücklicher Bestätigung zulassen. Sitzungen beim Verlassen schließen und Android-Berechtigungen nur bei Bedarf anfordern.
7. **Bauen und testen.** APK für ARM64 und x86_64 erstellen. Rust-Tests, Signatur und Ausrichtung prüfen. Im Emulator die Android-Oberfläche, QR-Anmeldung, Host-Verbindung und Viewer-Funktionen testen. Ergebnisse und Geräteabhängigkeiten dokumentieren.
8. **Ausliefern.** Installierbare APK, Quellcode, Build-Anleitung und Prüfbericht lokal bereitstellen.
