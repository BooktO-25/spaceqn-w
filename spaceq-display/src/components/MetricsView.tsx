import React, { useEffect, useMemo, useState } from 'react';
import { addDoc, collection, deleteDoc, doc, onSnapshot, query, updateDoc, where } from 'firebase/firestore';
import { BarChart3, Check, Copy, ExternalLink, Link2, Monitor, Pencil, Plus, RefreshCw, Trash2, Users, X } from 'lucide-react';
import { db } from '../lib/firebase';
import { Business, Client, ContentItem, Device, Location, Playlist } from '../types';
import { computeCreativeMetrics, formatAirtime } from '../../api/_lib/creativeMetrics';

/**
 * Metrics: every creative with the screens running it and its plays (verified by the
 * SpaceQ Player app vs reported by web /tv screens), plus Clients, each with one
 * permanent live report link (/report/<token>) to share with the advertiser.
 */

const newToken = () => Array.from(crypto.getRandomValues(new Uint8Array(16))).map(b => b.toString(16).padStart(2, '0')).join('');
const reportUrl = (token: string) => `${window.location.origin}/report/${token}`;
const n = (v: number) => v.toLocaleString('en-IN');

interface Props {
  selectedBusiness: Business;
  devices: Device[];
  contents: ContentItem[];
  playlists: Playlist[];
  locations: Location[];
  darkMode?: boolean;
}

export const MetricsView: React.FC<Props> = ({ selectedBusiness, devices, contents, playlists, locations }) => {
  const [clients, setClients] = useState<Client[]>([]);
  const [range, setRange] = useState<'today' | 'd7' | 'd30' | 'd60'>('d7');
  const [editing, setEditing] = useState<Partial<Client> | null>(null);
  const [copied, setCopied] = useState('');
  const [openCreative, setOpenCreative] = useState('');
  const [error, setError] = useState('');

  useEffect(() => {
    const q = query(collection(db, 'clients'), where('businessId', '==', selectedBusiness.id));
    return onSnapshot(q, snap => setClients(snap.docs.map(d => ({ id: d.id, ...d.data() } as Client))),
      e => setError(`Clients could not be loaded: ${e.message}`));
  }, [selectedBusiness.id]);

  const creatives = useMemo(() => contents.filter(c => c.businessId === selectedBusiness.id), [contents, selectedBusiness.id]);
  const metrics = useMemo(
    () => computeCreativeMetrics(creatives.map(c => c.id), devices as any, playlists as any),
    [creatives, devices, playlists],
  );
  const clientOf = useMemo(() => {
    const m = new Map<string, string>();
    clients.forEach(c => (c.contentIds || []).forEach(id => m.set(id, c.name)));
    return m;
  }, [clients]);
  const locName = (id: string) => locations.find(l => l.id === id)?.name || '';
  const rows = [...creatives].sort((a, b) =>
    (metrics[b.id]?.verified[range] || 0) + (metrics[b.id]?.reported[range] || 0) -
    ((metrics[a.id]?.verified[range] || 0) + (metrics[a.id]?.reported[range] || 0)));

  const copy = async (token: string) => {
    try { await navigator.clipboard.writeText(reportUrl(token)); } catch { window.prompt('Copy this link', reportUrl(token)); }
    setCopied(token);
    setTimeout(() => setCopied(''), 2000);
  };

  const saveClient = async () => {
    if (!editing?.name?.trim()) { setError('Give the client a name.'); return; }
    setError('');
    const now = new Date().toISOString();
    const data = { name: editing.name.trim(), contact: editing.contact?.trim() || '', contentIds: editing.contentIds || [], updatedAt: now };
    try {
      if (editing.id) await updateDoc(doc(db, 'clients', editing.id), data);
      else await addDoc(collection(db, 'clients'), { ...data, businessId: selectedBusiness.id, shareToken: newToken(), shareEnabled: true, createdAt: now });
      setEditing(null);
    } catch (e: any) { setError(`Could not save: ${e.message}`); }
  };

  const update = (c: Client, patch: Partial<Client>) =>
    updateDoc(doc(db, 'clients', c.id), { ...patch, updatedAt: new Date().toISOString() }).catch(e => setError(e.message));

  const card = 'rounded-xl border border-slate-200 dark:border-slate-700 bg-white dark:bg-slate-900';
  const rangeLabel = { today: 'Today', d7: '7 days', d30: '30 days', d60: '60 days' }[range];

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between flex-wrap gap-3">
        <div className="flex items-center gap-2">
          <BarChart3 className="w-5 h-5 text-indigo-500" />
          <h2 className="text-lg font-bold text-slate-900 dark:text-white">Metrics</h2>
        </div>
        <div className="flex rounded-lg border border-slate-300 dark:border-slate-600 overflow-hidden text-sm">
          {(['today', 'd7', 'd30', 'd60'] as const).map(r => (
            <button key={r} onClick={() => setRange(r)}
              className={`px-3 py-1.5 ${range === r ? 'bg-indigo-600 text-white' : 'text-slate-600 dark:text-slate-300'}`}>
              {{ today: 'Today', d7: '7 days', d30: '30 days', d60: '60 days' }[r]}
            </button>
          ))}
        </div>
      </div>
      {error && <p className="text-sm text-rose-600">{error}</p>}

      {/* ---------------- Clients ---------------- */}
      <div className={`${card} p-4`}>
        <div className="flex items-center justify-between mb-3">
          <div className="flex items-center gap-2">
            <Users className="w-4 h-4 text-indigo-500" />
            <h3 className="font-semibold text-slate-900 dark:text-white">Clients &amp; report links</h3>
          </div>
          <button onClick={() => setEditing({ name: '', contentIds: [] })}
            className="flex items-center gap-1 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white text-sm font-semibold px-3 py-1.5">
            <Plus className="w-4 h-4" /> Add client
          </button>
        </div>
        {clients.length === 0 && <p className="text-sm text-slate-500">No clients yet. Add one, pick their creatives, and share the link. It always shows live numbers.</p>}
        <div className="divide-y divide-slate-100 dark:divide-slate-800">
          {clients.map(c => {
            const ids = c.contentIds || [];
            const v = ids.reduce((t, id) => t + (metrics[id]?.verified[range] || 0), 0);
            const r = ids.reduce((t, id) => t + (metrics[id]?.reported[range] || 0), 0);
            return (
              <div key={c.id} className="py-3 flex items-center justify-between gap-3 flex-wrap">
                <div className="min-w-0">
                  <p className="font-semibold text-slate-900 dark:text-white">{c.name}</p>
                  <p className="text-xs text-slate-500">
                    {ids.length} creative{ids.length === 1 ? '' : 's'} · {rangeLabel}: {n(v)} verified + {n(r)} reported plays
                    {c.shareEnabled === false && <span className="ml-2 text-amber-600">link switched off</span>}
                  </p>
                </div>
                <div className="flex items-center gap-1.5 flex-wrap">
                  <button onClick={() => copy(c.shareToken)} disabled={c.shareEnabled === false}
                    className="flex items-center gap-1 rounded-lg border border-slate-300 dark:border-slate-600 px-2.5 py-1.5 text-xs font-semibold disabled:opacity-40">
                    {copied === c.shareToken ? <Check className="w-3.5 h-3.5 text-emerald-600" /> : <Copy className="w-3.5 h-3.5" />}
                    {copied === c.shareToken ? 'Copied' : 'Copy link'}
                  </button>
                  <a href={reportUrl(c.shareToken)} target="_blank" rel="noreferrer"
                    className={`flex items-center gap-1 rounded-lg border border-slate-300 dark:border-slate-600 px-2.5 py-1.5 text-xs font-semibold ${c.shareEnabled === false ? 'pointer-events-none opacity-40' : ''}`}>
                    <ExternalLink className="w-3.5 h-3.5" /> Open
                  </a>
                  <button onClick={() => update(c, { shareEnabled: c.shareEnabled === false })}
                    className="flex items-center gap-1 rounded-lg border border-slate-300 dark:border-slate-600 px-2.5 py-1.5 text-xs font-semibold">
                    <Link2 className="w-3.5 h-3.5" /> {c.shareEnabled === false ? 'Switch link on' : 'Switch link off'}
                  </button>
                  <button title="Replace the link (the old one stops working)"
                    onClick={() => { if (window.confirm(`Replace ${c.name}'s link? The old link stops working.`)) update(c, { shareToken: newToken(), shareEnabled: true }); }}
                    className="rounded-lg border border-slate-300 dark:border-slate-600 p-1.5"><RefreshCw className="w-3.5 h-3.5" /></button>
                  <button title="Edit" onClick={() => setEditing({ ...c })}
                    className="rounded-lg border border-slate-300 dark:border-slate-600 p-1.5"><Pencil className="w-3.5 h-3.5" /></button>
                  <button title="Delete client"
                    onClick={() => { if (window.confirm(`Delete client ${c.name}? Their link stops working; plays are kept.`)) deleteDoc(doc(db, 'clients', c.id)).catch(e => setError(e.message)); }}
                    className="rounded-lg border border-slate-300 dark:border-slate-600 p-1.5 text-rose-600"><Trash2 className="w-3.5 h-3.5" /></button>
                </div>
              </div>
            );
          })}
        </div>
      </div>

      {/* ---------------- Creatives ---------------- */}
      <div className={`${card} p-4`}>
        <div className="flex items-center gap-2 mb-1">
          <Monitor className="w-4 h-4 text-indigo-500" />
          <h3 className="font-semibold text-slate-900 dark:text-white">Creatives</h3>
        </div>
        <p className="text-xs text-slate-500 mb-3">
          <b>Verified</b> = counted by the SpaceQ Player app after the ad was on screen. <b>Reported</b> = web /tv screens, counted when the slot started.
          Days use India time. Tap a creative for its screens.
        </p>
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="text-xs text-slate-500 text-left">
              <tr>
                <th className="py-1.5">Creative</th><th>Client</th>
                <th className="text-right">Screens running</th>
                <th className="text-right">Verified</th><th className="text-right">Reported</th>
                <th className="text-right">Airtime</th><th className="text-right">Last played</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(c => {
                const m = metrics[c.id];
                if (!m) return null;
                const open = openCreative === c.id;
                return (
                  <React.Fragment key={c.id}>
                    <tr onClick={() => setOpenCreative(open ? '' : c.id)} className="border-t border-slate-100 dark:border-slate-800 cursor-pointer hover:bg-slate-50 dark:hover:bg-slate-800/50">
                      <td className="py-2 pr-2">
                        <span className="font-medium text-slate-900 dark:text-white">{c.title}</span>
                        <span className="ml-2 text-[11px] text-slate-400">{c.type}</span>
                      </td>
                      <td className="text-slate-500">{clientOf.get(c.id) || '-'}</td>
                      <td className="text-right">{m.screensRunning}{m.screensRunning ? <span className="text-xs text-slate-400"> ({m.screensOnline} online)</span> : ''}</td>
                      <td className="text-right font-semibold text-emerald-700 dark:text-emerald-400">{n(m.verified[range])}</td>
                      <td className="text-right">{n(m.reported[range])}</td>
                      <td className="text-right">{formatAirtime(m.airtimeSec[range])}</td>
                      <td className="text-right text-slate-500">{m.lastPlayedDay || '-'}</td>
                    </tr>
                    {open && (
                      <tr className="bg-slate-50 dark:bg-slate-800/40">
                        <td colSpan={7} className="p-3">
                          {m.screens.length === 0 ? <p className="text-xs text-slate-500">Not assigned to any screen and no plays in the last 60 days.</p> : (
                            <table className="w-full text-xs">
                              <thead className="text-slate-500 text-left"><tr><th>Screen</th><th>Location</th><th>Player</th><th>Status</th><th className="text-right">Plays ({rangeLabel})</th><th className="text-right">Airtime</th><th className="text-right">Last played</th></tr></thead>
                              <tbody>
                                {m.screens.map(s => (
                                  <tr key={s.id} className="border-t border-slate-200 dark:border-slate-700">
                                    <td className="py-1">{s.name}</td>
                                    <td>{locName(s.locationId) || '-'}</td>
                                    <td>{s.native ? 'App (verified)' : 'Web (reported)'}</td>
                                    <td>{s.running ? (s.online ? 'Running · online' : 'Running · offline') : 'Not assigned now'}</td>
                                    <td className="text-right">{n(s.plays[range])}</td>
                                    <td className="text-right">{formatAirtime(s.airtimeSec[range])}</td>
                                    <td className="text-right">{s.lastDay || '-'}</td>
                                  </tr>
                                ))}
                              </tbody>
                            </table>
                          )}
                        </td>
                      </tr>
                    )}
                  </React.Fragment>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>

      {/* ---------------- Client editor ---------------- */}
      {editing && (
        <div className="fixed inset-0 z-50 bg-black/50 flex items-center justify-center p-4" onClick={() => setEditing(null)}>
          <div className={`${card} w-full max-w-lg max-h-[85vh] flex flex-col`} onClick={e => e.stopPropagation()}>
            <div className="flex items-center justify-between p-4 border-b border-slate-200 dark:border-slate-700">
              <h3 className="font-semibold text-slate-900 dark:text-white">{editing.id ? 'Edit client' : 'New client'}</h3>
              <button onClick={() => setEditing(null)}><X className="w-4 h-4" /></button>
            </div>
            <div className="p-4 space-y-3 overflow-y-auto">
              <input value={editing.name || ''} onChange={e => setEditing({ ...editing, name: e.target.value })} placeholder="Client name (shown on their report)"
                className="w-full rounded-lg border border-slate-300 dark:border-slate-600 bg-transparent p-2 text-sm" />
              <input value={editing.contact || ''} onChange={e => setEditing({ ...editing, contact: e.target.value })} placeholder="Contact (optional, only for you)"
                className="w-full rounded-lg border border-slate-300 dark:border-slate-600 bg-transparent p-2 text-sm" />
              <p className="text-xs font-semibold text-slate-600 dark:text-slate-300">Creatives on their report</p>
              <div className="space-y-1">
                {creatives.map(c => {
                  const checked = (editing.contentIds || []).includes(c.id);
                  const other = clients.find(cl => cl.id !== editing.id && (cl.contentIds || []).includes(c.id));
                  return (
                    <label key={c.id} className="flex items-center gap-2 text-sm py-1">
                      <input type="checkbox" checked={checked}
                        onChange={() => setEditing({ ...editing, contentIds: checked ? (editing.contentIds || []).filter(x => x !== c.id) : [...(editing.contentIds || []), c.id] })} />
                      <span className="flex-1">{c.title} <span className="text-[11px] text-slate-400">{c.type}</span></span>
                      {other && <span className="text-[11px] text-amber-600">also on {other.name}</span>}
                    </label>
                  );
                })}
              </div>
            </div>
            <div className="p-4 border-t border-slate-200 dark:border-slate-700 flex justify-end gap-2">
              <button onClick={() => setEditing(null)} className="px-3 py-1.5 text-sm">Cancel</button>
              <button onClick={saveClient} className="rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white text-sm font-semibold px-4 py-1.5">Save</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
