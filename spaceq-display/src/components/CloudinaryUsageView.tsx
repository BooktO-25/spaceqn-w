import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Cloud, RefreshCw, AlertTriangle } from 'lucide-react';
import { auth } from '../lib/firebase';
import { Device } from '../types';

/**
 * Cloudinary usage: the account's plan quota (from Cloudinary's Admin API via
 * /api/cloudinary/usage) and how much our screens downloaded (native players report it).
 */

type Usage = {
  ok: boolean; configured?: boolean; error?: string; cloud?: string; plan?: string; lastUpdated?: string;
  credits?: { usage?: number; limit?: number; used_percent?: number };
  bandwidth?: { usage?: number; credits_usage?: number };
  storage?: { usage?: number; credits_usage?: number };
  transformations?: { usage?: number; credits_usage?: number };
  requests?: number; resources?: number; derivedResources?: number;
};

const gb = (b?: number) => (b ? (b / 1024 ** 3).toFixed(b < 1024 ** 3 ? 3 : 2) : '0');
const mb = (b?: number) => (b ? (b / 1024 ** 2).toFixed(1) : '0');
const n = (v?: number) => (v ?? 0).toLocaleString('en-IN');
const dayKey = (offset: number) => new Date(Date.now() - offset * 86_400_000).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });

export const CloudinaryUsageView: React.FC<{ devices: Device[]; darkMode?: boolean }> = ({ devices }) => {
  const [usage, setUsage] = useState<Usage | null>(null);
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const token = await auth.currentUser?.getIdToken();
      const res = await fetch('/api/cloudinary/usage', { headers: { authorization: `Bearer ${token || ''}` } });
      setUsage(await res.json() as Usage);
    } catch {
      setUsage({ ok: false, error: 'Could not reach the usage service.' });
    } finally {
      setLoading(false);
    }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const screens = useMemo(() => {
    const today = dayKey(0);
    const month = today.slice(0, 7);
    return devices.map(d => {
      const st: Record<string, { n?: number; b?: number }> = d.cloudStats || {};
      let tN = 0, tB = 0, mN = 0, mB = 0, aN = 0, aB = 0;
      for (const [day, v] of Object.entries(st)) {
        const fn = v?.n || 0, fb = v?.b || 0;
        aN += fn; aB += fb;
        if (day.startsWith(month)) { mN += fn; mB += fb; }
        if (day === today) { tN += fn; tB += fb; }
      }
      return { id: d.id, name: d.name, native: d.playerType === 'native', tN, tB, mN, mB, aN, aB };
    }).sort((a, b) => b.mB - a.mB);
  }, [devices]);
  const totals = screens.reduce((t, s) => ({ tN: t.tN + s.tN, tB: t.tB + s.tB, mN: t.mN + s.mN, mB: t.mB + s.mB }), { tN: 0, tB: 0, mN: 0, mB: 0 });

  const pct = Math.min(100, usage?.credits?.used_percent ?? (usage?.credits?.limit ? ((usage.credits.usage || 0) / usage.credits.limit) * 100 : 0));
  const barColor = pct >= 90 ? 'bg-rose-500' : pct >= 70 ? 'bg-amber-500' : 'bg-emerald-500';
  const card = 'rounded-xl border border-slate-200 dark:border-slate-700 p-4 bg-white dark:bg-slate-900';

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2">
          <Cloud className="w-5 h-5 text-sky-500" />
          <h2 className="text-lg font-bold text-slate-900 dark:text-white">Cloudinary usage</h2>
          {usage?.plan && <span className="text-xs rounded-full bg-sky-100 dark:bg-sky-900/40 text-sky-700 dark:text-sky-300 px-2 py-0.5">{usage.plan} plan · {usage.cloud}</span>}
        </div>
        <button onClick={load} disabled={loading} className="flex items-center gap-1.5 text-sm font-semibold text-indigo-600 disabled:opacity-50">
          <RefreshCw className={`w-4 h-4 ${loading ? 'animate-spin' : ''}`} /> Refresh
        </button>
      </div>

      {usage && !usage.ok && (
        <div className="flex items-start gap-2 rounded-xl border border-amber-300 bg-amber-50 dark:bg-amber-900/20 p-3 text-sm text-amber-800 dark:text-amber-200">
          <AlertTriangle className="w-4 h-4 mt-0.5 shrink-0" /> {usage.error}
        </div>
      )}

      {usage?.ok && (
        <>
          <div className={card}>
            <div className="flex items-baseline justify-between">
              <p className="text-sm font-semibold text-slate-700 dark:text-slate-200">Monthly credits</p>
              <p className="text-sm text-slate-500">{(usage.credits?.usage ?? 0).toFixed(2)} of {usage.credits?.limit ?? '?'} used · {pct.toFixed(1)}%</p>
            </div>
            <div className="mt-2 h-3 rounded-full bg-slate-100 dark:bg-slate-800 overflow-hidden">
              <div className={`h-full ${barColor}`} style={{ width: `${pct}%` }} />
            </div>
            <p className="mt-2 text-xs text-slate-500">
              1 credit = 1 GB bandwidth, or 1 GB storage, or 1,000 transformations. Resets monthly.
              {usage.lastUpdated ? ` Cloudinary last updated these numbers on ${usage.lastUpdated}.` : ''}
            </p>
          </div>

          <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
            <div className={card}><p className="text-xs text-slate-500">Bandwidth (delivered)</p><p className="text-xl font-bold text-slate-900 dark:text-white">{gb(usage.bandwidth?.usage)} GB</p><p className="text-xs text-slate-500">{(usage.bandwidth?.credits_usage ?? 0).toFixed(2)} credits</p></div>
            <div className={card}><p className="text-xs text-slate-500">Storage</p><p className="text-xl font-bold text-slate-900 dark:text-white">{gb(usage.storage?.usage)} GB</p><p className="text-xs text-slate-500">{(usage.storage?.credits_usage ?? 0).toFixed(2)} credits</p></div>
            <div className={card}><p className="text-xs text-slate-500">Transformations</p><p className="text-xl font-bold text-slate-900 dark:text-white">{n(usage.transformations?.usage)}</p><p className="text-xs text-slate-500">{(usage.transformations?.credits_usage ?? 0).toFixed(2)} credits</p></div>
            <div className={card}><p className="text-xs text-slate-500">Requests (all clients)</p><p className="text-xl font-bold text-slate-900 dark:text-white">{n(usage.requests)}</p><p className="text-xs text-slate-500">{n(usage.resources)} files stored</p></div>
          </div>
        </>
      )}

      <div className={card}>
        <p className="text-sm font-semibold text-slate-700 dark:text-slate-200 mb-1">Downloads by our screens</p>
        <p className="text-xs text-slate-500 mb-3">
          Counted by the SpaceQ Player app each time it fetches a file from Cloudinary (it then plays from its own storage).
          Web /tv screens load files straight from Cloudinary and can't be counted here.
        </p>
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="text-xs text-slate-500 text-left">
              <tr><th className="py-1.5">Screen</th><th className="text-right">Today</th><th className="text-right">This month</th><th className="text-right">All time</th></tr>
            </thead>
            <tbody>
              {screens.map(s => (
                <tr key={s.id} className="border-t border-slate-100 dark:border-slate-800">
                  <td className="py-1.5">{s.name || s.id}<span className="ml-2 text-[11px] text-slate-400">{s.native ? 'Player app' : 'web /tv (not counted)'}</span></td>
                  <td className="text-right">{s.native ? `${s.tN} files · ${mb(s.tB)} MB` : '-'}</td>
                  <td className="text-right">{s.native ? `${s.mN} files · ${mb(s.mB)} MB` : '-'}</td>
                  <td className="text-right">{s.native ? `${s.aN} files · ${mb(s.aB)} MB` : '-'}</td>
                </tr>
              ))}
              <tr className="border-t-2 border-slate-200 dark:border-slate-700 font-semibold">
                <td className="py-1.5">Total (Player app screens)</td>
                <td className="text-right">{totals.tN} files · {mb(totals.tB)} MB</td>
                <td className="text-right">{totals.mN} files · {mb(totals.mB)} MB</td>
                <td />
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
