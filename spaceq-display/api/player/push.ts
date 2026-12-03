import { fcmSend, firestoreRequest } from '../_lib/firebaseAdmin.js';
import { decodeFields, sv } from '../_lib/firestoreValues.js';
import { authenticateUser } from '../_lib/userAuth.js';
import { DEVICE_ID_RE, RequestLike, ResponseLike } from '../_lib/playerAuth.js';

/**
 * POST /api/player/push  { deviceId, kind: 'power' | 'sync' }   (signed-in CMS user)
 * Called by the CMS right after it saves a command on the device. Sends a high-priority push
 * through Firebase Cloud Messaging so the TV acts within seconds, even from standby, instead
 * of waiting for its next poll. The command itself stays in Firestore, so if the push can't
 * be delivered the TV still picks it up on its next check-in.
 */
export default async function handler(req: RequestLike, res: ResponseLike) {
  if (req.method !== 'POST') return res.status(405).json({ ok: false, error: 'Method not allowed.' });
  res.setHeader('Cache-Control', 'no-store');
  try {
    const h = req.headers?.authorization;
    const user = await authenticateUser((Array.isArray(h) ? h[0] : h) || '');
    if (!user) return res.status(401).json({ ok: false, error: 'Sign in again.' });

    const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, any>;
    const deviceId = String(body.deviceId || '');
    const kind = body.kind === 'sync' ? 'sync' : 'power';
    if (!DEVICE_ID_RE.test(deviceId)) return res.status(400).json({ ok: false, error: 'Bad device id.' });

    const dr = await firestoreRequest(`devices/${deviceId}`);
    if (dr.status === 404) return res.status(404).json({ ok: false, error: 'Device not found.' });
    if (!dr.ok) throw new Error(`device read ${dr.status}`);
    const d = decodeFields(((await dr.json()) as any).fields);
    if (user.role !== 'SUPER_ADMIN' && (!user.businessId || user.businessId !== d.businessId)) {
      return res.status(403).json({ ok: false, error: 'Not your screen.' });
    }
    const token = typeof d.playerFcmToken === 'string' ? d.playerFcmToken : '';
    if (!token) return res.status(200).json({ ok: true, pushed: false, reason: 'no-token' });

    const data: Record<string, string> = { t: kind };
    if (kind === 'power') {
      const cmd = d.playerPowerCommand || {};
      if (typeof cmd.id !== 'string' || !['WAKE', 'SLEEP'].includes(cmd.action)) {
        return res.status(400).json({ ok: false, error: 'No power command saved.' });
      }
      data.id = cmd.id;
      data.a = cmd.action;
    }
    const r = await fcmSend(token, data, kind === 'power' ? 900 : 3600);
    if (r === 'unregistered') {
      // Stale token: clear it; the TV sends a fresh one on its next report.
      await firestoreRequest(`devices/${deviceId}?updateMask.fieldPaths=playerFcmToken`, {
        method: 'PATCH', headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ fields: { playerFcmToken: sv('') } }),
      });
      return res.status(200).json({ ok: true, pushed: false, reason: 'token-expired' });
    }
    if (r !== 'ok') { console.error('push', deviceId, r); return res.status(200).json({ ok: true, pushed: false, reason: r }); }
    return res.status(200).json({ ok: true, pushed: true });
  } catch (e) {
    console.error('push failed', e);
    return res.status(500).json({ ok: false, error: 'Push failed.' });
  }
}
