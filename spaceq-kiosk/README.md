# SpaceQ Kiosk

Fully Kiosk-style app for Android TVs: enter a URL once, it plays fullscreen forever.

## Build
Push to `uat`. GitHub Actions builds the APK and publishes it as a GitHub Release
(Releases page > latest `kiosk-vN` > spaceq-kiosk-vN.apk). Also in the run's Artifacts.

## First-time setup on each TV
1. Install the APK, open it, enter the URL, Save & Start.
2. In Settings tap "Allow Display over other apps" and allow it.
3. Press Home once, choose SpaceQ Kiosk > Always.
4. In the TV's own settings set power-on behaviour to "always on".

## Behaviour
- Starts on boot; if anyone opens another app the player comes back in ~2-3 s
  (untick "Keep on top" in Settings to use other apps).
- Settings: tap the top-left corner 5 times quickly, or BACK x5 / MENU on a remote.
- Offline media: every image/video the web player announces (SpaceQNative.cacheMedia /
  setAssignedMedia) is downloaded once into app storage and served from disk.
  - Limit: 1 GB by default (Settings > Offline media limit). Files bigger than the limit,
    or that do not fit, still play online but are not stored.
  - Every 15 min: verifies files, re-downloads missing ones, deletes files that have been
    unassigned for 10+ min and not played for 60+ min. If space runs out, the least recently
    used unassigned files are deleted first; assigned files are never evicted.
  - Page shell is loaded from the WebView cache when the TV has no internet, and the player
    restores its saved playlist snapshot, so a screen that reboots offline keeps playing.
  - The very first launch needs internet.
- "Reset web data" in Settings also wipes the pairing, so use it only to re-pair a screen.

## Wi-Fi (known networks / host hotspot)
- Settings > Known Wi-Fi networks: add a name and password (for example one shared hotspot name
  that every host uses). A check runs every minute; if the TV has no internet it tries to join them.
- The moment internet works again, the app runs a media sync right away.
- Android 9 and below: the app joins the network itself.
- Android 10 and above: Google blocks apps from switching networks, so the app registers the
  networks as suggestions and Android joins them when in range. Android may ask for approval once
  (Android settings > Apps > SpaceQ Kiosk), and it may not switch away from a Wi-Fi that is
  connected but dead; "Open Android Wi-Fi settings" in Settings is the manual fallback.
