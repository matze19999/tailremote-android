# TailRemote für Android 1.0.3

## APK

- Paket `org.tailremote.android`, Android 8.0 oder neuer, Ziel-SDK 36.
- Architekturen `arm64-v8a` und `x86_64`. APK-Größe 2.139.114 Byte.
- APK-Signatur v2 und v3 mit `apksigner` verifiziert. Der lokale Build-Schlüssel ist vom offiziellen TailRemote-Signaturschlüssel unabhängig.
- `zipalign` und die ELF-Programmheader bestätigen die 16-KiB-Ausrichtung beider nativer Bibliotheken. Der verwendete Emulator lief mit 4-KiB-Speicherseiten. [Android-Anforderungen für 16-KiB-Speicherseiten](https://developer.android.com/guide/practices/page-sizes)
- SHA-256 der APK `5b9c9958df9e5b54b15f6e263589769da93a0fee4feee259f29b7075a0ececca`.

## Prüfungen

| Prüfung | Ergebnis |
| --- | --- |
| Rust | Acht Tests bestanden. Clippy ohne Warnungen. |
| Android | Signierte APK auf dem x86_64-Emulator mit Android 16 installiert und gestartet. |
| Lizenzprüfung | MIT-Lizenz für den Android-Client und sein neues App-Symbol. Die APK enthält die Drittlizenzhinweise. Die früher gebündelten Upstream-Übersetzungen und das Upstream-Symbol sind aus dem Paket entfernt. |
| Sitzungsleiste | Virtuelle Maus über die obere Leiste ein- und ausgeblendet. Die Auswahl blieb beim Neuladen erhalten. Die obere Tastaturtaste öffnete und schloss die Android-Bildschirmtastatur für die Sitzung. |
| Zwei-Finger-Scrollen | Eine Geste über 30 × 40 CSS-Pixel erzeugte 90 × 120 Scroll-Einheiten im ausgelieferten und im modularen TailRemote-Viewer. Pinch-Zoom erzeugte kein Scrollsignal. Das normale Mausrad behielt seine ursprünglichen Scrollwerte. Der Nachlauf wurde per Rust-Test geprüft. |
| QR und Anmeldung | TailRemote-Pairingcode als Bild über Android-Dateiauswahl erkannt. HTTP-Zustimmung angezeigt. Host nahm den Pairingcode an. |
| Stream | WebRTC/ICE gegen einen isolierten Windows-Host aus TailRemotes Upstream-Quellcode verbunden. Der Host kodierte H.264, das Android-WebView zeigte dekodierte Frames an, und die Host-Sitzung wurde nach dem Trennen entfernt. |
| Dateien | Datei via Android-Dateiauswahl hochgeladen und Host-Inhalt bytegenau verglichen. Datei mit Unicode-Dateinamen heruntergeladen und Android-Datei bytegenau verglichen. |
| Zwischenablage | Unicode-Text aus einem lokalen Host-Testdienst in die Android-Zwischenablage kopiert und über die App an den Testdienst zurückgesendet. |
| Verbindungsgrenzen | Weiterleitung zu einer anderen Origin vor der HTTP-Anfrage blockiert. Ein nicht vertrauenswürdiges HTTPS-Zertifikat vor der HTTP-Anfrage abgelehnt. |

## Grenzen der Prüfung

Die Laufzeitprüfung erfolgte im Emulator mit einem isolierten Windows-Testhost. [TailRemote-Quellstand](https://github.com/LewisOrton/tailremote/commit/aeb64bb4d9c464598ba08d858b5579ca5a609117) · [TailRemote-Sicherheitsmodell](https://github.com/LewisOrton/tailremote/blob/main/SECURITY.md)

Ein physisches ARM64-Gerät, eine angemeldete Tailscale-Verbindung, die Host-Laufzeit auf macOS und Linux sowie die Wiedergabe in HEVC/HDR wurden nicht separat verifiziert. Die Android-App verwendet im Emulator standardmäßig H.264. Ein 4K- oder Latenz-Benchmark ist nicht Teil dieser Prüfung.
