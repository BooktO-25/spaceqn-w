import { createVerify } from 'node:crypto';
import { firestoreRequest, getFirebaseProjectId } from './firebaseAdmin.js';
import { decodeFields } from './firestoreValues.js';

// Verifies a signed-in CMS user's Firebase ID token (Authorization: Bearer <idToken>).

const CERTS_URL = 'https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com';
let certs: { at: number; maxAgeMs: number; keys: Record<string, string> } | null = null;

async function googleCerts(): Promise<Record<string, string>> {
  if (certs && Date.now() - certs.at < certs.maxAgeMs) return certs.keys;
  const res = await fetch(CERTS_URL);
  if (!res.ok) throw new Error(`Google certs ${res.status}`);
  const maxAge = Number(/max-age=(\d+)/.exec(res.headers.get('cache-control') || '')?.[1] || 3600);
  certs = { at: Date.now(), maxAgeMs: maxAge * 1000, keys: await res.json() as Record<string, string> };
  return certs.keys;
}

const b64json = (s: string) => JSON.parse(Buffer.from(s.replace(/-/g, '+').replace(/_/g, '/'), 'base64').toString('utf8'));

export type CmsUser = { uid: string; email: string; role: string; businessId: string };

/** Returns the user, or null if the token is missing/invalid/expired. Throws only on infrastructure errors. */
export async function authenticateUser(authorization: string): Promise<CmsUser | null> {
  const token = authorization.startsWith('Bearer ') ? authorization.slice(7).trim() : '';
  const parts = token.split('.');
  if (parts.length !== 3) return null;
  let header: any, payload: any;
  try { header = b64json(parts[0]); payload = b64json(parts[1]); } catch { return null; }
  if (header.alg !== 'RS256' || typeof header.kid !== 'string') return null;

  const projectId = getFirebaseProjectId();
  const now = Math.floor(Date.now() / 1000);
  if (payload.aud !== projectId || payload.iss !== `https://securetoken.google.com/${projectId}`) return null;
  if (typeof payload.exp !== 'number' || payload.exp < now || typeof payload.sub !== 'string' || !payload.sub) return null;

  const cert = (await googleCerts())[header.kid];
  if (!cert) return null;
  const ok = createVerify('RSA-SHA256').update(`${parts[0]}.${parts[1]}`).verify(cert, Buffer.from(parts[2].replace(/-/g, '+').replace(/_/g, '/'), 'base64'));
  if (!ok) return null;

  const res = await firestoreRequest(`users/${encodeURIComponent(payload.sub)}`);
  const user = res.ok ? decodeFields(((await res.json()) as any).fields) : {};
  return { uid: payload.sub, email: String(payload.email || ''), role: String(user.role || ''), businessId: String(user.businessId || '') };
}
