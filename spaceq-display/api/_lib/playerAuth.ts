import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { firestoreRequest } from './firebaseAdmin.js';
import { decodeFields } from './firestoreValues.js';

// Shared plumbing for the native SpaceQ Player endpoints (api/player/*).

export interface RequestLike {
  method?: string;
  headers?: Record<string, string | string[] | undefined>;
  body?: unknown;
}
export interface ResponseLike {
  status(code: number): ResponseLike;
  json(body: unknown): void;
  setHeader(name: string, value: string): void;
  end(): void;
}

export const DEVICE_ID_RE = /^\d{6}$/;
const TOKEN_RE = /^[a-f0-9]{64}$/;

export function header(req: RequestLike, name: string): string {
  const v = req.headers?.[name.toLowerCase()];
  return (Array.isArray(v) ? v[0] : v) || '';
}

export function newToken(): string {
  return randomBytes(32).toString('hex');
}

export function hashToken(token: string): string {
  return createHash('sha256').update(token, 'utf8').digest('hex');
}

export type PlayerAuth =
  | { kind: 'ok'; deviceId: string; device: Record<string, any> }
  | { kind: 'malformed' }
  | { kind: 'removed' }   // device doc is gone: deleted in the CMS
  | { kind: 'invalid' };  // doc exists but this token doesn't match it

/**
 * Identifies a player from `X-Device-Id` + `Authorization: Bearer <token>`.
 * Throws only on infrastructure failure, so callers can answer 503 and the TV
 * keeps its credential. `removed`/`invalid` are definitive answers.
 */
export async function authenticatePlayer(req: RequestLike): Promise<PlayerAuth> {
  const deviceId = header(req, 'x-device-id');
  const auth = header(req, 'authorization');
  const token = auth.startsWith('Bearer ') ? auth.slice(7).trim() : '';
  if (!DEVICE_ID_RE.test(deviceId) || !TOKEN_RE.test(token)) return { kind: 'malformed' };

  const res = await firestoreRequest(`devices/${deviceId}`);
  if (res.status === 404) return { kind: 'removed' };
  if (!res.ok) throw new Error(`Device lookup failed (${res.status}).`);
  const doc = await res.json() as { fields?: Record<string, any> };
  const device = decodeFields(doc.fields);

  const stored = typeof device.deviceTokenHash === 'string' ? device.deviceTokenHash : '';
  if (!TOKEN_RE.test(stored)) return { kind: 'invalid' };
  const a = Buffer.from(stored, 'hex');
  const b = Buffer.from(hashToken(token), 'hex');
  if (a.length !== b.length || !timingSafeEqual(a, b)) return { kind: 'invalid' };
  return { kind: 'ok', deviceId, device };
}

/** Sends the definitive "this TV must re-pair" answers in one consistent shape. */
export function rejectAuth(res: ResponseLike, auth: Exclude<PlayerAuth, { kind: 'ok' }>) {
  if (auth.kind === 'removed') return res.status(410).json({ ok: false, error: 'DEVICE_REMOVED' });
  if (auth.kind === 'invalid') return res.status(401).json({ ok: false, error: 'INVALID_TOKEN' });
  return res.status(400).json({ ok: false, error: 'MALFORMED_CREDENTIAL' });
}
