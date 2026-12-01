import { authenticateDevice } from '../_lib/deviceAuth.js';
import { firestoreCommit, firestoreRequest, getFirebaseProjectId } from '../_lib/firebaseAdmin.js';

interface RequestLike { method?: string; headers?: Record<string, string | string[] | undefined>; body?: unknown }
interface ResponseLike { status(code: number): ResponseLike; json(body: unknown): void }

const DAY_RE = /^\d{4}-\d{2}-\d{2}$/;
const ID_RE = /^[A-Za-z0-9_-]{1,128}$/;
const tick = (s: string) => '`' + s + '`'; // Firestore field-path quoting (ids/dates contain dashes)

const num = (v: unknown, max: number) => {
  const n = Math.floor(Number(v));
  return Number.isFinite(n) && n >= 0 ? Math.min(n, max) : 0;
};
const str = (v: unknown, max: number) => (typeof v === 'string' ? v.slice(0, max) : '');
const sv = (v: string) => ({ stringValue: v });
const iv = (n: number) => ({ integerValue: String(n) });

const STATUSES = new Set(['AVAILABLE', 'OUTDATED', 'DOWNLOADING', 'PENDING', 'MISSING', 'FAILED', 'CORRUPTED', 'EXTRA']);
const EVENTS = new Set(['download_started', 'download_completed', 'download_failed', 'file_deleted', 'file_missing', 'file_corrupted', 'sync_completed']);
const NETS = new Set(['wifi', 'ethernet', 'cellular', 'other', 'none']);

/** Validates and re-encodes what the TV reports; nothing unvalidated is stored and no URLs are accepted. */
function buildSync(raw: unknown, nowIso: string) {
  if (!raw || typeof raw !== 'object') return null;
  const s = raw as Record<string, any>;
  const sum = (s.summary && typeof s.summary === 'object' ? s.summary : {}) as Record<string, unknown>;
  const summary: Record<string, any> = {};
  for (const k of ['assigned', 'available', 'outdated', 'downloading', 'pending', 'missing', 'failed', 'corrupted']) {
    summary[k] = iv(num(sum[k], 100000));
  }
  const items = (Array.isArray(s.items) ? s.items.slice(0, 200) : []).map((x: any) => ({
    mapValue: { fields: {
      id: sv(str(x?.id, 128)),
      t: sv(str(x?.t, 120)),
      ty: sv(str(x?.ty, 6)),
      s: iv(num(x?.s, 1e12)),
      at: iv(num(x?.at, 1e14)),
      vt: iv(num(x?.vt, 1e14)),
      st: sv(STATUSES.has(x?.st) ? x.st : 'PENDING'),
      err: sv(str(x?.err, 120)),
      a: { booleanValue: x?.a !== false },
    } },
  }));
  const events = Array.isArray(s.events)
    ? s.events.slice(0, 30).filter((e: any) => EVENTS.has(e?.ty)).map((e: any) => ({
        mapValue: { fields: {
          ty: sv(e.ty), id: sv(str(e.id, 128)), t: sv(str(e.t, 120)), m: sv(str(e.m, 160)), at: iv(num(e.at, 1e14)),
        } },
      }))
    : null;
  return {
    sync: {
      mapValue: { fields: {
        updatedAt: sv(nowIso),
        usedBytes: iv(num(s.usedBytes, 1e13)),
        limitBytes: iv(num(s.limitBytes, 1e13)),
        deviceTotal: iv(num(s.deviceTotal, 1e14)),
        deviceFree: iv(num(s.deviceFree, 1e14)),
        lastSyncAt: iv(num(s.lastSyncAt, 1e14)),
        app: sv(str(s.app, 24)),
        net: sv(NETS.has(s.net) ? s.net : 'none'),
        summary: { mapValue: { fields: summary } },
        items: { arrayValue: { values: items } },
      } },
    },
    events: events ? { arrayValue: { values: events } } : null,
  };
}

export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'POST') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  try {
    const header = req.headers?.authorization;
    const bearer = Array.isArray(header) ? header[0] : header;
    const token = bearer?.startsWith('Bearer ') ? bearer.slice(7) : '';
    const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, unknown>;
    const deviceId = typeof body.deviceId === 'string' ? body.deviceId : '';
    const device = await authenticateDevice(deviceId, token);
    if (!device) return res.status(401).json({ ok: false, error: 'Display credential is invalid. Re-pair this display.' });

    const nowIso = new Date().toISOString();
    const maskPaths: string[] = [];
    const transforms: unknown[] = [];
    const fields: Record<string, any> = {};

    // ---- play counts (increments, so several reports never overwrite each other) ----
    const playsRaw = body.plays && typeof body.plays === 'object' ? (body.plays as Record<string, unknown>) : {};
    const dayFields: Record<string, any> = {};
    for (const day of Object.keys(playsRaw).filter(d => DAY_RE.test(d)).slice(0, 40)) {
      const assets = playsRaw[day] && typeof playsRaw[day] === 'object' ? (playsRaw[day] as Record<string, any>) : {};
      const assetFields: Record<string, any> = {};
      for (const id of Object.keys(assets).filter(i => ID_RE.test(i)).slice(0, 300)) {
        const a = assets[id] || {};
        const p = num(a.p, 1_000_000);
        if (p <= 0) continue;
        const s = num(a.s, 1e9);
        const title = str(a.t, 120);
        const base = `playStats.${tick(day)}.${tick(id)}`;
        assetFields[id] = { mapValue: { fields: { t: sv(title) } } };
        maskPaths.push(`${base}.t`);
        transforms.push({ fieldPath: `${base}.p`, increment: iv(p) });
        if (s > 0) transforms.push({ fieldPath: `${base}.s`, increment: iv(s) });
      }
      if (Object.keys(assetFields).length) dayFields[day] = { mapValue: { fields: assetFields } };
    }
    if (Object.keys(dayFields).length) fields.playStats = { mapValue: { fields: dayFields } };

    // ---- what the TV has stored ----
    const built = buildSync(body.sync, nowIso);
    if (built) {
      fields.mediaSync = built.sync;
      maskPaths.push('mediaSync');
      if (built.events) {
        fields.mediaEvents = built.events;
        maskPaths.push('mediaEvents');
      }
      const used = num((body.sync as any).usedBytes, 1e13);
      fields.storageCachedMb = iv(Math.round(used / (1024 * 1024)));
      maskPaths.push('storageCachedMb');
    }

    if (!maskPaths.length && !transforms.length) return res.status(200).json({ ok: true, deviceId });

    const name = `projects/${getFirebaseProjectId()}/databases/(default)/documents/devices/${deviceId}`;
    const commit = await firestoreCommit([{
      update: { name, fields },
      updateMask: { fieldPaths: maskPaths },
      updateTransforms: transforms,
      currentDocument: { exists: true },
    }]);
    if (!commit.ok) {
      console.error('media-report commit failed:', commit.status, await commit.text());
      throw new Error('Could not save media report.');
    }

    // ---- occasional cleanup of play history older than 60 days ----
    if (Math.random() < 0.05) {
      try {
        const doc = await firestoreRequest(`devices/${encodeURIComponent(deviceId)}`);
        if (doc.ok) {
          const data = await doc.json() as { fields?: Record<string, any> };
          const days = Object.keys(data.fields?.playStats?.mapValue?.fields || {});
          const cutoff = new Date(Date.now() - 60 * 86_400_000).toISOString().slice(0, 10);
          const old = days.filter(d => DAY_RE.test(d) && d < cutoff);
          if (old.length) {
            await firestoreCommit([{
              update: { name, fields: {} },
              updateMask: { fieldPaths: old.map(d => `playStats.${tick(d)}`) },
              currentDocument: { exists: true },
            }]);
          }
        }
      } catch (e) { console.warn('play history prune skipped:', e); }
    }
    return res.status(200).json({ ok: true, deviceId, serverTime: nowIso });
  } catch (error) {
    console.error('Device media report failed:', error);
    return res.status(503).json({ ok: false, error: 'Media report service is temporarily unavailable.' });
  }
}
