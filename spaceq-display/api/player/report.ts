import { firestoreCommit, firestoreRequest, getFirebaseProjectId } from '../_lib/firebaseAdmin.js';
import { av, bv, fieldSeg, FsValue, iv, mv, sv, tv } from '../_lib/firestoreValues.js';
import { authenticatePlayer, rejectAuth, RequestLike, ResponseLike } from '../_lib/playerAuth.js';

/**
 * POST /api/player/report  (every ~60 s from each SpaceQ Player)
 * Heartbeat + player health + a batch of proof-of-play rows.
 *
 * Plays are stored twice, in ONE atomic commit:
 *   playLogs/{deviceId}_{batchId}            raw rows: content, playlist, start time, duration
 *   devices/{id}.playStats.{day}.{contentId} daily counters {t, p, s} read by the CMS media panel
 * The playLog write requires that doc NOT to exist, so a batch the TV retries after a
 * lost response is rejected as a duplicate and never double-counted.
 */

const ID_RE = /^[A-Za-z0-9_-]{1,128}$/;
const BATCH_RE = /^[A-Za-z0-9-]{8,64}$/;
const DAY_RE = /^\d{4}-\d{2}-\d{2}$/;
const MAX_PLAYS = 500;
// Player asset states -> the status words the CMS Device Media panel understands.
const ITEM_STATUS: Record<string, string> = { READY: 'AVAILABLE', DOWNLOADING: 'DOWNLOADING', PENDING: 'PENDING', FAILED: 'FAILED' };
const NETS = new Set(['wifi', 'ethernet', 'cellular', 'other', 'none']);

const num = (v: unknown, max: number) => {
  const n = Math.floor(Number(v));
  return Number.isFinite(n) && n >= 0 ? Math.min(n, max) : 0;
};
const str = (v: unknown, max: number) => (typeof v === 'string' ? v.slice(0, max) : '');

interface Play { c: string; p: string; t: string; ty: string; s: number; d: number; day: string }

function parsePlays(raw: unknown, nowMs: number): Play[] {
  if (!Array.isArray(raw)) return [];
  const oldest = nowMs - 40 * 86_400_000;
  const newest = nowMs + 86_400_000;
  const out: Play[] = [];
  for (const r of raw.slice(0, MAX_PLAYS)) {
    if (!r || typeof r !== 'object') continue;
    const x = r as Record<string, unknown>;
    const c = str(x.c, 128);
    const s = Number(x.s);
    const day = str(x.day, 10);
    if (!ID_RE.test(c) || !Number.isFinite(s) || s < oldest || s > newest || !DAY_RE.test(day)) continue;
    out.push({
      c,
      p: ID_RE.test(str(x.p, 128)) ? str(x.p, 128) : '',
      t: str(x.t, 120),
      ty: str(x.ty, 10),
      s: Math.floor(s),
      d: num(x.d, 86_400_000),
      day,
    });
  }
  return out;
}

export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'POST') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  const nowMs = Date.now();
  const nowIso = new Date(nowMs).toISOString();
  res.setHeader('X-Server-Time', nowIso);

  try {
    const auth = await authenticatePlayer(req);
    if (auth.kind !== 'ok') return rejectAuth(res, auth);
    const d = auth.device;
    const deviceId = auth.deviceId;
    const businessId: string = typeof d.businessId === 'string' ? d.businessId : '';
    const paired = Boolean(businessId) && d.status !== 'PAIRING';

    const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, any>;
    const batchId = str(body.batchId, 64);
    const plays = paired && BATCH_RE.test(batchId) ? parsePlays(body.plays, nowMs) : [];
    const st = (body.status && typeof body.status === 'object' ? body.status : {}) as Record<string, any>;

    // ---------- device update: heartbeat + health ----------
    const fields: Record<string, FsValue> = {};
    const mask: string[] = [];
    const transforms: unknown[] = [];
    const set = (path: string, value: FsValue) => { fields[path] = value; mask.push(path); };

    set('lastSeenAt', sv(nowIso));
    set('lastPlayerReportAt', sv(nowIso));
    if (paired) set('status', sv('ONLINE'));
    if (str(st.appVersion, 32)) set('appVersion', sv(str(st.appVersion, 32)));

    const usedBytes = num(st.cacheBytes, 1e13);
    set('playerStatus', mv({
      updatedAt: sv(nowIso),
      appVersion: sv(str(st.appVersion, 32)),
      uptimeSec: iv(num(st.uptimeSec, 1e9)),
      manifestVersion: sv(str(st.manifestVersion, 64)),
      nowPlaying: sv(str(st.nowPlaying, 128)),
      playlistId: sv(str(st.playlistId, 128)),
      offline: bv(st.offline === true),
      lastError: sv(str(st.lastError, 200)),
      clockSkewMs: iv(Math.max(-1e12, Math.min(1e12, Math.round(Number(st.clockSkewMs) || 0)))),
      overlayAllowed: bv(st.overlayAllowed === true),
      keepOnTop: bv(st.keepOnTop !== false),
      comeBackSeconds: iv(num(st.comeBackSeconds, 3600)),
      versionCode: iv(num(st.versionCode, 1e9)),
      updateState: sv(str(st.updateState, 160)),
      installAllowed: bv(st.installAllowed === true),
      screenOn: bv(st.screenOn !== false),
      screenMode: sv(['on', 'standby', 'black'].includes(st.screenMode) ? st.screenMode : ''),
      adminAllowed: bv(st.adminAllowed === true),
    }));
    // Push token so the CMS can reach this TV instantly, even in standby (see api/player/push.ts).
    const fcm = str(st.fcmToken, 400);
    if (/^[A-Za-z0-9_:\-]{20,400}$/.test(fcm) && fcm !== d.playerFcmToken) set('playerFcmToken', sv(fcm));
    set('storageCachedMb', iv(Math.round(usedBytes / (1024 * 1024))));

    // Same shape as the web kiosk's mediaSync so the existing CMS media panel shows native players too.
    // Only stored files are listed (pages and websites aren't kept on the TV).
    const items = (Array.isArray(st.items) ? st.items.slice(0, 200) : [])
      .filter((x: any) => x?.st !== 'ONLINE_ONLY')
      .map((x: any) => {
        const status = ITEM_STATUS[x?.st] || 'PENDING';
        return mv({
          id: sv(str(x?.id, 128)),
          t: sv(str(x?.t, 120)),
          ty: sv(str(x?.ty, 6)),
          s: iv(num(x?.s, 1e12)),
          st: sv(status),
          err: sv(str(x?.err, 120)),
          vt: iv(status === 'AVAILABLE' ? nowMs : 0), // "Verified": the TV re-checked it in this report
          a: bv(true),
        });
      });
    set('mediaSync', mv({
      updatedAt: sv(nowIso),
      usedBytes: iv(usedBytes),
      limitBytes: iv(num(st.limitBytes, 1e13)),
      deviceTotal: iv(num(st.totalBytes, 1e14)),
      deviceFree: iv(num(st.freeBytes, 1e14)),
      lastSyncAt: iv(num(st.lastSyncAt, 1e14)),
      app: sv(str(st.appVersion, 24)),
      net: sv(NETS.has(st.net) ? st.net : 'none'),
      summary: mv({
        assigned: iv(num(st.assetsTotal, 1e5)),
        available: iv(num(st.assetsReady, 1e5)),
        downloading: iv(num(st.assetsDownloading, 1e5)),
        failed: iv(num(st.assetsFailed, 1e5)),
        outdated: iv(0), pending: iv(0), missing: iv(0), corrupted: iv(0),
      }),
      items: av(items),
    }));

    // CMS "Sync now": acknowledge the command once the TV has pulled the latest manifest.
    const syncAck = str(body.syncAck, 128);
    if (syncAck && syncAck === d.syncCommandId) {
      set('lastSyncCommandId', sv(syncAck));
      set('lastSyncStatus', sv('COMPLETED'));
      set('lastSyncAt', sv(nowIso));
      set('lastSyncError', sv(''));
    }

    // CMS "Turn screen on/off": record that the TV carried it out.
    const powerAck = str(body.powerAck, 128);
    if (powerAck && powerAck === d.playerPowerCommand?.id) {
      set('playerPowerAck', mv({ id: sv(powerAck), at: sv(nowIso) }));
    }

    // Daily counters, aggregated from this batch.
    const agg = new Map<string, { day: string; c: string; t: string; p: number; s: number }>();
    for (const p of plays) {
      const k = `${p.day}|${p.c}`;
      const a = agg.get(k) || { day: p.day, c: p.c, t: '', p: 0, s: 0 };
      a.p += 1;
      a.s += Math.round(p.d / 1000);
      if (p.t) a.t = p.t;
      agg.set(k, a);
    }
    const statsFields: Record<string, Record<string, FsValue>> = {};
    for (const a of agg.values()) {
      (statsFields[a.day] ||= {})[a.c] = mv({ t: sv(a.t) });
      const base = `playStats.${fieldSeg(a.day)}.${fieldSeg(a.c)}`;
      mask.push(`${base}.t`);
      transforms.push({ fieldPath: `${base}.p`, increment: iv(a.p) });
      if (a.s > 0) transforms.push({ fieldPath: `${base}.s`, increment: iv(a.s) });
    }
    // Cloudinary downloads made by this TV, per day (files + bytes), for the usage screen.
    const cloud = body.cloud && typeof body.cloud === 'object' ? body.cloud as Record<string, unknown> : null;
    if (cloud && DAY_RE.test(str(cloud.day, 10))) {
      const n = num(cloud.n, 100_000);
      const b = num(cloud.b, 1e12);
      const base = `cloudStats.${fieldSeg(str(cloud.day, 10))}`;
      if (n > 0) transforms.push({ fieldPath: `${base}.n`, increment: iv(n) });
      if (b > 0) transforms.push({ fieldPath: `${base}.b`, increment: iv(b) });
    }
    if (Object.keys(statsFields).length) {
      fields.playStats = mv(Object.fromEntries(Object.entries(statsFields).map(([day, f]) => [day, mv(f)])));
    }

    const root = `projects/${getFirebaseProjectId()}/databases/(default)/documents`;
    const deviceWrite = (withStats: boolean) => ({
      update: { name: `${root}/devices/${deviceId}`, fields: withStats ? fields : { ...fields, playStats: undefined } },
      updateMask: { fieldPaths: withStats ? mask : mask.filter(m => !m.startsWith('playStats.')) },
      ...(withStats && transforms.length ? { updateTransforms: transforms } : {}),
      currentDocument: { exists: true }, // never resurrect a device deleted in the CMS
    });

    const writes: unknown[] = [];
    if (plays.length) {
      const times = plays.map(p => p.s);
      writes.push({
        update: {
          name: `${root}/playLogs/${deviceId}_${batchId}`,
          fields: {
            deviceId: sv(deviceId),
            deviceName: sv(str(d.name, 120)),
            businessId: sv(businessId),
            locationId: sv(str(d.locationId, 128)),
            batchId: sv(batchId),
            receivedAt: tv(nowIso),
            firstPlayAt: tv(new Date(Math.min(...times)).toISOString()),
            lastPlayAt: tv(new Date(Math.max(...times)).toISOString()),
            count: iv(plays.length),
            plays: av(plays.map(p => mv({
              c: sv(p.c), p: sv(p.p), t: sv(p.t), ty: sv(p.ty),
              s: tv(new Date(p.s).toISOString()), d: iv(p.d), day: sv(p.day),
            }))),
          },
        },
        currentDocument: { exists: false },
      });
    }
    writes.push(deviceWrite(true));

    const commit = await firestoreCommit(writes);
    if (commit.ok) return res.status(200).json({ ok: true, accepted: plays.length, duplicate: false, serverTime: nowIso });

    const errText = await commit.text();
    // A precondition failed: either the device was deleted, or this batch was already stored.
    const check = await firestoreRequest(`devices/${deviceId}`);
    if (check.status === 404) return rejectAuth(res, { kind: 'removed' });
    if (plays.length) {
      const existing = await firestoreRequest(`playLogs/${deviceId}_${batchId}`);
      if (existing.ok) {
        // Already stored by an earlier attempt: record the heartbeat only, never count twice.
        const retry = await firestoreCommit([deviceWrite(false)]);
        if (retry.ok) return res.status(200).json({ ok: true, accepted: 0, duplicate: true, serverTime: nowIso });
      }
    }
    console.error('player report commit failed:', commit.status, errText);
    return res.status(503).json({ ok: false, error: 'Report temporarily unavailable.' });
  } catch (error) {
    console.error('player report failed:', error);
    return res.status(503).json({ ok: false, error: 'Report temporarily unavailable.' });
  }
}
