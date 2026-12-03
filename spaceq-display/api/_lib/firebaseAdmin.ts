import { createSign } from 'node:crypto';

type ServiceAccount = {
  project_id: string;
  client_email: string;
  private_key: string;
};

let cachedToken: { value: string; expiresAt: number } | null = null;

function base64Url(value: string | Buffer): string {
  return Buffer.from(value).toString('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
}

function loadServiceAccount(): ServiceAccount {
  const raw = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!raw) throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON is not configured.');
  let parsed: Record<string, unknown>;
  try { parsed = JSON.parse(raw); }
  catch { throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON.'); }
  if (typeof parsed.project_id !== 'string' || typeof parsed.client_email !== 'string' || typeof parsed.private_key !== 'string') {
    throw new Error('Firebase service-account JSON is missing required fields.');
  }
  if (process.env.FIREBASE_PROJECT_ID && parsed.project_id !== process.env.FIREBASE_PROJECT_ID) {
    throw new Error('Firebase Admin credential project does not match FIREBASE_PROJECT_ID.');
  }
  return parsed as ServiceAccount;
}

async function getAccessToken(account: ServiceAccount): Promise<string> {
  if (cachedToken && cachedToken.expiresAt > Date.now() + 60_000) return cachedToken.value;
  const now = Math.floor(Date.now() / 1000);
  const unsigned = base64Url(JSON.stringify({ alg: 'RS256', typ: 'JWT' })) + '.' + base64Url(JSON.stringify({
    iss: account.client_email, scope: 'https://www.googleapis.com/auth/datastore https://www.googleapis.com/auth/firebase.messaging',
    aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600,
  }));
  const signer = createSign('RSA-SHA256');
  signer.update(unsigned); signer.end();
  const assertion = unsigned + '.' + base64Url(signer.sign(account.private_key));
  const response = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }),
  });
  if (!response.ok) throw new Error('Google OAuth token exchange failed.');
  const token = await response.json() as { access_token?: string; expires_in?: number };
  if (!token.access_token) throw new Error('Google OAuth did not return an access token.');
  cachedToken = { value: token.access_token, expiresAt: Date.now() + (token.expires_in || 3600) * 1000 };
  return token.access_token;
}

async function authenticatedFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const account = loadServiceAccount();
  const token = await getAccessToken(account);
  return fetch(url, { ...init, headers: { authorization: `Bearer ${token}`, ...(init.headers || {}) } });
}

export async function firestoreRequest(path: string, init: RequestInit = {}): Promise<Response> {
  const account = loadServiceAccount();
  const safePath = path.replace(/^\/+/, '');
  return authenticatedFetch(`https://firestore.googleapis.com/v1/projects/${encodeURIComponent(account.project_id)}/databases/(default)/documents/${safePath}`, init);
}

export async function firestoreCommit(writes: unknown[]): Promise<Response> {
  const account = loadServiceAccount();
  return authenticatedFetch(`https://firestore.googleapis.com/v1/projects/${encodeURIComponent(account.project_id)}/databases/(default)/documents:commit`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ writes }),
  });
}

/** Reads several documents in one request. `paths` are relative, e.g. "playlists/abc". */
export async function firestoreBatchGet(paths: string[]): Promise<Response> {
  const account = loadServiceAccount();
  const root = `projects/${account.project_id}/databases/(default)/documents`;
  return authenticatedFetch(`https://firestore.googleapis.com/v1/${root}:batchGet`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ documents: paths.map(p => `${root}/${p.replace(/^\/+/, '')}`) }),
  });
}

/** Simple equality query, e.g. firestoreQueryEq('devices', 'businessId', 'abc'). Returns {id, fields}[] (raw values). */
export async function firestoreQueryEq(collection: string, field: string, value: string, limit = 500): Promise<Array<{ id: string; fields: Record<string, any> }>> {
  const account = loadServiceAccount();
  const root = `projects/${account.project_id}/databases/(default)/documents`;
  const res = await authenticatedFetch(`https://firestore.googleapis.com/v1/${root}:runQuery`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({
      structuredQuery: {
        from: [{ collectionId: collection }],
        where: { fieldFilter: { field: { fieldPath: field }, op: 'EQUAL', value: { stringValue: value } } },
        limit,
      },
    }),
  });
  if (!res.ok) throw new Error(`runQuery ${collection} failed (${res.status}).`);
  const rows = await res.json() as Array<{ document?: { name: string; fields?: Record<string, any> } }>;
  return rows.filter(r => r.document).map(r => ({
    id: r.document!.name.slice(r.document!.name.lastIndexOf('/') + 1),
    fields: r.document!.fields || {},
  }));
}

export function getFirebaseProjectId(): string {
  return loadServiceAccount().project_id;
}

/**
 * Sends a high-priority FCM data message to one TV. High priority is what lets Google Play
 * services wake the app while the TV is in standby (the same channel Google Home uses).
 * Returns 'ok', 'unregistered' (token is dead: app uninstalled / data cleared) or an error text.
 */
export async function fcmSend(token: string, data: Record<string, string>, ttlSeconds = 600): Promise<'ok' | 'unregistered' | string> {
  const account = loadServiceAccount();
  const res = await authenticatedFetch(`https://fcm.googleapis.com/v1/projects/${encodeURIComponent(account.project_id)}/messages:send`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ message: { token, data, android: { priority: 'HIGH', ttl: `${ttlSeconds}s` } } }),
  });
  if (res.ok) return 'ok';
  const body = await res.json().catch(() => ({})) as any;
  const code = String(body?.error?.details?.find?.((d: any) => d?.errorCode)?.errorCode || body?.error?.status || res.status);
  if (code === 'UNREGISTERED' || (res.status === 404)) return 'unregistered';
  return `FCM ${res.status} ${code}: ${String(body?.error?.message || '').slice(0, 160)}`;
}
