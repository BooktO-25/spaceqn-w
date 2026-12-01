import React, { useMemo, useState } from 'react';
import { X, HardDrive, Wifi, WifiOff, Activity, RefreshCw } from 'lucide-react';
import { Device } from '../types';
import { effectiveStatus, formatLastSeen } from '../lib/deviceStatus';
import { PlayerBehaviourCard } from './PlayerBehaviourCard';

const mb = (b: number) => (b / (1024 * 1024)).toFixed(b >= 10 * 1024 * 1024 ? 0 : 1);
const gb = (b: number) => (b / (1024 * 1024 * 1024)).toFixed(1);
const dayKey = (offset: number) =>
  new Date(Date.now() - offset * 86_400_000).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
const when = (ms?: number) => (ms ? new Date(ms).toLocaleString() : 'never');

type Filter = 'ALL' | 'DOWNLOADED' | 'MISSING' | 'FAILED' | 'OUTDATED' | 'PENDING';
const FILTERS: { id: Filter; label: string }[] = [
  { id: 'ALL', label: 'All media' }, { id: 'DOWNLOADED', label: 'Downloaded' }, { id: 'MISSING', label: 'Missing' },
  { id: 'FAILED', label: 'Failed' }, { id: 'OUTDATED', label: 'Outdated' }, { id: 'PENDING', label: 'Pending sync' },
];
const STATUS_LABEL: Record<string, { text: string; cls: string }> = {
  AVAILABLE: { text: 'Available', cls: 'text-emerald-600' },
  OUTDATED: { text: 'Outdated', cls: 'text-amber-600' },
  DOWNLOADING: { text: 'Downloading', cls: 'text-sky-600' },
  PENDING: { text: 'Pending', cls: 'text-sky-600' },
  MISSING: { text: 'Missing', cls: 'text-rose-600' },
  FAILED: { text: 'Download failed', cls: 'text-rose-600' },
  CORRUPTED: { text: 'Corrupted', cls: 'text-rose-600' },
  EXTRA: { text: 'Not assigned', cls: 'text-slate-400' },
};
const EVENT_LABEL: Record<string, string> = {
  download_started: 'Download started', download_completed: 'Download completed', download_failed: 'Download failed',
  file_deleted: 'File deleted', file_missing: 'File missing', file_corrupted: 'File corrupted', sync_completed: 'Sync completed',
};
const matches = (f: Filter, st: string) =>
  f === 'ALL' ? true :
  f === 'DOWNLOADED' ? st === 'AVAILABLE' || st === 'OUTDATED' :
  f === 'MISSING' ? st === 'MISSING' :
  f === 'FAILED' ? st === 'FAILED' || st === 'CORRUPTED' :
  f === 'OUTDATED' ? st === 'OUTDATED' :
  st === 'PENDING' || st === 'DOWNLOADING';

export const DeviceMediaPanel: React.FC<{ device: Device; onClose: () => void }> = ({ device, onClose }) => {
  const sync = device.mediaSync;
  const [filter, setFilter] = useState<Filter>('ALL');
  const items = useMemo(() => (sync?.items || []).filter(i => i.a), [sync?.items]);
  const shown = items.filter(i => matches(filter, i.st));
  const sum = sync?.summary;
  const assigned = sum?.assigned ?? items.length;
  const downloaded = (sum?.available ?? 0) + (sum?.outdated ?? 0);
  const pct = assigned > 0 ? Math.round(((sum?.available ?? 0) / assigned) * 100) : 100;
  const status = effectiveStatus(device);
  const stale = sync ? Date.now() - new Date(sync.updatedAt).getTime() > 10 * 60_000 : false;
  const rows = useMemo(() => {
    const stats = device.playStats || {};
    const today = dayKey(0);
    const d7 = new Set(Array.from({ length: 7 }, (_, i) => dayKey(i)));
    const d30 = new Set(Array.from({ length: 30 }, (_, i) => dayKey(i)));
    const map = new Map<string, { id: string; title: string; today: number; w: number; m: number; total: number; secs: number }>();
    for (const [day, assets] of Object.entries(stats)) {
      for (const [id, a] of Object.entries(assets || {})) {
        const r = map.get(id) || { id, title: '', today: 0, w: 0, m: 0, total: 0, secs: 0 };
        const p = a?.p || 0;
        if (a?.t) r.title = a.t;
        if (day === today) r.today += p;
        if (d7.has(day)) r.w += p;
        if (d30.has(day)) r.m += p;
        r.total += p;
        r.secs += a?.s || 0;
        map.set(id, r);
      }
    }
    return Array.from(map.values()).sort((a, b) => b.total - a.total);
  }, [device.playStats]);

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4" onClick={onClose}>
      <div className="w-full max-w-4xl max-h-[90vh] overflow-y-auto rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 p-5" onClick={e => e.stopPropagation()}>
        <div className="flex items-start justify-between mb-4">
          <div>
            <h3 className="text-lg font-bold text-slate-900 dark:text-white">{device.name} - media inventory</h3>
            <p className="text-xs text-slate-500">Screen {device.id}{sync?.app ? ` · app v${sync.app}` : ''}</p>
          </div>
          <button onClick={onClose} className="p-2 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800"><X className="w-4 h-4" /></button>
        </div>
        {device.playerType === 'native' && <PlayerBehaviourCard device={device} />}

        <div className="grid grid-cols-2 md:grid-cols-4 gap-3 mb-4 text-sm">
          <div className="rounded-xl border border-slate-200 dark:border-slate-700 p-3">
            <div className="text-xs text-slate-500 flex items-center gap-1">{status === 'ONLINE' ? <Wifi className="w-3.5 h-3.5 text-emerald-500" /> : <WifiOff className="w-3.5 h-3.5 text-rose-500" />} Status</div>
            <div className="font-semibold text-slate-900 dark:text-white">{status === 'ONLINE' ? 'Online' : 'Offline'}</div>
            <div className="text-xs text-slate-500">Heartbeat {formatLastSeen(device.lastSeenAt)}</div>
          </div>
          <div className="rounded-xl border border-slate-200 dark:border-slate-700 p-3">
            <div className="text-xs text-slate-500 flex items-center gap-1"><RefreshCw className="w-3.5 h-3.5" /> Last TV sync</div>
            <div className="font-semibold text-slate-900 dark:text-white text-xs">{sync ? when(sync.lastSyncAt) : 'no report'}</div>
            <div className="text-xs text-slate-500">Network: {sync?.net || 'unknown'}</div>
          </div>
          <div className="rounded-xl border border-slate-200 dark:border-slate-700 p-3">
            <div className="text-xs text-slate-500 flex items-center gap-1"><HardDrive className="w-3.5 h-3.5" /> TV storage</div>
            {sync && sync.deviceTotal > 0 ? (
              <>
                <div className="font-semibold text-slate-900 dark:text-white">{gb(sync.deviceTotal - sync.deviceFree)} / {gb(sync.deviceTotal)} GB used</div>
                <div className="text-xs text-slate-500">{gb(sync.deviceFree)} GB free · our media {mb(sync.usedBytes)} MB of {mb(sync.limitBytes)} MB</div>
              </>
            ) : <div className="text-xs text-slate-500">no report</div>}
          </div>
          <div className="rounded-xl border border-slate-200 dark:border-slate-700 p-3">
            <div className="text-xs text-slate-500 flex items-center gap-1"><Activity className="w-3.5 h-3.5" /> Media sync</div>
            <div className="font-semibold text-slate-900 dark:text-white">{sync ? `${pct}%` : '-'}</div>
            <div className="text-xs text-slate-500">{downloaded} downloaded · {Math.max(0, assigned - downloaded)} not on TV · {(sum?.failed ?? 0) + (sum?.corrupted ?? 0)} failed</div>
          </div>
        </div>

        {!sync ? (
          <p className="text-sm text-slate-500 mb-6">No report yet. This appears once the SpaceQ Kiosk app (v1.5 or newer) is online and playing. Browser players do not store files.</p>
        ) : (
          <>
            <p className={`text-xs mb-3 ${stale ? 'text-amber-600' : 'text-slate-500'}`}>
              Last verified by the TV {new Date(sync.updatedAt).toLocaleString()}{stale ? ' - report is stale, the TV may be offline' : ''}.
            </p>
            <div className="flex flex-wrap gap-2 mb-3">
              {FILTERS.map(f => (
                <button key={f.id} onClick={() => setFilter(f.id)}
                  className={`px-3 py-1 rounded-full text-xs font-semibold border ${filter === f.id ? 'bg-indigo-600 text-white border-indigo-600' : 'border-slate-200 dark:border-slate-700 text-slate-600 dark:text-slate-300'}`}>
                  {f.label} ({items.filter(i => matches(f.id, i.st)).length})
                </button>
              ))}
            </div>
            <div className="overflow-x-auto mb-6">
              <table className="w-full text-sm">
                <thead>
                  <tr className="text-left text-xs text-slate-500 border-b border-slate-200 dark:border-slate-700">
                    <th className="py-1.5">Media</th><th>Type</th><th className="text-right">Size</th><th className="text-center">Expected</th><th className="text-center">Actual</th><th>Status</th><th>Verified</th>
                  </tr>
                </thead>
                <tbody>
                  {shown.map(i => {
                    const lab = STATUS_LABEL[i.st] || STATUS_LABEL.PENDING;
                    const actual = i.st === 'AVAILABLE' || i.st === 'OUTDATED';
                    return (
                      <tr key={i.id} className="border-b border-slate-100 dark:border-slate-800">
                        <td className="py-1.5 truncate max-w-[16rem] text-slate-800 dark:text-slate-100">{i.t || i.id}</td>
                        <td>{i.ty || '-'}</td>
                        <td className="text-right tabular-nums">{i.s ? `${mb(i.s)} MB` : '-'}</td>
                        <td className="text-center">Yes</td>
                        <td className="text-center">{actual ? 'Yes' : 'No'}</td>
                        <td className={`font-semibold ${lab.cls}`}>{lab.text}{i.err ? <span className="block text-[11px] font-normal text-slate-500">{i.err}</span> : null}</td>
                        <td className="text-xs text-slate-500">{i.vt ? new Date(i.vt).toLocaleString() : '-'}</td>
                      </tr>
                    );
                  })}
                  {shown.length === 0 && <tr><td colSpan={7} className="py-3 text-center text-slate-500">Nothing in this filter.</td></tr>}
                </tbody>
              </table>
            </div>
            {device.mediaEvents && device.mediaEvents.length > 0 && (
              <div className="mb-6">
                <h4 className="text-sm font-bold text-slate-700 dark:text-slate-200 mb-2">Recent activity on the TV</h4>
                <ul className="text-xs divide-y divide-slate-100 dark:divide-slate-800 max-h-48 overflow-y-auto">
                  {device.mediaEvents.map((e, n) => (
                    <li key={n} className="py-1 flex gap-2">
                      <span className="text-slate-400 w-36 shrink-0">{new Date(e.at).toLocaleString()}</span>
                      <span className="font-semibold w-36 shrink-0">{EVENT_LABEL[e.ty] || e.ty}</span>
                      <span className="truncate text-slate-600 dark:text-slate-300">{e.t || e.id}{e.m ? ` - ${e.m}` : ''}</span>
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </>
        )}

        <h4 className="text-sm font-bold text-slate-700 dark:text-slate-200 mb-2">Plays per asset</h4>
        {rows.length === 0 ? (
          <p className="text-sm text-slate-500">No plays recorded yet. Counting starts once this TV runs the updated player.</p>
        ) : (
          <table className="w-full text-sm">
            <thead>
              <tr className="text-left text-xs text-slate-500 border-b border-slate-200 dark:border-slate-700">
                <th className="py-1.5">Asset</th><th className="text-right">Today</th><th className="text-right">7 days</th><th className="text-right">30 days</th><th className="text-right">Total</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(r => (
                <tr key={r.id} className="border-b border-slate-100 dark:border-slate-800">
                  <td className="py-1.5 truncate max-w-[16rem] text-slate-800 dark:text-slate-100">{r.title || r.id}</td>
                  <td className="text-right tabular-nums">{r.today}</td>
                  <td className="text-right tabular-nums">{r.w}</td>
                  <td className="text-right tabular-nums">{r.m}</td>
                  <td className="text-right tabular-nums font-semibold">{r.total}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        <p className="text-[11px] text-slate-400 mt-3">A play is counted each time the asset's slot starts on screen (days use India time). It shows what was scheduled to play, not whether the TV panel was switched on.</p>
      </div>
    </div>
  );
};
