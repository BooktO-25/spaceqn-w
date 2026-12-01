import { firestoreCommit, getFirebaseProjectId } from '../_lib/firebaseAdmin.js';
import { av, iv, sv } from '../_lib/firestoreValues.js';
import { header, hashToken, newToken, RequestLike, ResponseLike } from '../_lib/playerAuth.js';

/**
 * POST /api/player/register
 * A new (or reset) SpaceQ Player asks for an identity. The server picks a free
 * 6-digit code, stores only the SHA-256 of a fresh secret token, and returns the
 * token once. The device doc looks exactly like one made by the web kiosk, so the
 * existing CMS "Pair New Display" flow claims it unchanged.
 *
 * Optional hardening: set PLAYER_REGISTRATION_KEY in Vercel and build the APK
 * with the same value; requests without it are refused.
 */
export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'POST') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  const requiredKey = process.env.PLAYER_REGISTRATION_KEY;
  if (requiredKey && header(req, 'x-player-key') !== requiredKey) {
    return res.status(403).json({ ok: false, error: 'REGISTRATION_REFUSED' });
  }

  const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, unknown>;
  const str = (v: unknown, max: number) => (typeof v === 'string' ? v.slice(0, max) : '');
  const w = Number(body.screenWidth) || 0;
  const h = Number(body.screenHeight) || 0;
  const appVersion = str(body.appVersion, 32) || 'player';
  const model = str(body.model, 80);

  try {
    const root = `projects/${getFirebaseProjectId()}/databases/(default)/documents`;
    for (let attempt = 0; attempt < 6; attempt++) {
      const code = String(Math.floor(100000 + Math.random() * 900000));
      const token = newToken();
      const now = new Date().toISOString();
      const commit = await firestoreCommit([{
        update: {
          name: `${root}/devices/${code}`,
          fields: {
            id: sv(code),
            pairingCode: sv(code),
            deviceTokenHash: sv(hashToken(token)),
            name: sv('Unpaired Display'),
            businessId: sv(''),
            locationId: sv(''),
            status: sv('PAIRING'),
            orientation: sv(h > w ? 'PORTRAIT' : 'LANDSCAPE'),
            ipAddress: sv(''),
            appVersion: sv(appVersion),
            playerType: sv('native'),
            hardwareModel: sv(model),
            lastSeenAt: sv(now),
            registeredAt: sv(now),
            storageCachedMb: iv(0),
            tags: av([]),
          },
        },
        currentDocument: { exists: false }, // never overwrite an existing display
      }]);
      if (commit.ok) {
        return res.status(200).json({ ok: true, deviceId: code, pairingCode: code, token });
      }
      // 409 / FAILED_PRECONDITION: that code is taken, try another one.
      if (commit.status !== 409 && commit.status !== 400) {
        console.error('player register commit failed:', commit.status, await commit.text());
        break;
      }
    }
    return res.status(503).json({ ok: false, error: 'Could not allocate a pairing code. Retry shortly.' });
  } catch (error) {
    console.error('player register failed:', error);
    return res.status(503).json({ ok: false, error: 'Registration temporarily unavailable.' });
  }
}
