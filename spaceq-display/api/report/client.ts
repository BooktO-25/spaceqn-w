import { firestoreBatchGet, firestoreQueryEq, firestoreRequest } from '../_lib/firebaseAdmin.js';
import { decodeFields, docIdFromName } from '../_lib/firestoreValues.js';
import { computeCreativeMetrics, MetricsDevice, MetricsPlaylist } from '../_lib/creativeMetrics.js';

/**
 * GET /api/report/client?t=<shareToken>   (public, no login)
 * Live ad report for one client: only the creatives assigned to that client in the CMS,
 * the screens running them and their plays. The token is the client's permanent link;
 * the owner can switch it off or replace it in the CMS (Metrics → Clients).
 */

interface RequestLike { method?: string; query?: Record<string, string | string[] | undefined>; url?: string }
interface ResponseLike { status(code: number): ResponseLike; json(body: unknown): void; setHeader(n: string, v: string): void }

const TOKEN_RE = /^[a-f0-9]{32}$/;
const CACHE_MS = 60_000;
const cache = new Map<string, { at: number; body: unknown }>();

export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'GET') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  res.setHeader('Cache-Control', 'no-store');
  const q = req.query?.t;
  const token = String((Array.isArray(q) ? q[0] : q) || new URL(req.url || '/', 'http://x').searchParams.get('t') || '');
  if (!TOKEN_RE.test(token)) return res.status(404).json({ ok: false, error: 'This report link is not valid.' });

  const hit = cache.get(token);
  if (hit && Date.now() - hit.at < CACHE_MS) return res.status(200).json(hit.body);

  try {
    const found = await firestoreQueryEq('clients', 'shareToken', token, 1);
    const client = found[0] ? decodeFields(found[0].fields) : null;
    if (!client || client.shareEnabled === false || !client.businessId) {
      return res.status(404).json({ ok: false, error: 'This report link is no longer active. Please ask for a new link.' });
    }
    const businessId: string = client.businessId;
    const contentIds: string[] = (Array.isArray(client.contentIds) ? client.contentIds : []).filter((x: unknown) => typeof x === 'string').slice(0, 200);

    const [deviceRows, playlistRows, locationRows, businessRes, contentRes] = await Promise.all([
      firestoreQueryEq('devices', 'businessId', businessId),
      firestoreQueryEq('playlists', 'businessId', businessId),
      firestoreQueryEq('locations', 'businessId', businessId),
      firestoreRequest(`businesses/${businessId}`),
      contentIds.length ? firestoreBatchGet(contentIds.map(id => `contents/${id}`)) : Promise.resolve(null),
    ]);

    const devices = deviceRows.map(r => ({ id: r.id, ...decodeFields(r.fields) })) as MetricsDevice[];
    const playlists = playlistRows.map(r => ({ id: r.id, ...decodeFields(r.fields) })) as MetricsPlaylist[];
    const locations = Object.fromEntries(locationRows.map(r => {
      const l = decodeFields(r.fields);
      return [r.id, [l.name, l.city].filter(Boolean).join(', ')];
    }));
    const business = businessRes.ok ? decodeFields(((await businessRes.json()) as any).fields) : {};

    const contents: Array<Record<string, any>> = [];
    if (contentRes) {
      if (!contentRes.ok) throw new Error(`contents batchGet ${contentRes.status}`);
      for (const row of await contentRes.json() as Array<{ found?: { name: string; fields?: Record<string, any> } }>) {
        if (!row.found) continue;
        const c = decodeFields(row.found.fields);
        if (c.businessId === businessId) contents.push({ id: docIdFromName(row.found.name), ...c });
      }
    }

    const metrics = computeCreativeMetrics(contents.map(c => c.id), devices, playlists);
    // Each physical screen counted once, even if it runs several of this client's creatives.
    const running = new Set<string>(), online = new Set<string>();
    for (const m of Object.values(metrics)) {
      for (const s of m.screens) {
        if (!s.running) continue;
        running.add(s.id);
        if (s.online) online.add(s.id);
      }
    }
    const body = {
      ok: true,
      summary: { screensRunning: running.size, screensOnline: online.size },
      generatedAt: new Date().toISOString(),
      client: { name: String(client.name || 'Client') },
      network: String(business.name || 'SpaceQ Display'),
      creatives: contents.map(c => {
        const m = metrics[c.id];
        return {
          id: c.id,
          title: String(c.title || 'Untitled'),
          type: String(c.type || ''),
          // Preview: images use the file itself; videos a thumbnail if one exists.
          preview: c.type === 'IMAGE' ? String(c.url || '') : String(c.thumbnailUrl || ''),
          videoUrl: c.type === 'VIDEO' ? String(c.url || '') : '',
          durationSeconds: Number(c.durationSeconds) || 0,
          screensRunning: m.screensRunning,
          screensOnline: m.screensOnline,
          verified: m.verified,
          reported: m.reported,
          airtimeSec: m.airtimeSec,
          lastPlayedDay: m.lastPlayedDay,
          daily: m.daily,
          screens: m.screens.map(s => ({
            name: s.name, location: locations[s.locationId] || '', native: s.native, online: s.online,
            running: s.running, plays: s.plays, airtimeSec: s.airtimeSec, lastDay: s.lastDay,
          })),
        };
      }),
    };
    cache.set(token, { at: Date.now(), body });
    return res.status(200).json(body);
  } catch (error) {
    console.error('client report failed:', error);
    return res.status(503).json({ ok: false, error: 'Report temporarily unavailable. Please try again in a minute.' });
  }
}
