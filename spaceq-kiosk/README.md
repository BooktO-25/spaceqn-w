# SpaceQ Kiosk

Fully Kiosk-style app: enter a URL once, it plays fullscreen forever.

## Build (GitHub Actions)
Push to the `uat` branch. Actions > "Build Kiosk APK" > download artifact `spaceq-kiosk-apk`
(app-debug.apk). Or open this folder in Android Studio and Build > Build APK(s).

## First-time setup on the box
1. Install the APK, open it, enter the URL, Save & Start.
2. In Settings tap "Allow Display over other apps" and allow it
   (required on Android 10+ for boot start and keep-on-top).
3. Press Home once and choose SpaceQ Kiosk > Always (makes Home return to the player).

## Behaviour
- Starts on boot (default ON).
- Keep on top (default ON): if anyone opens another app, the player comes back within ~2-3 s.
  Turn it off in Settings to use other apps (e.g. to change Wi-Fi), then turn it back on.
- Settings: tap top-left corner 5 times quickly (touch), or BACK x5 / MENU (remote).
- Offline retry every 10 s, optional auto-reload, optional PIN.
