# LiveTrack GPX – Native Android App (mit Standby-GPS & 10s GPX-Aufzeichnung)

Diese native **Android-App (Kotlin)** erweitert deine Live-Tracking-Website (`livetrack-gpx-render.zip`) um zuverlässige **Hintergrund- und Standby-Aufzeichnung**:

### Warum funktioniert das GPS jetzt auch im Smartphone-Standby?
Normale Websites im Handy-Browser werden von Android gestoppt, sobald das Display ausgeschaltet wird. Diese Android-App nutzt stattdessen:
1. **Android Foreground Service (`foregroundServiceType="location"`)**: Läuft offiziell als geschützter Ortungsdienst mit permanenter Status-/Sperrbildschirm-Anzeige weiter, wenn das Display ausgeschaltet in der Tasche steckt.
2. **CPU Partial WakeLock (`PARTIAL_WAKE_LOCK`)**: Hält den 10-Sekunden-Taktgeber und den GPS-Empfänger aktiv, während das Display komplett aus ist.
3. **1-Klick Akku-Optimierung-Freigabe**: Direkt in der App kannst du den Android-Energiesparmodus (Doze-Modus) für LiveTrack GPX deaktivieren, damit auch nach mehreren Stunden im Standby kein einziger 10-Sekunden-Punkt fehlt.
4. **Doppelte Speicherung (Lokal + Render.com Live-Website)**:
   - Speichert alle **10 Sekunden** lokal auf dem Smartphone in einer **GPX-1.1-Datei** (Export in `Downloads` oder Teilen per WhatsApp/Komoot/Mail).
   - Sendet jeden 10-Sekunden-Punkt live an deine **Render.com-Website** (inkl. Offline-Funkloch-Puffer, falls unterwegs im Wald kein Netz besteht).

---

## Weg A: Fertige `.apk`-Datei automatisch über GitHub erstellen lassen (ohne Android Studio!)

Du musst nichts auf deinem PC installieren – GitHub baut die installierbare `.apk`-Datei kostenlos in ca. 2 Minuten für dich:

1. Entpacke diese ZIP-Datei auf deinem Computer.
2. Erstelle auf [github.com/new](https://github.com/new) ein neues Repository (z. B. `livetrack-gpx-android`).
3. Lade **alle entpackten Dateien und Ordner** (inklusive des Ordners `.github`, `app`, `gradle`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`) in das Repository hoch.
   > **Tipp für Mac-Nutzer:** Im macOS Finder einmal `Cmd + Shift + .` drücken, damit der Punkt-Ordner `.github` sichtbar ist und mit hochgeladen wird.
4. Klicke in deinem GitHub-Repository oben auf den Reiter **Actions**.
5. Dort startet automatisch der Workflow **„Android APK erstellen“** (grüner Haken nach ca. 2 Minuten).
6. Klicke auf den fertigen Workflow-Lauf und lade ganz unten unter **Artifacts** die Datei **`LiveTrack-GPX-Standby-APK`** herunter. Darin befindet sich **`LiveTrack-GPX-Standby.apk`** zum Installieren auf deinem Android-Smartphone!

---

## Weg B: Lokal in Android Studio öffnen

1. Öffne **Android Studio** (Jellyfish / Koala / Ladybug oder neuer).
2. Wähle **Open** und wähle den entpackten Projektordner aus.
3. Warte kurz auf den Gradle-Sync und klicke im Menü auf **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

---

## Einrichtung auf dem Android-Smartphone

1. Installiere und öffne **LiveTrack GPX**.
2. Tippe oben in der Karte **Smartphone-Standby-Schutz** auf:
   - **⚡ Akku-Optimierung ausschalten** → *Zulassen*
   - **📍 Standort „Immer zulassen“** → *Immer zulassen*
3. Gib unten deinen **Namen**, optional deine **Startnummer** und deine **Render.com Website-URL** (z. B. `https://dein-livetrack.onrender.com`) ein und tippe auf **Einstellungen speichern**.
4. Drücke auf **▶ TRACKING STARTEN** und schalte ruhig das Display aus (Standby) – auf dem Sperrbildschirm und auf deiner Render-Website siehst du alle 10 Sekunden deinen Live-Fortschritt!
