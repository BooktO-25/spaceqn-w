# SpaceQ Player — architecture

A native Android TV signage player for the SpaceQ CMS. It replaces the WebView
kiosk for screens that must run unattended.

## Goal

**Install once and the screen runs itself.** Once installed, the TV:

1. starts by itself on power-on,
2. pairs with the CMS once using a 6-digit code and keeps that pairing until the
   device is deleted in the CMS,
3. downloads its assigned content to local storage,
4. plays it on schedule, with or without internet,
5. logs every play (what, when, for how long) and reports it to the CMS,
6. picks up playlist changes made in the CMS within about a minute,
7. **never shows a black or error screen** once it has played something.

## The never-black rules

These rules govern every design decision in the app.

| Rule | How |
|---|---|
| Never show an item that isn't ready | Images and videos play only from fully downloaded, verified files. A download that's in progress or failed is skipped, not shown. |
| Keep the last good frame | Switching items is "prepare next → swap when it renders its first frame". The old frame stays on screen until the new one is drawn. One ExoPlayer instance is reused, with `keepContentOnPlayerReset`, so the TV's decoders are never exhausted. |
| A bad item is skipped, not shown | Decode error, missing file, web page timeout → log it, mark it bad for 10 minutes, advance. |
| A new manifest only replaces the old one when it can play | If none of the new playlist's media is downloaded yet, the old playlist keeps playing until something new is ready. |
| Offline is normal | The last good manifest and all media are kept on disk. Boot with no internet plays straight from disk. |
| Pairing survives power cuts | The credential is written synchronously (`commit()` plus an atomic backup file) before it's used. |
| Credentials are only wiped on a clear signal | Only an explicit `DEVICE_REMOVED` / `INVALID_TOKEN` answer from the CMS, seen 3 times in a row over at least 2 minutes, resets pairing. Network errors and 5xx never do. |
| Self-healing | A foreground service watches the player. If playback stops advancing for 2 minutes, or the app crashes, it's restarted. Boot receiver plus an optional "Home app" role cover power-on. |

## Structure

```
spaceq-player/
  app/src/main/java/com/spaceq/player/
    App.kt                  process start, crash handler → restart
    core/                   Config, AppLog (file ring log), TrustedClock (server-time offset)
    auth/CredentialStore    device id + token, durable (prefs commit + atomic file)
    api/CmsApi              register / manifest (ETag) / report — typed results
    model/                  Manifest, Playlist, Item, Content, ScheduleRule (+ JSON parsing)
    store/ManifestStore     last good manifest on disk (atomic)
    media/MediaRepository   downloads, verification, storage limit, cleanup
    schedule/ScheduleResolver  same rules as the CMS web player (broadcast > schedule > default)
    playback/               PlaybackEngine (what to play next), PlayerActivity (renders it)
    report/PlayLog          durable play queue (JSONL) + idempotent batched upload
    sync/SyncEngine         poll → download → activate loop
    service/                PlayerService (foreground, watchdog), BootReceiver
    ui/                     PairingView, StatusOverlay, RotatedStage
```

Each package has one job, and only `SyncEngine` and `PlaybackEngine` coordinate the others.

## Data flow

```
          ┌────────────── PlayerService (foreground, always running) ──────────────┐
CMS API ⇄ │ SyncEngine: manifest poll (60 s, ETag) → MediaRepository downloads    │
          │            → activate manifest when playable → ManifestStore           │
          │ PlayLog uploader: every 60 s, batches of ≤500 plays, idempotent ids   │
          │ Watchdog: playback heartbeat, relaunch activity, restart if stuck      │
          └─────────────────────────────────┬──────────────────────────────────────┘
                                            │ active manifest + ready files
                                PlaybackEngine → PlayerActivity (ExoPlayer / ImageView / WebView)
                                            │ play events
                                          PlayLog (disk)
```

## CMS API contract (`spaceq-display/api/player/*`)

All requests after registration carry `Authorization: Bearer <token>` and
`X-Device-Id: <id>`. The server stores only the SHA-256 of the token
(`devices/{id}.deviceTokenHash`), which is the same scheme as the web kiosk.

| Endpoint | Purpose | Key responses |
|---|---|---|
| `POST /api/player/register` | New TV: server creates `devices/{code}` (status `PAIRING`) and returns `{deviceId, token, pairingCode}` | 200 |
| `GET /api/player/manifest` | Everything the TV needs to play, as of now | 200 manifest + `ETag`; 304 unchanged; 200 `{state:"PAIRING"}`; 401 `INVALID_TOKEN`; 410 `DEVICE_REMOVED` |
| `POST /api/player/report` | Heartbeat + play batch (`batchId` makes retries safe) | 200 `{accepted, duplicate}`; 401/410 as above |

Pairing in the CMS is unchanged: the owner types the code in **Devices → Pair New
Display** (or scans the QR), which sets `businessId` on the device doc.
Deleting the device in the CMS deletes the doc, the next manifest call returns
410, and the TV shows a fresh pairing code.

### Manifest (v1)

```json
{
  "state": "ACTIVE",
  "serverTime": "2026-12-01T10:00:00.000Z",
  "pollSeconds": 60,
  "timezone": "Asia/Kolkata",
  "device": { "id": "420156", "name": "Lobby", "rotation": 90, "syncCommandId": "…" },
  "defaultPlaylistId": "p1",
  "assignedPlaylistIds": ["p1", "p2"],
  "broadcast": { "playlistId": "p3", "expiresAt": null },
  "playlists": [{ "id": "p1", "loop": true, "shuffle": false, "schedules": [], "items": [
    { "id": "i1", "contentId": "c1", "durationSeconds": 15, "fit": "COVER", "zoom": 1, "rotation": 0 }
  ]}],
  "contents": [{ "id": "c1", "type": "VIDEO", "title": "Diwali offer", "url": "https://…",
                 "durationSeconds": 15, "revision": "2026-11-30T…", "sizeBytes": 1234567 }]
}
```

Schedules are resolved **on the TV**, using the CMS server clock and business
timezone, so dayparting keeps working offline and on TVs with a wrong clock.

### Play reporting

Every play is recorded on disk the moment the item leaves the screen:
`{contentId, playlistId, title, startedAt (epoch ms, server-corrected), durationMs, day}`.
The CMS gets:

- `playLogs/{deviceId}_{batchId}`: raw proof-of-play rows (who / what / when / how long),
- `devices/{id}.playStats.{day}.{contentId}`: `{t, p, s}` daily counters (title, plays, seconds),
  the same shape the existing Device Media panel already reads.

The log write and the counter increments are one atomic Firestore commit
guarded by "playLog doc must not exist", so a retried batch is never double-counted.

## Version 1 scope

**In:** auto-start, pairing, durable credentials, full-screen playlists, schedules,
broadcast override, images, videos, CMS-built pages and websites (online only, skipped
offline), per-item fit/zoom/rotation, screen rotation, play logs and counters, heartbeat,
cache inventory, CMS "Sync now".

**Phase 2:** split zones and custom layouts (v1 plays zone 1 full screen), QR and mascot
overlays, transitions beyond crossfade, remote APK update, Wi-Fi provisioning
(port from `spaceq-kiosk/WifiHelper.kt`), remote screenshot.

## Cost note

One manifest poll reads the device doc plus its playlists and contents (about 5–15
reads). At 60 s polling that's roughly 15k reads per screen per day. If that grows,
the next step is a `manifestVersion` stamp the CMS bumps on edits, so polls only read
one document.
