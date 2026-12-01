import { authenticatePlayer, rejectAuth, RequestLike, ResponseLike } from '../_lib/playerAuth.js';

/**
 * GET /api/player/update
 * Tells a SpaceQ Player whether a newer build exists. Builds are GitHub Releases made by
 * .github/workflows/build-player-apk.yml: "player-prod-vN" from main, "player-uat-vN" from
 * uat, each with a latest.json {versionCode, versionName, sha256, size, url}.
 * The TV installs only a higher versionCode whose SHA-256 matches; Android itself also
 * refuses any APK not signed with the same key.
 */

const REPO = process.env.PLAYER_RELEASES_REPO || 'BooktO-25/spaceqn-w';
const CACHE_MS = 10 * 60_000;

type Latest = { versionCode: number; versionName: string; sha256: string; size: number; url: string };
const cache: Record<string, { at: number; value: Latest | null }> = {};

async function latestFor(channel: 'prod' | 'uat'): Promise<Latest | null> {
  const hit = cache[channel];
  if (hit && Date.now() - hit.at < CACHE_MS) return hit.value;
  const headers: Record<string, string> = { 'user-agent': 'spaceq-player-update', accept: 'application/vnd.github+json' };
  if (process.env.GITHUB_TOKEN) headers.authorization = `Bearer ${process.env.GITHUB_TOKEN}`;

  const res = await fetch(`https://api.github.com/repos/${REPO}/releases?per_page=30`, { headers });
  if (!res.ok) throw new Error(`GitHub releases ${res.status}`);
  const releases = await res.json() as Array<{ tag_name: string; draft: boolean; assets: Array<{ name: string; browser_download_url: string }> }>;
  const prefix = `player-${channel}-v`;
  const best = releases
    .filter(r => !r.draft && r.tag_name.startsWith(prefix) && r.assets.some(a => a.name === 'latest.json'))
    .sort((a, b) => Number(b.tag_name.slice(prefix.length)) - Number(a.tag_name.slice(prefix.length)))[0];

  let value: Latest | null = null;
  if (best) {
    const asset = best.assets.find(a => a.name === 'latest.json')!;
    const meta = await fetch(asset.browser_download_url, { headers: { 'user-agent': 'spaceq-player-update' } });
    if (!meta.ok) throw new Error(`latest.json ${meta.status}`);
    const j = await meta.json() as Partial<Latest>;
    if (Number.isFinite(Number(j.versionCode)) && /^[a-f0-9]{64}$/.test(String(j.sha256)) && String(j.url).startsWith('https://github.com/')) {
      value = {
        versionCode: Number(j.versionCode), versionName: String(j.versionName || ''),
        sha256: String(j.sha256), size: Number(j.size) || 0, url: String(j.url),
      };
    }
  }
  cache[channel] = { at: Date.now(), value };
  return value;
}

export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'GET') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  res.setHeader('Cache-Control', 'no-store');
  try {
    const auth = await authenticatePlayer(req);
    if (auth.kind !== 'ok') return rejectAuth(res, auth);
    const channel = process.env.VERCEL_ENV === 'production' ? 'prod' : 'uat';
    const latest = await latestFor(channel);
    const autoUpdate = auth.device.playerAutoUpdate !== false;
    return res.status(200).json({ ok: true, channel, autoUpdate, latest });
  } catch (error) {
    console.error('player update check failed:', error);
    return res.status(503).json({ ok: false, error: 'Update check temporarily unavailable.' });
  }
}
