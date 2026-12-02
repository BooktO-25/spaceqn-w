/**
 * GET /apk  (rewritten to /api/apk): short link that always downloads the newest
 * SpaceQ Player APK. Production builds on the production site, UAT builds elsewhere.
 * ?env=uat or ?env=prod overrides.
 */

interface RequestLike { query?: Record<string, string | string[] | undefined> }
interface ResponseLike { status(code: number): ResponseLike; json(body: unknown): void; setHeader(n: string, v: string): void; end(): void }

const REPO = process.env.PLAYER_RELEASES_REPO || 'BooktO-25/spaceqn-w';
const cache: Record<string, { at: number; url: string }> = {};

export default async function handler(req: RequestLike, res: ResponseLike) {
  const q = req.query?.env;
  const asked = String(Array.isArray(q) ? q[0] : q || '');
  const channel = asked === 'uat' || asked === 'prod' ? asked : process.env.VERCEL_ENV === 'production' ? 'prod' : 'uat';
  try {
    const hit = cache[channel];
    let url = hit && Date.now() - hit.at < 5 * 60_000 ? hit.url : '';
    if (!url) {
      const headers: Record<string, string> = { 'user-agent': 'spaceq-apk-link', accept: 'application/vnd.github+json' };
      if (process.env.GITHUB_TOKEN) headers.authorization = `Bearer ${process.env.GITHUB_TOKEN}`;
      const r = await fetch(`https://api.github.com/repos/${REPO}/releases?per_page=30`, { headers });
      if (!r.ok) throw new Error(`GitHub ${r.status}`);
      const prefix = `player-${channel}-v`;
      const releases = (await r.json() as Array<{ tag_name: string; draft: boolean; assets: Array<{ name: string; browser_download_url: string }> }>)
        .filter(x => !x.draft && x.tag_name.startsWith(prefix))
        .sort((a, b) => Number(b.tag_name.slice(prefix.length)) - Number(a.tag_name.slice(prefix.length)));
      url = releases[0]?.assets.find(a => a.name.endsWith('.apk'))?.browser_download_url || '';
      if (!url) return res.status(404).json({ ok: false, error: `No ${channel} build published yet.` });
      cache[channel] = { at: Date.now(), url };
    }
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Location', url);
    res.status(302);
    return res.end();
  } catch (error) {
    console.error('apk link failed:', error);
    return res.status(503).json({ ok: false, error: 'Download link temporarily unavailable. Try again in a minute.' });
  }
}
