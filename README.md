# HoloMe Companion (Android)

A full-screen kiosk app for the Xiaodu 添添 tablet that opens
[omar.byond.asia/companion](https://omar.byond.asia/companion) (Mariam, Rashid, Dr. Alan and
Helen). It is Avatar Kiosk's wrapper with the camera allowed, for the page's "How I feel" check-in
and "Take a photo", and it keeps the base's face-tracking follow mode (智能跟随) running.

- Package `asia.byond.companion`, minimum Android 8, target SDK 30 (needed to read the
  launcher's follow state).
- Follow restarts go through Avatar Kiosk Helper (`com.avatarkiosk.helper`), which must be
  installed on the tablet.
- Hold the top-left corner for 3 seconds for the menu: page address, log, check for updates, exit.

## Updates

Every push to `main` runs [.github/workflows/release.yml](.github/workflows/release.yml), which
builds a signed APK and publishes it as the latest release with a `version.json`
(version, download link, SHA-256). The app reads
`https://github.com/stefman1234/holome-companion-app/releases/latest/download/version.json`
30 seconds after it starts and then every 15 minutes. When there is a newer build it downloads
it, checks the SHA-256, and installs it once the page is back on its attract screen (or nobody
has touched it for 5 minutes, outside a conversation).

On Android 12 and later the app can update itself without a tap. If the tablet's Android still
asks, it shows its own prompt: tap **更新** (Update). The first time, it may also ask to allow
installs from this app: **设置** (Settings) → switch on **允许来自此来源的应用** (Allow from this
source), then go back.

Versions are `1.<workflow run number>`; the version code is the run number plus one.

## Building

```bash
./build.sh
```

Without Gradle: aapt2 → javac → d8 → zipalign → apksigner, with Android build-tools 37.0.0 and
platform android-34. It writes `public/HoloMeCompanion.apk` and copies it to the :8000 download
page in `../avatar-kiosk/public` when that folder exists.

The signing key must stay the same for every build, or Android refuses the update. It is not
in this repository: CI reads it from the `KEYSTORE_B64` secret (base64 of the keystore), and a
local build uses `debug.keystore` beside `build.sh`.
