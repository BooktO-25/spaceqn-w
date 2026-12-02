// Shared by the CMS Metrics screen and the public client report (api/report/client),
// so both always show the same numbers. No imports: safe for the browser and the server.
//
// Sources:
//  - devices.playStats.{day}.{contentId} = {t, p, s}  (day = India date, p = plays, s = seconds)
//    Written by the SpaceQ Player app ("verified": counted after the item was on screen)
//    and by the web /tv player ("reported": counted when the slot started).
//  - device playlist assignments → which screens are scheduled to run a creative now.

export interface MetricsDevice {
  id: string;
  name?: string;
  locationId?: string;
  playerType?: string;
  status?: string;
  lastSeenAt?: string;
  assignedPlaylistIds?: string[];
  activePlaylistId?: string;
  layoutMode?: string;
  zones?: Array<{ assignedPlaylistIds?: string[]; defaultPlaylistId?: string }>;
  broadcastOverride?: { playlistId?: string; expiresAt?: string | null } | null;
  playStats?: Record<string, Record<string, { t?: string; p?: number; s?: number }>>;
}

export interface MetricsPlaylist { id: string; items?: Array<{ contentId?: string }> }

export interface Counts { today: number; d7: number; d30: number; d60: number }
export interface ScreenRow {
  id: string; name: string; locationId: string; native: boolean; online: boolean; running: boolean;
  plays: Counts; airtimeSec: Counts; lastDay: string;
}
export interface CreativeMetrics {
  screensRunning: number;
  screensOnline: number;
  verified: Counts;
  reported: Counts;
  airtimeSec: Counts;
  lastPlayedDay: string;
  daily: Array<{ day: string; verified: number; reported: number }>; // last 30 days, oldest first
  screens: ScreenRow[];
}

const zero = (): Counts => ({ today: 0, d7: 0, d30: 0, d60: 0 });

/** India calendar day, `offset` days ago. */
export function indiaDay(offset = 0, now = Date.now()): string {
  return new Date(now - offset * 86_400_000).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
}

/** Playlists a device is scheduled to play from (any zone, plus a live broadcast). */
export function devicePlaylistIds(d: MetricsDevice, now = Date.now()): string[] {
  const ids = new Set<string>();
  (d.assignedPlaylistIds || []).forEach(id => id && ids.add(id));
  if (d.activePlaylistId) ids.add(d.activePlaylistId);
  if (d.layoutMode && d.layoutMode !== 'SINGLE') {
    (d.zones || []).forEach(z => {
      (z?.assignedPlaylistIds || []).forEach(id => id && ids.add(id));
      if (z?.defaultPlaylistId) ids.add(z.defaultPlaylistId);
    });
  }
  const b = d.broadcastOverride;
  if (b?.playlistId && (!b.expiresAt || Date.parse(b.expiresAt) > now)) ids.add(b.playlistId);
  return [...ids];
}

export function isOnline(d: MetricsDevice, now = Date.now()): boolean {
  const seen = d.lastSeenAt ? Date.parse(d.lastSeenAt) : NaN;
  return Number.isFinite(seen) && now - seen < 5 * 60_000 && d.status !== 'PAIRING';
}

export function computeCreativeMetrics(
  contentIds: string[],
  devices: MetricsDevice[],
  playlists: MetricsPlaylist[],
  now = Date.now(),
): Record<string, CreativeMetrics> {
  const days = { today: indiaDay(0, now), d7: indiaDay(6, now), d30: indiaDay(29, now), d60: indiaDay(59, now) };
  const last30 = Array.from({ length: 30 }, (_, i) => indiaDay(29 - i, now));
  const inPlaylist = new Map<string, Set<string>>(); // playlistId -> contentIds
  for (const p of playlists) inPlaylist.set(p.id, new Set((p.items || []).map(i => i?.contentId || '').filter(Boolean)));

  const out: Record<string, CreativeMetrics> = {};
  for (const cid of contentIds) {
    out[cid] = {
      screensRunning: 0, screensOnline: 0, verified: zero(), reported: zero(), airtimeSec: zero(),
      lastPlayedDay: '', daily: last30.map(day => ({ day, verified: 0, reported: 0 })), screens: [],
    };
  }
  const dailyIndex = new Map(last30.map((d, i) => [d, i]));

  for (const d of devices) {
    const native = d.playerType === 'native';
    const online = isOnline(d, now);
    const pls = devicePlaylistIds(d, now);
    for (const cid of contentIds) {
      const m = out[cid];
      const running = pls.some(pid => inPlaylist.get(pid)?.has(cid));
      const plays = zero(), air = zero();
      let lastDay = '';
      for (const [day, perContent] of Object.entries(d.playStats || {})) {
        const v = perContent?.[cid];
        if (!v || day < days.d60) continue;
        const p = Number(v.p) || 0, s = Number(v.s) || 0;
        if (p <= 0 && s <= 0) continue;
        if (day > lastDay) lastDay = day;
        plays.d60 += p; air.d60 += s;
        if (day >= days.d30) { plays.d30 += p; air.d30 += s; }
        if (day >= days.d7) { plays.d7 += p; air.d7 += s; }
        if (day === days.today) { plays.today += p; air.today += s; }
        const i = dailyIndex.get(day);
        if (i !== undefined) m.daily[i][native ? 'verified' : 'reported'] += p;
      }
      if (!running && plays.d60 === 0) continue; // screen never involved with this creative
      const bucket = native ? m.verified : m.reported;
      (Object.keys(plays) as (keyof Counts)[]).forEach(k => { bucket[k] += plays[k]; m.airtimeSec[k] += air[k]; });
      if (lastDay > m.lastPlayedDay) m.lastPlayedDay = lastDay;
      if (running) { m.screensRunning++; if (online) m.screensOnline++; }
      m.screens.push({ id: d.id, name: d.name || d.id, locationId: d.locationId || '', native, online, running, plays, airtimeSec: air, lastDay });
    }
  }
  for (const m of Object.values(out)) m.screens.sort((a, b) => Number(b.running) - Number(a.running) || b.plays.d30 - a.plays.d30);
  return out;
}

export function formatAirtime(sec: number): string {
  if (sec < 60) return `${sec}s`;
  const h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60);
  return h > 0 ? `${h}h ${m}m` : `${m}m`;
}
