import { createHash, createHmac } from 'node:crypto';

/**
 * Cloudflare R2 (S3-compatible) helpers. Uploads go straight from the browser to R2 with a
 * short-lived presigned PUT URL, so files never pass through Vercel and no key reaches the
 * browser. Env: R2_ACCOUNT_ID, R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY, R2_BUCKET,
 * R2_PUBLIC_BASE_URL (the bucket's public URL, e.g. https://pub-xxxx.r2.dev or a custom domain).
 */
export function r2Config() {
  const accountId = process.env.R2_ACCOUNT_ID || '';
  const accessKeyId = process.env.R2_ACCESS_KEY_ID || '';
  const secretAccessKey = process.env.R2_SECRET_ACCESS_KEY || '';
  const bucket = process.env.R2_BUCKET || '';
  const publicBase = (process.env.R2_PUBLIC_BASE_URL || '').replace(/\/+$/, '');
  const ok = !!(accountId && accessKeyId && secretAccessKey && bucket && /^https:\/\//.test(publicBase));
  return { ok, accountId, accessKeyId, secretAccessKey, bucket, publicBase };
}

const enc = (s: string) => encodeURIComponent(s).replace(/[!'()*]/g, c => '%' + c.charCodeAt(0).toString(16).toUpperCase());
const encKey = (k: string) => k.split('/').map(enc).join('/');
const sha256 = (s: string) => createHash('sha256').update(s).digest('hex');
const hmac = (key: Buffer | string, s: string) => createHmac('sha256', key).update(s).digest();

/** AWS Signature V4 query-string presign (generic; tested against AWS's documented example). */
export function sigv4Presign(o: { method: string; host: string; path: string; region: string; accessKeyId: string; secretAccessKey: string; expires: number; now: Date }) {
  const amzDate = o.now.toISOString().replace(/[-:]/g, '').replace(/\.\d{3}/, '');
  const day = amzDate.slice(0, 8);
  const scope = `${day}/${o.region}/s3/aws4_request`;
  const q: Record<string, string> = {
    'X-Amz-Algorithm': 'AWS4-HMAC-SHA256',
    'X-Amz-Credential': `${o.accessKeyId}/${scope}`,
    'X-Amz-Date': amzDate,
    'X-Amz-Expires': String(o.expires),
    'X-Amz-SignedHeaders': 'host',
  };
  const query = Object.keys(q).sort().map(k => `${enc(k)}=${enc(q[k])}`).join('&');
  const canonical = [o.method, o.path, query, `host:${o.host}\n`, 'host', 'UNSIGNED-PAYLOAD'].join('\n');
  const toSign = ['AWS4-HMAC-SHA256', amzDate, scope, sha256(canonical)].join('\n');
  const kDate = hmac('AWS4' + o.secretAccessKey, day);
  const kSigning = hmac(hmac(hmac(kDate, o.region), 's3'), 'aws4_request');
  const sig = createHmac('sha256', kSigning).update(toSign).digest('hex');
  return `https://${o.host}${o.path}?${query}&X-Amz-Signature=${sig}`;
}

/** Presigned URL for one object in the R2 bucket (path style, region "auto"). */
export function presign(method: 'PUT' | 'GET' | 'DELETE', key: string, expiresSeconds = 900, now = new Date()) {
  const c = r2Config();
  return sigv4Presign({
    method, host: `${c.accountId}.r2.cloudflarestorage.com`, path: `/${enc(c.bucket)}/${encKey(key)}`,
    region: 'auto', accessKeyId: c.accessKeyId, secretAccessKey: c.secretAccessKey, expires: expiresSeconds, now,
  });
}

export function publicUrl(key: string) {
  return `${r2Config().publicBase}/${encKey(key)}`;
}
