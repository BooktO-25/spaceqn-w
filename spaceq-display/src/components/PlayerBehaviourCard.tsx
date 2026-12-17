import React, { useEffect, useState } from 'react';
import { doc, updateDoc, deleteField } from 'firebase/firestore';
import { Download, Power, RotateCcw, ShieldAlert, ShieldCheck, Lock, Unlock } from 'lucide-react';
import { auth, db } from '../lib/firebase';
import { Device } from '../types';

/**
 * Per-screen "come back" control for the native SpaceQ Player: if someone opens another
 * app on the TV, the player returns after the chosen delay. "Use the TV's setting" removes
 * the CMS value, so the TV's own menu decides again. Only shown for native players.
 */
const DELAYS = [5, 10, 30, 60, 300];
const label = (s: number) => (s < 60 ? `${s} seconds` : `${s / 60} minute${s >= 120 ? 's' : ''}`);

/** Instant delivery through Firebase push (wakes the TV app even in standby). Falls back to the poll. */
async function pushNow(deviceId: string, kind: 'power' | 'sync'): Promise<boolean> {
  try {
    const token = await auth.currentUser?.getIdToken();
    if (!token) return false;
    const r = await fetch('/api/player/push', {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: `Bearer ${token}` },
      body: JSON.stringify({ deviceId, kind }),
    });
    const j = await r.json().catch(() => ({}));
    return r.ok && j.pushed === true;
  } catch {
    return false;
  }
}

const SHOW_SCREEN_POWER = false;

export const PlayerBehaviourCard: React.FC<{ device: Device }> = ({ device }) => {
  const [saving, setSaving] = useState(false);
  const [note, setNote] = useState('');
  const managed = typeof device.playerKeepOnTop === 'boolean' || typeof device.playerComeBackSeconds === 'number';
  const keep = device.playerKeepOnTop ?? device.playerStatus?.keepOnTop ?? true;
  const delay = device.playerComeBackSeconds ?? device.playerStatus?.comeBackSeconds ?? 10;
  const soundOn = device.playerSoundOn === true;
  const volume = typeof device.playerVolume === 'number' ? device.playerVolume : 30;
  const [volDraft, setVolDraft] = useState(volume);
  useEffect(() => { setVolDraft(volume); }, [volume]);
  const overlay = device.playerStatus?.overlayAllowed;

  const save = async (patch: Record<string, unknown>, msg: string) => {
    setSaving(true);
    setNote('');
    try {
      await updateDoc(doc(db, 'devices', device.id), patch);
      const pushed = await pushNow(device.id, 'playerPowerCommand' in patch ? 'power' : 'sync');
      setNote(pushed ? `${msg.split(':')[0]}: sent instantly to the TV.` : `${msg} The TV applies it within about a minute.`);
    } catch (e) {
      console.error(e);
      setNote('Could not save. Check your permissions.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="mb-5 rounded-xl border border-slate-200 dark:border-slate-700 p-4">
      <div className="flex items-center justify-between gap-3 mb-3">
        <div className="flex items-center gap-2">
          <RotateCcw className="w-4 h-4 text-indigo-500" />
          <h4 className="font-semibold text-sm text-slate-900 dark:text-white">Player behaviour</h4>
          <span className="text-[11px] text-slate-500">{managed ? 'Set from CMS' : "Using the TV's setting"}</span>
        </div>
        {overlay !== undefined && (
          <span className={`flex items-center gap-1 text-xs ${overlay ? 'text-emerald-600' : 'text-amber-600'}`}>
            {overlay ? <ShieldCheck className="w-3.5 h-3.5" /> : <ShieldAlert className="w-3.5 h-3.5" />}
            {overlay ? 'Can come back by itself' : "'Display over other apps' not allowed on the TV"}
          </span>
        )}
      </div>

      <div className="grid sm:grid-cols-2 gap-3">
        <label className="text-xs font-semibold text-slate-600 dark:text-slate-300">
          Bring the player back if another app opens
          <select
            disabled={saving}
            value={keep ? 'on' : 'off'}
            onChange={e => save({ playerKeepOnTop: e.target.value === 'on' }, e.target.value === 'on' ? 'Come-back turned on.' : 'Come-back turned off.')}
            className="mt-1 w-full rounded-lg border border-slate-300 dark:border-slate-600 bg-transparent p-2 text-sm"
          >
            <option value="on">On</option>
            <option value="off">Off</option>
          </select>
        </label>
        <label className="text-xs font-semibold text-slate-600 dark:text-slate-300">
          Come back after
          <select
            disabled={saving || !keep}
            value={DELAYS.includes(delay) ? delay : 10}
            onChange={e => save({ playerComeBackSeconds: Number(e.target.value) }, `Come-back delay set to ${label(Number(e.target.value))}.`)}
            className="mt-1 w-full rounded-lg border border-slate-300 dark:border-slate-600 bg-transparent p-2 text-sm disabled:opacity-50"
          >
            {DELAYS.map(s => <option key={s} value={s}>{label(s)}</option>)}
          </select>
        </label>
      </div>

      <div className="rounded-lg border border-slate-200 dark:border-slate-700 p-3">
        <div className="flex items-center justify-between gap-3 flex-wrap">
          <div>
            <div className="text-xs font-semibold text-slate-600 dark:text-slate-300">Sound</div>
            <div className="text-[11px] text-slate-500">Muted by default. When on, videos play at the volume below (default 30).</div>
          </div>
          <div className="inline-flex rounded-lg border border-slate-300 dark:border-slate-600 overflow-hidden text-sm">
            <button type="button" disabled={saving} onClick={() => save({ playerSoundOn: false }, 'Sound muted on this screen.')}
              className={`px-3 py-1.5 ${!soundOn ? 'bg-slate-900 text-white dark:bg-white dark:text-slate-900' : ''}`}>Mute</button>
            <button type="button" disabled={saving} onClick={() => save({ playerSoundOn: true, playerVolume: volume }, `Sound on at ${volume}.`)}
              className={`px-3 py-1.5 ${soundOn ? 'bg-slate-900 text-white dark:bg-white dark:text-slate-900' : ''}`}>On</button>
          </div>
        </div>
        <div className={`mt-3 flex items-center gap-3 ${soundOn ? '' : 'opacity-40 pointer-events-none'}`}>
          <span className="text-xs text-slate-500 w-14">Volume</span>
          <input type="range" min={0} max={100} step={5} value={volDraft}
            onChange={e => setVolDraft(Number(e.target.value))}
            onMouseUp={() => volDraft !== volume && save({ playerVolume: volDraft }, `Volume set to ${volDraft}.`)}
            onTouchEnd={() => volDraft !== volume && save({ playerVolume: volDraft }, `Volume set to ${volDraft}.`)}
            onKeyUp={() => volDraft !== volume && save({ playerVolume: volDraft }, `Volume set to ${volDraft}.`)}
            className="flex-1 accent-indigo-600" />
          <span className="text-sm font-semibold w-8 text-right">{volDraft}</span>
          <button type="button" disabled={saving || volume === 30} onClick={() => { setVolDraft(30); save({ playerVolume: 30 }, 'Volume reset to 30.'); }}
            className="text-xs underline text-slate-500 disabled:opacity-40">Reset to 30</button>
        </div>
        <div className="mt-2 text-[11px] text-slate-500">Changes reach the TV within a minute. Staff can still adjust with the TV remote's volume keys.</div>
      </div>

      {/* Screen power controls hidden: TVs are switched on/off by smart plugs, and the CMS only
          manages content. The TV app still supports the commands if this is ever turned back on. */}
      {SHOW_SCREEN_POWER && (
      <div className="mt-4 pt-3 border-t border-slate-200 dark:border-slate-700">
        <div className="flex items-center justify-between gap-3 flex-wrap">
          <div className="flex items-center gap-2">
            <Power className="w-4 h-4 text-indigo-500" />
            <span className="text-sm font-semibold text-slate-900 dark:text-white">Screen power</span>
            <span className="text-[11px] text-slate-500">
              {device.playerStatus?.screenMode === 'black' ? 'Screen is off (black, backlight minimum)'
                : device.playerStatus?.screenMode === 'standby' ? 'Screen is off (TV standby)'
                : device.playerStatus?.screenOn === undefined ? '' : device.playerStatus.screenOn ? 'Screen is on' : 'Screen is off (standby)'}
              {device.playerPowerCommand && (device.playerPowerAck?.id === device.playerPowerCommand.id
                ? ` · last command done (${device.playerPowerCommand.action === 'WAKE' ? 'on' : 'off'})`
                : ` · sending "${device.playerPowerCommand.action === 'WAKE' ? 'turn on' : 'turn off'}"…`)}
            </span>
          </div>
          <div className="flex items-center gap-2">
            <button disabled={saving}
              onClick={() => save({ playerPowerCommand: { id: String(Date.now()), action: 'WAKE', at: new Date().toISOString() } }, 'Turn on sent: the TV wakes within about a minute.')}
              className="rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white text-xs font-semibold px-3 py-1.5">Turn screen on</button>
            <button disabled={saving}
              onClick={() => save({ playerPowerCommand: { id: String(Date.now()), action: 'SLEEP', at: new Date().toISOString() } }, 'Turn off sent: the screen goes off within about a minute.')}
              className="rounded-lg bg-slate-700 hover:bg-slate-600 disabled:opacity-40 text-white text-xs font-semibold px-3 py-1.5">Turn screen off</button>
          </div>
        </div>
        <p className="mt-1 text-[11px] text-slate-500">
          "Turn off" stops content and blacks the screen with the backlight at minimum; if the TV supports it (and "Screen off from CMS" is allowed on the TV), it also goes into real standby.
          Any remote button or "Turn on" brings it back. "Turn on" can't power a TV with no electricity.
        </p>
      </div>
      )}

      <div className="mt-4 pt-3 border-t border-slate-200 dark:border-slate-700">
        {(() => {
          const until = Number(device.playerRemoteUnlockUntil || 0);
          const open = until > Date.now();
          return (
            <>
              <div className="flex items-center justify-between gap-3 flex-wrap">
                <div className="flex items-center gap-2">
                  {open ? <Unlock className="w-4 h-4 text-amber-500" /> : <Lock className="w-4 h-4 text-indigo-500" />}
                  <span className="text-sm font-semibold text-slate-900 dark:text-white">Remote lock</span>
                  <span className="text-[11px] text-slate-500">
                    {open ? `Unlocked until ${new Date(until).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}` : 'Locked: the remote can\'t open any menu'}
                  </span>
                </div>
                <div className="flex items-center gap-2">
                  {open ? (
                    <button disabled={saving}
                      onClick={() => save({ playerRemoteUnlockUntil: 0 }, 'Remote locked again.')}
                      className="rounded-lg bg-slate-700 hover:bg-slate-600 disabled:opacity-40 text-white text-xs font-semibold px-3 py-1.5">Lock now</button>
                  ) : (
                    <button disabled={saving}
                      onClick={() => save({ playerRemoteUnlockUntil: Date.now() + 15 * 60 * 1000 }, 'Remote unlocked for 15 minutes.')}
                      className="rounded-lg bg-amber-600 hover:bg-amber-500 disabled:opacity-50 text-white text-xs font-semibold px-3 py-1.5">Unlock for 15 min</button>
                  )}
                </div>
              </div>
              <p className="mt-1 text-[11px] text-slate-500">
                Locked by default, so no menu pops up at the venue. To unlock at the TV without the CMS, press on the remote:
                Up, Up, Down, Down, Left, Right, Left, Right (within 15 seconds). It locks again by itself after 15 minutes.
              </p>
            </>
          );
        })()}
      </div>

      <div className="mt-4 pt-3 border-t border-slate-200 dark:border-slate-700">
        <div className="flex items-center justify-between gap-3 flex-wrap">
          <div className="flex items-center gap-2">
            <Download className="w-4 h-4 text-indigo-500" />
            <span className="text-sm font-semibold text-slate-900 dark:text-white">App updates</span>
            <span className="text-[11px] text-slate-500">
              v{device.playerStatus?.appVersion || '?'}{device.playerStatus?.updateState ? ` · ${device.playerStatus.updateState}` : ''}
            </span>
          </div>
          <div className="flex items-center gap-2">
            <select
              disabled={saving}
              value={device.playerAutoUpdate === false ? 'off' : 'on'}
              onChange={e => save({ playerAutoUpdate: e.target.value === 'on' }, e.target.value === 'on' ? 'Auto-update turned on.' : 'Auto-update turned off.')}
              className="rounded-lg border border-slate-300 dark:border-slate-600 bg-transparent p-1.5 text-xs"
            >
              <option value="on">Auto-update on</option>
              <option value="off">Auto-update off</option>
            </select>
            <button
              disabled={saving}
              onClick={() => save({ playerUpdateCommandId: String(Date.now()) }, 'Install prompt requested: someone at the TV needs to press Install.')}
              className="rounded-lg bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white text-xs font-semibold px-3 py-1.5"
            >
              Install update now
            </button>
          </div>
        </div>
        {device.playerStatus?.installAllowed === false && (
          <p className="mt-2 text-xs text-amber-600">
            On the TV, allow "Install unknown apps" for SpaceQ Player (MENU key → More) so updates can install.
          </p>
        )}
        <p className="mt-1 text-[11px] text-slate-500">
          New builds download in the background; the TV then shows Android's "Install?" prompt for 3 minutes (again every 6 h until installed).
        </p>
      </div>

      <div className="mt-3 flex items-center justify-between gap-3">
        <p className="text-xs text-slate-500">{note || 'Only affects screens running the SpaceQ Player app.'}</p>
        {managed && (
          <button
            disabled={saving}
            onClick={() => save({ playerKeepOnTop: deleteField(), playerComeBackSeconds: deleteField() }, "Back to the TV's own setting.")}
            className="text-xs font-semibold text-indigo-600 hover:underline disabled:opacity-50 shrink-0"
          >
            Use the TV's setting
          </button>
        )}
      </div>
    </div>
  );
};
