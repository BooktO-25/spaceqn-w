# SpaceQ Player

Native Android TV player for SpaceQ Display. Install it once; the TV then starts by
itself, pairs with a code, downloads its content, plays it on schedule (online or
offline), counts every play and reports to the CMS. See [ARCHITECTURE.md](ARCHITECTURE.md).

## Get the APK
Push to `uat` or `main`: GitHub Actions runs the unit tests, builds a signed release APK
and publishes it under **Releases → `player-uat-vN`** or **`player-prod-vN`**. Builds from
`main` point at `https://spaceqn-w.vercel.app`; every other branch points at the UAT deployment.

### Signing key (required before installing on screens)
Every build must be signed with the same permanent key, or Android refuses to update an
installed player without uninstalling it (which wipes its pairing). The key is kept out of
this public repo, in two GitHub secrets (Settings → Secrets and variables → Actions):
- `PLAYER_KEYSTORE_B64`: the base64 of `spaceq-player-release.p12`
- `PLAYER_KEYSTORE_PASSWORD`: its password (key alias `spaceq`)

Keep an offline backup of the .p12 and password: if they're lost, every TV needs a
reinstall and re-pair. Without the secrets the build warns and uses a throwaway key.
The address can also be changed on the TV (status screen → More → Change CMS address).

## CMS requirements (once per environment)
1. Vercel env var `FIREBASE_SERVICE_ACCOUNT_JSON` for that environment
   (UAT already has it, scoped to the `uat` branch; production does not yet).
2. Deploy `spaceq-display/firestore.rules` (adds read access to `playLogs`).
3. Optional: set `PLAYER_REGISTRATION_KEY` in Vercel and as a GitHub secret with the
   same value, so only your APK can create new displays.

## Setting up a TV
1. Install the APK and open **SpaceQ Player**. A 6-digit code appears.
2. In the CMS: Devices → Pair New Display → enter the code (or scan the QR).
3. Allow **Display over other apps** when asked (status screen → More), so the player
   can bring itself back and start on boot on Android 10+.
4. Recommended: press Home once and choose SpaceQ Player → Always.
5. In the TV's own settings set power-on behaviour to "last state" / "always on".

## On the TV
- **Status screen**: MENU / SETTINGS / INFO key, BACK ×5, long-press OK, or tap the
  top-left corner ×5. Shows display ID, sync time, downloads, storage, queued plays,
  recent log; offers Sync now, Re-pair, CMS address, keep-on-top, Android settings.
- **Deleting the display in the CMS** makes the TV wipe its content and show a new code
  (after 3 consistent answers over 2 minutes, so a glitch can't unpair it).
- **Pulling the power** is safe at any moment: pairing, media, the playlist and
  unsent play counts are all written to disk with crash-safe writes.

## Reports in the CMS
- `devices/{id}.playStats.{day}.{contentId}` → `{t: title, p: plays, s: seconds}`
  (already shown in the Device Media panel).
- `playLogs/{deviceId}_{batchId}` → every play with start time and duration (proof of play).
- `devices/{id}.playerStatus` / `mediaSync` → health, now playing, downloads, storage.
