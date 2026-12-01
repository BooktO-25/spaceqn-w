import React, { useEffect, useState, useRef } from 'react';
import { doc, onSnapshot, setDoc, updateDoc, increment, deleteField, FieldPath } from 'firebase/firestore';
import { db } from '../lib/firebase';
import { Device, Playlist, ContentItem } from '../types';
import { PlayerView } from './PlayerView';
import { resolveAllPanePlaylistIds, allAssignedPlaylistIds } from '../lib/scheduling';
import { Tv, Copy, CheckCircle2, Maximize } from 'lucide-react';
import QRCode from 'qrcode';

const STORAGE_KEY = 'spaceq_device_id';
const APP_VERSION = 'v2.2.2-kiosk';
const OFFLINE_SNAPSHOT_KEY = 'spaceq_offline_cycle_v1';

// Per-asset play log. Counts live in localStorage (survive reboots and offline periods)
// and are sent to the CMS with the 30 s heartbeat; sent counts are then subtracted.
type PlayLog = Record<string, Record<string, { t: string; p: number; s: number }>>;
const PLAY_LOG_KEY = 'spaceq_play_log_v1';
const indiaDay = () => new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
function readPlayLog(): PlayLog {
  try { return JSON.parse(localStorage.getItem(PLAY_LOG_KEY) || '{}') as PlayLog; } catch { return {}; }
}
function subtractPlayLog(current: PlayLog, sent: PlayLog): PlayLog {
  const out: PlayLog = {};
  for (const [day, assets] of Object.entries(current)) {
    for (const [id, a] of Object.entries(assets)) {
      const done = sent[day]?.[id];
      const p = a.p - (done?.p || 0);
      if (p <= 0) continue;
      (out[day] || (out[day] = {}))[id] = { t: a.t, p, s: Math.max(0, a.s - (done?.s || 0)) };
    }
  }
  return out;
}

function generateCode(): string {
  // 6-digit numeric code, easy to read and type from across a room.
  return String(Math.floor(100000 + Math.random() * 900000));
}

/**
 * The TV/kiosk entry point. Every physical display opens the exact same
 * fixed URL (no device ID, no business ID, nothing identifying in the URL
 * at all). On first load it mints its own 6-digit pairing code, creates an
 * unclaimed placeholder device doc using that code as its permanent ID, and
 * displays the code full-screen. A Business Owner enters that code once in
 * their dashboard to claim it. From then on this same browser reconnects to
 * the same device ID forever (stored in localStorage) — no new code is ever
 * generated again unless the device is unpaired/deleted or local storage is
 * cleared, matching "don't regenerate while still active."
 *
 * Crucially: this never calls Firebase Auth (no signInAnonymously). Reusing
 * the same Auth session for kiosk + dashboard was what caused real logins to
 * get silently clobbered when a kiosk tab was open — removing auth from this
 * path entirely fixes that at the root.
 */
export const KioskDisplay: React.FC = () => {
  const [deviceId, setDeviceId] = useState<string | null>(null);
  const [device, setDevice] = useState<Device | null | undefined>(undefined); // undefined = loading
  const [assignedPlaylists, setAssignedPlaylists] = useState<Playlist[]>([]);
  const [contents, setContents] = useState<ContentItem[]>([]);
  const [now, setNow] = useState(() => new Date());
  const [copied, setCopied] = useState(false);
  const [qrDataUrl, setQrDataUrl] = useState<string | null>(null);
  const [remoteSyncing, setRemoteSyncing] = useState(false);
  const syncCommandInFlightRef = useRef<string | null>(null);
  // Forgets this device's identity and starts over with a brand-new code.
  // Used only when the device is explicitly deleted/unpaired from the dashboard.
  const resetPairing = () => {
    localStorage.removeItem(STORAGE_KEY);
    setDeviceId(null);
    setDevice(undefined);
    setAssignedPlaylists([]);
    setContents([]);
  };

  // Re-check schedules every 20s so dayparting takes effect live.
  useEffect(() => {
    const interval = setInterval(() => setNow(new Date()), 20000);
    return () => clearInterval(interval);
  }, []);

  // 1. Establish (or reuse) this device's permanent ID.
  // Establishes (or reuses) this device's permanent ID. Runs on initial
  // mount and again only when an explicit unpair/delete clears the local ID.
  useEffect(() => {
    if (deviceId !== null) return; // already have one, nothing to do

    const existing = localStorage.getItem(STORAGE_KEY);
    if (existing) {
      setDeviceId(existing);
      return;
    }

    let cancelled = false;
    const create = async () => {
      // Extremely small chance of collision on a 6-digit code; retry a
      // couple of times with a fresh code if the doc somehow already exists.
      for (let attempt = 0; attempt < 5; attempt++) {
        if (cancelled) return;
        const code = generateCode();
        const ref = doc(db, 'devices', code);
        try {
          await setDoc(ref, {
            id: code,
            pairingCode: code,
            name: 'Unpaired Display',
            businessId: '',
            locationId: '',
            status: 'PAIRING',
            orientation: 'LANDSCAPE',
            ipAddress: '',
            appVersion: APP_VERSION,
            lastSeenAt: new Date().toISOString(),
            registeredAt: new Date().toISOString(),
            storageCachedMb: 0,
            tags: [],
          }, { merge: false });
          if (cancelled) return;
          localStorage.setItem(STORAGE_KEY, code);
          setDeviceId(code);
          return;
        } catch (err) {
          // Rules reject this if a doc with that code already exists (see
          // firestore.rules) — just try another code.
          continue;
        }
      }
      console.error('Could not generate a pairing code after several attempts. Will retry automatically.');
    };
    create();
    return () => { cancelled = true; };
  }, [deviceId]);

  // Restore the last known complete cycle immediately so a reboot with no
  // internet still has a device, playlist and content snapshot to render.
  useEffect(() => {
    try {
      const raw = localStorage.getItem(OFFLINE_SNAPSHOT_KEY);
      if (!raw) return;
      const snapshot = JSON.parse(raw);
      if (snapshot.device) setDevice(snapshot.device as Device);
      if (Array.isArray(snapshot.assignedPlaylists)) setAssignedPlaylists(snapshot.assignedPlaylists as Playlist[]);
      if (Array.isArray(snapshot.contents)) setContents(snapshot.contents as ContentItem[]);
    } catch (err) {
      console.warn('Offline snapshot restore failed:', err);
    }
  }, []);

  // 2. Subscribe to our own device doc once we have an ID.
  useEffect(() => {
    if (!deviceId) return;
    const unsub = onSnapshot(
      doc(db, 'devices', deviceId),
      snap => {
        if (!snap.exists()) {
          // Unpaired / deleted from the dashboard — forget this ID and
          // start over with a brand-new code, no restart needed.
          resetPairing();
          return;
        }
        setDevice({ id: snap.id, ...snap.data() } as Device);
      },
      err => {
        console.error('Device subscription error:', err);
        // A transient listener error must never destroy the device identity.
        // Firestore will reconnect the listener when the network recovers.
      }
    );
    return () => unsub();
  }, [deviceId]);

  // Remote troubleshooting sync. The dashboard writes a unique command ID to
  // the device document. The kiosk consumes it once, acknowledges it, then
  // acknowledges it once and lets the existing Firestore listeners reconcile
  // the device without reloading the WebView. This keeps the current frame
  // visible and makes the console Sync button a non-destructive troubleshoot
  // action. The completed marker prevents repeat consumption.
  useEffect(() => {
    const commandId = device?.syncCommandId;
    if (!deviceId || !commandId || !device) return;
    if (device.lastSyncCommandId === commandId && device.lastSyncStatus === 'COMPLETED') return;
    if (syncCommandInFlightRef.current === commandId) return;

    syncCommandInFlightRef.current = commandId;
    setRemoteSyncing(true);

    const runRemoteSync = async () => {
      try {
        await updateDoc(doc(db, 'devices', deviceId), {
          status: 'SYNCING',
          lastSyncCommandId: commandId,
          lastSyncAt: new Date().toISOString(),
          lastSyncStatus: 'COMPLETED',
          lastSyncError: '',
        });
        // Do NOT reload the WebView. A full-page reload causes a visible
        // blackout/flicker and re-creates every media element. Firestore
        // listeners already receive the latest device/playlist/content state.
        // Keep the current frame playing while those listeners settle.
        await new Promise(resolve => setTimeout(resolve, 350));
      } catch (error: any) {
        console.warn('Remote sync failed:', error);
        try {
          await updateDoc(doc(db, 'devices', deviceId), {
            status: 'ONLINE',
            lastSyncCommandId: commandId,
            lastSyncAt: new Date().toISOString(),
            lastSyncStatus: 'FAILED',
            lastSyncError: error?.message || 'Remote sync failed',
          });
        } catch {
          // If the network is unavailable there is nothing else to write.
        }
        syncCommandInFlightRef.current = null;
        setRemoteSyncing(false);
      }
    };

    void runRemoteSync();
  }, [deviceId, device?.syncCommandId, device?.lastSyncCommandId, device?.lastSyncStatus]);

  // IMPORTANT: do not reset pairing just because Firestore has been quiet.
  // onSnapshot only emits when the document changes; a healthy device can
  // legitimately receive no document event for longer than 45 seconds.
  // Resetting the pairing ID here used to create new devices during transient
  // network/background-throttling periods and was a major source of "old
  // screen / wrong device" behaviour. A real missing device is handled by
  // the explicit !snap.exists() path above.
  // 3. Once claimed (has a businessId), subscribe to every playlist assigned
  // to any zone (or the whole screen, for a normal SINGLE-layout device).
  useEffect(() => {
    if (!device || !device.businessId) {
      setAssignedPlaylists([]);
      return;
    }

    const assignedIds = allAssignedPlaylistIds(device);

    // Remove playlists that are no longer deployed to this device immediately.
    // Without this, an old playlist could remain in memory after a layout/schedule
    // change and continue to be rendered until the page was refreshed.
    setAssignedPlaylists(prev => prev.filter(p => assignedIds.includes(p.id)));

    if (assignedIds.length === 0) {
      setAssignedPlaylists([]);
      return;
    }

    const unsubs = assignedIds.map(id =>
      onSnapshot(
        doc(db, 'playlists', id),
        snap => {
          if (!snap.exists()) {
            setAssignedPlaylists(prev => prev.filter(p => p.id !== id));
            return;
          }
          const pl = { id: snap.id, ...snap.data() } as Playlist;
          setAssignedPlaylists(prev => {
            const next = prev.filter(p => p.id !== pl.id);
            next.push(pl);
            return next;
          });
        },
        err => console.warn(`Playlist ${id} subscription error:`, err)
      )
    );

    return () => unsubs.forEach(u => u());
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [device?.businessId, device?.assignedPlaylistIds?.join(','), device?.activePlaylistId, device?.layoutMode, JSON.stringify(device?.zones)]);

  const panePlaylistIds = device ? resolveAllPanePlaylistIds(device, assignedPlaylists, now) : [undefined];
  const panePlaylists = panePlaylistIds.map(id => assignedPlaylists.find(p => p.id === id));

  // 4. Subscribe to content referenced by all assigned playlists, by exact ID.
  useEffect(() => {
    const contentIds: string[] = Array.from(new Set<string>(
      assignedPlaylists
        .flatMap(p => p.items || [])
        .map(i => i.contentId)
        .filter((id): id is string => Boolean(id))
    ));

    // Prune content that is no longer referenced by any active playlist.
    // This prevents deleted/replaced content from surviving in player memory.
    setContents(prev => prev.filter(c => contentIds.includes(c.id)));

    if (contentIds.length === 0) {
      setContents([]);
      return;
    }

    const unsubs = contentIds.map(id =>
      onSnapshot(
        doc(db, 'contents', id),
        snap => {
          if (!snap.exists()) {
            setContents(prev => prev.filter(c => c.id !== id));
            return;
          }
          const item = { id: snap.id, ...snap.data() } as ContentItem;
          setContents(prev => {
            const next = prev.filter(c => c.id !== item.id);
            next.push(item);
            return next;
          });
        },
        err => console.warn(`Content ${id} subscription error:`, err)
      )
    );

    return () => unsubs.forEach(u => u());
    // Rebuild subscriptions when the actual referenced content IDs change,
    // not merely when the playlist IDs stay the same.
  }, [assignedPlaylists.map(p => p.items?.map(i => i.contentId).join(',') || '').join('|')]);

  // Persist the last complete cycle. A transient Firestore disconnect must
  // never erase the only known-good offline state.
  useEffect(() => {
    if (!device?.businessId || assignedPlaylists.length === 0 || contents.length === 0) return;
    try {
      localStorage.setItem(OFFLINE_SNAPSHOT_KEY, JSON.stringify({
        savedAt: Date.now(),
        device,
        assignedPlaylists,
        contents,
      }));
    } catch (err) {
      console.warn('Offline snapshot save failed:', err);
    }
  }, [device, assignedPlaylists, contents]);

  // Proactively download all assigned image/video assets into the native cache.
  // This runs in the background and never blocks current playback.
  useEffect(() => {
    if (!device?.businessId) return;
    const urls: { u: string; id: string; t: string; v: string }[] = [];
    for (const item of contents) {
      if (item.type !== 'IMAGE' && item.type !== 'VIDEO') continue;
      urls.push({ u: item.url, id: item.id, t: (item.title || '').slice(0, 120), v: item.updatedAt || '' });
      try { (window as any).SpaceQNative?.cacheMedia?.(item.url); } catch {}
    }
    // Tell the native player the full assigned list so it can delete files that are
    // no longer assigned. Skipped when empty so a transient empty state never wipes the cache.
    if (urls.length > 0) {
      try { (window as any).SpaceQNative?.setAssignedMedia?.(JSON.stringify(urls)); } catch {}
    }
  }, [device?.businessId, contents]);

  useEffect(() => {
    try { (window as any).SpaceQNative?.setDeviceInfo?.(deviceId || '', device?.name || ''); } catch {}
  }, [deviceId, device?.name]);

  const contentsRef = useRef(contents);
  contentsRef.current = contents;
  const reportInFlightRef = useRef(false);
  const syncSigRef = useRef('');
  const syncSentAtRef = useRef(0);
  const evSeqSentRef = useRef(-1);

  const handleAssetPlay = (event: { contentId: string; title: string; durationSeconds: number }) => {
    try {
      const playing = contentsRef.current.find(c => c.id === event.contentId);
      if (playing && (playing.type === 'IMAGE' || playing.type === 'VIDEO')) {
        (window as any).SpaceQNative?.setNowPlaying?.(playing.url); // never delete what is on screen
      }
    } catch {}
    try {
      const day = indiaDay();
      const log = readPlayLog();
      const dayLog = log[day] || (log[day] = {});
      const entry = dayLog[event.contentId] || (dayLog[event.contentId] = { t: '', p: 0, s: 0 });
      entry.p += 1;
      entry.s += Math.max(0, Math.round(event.durationSeconds || 0));
      if (event.title) entry.t = event.title.slice(0, 120);
      const days = Object.keys(log).sort();
      while (days.length > 35) delete log[days.shift() as string];
      localStorage.setItem(PLAY_LOG_KEY, JSON.stringify(log));
    } catch {}
  };

  // Sends unsent play counts plus what the TV has stored (native player only).
  const reportMedia = async (deviceToken: string) => {
    if (!deviceId || reportInFlightRef.current) return;
    const plays = readPlayLog();
    let sync: Record<string, unknown> | null = null;
    let evSeq = 0;
    try {
      const native = (window as any).SpaceQNative;
      if (native?.getCacheInfo) {
        const info = JSON.parse(native.getCacheInfo());
        evSeq = Number(info.evSeq) || 0;
        // Send the full inventory when it changed, otherwise only every 5 minutes as a "still verified" tick.
        const sig = JSON.stringify([info.summary, info.items, info.usedBytes, info.deviceFree, info.net, info.lastSyncAt]);
        const due = sig !== syncSigRef.current || Date.now() - syncSentAtRef.current > 5 * 60_000;
        if (due) {
          sync = {
            usedBytes: info.usedBytes, limitBytes: info.limitBytes,
            deviceTotal: info.deviceTotal, deviceFree: info.deviceFree,
            lastSyncAt: info.lastSyncAt, app: info.app, net: info.net,
            summary: info.summary, items: info.items,
            events: evSeq !== evSeqSentRef.current ? info.events : undefined,
          };
          (sync as any).__sig = sig;
        }
      }
    } catch {}
    if (!sync && Object.keys(plays).length === 0) return;
    reportInFlightRef.current = true;
    try {
      // Same unauthenticated, field-scoped Firestore write path as the playback telemetry above.
      const args: unknown[] = [];
      for (const [day, assets] of Object.entries(plays)) {
        for (const [id, a] of Object.entries(assets)) {
          if (!a || a.p <= 0) continue;
          args.push(new FieldPath('playStats', day, id, 't'), a.t || '');
          args.push(new FieldPath('playStats', day, id, 'p'), increment(a.p));
          if (a.s > 0) args.push(new FieldPath('playStats', day, id, 's'), increment(a.s));
        }
      }
      if (sync) {
        const { __sig, events, ...rest } = sync as Record<string, any>;
        args.push('mediaSync', { ...JSON.parse(JSON.stringify(rest)), updatedAt: new Date().toISOString() });
        args.push('storageCachedMb', Math.round((Number(rest.usedBytes) || 0) / (1024 * 1024)));
        if (events) args.push('mediaEvents', events);
      }
      if (args.length === 0) return;
      await (updateDoc as any)(doc(db, 'devices', deviceId), ...args);
      try { (window as any).SpaceQNative?.setCmsStatus?.(true); } catch {}
      localStorage.setItem(PLAY_LOG_KEY, JSON.stringify(subtractPlayLog(readPlayLog(), plays)));
      if (sync) {
        syncSigRef.current = (sync as any).__sig;
        syncSentAtRef.current = Date.now();
        if ((sync as any).events) evSeqSentRef.current = evSeq;
      }
    } catch (err) {
      try { (window as any).SpaceQNative?.setCmsStatus?.(false); } catch {}
      console.warn('Media report failed (needs the updated Firestore rules):', err);
    } finally {
      reportInFlightRef.current = false;
    }
  };
  const prunedRef = useRef(false);
  const reportMediaRef = useRef(reportMedia);
  reportMediaRef.current = reportMedia;

  // 5. Heartbeat + playback telemetry. The kiosk is unauthenticated, so
  // Firestore rules intentionally allow only the specific fields touched
  // below (see firestore.rules — the heartbeat rule's allowed-field list).
  // Playback time is conservative: only time the player was actually
  // showing that item counts, and it's capped so a stuck clock can't
  // credit runaway numbers.
  const playbackRef = useRef<{ contentId: string; title: string; durationSeconds: number; startedAtMs: number } | null>(null);
  const playbackFlushInFlightRef = useRef(false);

  const flushPlaybackTelemetry = async (countPlay: boolean, resetClock: boolean = true) => {
    if (!deviceId || !playbackRef.current || playbackFlushInFlightRef.current) return;
    const current = playbackRef.current;
    const elapsed = Math.max(0, Math.min((Date.now() - current.startedAtMs) / 1000, Math.max(current.durationSeconds + 5, 10)));
    if (elapsed < 0.25) return;

    playbackFlushInFlightRef.current = true;
    try {
      await updateDoc(doc(db, 'devices', deviceId), {
        totalPlaybackSeconds: increment(Math.round(elapsed * 10) / 10),
        ...(countPlay ? { totalPlaybackCount: increment(1) } : {}),
        lastPlaybackAt: new Date().toISOString(),
        lastPlayedContentId: current.contentId,
        lastPlayedContentTitle: current.title,
        lastPlaybackDurationSeconds: Math.round(elapsed * 10) / 10,
      });
      if (resetClock && playbackRef.current?.contentId === current.contentId) {
        playbackRef.current = { ...current, startedAtMs: Date.now() };
      }
    } catch (err) {
      console.warn('Playback telemetry failed (requires the extended Firestore rule — see docs):', err);
    } finally {
      playbackFlushInFlightRef.current = false;
    }
  };

  const handlePlaybackStart = (event: { contentId: string; title: string; durationSeconds: number }) => {
    const previous = playbackRef.current;
    if (previous) {
      void flushPlaybackTelemetry(true);
    }
    playbackRef.current = { ...event, startedAtMs: Date.now() };
  };

  useEffect(() => {
    if (!deviceId || !device) return;
    const beat = async () => {
      await flushPlaybackTelemetry(false);
      updateDoc(doc(db, 'devices', deviceId), {
        lastSeenAt: new Date().toISOString(),
        status: device.businessId ? 'ONLINE' : 'PAIRING',
      }).catch(err => console.warn('Heartbeat failed:', err));
      void reportMediaRef.current('');
      // Once per session, drop play history older than 60 days so the device doc stays small.
      if (!prunedRef.current && device.playStats) {
        prunedRef.current = true;
        const cutoff = new Date(Date.now() - 60 * 86_400_000).toISOString().slice(0, 10);
        const old = Object.keys(device.playStats).filter(d => /^\d{4}-\d{2}-\d{2}$/.test(d) && d < cutoff);
        if (old.length) {
          const a: unknown[] = [];
          old.forEach(d => a.push(new FieldPath('playStats', d), deleteField()));
          (updateDoc as any)(doc(db, 'devices', deviceId), ...a).catch(() => {});
        }
      }
    };
    beat();
    const interval = setInterval(beat, 30000);
    return () => clearInterval(interval);
  }, [deviceId, device?.businessId]);

  const handleCopyCode = () => {
    if (!device?.pairingCode) return;
    navigator.clipboard?.writeText(device.pairingCode).catch(() => {});
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  // Generate a QR code that deep-links straight into the claim flow — scan
  // it on a phone/laptop already signed in and it jumps right to "confirm
  // this display" with the code pre-filled, no typing required.
  useEffect(() => {
    if (!device?.pairingCode || device.businessId) {
      setQrDataUrl(null);
      return;
    }
    const claimUrl = `${window.location.origin}/?claim=${device.pairingCode}`;
    QRCode.toDataURL(claimUrl, {
      width: 260,
      margin: 1,
      color: { dark: '#0f172a', light: '#ffffff' },
    })
      .then(setQrDataUrl)
      .catch(err => console.warn('QR generation failed:', err));
  }, [device?.pairingCode, device?.businessId]);



  // --- Render states ---

  if (!deviceId || device === undefined) {
    // A screen that has played before never shows a status message: plain black until it
    // restores its saved playlist (instant) or reconnects.
    let hasSavedCycle = false;
    try { hasSavedCycle = !!localStorage.getItem(OFFLINE_SNAPSHOT_KEY); } catch {}
    if (hasSavedCycle) return <div className="fixed inset-0 bg-black" />;
    return (
      <div className="fixed inset-0 bg-black text-white flex flex-col items-center justify-center gap-4">
        <Tv className="w-10 h-10 text-slate-500 animate-pulse" />
        <p className="text-xs text-slate-400">Connecting to SPACEQ Cloud…</p>
      </div>
    );
  }

  if (device && device.businessId) {
    // Claimed — play content.
    return (
      <div className="fixed inset-0">
        <PlayerView
          device={device}
          panePlaylists={panePlaylists}
          contents={contents}
          onHeartbeat={() => {}}
          darkMode={true}
          kioskMode
          onPlaybackStart={handlePlaybackStart}
          onAssetPlay={handleAssetPlay}
        />

        {/* Remote sync is intentionally non-visual: never interrupt playback. */}
        <FullscreenTapButton />
      </div>
    );
  }

  // Unclaimed — show the pairing code full-screen.
  return (
    <div className="fixed inset-0 bg-gradient-to-br from-slate-950 via-slate-900 to-black text-white flex flex-col items-center justify-center gap-8 p-8">
      <div className="flex items-center gap-3 text-slate-400">
        <Tv className="w-6 h-6" />
        <span className="text-sm font-semibold tracking-wide">SPACEQ Display</span>
      </div>

      <div className="flex items-center gap-12">
        <div className="text-center space-y-3">
          <p className="text-lg text-slate-300">Enter this code in your SPACEQ dashboard:</p>
          <div
            onClick={handleCopyCode}
            className="text-8xl font-black tracking-[0.25em] text-rose-500 font-mono cursor-pointer select-all"
          >
            {device?.pairingCode?.match(/.{1,3}/g)?.join(' ') || '------'}
          </div>
          <button
            onClick={handleCopyCode}
            className="mx-auto flex items-center gap-2 text-xs font-semibold text-slate-400 hover:text-white transition-colors px-3 py-1.5 rounded-lg border border-slate-700"
          >
            {copied ? <CheckCircle2 className="w-3.5 h-3.5 text-emerald-400" /> : <Copy className="w-3.5 h-3.5" />}
            {copied ? 'Copied' : 'Copy code'}
          </button>
        </div>

        {qrDataUrl && (
          <>
            <div className="w-px h-40 bg-slate-800" />
            <div className="text-center space-y-3">
              <p className="text-sm text-slate-400 max-w-[220px]">Or scan with your phone —<br/>jumps straight to pairing</p>
              <div className="bg-white p-3 rounded-2xl inline-block">
                <img src={qrDataUrl} alt="Scan to pair this display" width={180} height={180} />
              </div>
            </div>
          </>
        )}
      </div>

      <p className="text-xs text-slate-500 max-w-md text-center">
        Dashboard → Devices → Pair New Display, then enter this code — or scan the QR code above from a phone that's already signed in. This screen will switch to your content automatically, no reload needed.
      </p>
    </div>
  );
};

/**
 * A small, unobtrusive tap target for browsers that opened this page as a
 * normal tab (not launched with a real --kiosk browser flag) — one tap
 * requests true browser Fullscreen, hiding the browser's own address bar
 * and tabs. Devices that ARE launched in real kiosk mode already have no
 * browser chrome at all, so this button is harmless and simply unused there.
 * Browsers require a direct user gesture for this API, so it can't be
 * triggered automatically on page load.
 */
const FullscreenTapButton: React.FC = () => {
  const [isFullscreen, setIsFullscreen] = useState(false);

  useEffect(() => {
    const onChange = () => setIsFullscreen(!!document.fullscreenElement);
    document.addEventListener('fullscreenchange', onChange);
    return () => document.removeEventListener('fullscreenchange', onChange);
  }, []);

  if (isFullscreen) return null;

  return (
    <button
      onClick={() => document.documentElement.requestFullscreen?.().catch(() => {})}
      className="absolute bottom-3 right-3 z-50 p-2 rounded-full bg-black/40 text-white/60 hover:text-white hover:bg-black/70 transition-colors"
      title="Fill Screen"
    >
      <Maximize className="w-4 h-4" />
    </button>
  );
};
