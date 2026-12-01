import React, { useMemo } from 'react';
import { X, HardDrive, CheckCircle2, AlertTriangle } from 'lucide-react';
import { Device } from '../types';

const mb = (b: number) => (b / (1024 * 1024)).toFixed(b >= 10 * 1024 * 1024 ? 0 : 1);
const dayKey = (offset: number) =>
  new Date(Date.now() - offset * 86_400_000).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });

export const DeviceMediaPanel: React.FC<{ device: Device; onClose: () => void }> = ({ device, onClose }) => {
  const sync = device.mediaSync;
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

  const pct = sync && sync.limitBytes ? Math.min(100, Math.round((sync.usedBytes / sync.limitBytes) * 100)) : 0;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4" onClick={onClose}>
      <div className="w-full max-w-3xl max-h-[88vh] overflow-y-auto rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 p-5" onClick={e => e.stopPropagation()}>
        <div className="flex items-start justify-between mb-4">
          <div>
            <h3 className="text-lg font-bold text-slate-900 dark:text-white">{device.name} - media &amp; plays</h3>
            <p className="text-xs text-slate-500">Screen {device.id}</p>
          </div>
          <button onClick={onClose} className="p-2 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800"><X className="w-4 h-4" /></button>
        </div>

        <h4 className="text-sm font-bold text-slate-700 dark:text-slate-200 mb-2 flex items-center gap-2"><HardDrive className="w-4 h-4" /> Stored on this TV</h4>
        {!sync ? (
          <p className="text-sm text-slate-500 mb-6">No report yet. This appears once the SpaceQ Kiosk app (v1.4 or newer) is online and playing. Browser players do not store files.</p>
        ) : (
          <div className="mb-6">
            <div className="flex flex-wrap gap-4 text-sm mb-2">
              <span className="font-semibold text-slate-800 dark:text-slate-100">{sync.cached} of {sync.assigned} assigned files downloaded</span>
              <span className="text-slate-500">{mb(sync.usedBytes)} MB of {mb(sync.limitBytes)} MB used</span>
              <span className="text-slate-400 text-xs self-center">Updated {new Date(sync.updatedAt).toLocaleString()}</span>
            </div>
            <div className="h-2 rounded-full bg-slate-200 dark:bg-slate-700 overflow-hidden mb-3">
              <div className="h-full bg-indigo-500" style={{ width: `${pct}%` }} />
            </div>
            {sync.missing && sync.missing.length > 0 && (
              <div className="rounded-xl border border-amber-300 bg-amber-50 dark:bg-amber-950/30 p-3 mb-3 text-sm">
                <div className="font-semibold flex items-center gap-1 text-amber-700 dark:text-amber-300"><AlertTriangle className="w-4 h-4" /> Not downloaded yet ({sync.missing.length})</div>
                <ul className="mt-1 text-amber-800 dark:text-amber-200 list-disc pl-5">
                  {sync.missing.map(m => <li key={m.id}>{m.t || m.id}</li>)}
                </ul>
                <p className="text-xs mt-1 text-amber-700/80">It keeps trying every 15 minutes while the TV is online.</p>
              </div>
            )}
            <ul className="text-sm divide-y divide-slate-100 dark:divide-slate-800">
              {(sync.files || []).map(f => (
                <li key={f.id} className="py-1.5 flex items-center gap-2">
                  <CheckCircle2 className="w-4 h-4 text-emerald-500 shrink-0" />
                  <span className="flex-1 truncate text-slate-800 dark:text-slate-100">{f.t || f.id}</span>
                  <span className="text-slate-500 tabular-nums">{mb(f.b)} MB</span>
                </li>
              ))}
            </ul>
          </div>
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
