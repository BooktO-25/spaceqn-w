import { createHash } from 'node:crypto';
import { firestoreBatchGet } from '../_lib/firebaseAdmin.js';
import { decodeFields, docIdFromName } from '../_lib/firestoreValues.js';
import { authenticatePlayer, header, rejectAuth, RequestLike, ResponseLike } from '../_lib/playerAuth.js';
import { toYouTubeEmbedUrl } from '../_lib/youtubeEmbed.js';
import { pickOverlayConfigs } from '../_lib/overlays.js';
import { zoneRects } from '../_lib/zones.js';

/**
 * GET /api/player/manifest
 * Everything a SpaceQ Player needs to play right now: its assigned playlists
 * (with schedules, so the TV resolves dayparting itself, even offline), the
 * content they reference, the broadcast override and screen rotation.
 * Supports ETag / If-None-Match so an unchanged poll costs one small 304.
 */

const POLL_SECONDS = 60;
const PLAYABLE = new Set(['IMAGE', 'VIDEO', 'TEMPLATE', 'WEBSITE', 'YOUTUBE']);

async function batchGetDocs(paths: string[]): Promise<Record<string, any>[]> {
  const out: Record<string, any>[] = [];
  for (let i = 0; i < paths.length; i += 100) {
    const chunk = paths.slice(i, i + 100);
    const res = await firestoreBatchGet(chunk);
    if (!res.ok) throw new Error(`batchGet failed (${res.status}).`);
    const rows = await res.json() as Array<{ found?: { name: string; fields?: Record<string, any> } }>;
    for (const row of rows) {
      if (row.found) out.push({ id: docIdFromName(row.found.name), ...decodeFields(row.found.fields) });
    }
  }
  return out;
}

const num = (v: unknown, fallback: number) => (Number.isFinite(Number(v)) ? Number(v) : fallback);
const ids = (v: unknown): string[] => (Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string' && x.length > 0) : []);

export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'GET') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  res.setHeader('Cache-Control', 'no-store');
  const serverTime = new Date().toISOString();
  res.setHeader('X-Server-Time', serverTime);

  try {
    const auth = await authenticatePlayer(req);
    if (auth.kind !== 'ok') return rejectAuth(res, auth);
    const d = auth.device;

    if (d.status === 'PAIRING' || !d.businessId) {
      return res.status(200).json({ state: 'PAIRING', pairingCode: d.pairingCode || auth.deviceId, serverTime, pollSeconds: 5 });
    }
    const businessId: string = d.businessId;

    // v1 plays one full-screen pane. Split layouts play their first zone full screen.
    let assigned: string[];
    let defaultId: string | undefined;
    const zone0 = d.layoutMode && d.layoutMode !== 'SINGLE' && Array.isArray(d.zones) && d.zones[0] ? d.zones[0] : null;
    if (zone0) {
      assigned = ids(zone0.assignedPlaylistIds).length ? ids(zone0.assignedPlaylistIds) : ids([zone0.defaultPlaylistId]);
      defaultId = zone0.defaultPlaylistId || undefined;
    } else {
      assigned = ids(d.assignedPlaylistIds).length ? ids(d.assignedPlaylistIds) : ids([d.activePlaylistId]);
      defaultId = d.activePlaylistId || undefined;
    }
    const bo = d.broadcastOverride && typeof d.broadcastOverride.playlistId === 'string' ? d.broadcastOverride : null;
    const broadcast = bo ? { playlistId: bo.playlistId as string, expiresAt: typeof bo.expiresAt === 'string' ? bo.expiresAt : null } : null;

    // Split layouts: every zone's area and playlists (players from v1.2.36 draw them all;
    // older players keep using the top-level zone-1 fields above).
    const zoneList = zoneRects(d).map(r => {
      const z = Array.isArray(d.zones) ? d.zones[r.index] || {} : {};
      const zAssigned = ids(z.assignedPlaylistIds).length ? ids(z.assignedPlaylistIds) : ids([z.defaultPlaylistId]);
      return { ...r, assignedPlaylistIds: zAssigned, defaultPlaylistId: typeof z.defaultPlaylistId === 'string' && z.defaultPlaylistId ? z.defaultPlaylistId : null };
    });

    const playlistIds = Array.from(new Set([...assigned, ...(broadcast ? [broadcast.playlistId] : []), ...zoneList.flatMap(z => z.assignedPlaylistIds)])).slice(0, 50);
    // Feature Editor overlays (ticker, frame, cube, mascot, QR) for this screen.
    const overlayDocs = await batchGetDocs([`scrollingMessages/${businessId}`, `scrollingMessages/${businessId}_devices`]);
    const overlays = pickOverlayConfigs(
      overlayDocs.find(o => o.id === businessId) || null,
      overlayDocs.find(o => o.id === `${businessId}_devices`) || null,
      auth.deviceId,
    );
    const host = String(header(req, 'x-forwarded-host') || header(req, 'host') || '').split(',')[0].trim();
    const qrUrl = overlays.qr && /^[a-z0-9.-]+(:\d+)?$/i.test(host)
      ? `https://${host}/info?businessId=${encodeURIComponent(businessId)}${overlays.qr.deviceScope ? `&deviceId=${encodeURIComponent(auth.deviceId)}` : ''}`
      : '';

    const playlistDocs = (await batchGetDocs(playlistIds.map(id => `playlists/${id}`)))
      .filter(p => p.businessId === businessId);

    const contentIds = Array.from(new Set(playlistDocs.flatMap(p =>
      (Array.isArray(p.items) ? p.items : []).map((i: any) => i?.contentId).filter((x: unknown) => typeof x === 'string')
    ))).slice(0, 500) as string[];
    const contentDocs = (await batchGetDocs(contentIds.map(id => `contents/${id}`)))
      .filter(c => c.businessId === businessId && PLAYABLE.has(c.type));

    const contents = contentDocs.map(c => {
      let url: string = typeof c.url === 'string' ? c.url : '';
      if (c.type === 'YOUTUBE') url = toYouTubeEmbedUrl(url) || '';
      return {
        id: c.id as string,
        type: c.type as string,
        title: String(c.title || '').slice(0, 160),
        url,
        durationSeconds: Math.max(0, num(c.durationSeconds, 0)),
        revision: String(c.updatedAt || c.createdAt || ''),
        sizeBytes: Math.max(0, num(c.fileSizeBytes, 0)),
        ...(c.type === 'TEMPLATE' && c.pageContent ? { pageContent: c.pageContent } : {}),
      };
    }).filter(c => c.type === 'TEMPLATE' ? Boolean(c.pageContent) : Boolean(c.url));
    const known = new Set(contents.map(c => c.id));

    const playlists = playlistDocs.map(p => ({
      id: p.id as string,
      name: String(p.name || ''),
      loop: p.loop !== false,
      shuffle: Boolean(p.shuffle),
      updatedAt: String(p.updatedAt || ''),
      schedules: (Array.isArray(p.schedules) ? p.schedules : []).map((r: any) => ({
        id: String(r?.id || ''),
        startTime: String(r?.startTime || '00:00'),
        endTime: String(r?.endTime || '00:00'),
        daysOfWeek: Array.isArray(r?.daysOfWeek) ? r.daysOfWeek.map(Number).filter((n: number) => n >= 0 && n <= 6) : [],
        startDate: typeof r?.startDate === 'string' ? r.startDate : null,
        endDate: typeof r?.endDate === 'string' ? r.endDate : null,
        priority: num(r?.priority, 0),
      })),
      items: (Array.isArray(p.items) ? [...p.items] : [])
        .sort((a: any, b: any) => num(a?.order, 0) - num(b?.order, 0))
        .filter((i: any) => known.has(i?.contentId))
        .map((i: any) => ({
          id: String(i.id || i.contentId),
          contentId: String(i.contentId),
          durationSeconds: num(i.customDurationSeconds, 0) > 0 ? num(i.customDurationSeconds, 0) : null,
          transition: String(i.transitionEffect || 'FADE'),
          fit: i.framing?.fit === 'CONTAIN' ? 'CONTAIN' : 'COVER',
          zoom: Math.min(3, Math.max(1, num(i.framing?.zoom, 1))),
          positionX: Math.min(100, Math.max(0, num(i.framing?.positionX, 50))),
          positionY: Math.min(100, Math.max(0, num(i.framing?.positionY, 50))),
          rotation: [0, 90, 180, 270].includes(num(i.framing?.rotation, 0)) ? num(i.framing?.rotation, 0) : 0,
        })),
    }));

    const manifest = {
      state: 'ACTIVE',
      pollSeconds: POLL_SECONDS,
      timezone: typeof d.timezone === 'string' && d.timezone ? d.timezone : 'Asia/Kolkata',
      device: {
        id: auth.deviceId,
        name: String(d.name || ''),
        orientation: d.orientation === 'PORTRAIT' ? 'PORTRAIT' : 'LANDSCAPE',
        rotation: [0, 90, 180, 270].includes(num(d.rotation, 0)) ? num(d.rotation, 0) : 0,
        syncCommandId: typeof d.syncCommandId === 'string' ? d.syncCommandId : '',
        // "Come back" watchdog, set per screen in the CMS. null = use the TV's own setting.
        keepOnTop: typeof d.playerKeepOnTop === 'boolean' ? d.playerKeepOnTop : null,
        comeBackSeconds: Number.isFinite(Number(d.playerComeBackSeconds)) && Number(d.playerComeBackSeconds) > 0
          ? Math.min(3600, Math.max(5, Math.round(Number(d.playerComeBackSeconds)))) : null,
        // App updates: on by default; "Install update now" from the CMS changes this id.
        autoUpdate: d.playerAutoUpdate !== false,
        // Remote lock: menus open on the TV only until this time (ms). 0 = locked.
        soundOn: d.playerSoundOn === true,
        volume: Number.isFinite(Number(d.playerVolume)) ? Math.min(100, Math.max(0, Math.round(Number(d.playerVolume)))) : 30,
        remoteUnlockUntil: Number.isFinite(Number(d.playerRemoteUnlockUntil)) ? Math.max(0, Math.round(Number(d.playerRemoteUnlockUntil))) : 0,
        updateCommandId: typeof d.playerUpdateCommandId === 'string' ? d.playerUpdateCommandId : '',
        // "Turn screen on/off" from the CMS: { id, action: 'WAKE' | 'SLEEP' }.
        powerCommandId: typeof d.playerPowerCommand?.id === 'string' ? d.playerPowerCommand.id : '',
        powerAction: d.playerPowerCommand?.action === 'SLEEP' ? 'SLEEP' : d.playerPowerCommand?.action === 'WAKE' ? 'WAKE' : '',
      },
      defaultPlaylistId: defaultId || null,
      assignedPlaylistIds: assigned,
      broadcast,
      playlists,
      contents,
      overlays: { ...overlays, qrUrl },
      zones: zoneList.length > 1 ? zoneList : [],
    };

    const body = JSON.stringify(manifest);
    const etag = `"${createHash('sha256').update(body).digest('hex').slice(0, 32)}"`;
    res.setHeader('ETag', etag);
    if (header(req, 'if-none-match') === etag) {
      res.status(304);
      return res.end();
    }
    return res.status(200).json({ ...manifest, serverTime, version: etag.replace(/"/g, '') });
  } catch (error) {
    console.error('player manifest failed:', error);
    return res.status(503).json({ ok: false, error: 'Manifest temporarily unavailable.' });
  }
}
