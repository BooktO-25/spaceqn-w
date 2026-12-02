import React, { useEffect, useState } from 'react';

/**
 * Public live ad report: /report/<token>. No login. Shows only the creatives the
 * network owner assigned to this client in the CMS (Metrics → Clients).
 * Refreshes itself every 5 minutes.
 */

type Counts = { today: number; d7: number; d30: number; d60: number };
type Screen = { name: string; location: string; native: boolean; online: boolean; running: boolean; plays: Counts; airtimeSec: Counts; lastDay: string };
type Creative = {
  id: string; title: string; type: string; preview: string; videoUrl: string; durationSeconds: number;
  screensRunning: number; screensOnline: number; verified: Counts; reported: Counts; airtimeSec: Counts;
  lastPlayedDay: string; daily: Array<{ day: string; verified: number; reported: number }>; screens: Screen[];
};
type Report = {
  ok: boolean; error?: string; generatedAt?: string; client?: { name: string }; network?: string; creatives?: Creative[];
  summary?: { screensRunning: number; screensOnline: number };
};
type Range = 'today' | 'd7' | 'd30' | 'd60';

const RANGES: Record<Range, string> = { today: 'Today', d7: 'Last 7 days', d30: 'Last 30 days', d60: 'Last 60 days' };
const n = (v: number) => v.toLocaleString('en-IN');
const air = (s: number) => (s < 60 ? `${s}s` : s < 3600 ? `${Math.floor(s / 60)}m` : `${Math.floor(s / 3600)}h ${Math.floor((s % 3600) / 60)}m`);
const prettyDay = (d: string) => (d ? new Date(`${d}T00:00:00`).toLocaleDateString('en-IN', { day: 'numeric', month: 'short' }) : '-');

export const ClientReportPage: React.FC<{ token: string }> = ({ token }) => {
  const [report, setReport] = useState<Report | null>(null);
  const [range, setRange] = useState<Range>('d7');

  useEffect(() => {
    let alive = true;
    const load = async () => {
      try {
        const res = await fetch(`/api/report/client?t=${encodeURIComponent(token)}`);
        const body = await res.json() as Report;
        if (alive) setReport(body);
      } catch {
        if (alive) setReport(r => r?.ok ? r : { ok: false, error: 'Could not load the report. Check your connection.' });
      }
    };
    void load();
    const id = setInterval(load, 5 * 60_000);
    return () => { alive = false; clearInterval(id); };
  }, [token]);

  useEffect(() => {
    if (report?.client?.name) document.title = `${report.client.name} · Ad report`;
  }, [report?.client?.name]);

  if (!report) return <Shell><p className="text-slate-400 text-center py-24">Loading your report…</p></Shell>;
  if (!report.ok) return <Shell><p className="text-slate-300 text-center py-24">{report.error}</p></Shell>;

  const cs = report.creatives || [];
  const total = (f: (c: Creative) => number) => cs.reduce((t, c) => t + f(c), 0);
  const verified = total(c => c.verified[range]);
  const reported = total(c => c.reported[range]);
  // Distinct screens (a screen running two of the client's ads counts once).
  const screensLive = report.summary?.screensRunning ?? Math.max(0, ...cs.map(c => c.screensRunning));
  const airtime = total(c => c.airtimeSec[range]);

  return (
    <Shell>
      <header className="flex flex-wrap items-end justify-between gap-3 mb-6">
        <div>
          <p className="text-xs uppercase tracking-[0.25em] text-cyan-300">{report.network} · Live ad report</p>
          <h1 className="text-2xl sm:text-3xl font-bold text-white mt-1">{report.client?.name}</h1>
          <p className="text-xs text-slate-400 mt-1">Updated {new Date(report.generatedAt || Date.now()).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' })} · refreshes automatically</p>
        </div>
        <div className="flex rounded-xl bg-white/5 p-1 text-sm">
          {(Object.keys(RANGES) as Range[]).map(r => (
            <button key={r} onClick={() => setRange(r)}
              className={`px-3 py-1.5 rounded-lg ${range === r ? 'bg-pink-500 text-white' : 'text-slate-300'}`}>{RANGES[r].replace('Last ', '')}</button>
          ))}
        </div>
      </header>

      <section className="grid grid-cols-2 lg:grid-cols-4 gap-3 mb-8">
        <Stat label="Screens running your ads" value={n(screensLive)} sub={report.summary ? `${report.summary.screensOnline} online now` : ''} />
        <Stat label="Verified plays" value={n(verified)} accent />
        <Stat label="Other reported plays" value={n(reported)} />
        <Stat label="Total airtime" value={air(airtime)} />
      </section>

      {cs.length === 0 && <p className="text-slate-400">No creatives are linked to this report yet.</p>}

      <div className="space-y-6">
        {cs.map(c => {
          const max = Math.max(1, ...c.daily.map(d => d.verified + d.reported));
          return (
            <article key={c.id} className="rounded-2xl bg-white/[0.04] border border-white/10 overflow-hidden">
              <div className="flex flex-col md:flex-row">
                <div className="md:w-72 bg-black/40 flex items-center justify-center aspect-video md:aspect-auto">
                  {c.preview ? <img src={c.preview} alt="" className="w-full h-full object-cover" loading="lazy" />
                    : c.videoUrl ? <video src={`${c.videoUrl}#t=1`} muted playsInline preload="metadata" className="w-full h-full object-cover" />
                    : <span className="text-slate-500 text-sm">{c.type}</span>}
                </div>
                <div className="flex-1 p-4 sm:p-5">
                  <div className="flex flex-wrap items-baseline justify-between gap-2">
                    <h2 className="text-lg font-semibold text-white">{c.title}</h2>
                    <span className="text-xs text-slate-400">{c.type === 'VIDEO' ? 'Video' : c.type === 'IMAGE' ? 'Image' : c.type}{c.durationSeconds ? ` · ${c.durationSeconds}s` : ''} · last played {prettyDay(c.lastPlayedDay)}</span>
                  </div>
                  <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 mt-3 text-sm">
                    <Mini label="Screens running" value={`${c.screensRunning}`} sub={c.screensRunning ? `${c.screensOnline} online now` : ''} />
                    <Mini label="Verified plays" value={n(c.verified[range])} accent />
                    <Mini label="Reported plays" value={n(c.reported[range])} />
                    <Mini label="Airtime" value={air(c.airtimeSec[range])} />
                  </div>
                  <div className="mt-4">
                    <p className="text-[11px] text-slate-400 mb-1">Plays per day, last 30 days</p>
                    <div className="flex items-end gap-[3px] h-16">
                      {c.daily.map(d => (
                        <div key={d.day} title={`${prettyDay(d.day)}: ${d.verified} verified, ${d.reported} reported`} className="flex-1 flex flex-col justify-end h-full">
                          <div className="bg-slate-500/70 rounded-t-sm" style={{ height: `${(d.reported / max) * 100}%` }} />
                          <div className="bg-pink-500" style={{ height: `${(d.verified / max) * 100}%` }} />
                        </div>
                      ))}
                    </div>
                  </div>
                </div>
              </div>
              {c.screens.length > 0 && (
                <div className="border-t border-white/10 overflow-x-auto">
                  <table className="w-full text-sm">
                    <thead className="text-xs text-slate-400 text-left">
                      <tr><th className="px-4 py-2">Screen</th><th>Location</th><th>Status</th><th className="text-right">Plays</th><th className="text-right px-4">Airtime</th></tr>
                    </thead>
                    <tbody>
                      {c.screens.map((s, i) => (
                        <tr key={i} className="border-t border-white/5 text-slate-200">
                          <td className="px-4 py-2">{s.name}</td>
                          <td className="text-slate-400">{s.location || '-'}</td>
                          <td>
                            <span className={`inline-block w-2 h-2 rounded-full mr-1.5 ${s.running && s.online ? 'bg-emerald-400' : s.running ? 'bg-amber-400' : 'bg-slate-500'}`} />
                            {s.running ? (s.online ? 'Live' : 'Scheduled · offline') : 'Not running now'}
                          </td>
                          <td className="text-right">{n(s.plays[range])} <span className="text-[11px] text-slate-500">{s.native ? 'verified' : 'reported'}</span></td>
                          <td className="text-right px-4">{air(s.airtimeSec[range])}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </article>
          );
        })}
      </div>

      <footer className="mt-10 text-xs text-slate-500 leading-relaxed">
        <p><span className="inline-block w-2 h-2 bg-pink-500 mr-1.5" />Verified plays are counted by the screen's player app after your ad was shown on screen.</p>
        <p><span className="inline-block w-2 h-2 bg-slate-500 mr-1.5" />Reported plays come from screens running the web player, counted when the ad's slot started.</p>
        <p className="mt-1">Days follow India time. History covers the last 60 days.</p>
      </footer>
    </Shell>
  );
};

const Shell: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <div className="min-h-screen bg-gradient-to-b from-[#0b1230] to-[#05070f] text-slate-100">
    <div className="max-w-5xl mx-auto px-4 sm:px-6 py-8">{children}</div>
  </div>
);

const Stat: React.FC<{ label: string; value: string; accent?: boolean; sub?: string }> = ({ label, value, accent, sub }) => (
  <div className="rounded-2xl bg-white/[0.04] border border-white/10 p-4">
    <p className="text-xs text-slate-400">{label}</p>
    <p className={`text-2xl font-bold mt-1 ${accent ? 'text-pink-400' : 'text-white'}`}>{value}</p>
    {sub && <p className="text-[11px] text-slate-500 mt-0.5">{sub}</p>}
  </div>
);

const Mini: React.FC<{ label: string; value: string; sub?: string; accent?: boolean }> = ({ label, value, sub, accent }) => (
  <div>
    <p className="text-[11px] text-slate-400">{label}</p>
    <p className={`font-semibold ${accent ? 'text-pink-400' : 'text-white'}`}>{value}</p>
    {sub && <p className="text-[11px] text-slate-500">{sub}</p>}
  </div>
);
