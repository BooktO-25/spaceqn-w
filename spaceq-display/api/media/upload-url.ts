import { randomUUID } from 'node:crypto';
import { authenticateUser } from '../_lib/userAuth.js';
import { presign, publicUrl, r2Config } from '../_lib/r2.js';
import type { RequestLike, ResponseLike } from '../_lib/playerAuth.js';

const MAX_BYTES = 1024 * 1024 * 1024; // 1 GB per file
const ALLOWED = /^(image|video|audio)\/[a-z0-9.+-]+$|^application\/pdf$/i;

/**
 * POST /api/media/upload-url  { fileName, contentType, size }   (signed-in CMS user)
 * Returns a 15-minute presigned PUT URL to Cloudflare R2 and the file's public URL.
 */
export default async function handler(req: RequestLike, res: ResponseLike) {
  res.setHeader('Cache-Control', 'no-store');
  if (req.method !== 'POST') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  const cfg = r2Config();
  if (!cfg.ok) return res.status(503).json({ ok: false, error: 'File storage (Cloudflare R2) is not configured yet.' });
  try {
    const h = req.headers?.authorization;
    const user = await authenticateUser((Array.isArray(h) ? h[0] : h) || '');
    if (!user) return res.status(401).json({ ok: false, error: 'Sign in again.' });
    const b = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, any>;
    const type = String(b.contentType || '');
    const size = Number(b.size || 0);
    if (!ALLOWED.test(type)) return res.status(400).json({ ok: false, error: 'Only images, videos, audio or PDF can be uploaded.' });
    if (!(size > 0) || size > MAX_BYTES) return res.status(400).json({ ok: false, error: 'Files must be under 1 GB.' });
    const base = String(b.fileName || 'file').split(/[\\/]/).pop()!.normalize('NFKD').replace(/[^\w.-]+/g, '-').replace(/-+/g, '-').slice(-80) || 'file';
    const owner = (user.businessId || (user.role === 'SUPER_ADMIN' ? 'admin' : 'shared')).replace(/[^\w-]/g, '');
    const d = new Date();
    const key = `${owner}/${d.getUTCFullYear()}/${String(d.getUTCMonth() + 1).padStart(2, '0')}/${randomUUID().slice(0, 12)}-${base}`;
    return res.status(200).json({ ok: true, uploadUrl: presign('PUT', key, 900), url: publicUrl(key), key });
  } catch (e) {
    console.error('upload-url failed', e);
    return res.status(500).json({ ok: false, error: 'Could not start the upload.' });
  }
}
