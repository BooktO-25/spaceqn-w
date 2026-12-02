import { authenticateUser } from '../_lib/userAuth.js';

/**
 * GET /api/cloudinary/usage  (signed-in Super Admin / Business Owner only)
 * Cloudinary account usage and plan limits, straight from Cloudinary's Admin API.
 * Needs CLOUDINARY_API_KEY and CLOUDINARY_API_SECRET in Vercel (never sent to browsers);
 * CLOUDINARY_CLOUD_NAME defaults to the cloud in cloudinary-config.json.
 */

interface RequestLike { method?: string; headers?: Record<string, string | string[] | undefined> }
interface ResponseLike { status(code: number): ResponseLike; json(body: unknown): void; setHeader(n: string, v: string): void }

const ALLOWED_ROLES = new Set(['SUPER_ADMIN', 'BUSINESS_OWNER']);

export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'GET') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  res.setHeader('Cache-Control', 'no-store');
  try {
    const h = req.headers?.authorization;
    const user = await authenticateUser((Array.isArray(h) ? h[0] : h) || '');
    if (!user) return res.status(401).json({ ok: false, error: 'Sign in again.' });
    if (!ALLOWED_ROLES.has(user.role)) return res.status(403).json({ ok: false, error: 'Only owners and Super Admins can see Cloudinary usage.' });

    const key = process.env.CLOUDINARY_API_KEY;
    const secret = process.env.CLOUDINARY_API_SECRET;
    const cloud = process.env.CLOUDINARY_CLOUD_NAME || 'ca3kydaj';
    if (!key || !secret) {
      return res.status(200).json({ ok: false, configured: false, error: 'Add CLOUDINARY_API_KEY and CLOUDINARY_API_SECRET in Vercel to see usage.' });
    }

    const cr = await fetch(`https://api.cloudinary.com/v1_1/${encodeURIComponent(cloud)}/usage`, {
      headers: { authorization: 'Basic ' + Buffer.from(`${key}:${secret}`).toString('base64') },
    });
    const body = await cr.json().catch(() => ({})) as Record<string, any>;
    if (!cr.ok) {
      return res.status(200).json({ ok: false, configured: true, error: `Cloudinary answered ${cr.status}: ${body?.error?.message || 'check the API key/secret'}` });
    }
    const pick = (o: any) => (o && typeof o === 'object' ? o : {});
    return res.status(200).json({
      ok: true,
      configured: true,
      cloud,
      plan: String(body.plan || ''),
      lastUpdated: String(body.last_updated || ''),
      credits: pick(body.credits),
      bandwidth: pick(body.bandwidth),
      storage: pick(body.storage),
      transformations: pick(body.transformations),
      requests: Number(body.requests) || 0,
      resources: Number(body.resources) || 0,
      derivedResources: Number(body.derived_resources) || 0,
      mediaLimits: pick(body.media_limits),
    });
  } catch (error) {
    console.error('cloudinary usage failed:', error);
    return res.status(503).json({ ok: false, error: 'Usage temporarily unavailable.' });
  }
}
