import React, { useEffect, useRef, useState } from 'react';
import { doc, onSnapshot, setDoc } from 'firebase/firestore';
import { db } from '../lib/firebase';
import { uploadToCloudinary } from '../lib/cloudinary';
import { Device } from '../types';
import { ArrowDown, ArrowUp, Film, Globe2, ImagePlus, Loader2, Monitor, PanelBottom, Plus, Save, Trash2, Type } from 'lucide-react';
import { FooterBand, FooterConfig, FooterItem, emptyFooter } from './FooterBand';

type Scope = 'GLOBAL' | 'DEVICES';
const PRESETS = [
  { name: 'Temple maroon & gold', background: '#5b0f14', accent: '#f2b705', textColor: '#ffffff' },
  { name: 'Saffron', background: '#b34700', accent: '#ffe08a', textColor: '#ffffff' },
  { name: 'Royal blue', background: '#0b2a6b', accent: '#ffcc33', textColor: '#ffffff' },
  { name: 'News red', background: '#141414', accent: '#d71920', textColor: '#ffffff' },
];
const uid = () => Math.random().toString(36).slice(2, 10);

/** Feature Editor → Footer band: news-channel style strip for temple and venue screens. */
export const FooterEditor: React.FC<{ businessId: string; devices: Device[]; darkMode: boolean }> = ({ businessId, devices, darkMode }) => {
  const [scope, setScope] = useState<Scope>('GLOBAL');
  const [globalCfg, setGlobalCfg] = useState<FooterConfig>(emptyFooter());
  const [deviceCfg, setDeviceCfg] = useState<FooterConfig>(emptyFooter());
  const [cfg, setCfg] = useState<FooterConfig>(emptyFooter());
  const [saving, setSaving] = useState(false);
  const [uploading, setUploading] = useState<string | null>(null);
  const [pct, setPct] = useState(0);
  const [notice, setNotice] = useState('');
  const previewRef = useRef<HTMLDivElement>(null);
  const [pw, setPw] = useState(640);
  const panel = darkMode ? 'bg-slate-900 border-slate-800 text-slate-100' : 'bg-white border-gray-200 text-gray-900';
  const field = 'block w-full mt-1 rounded-lg bg-transparent border border-slate-500/30 p-2 text-sm';

  useEffect(() => {
    if (!businessId) return;
    const norm = (v: any): FooterConfig => ({ ...emptyFooter(), ...(v || {}), items: Array.isArray(v?.items) ? v.items : emptyFooter().items });
    const a = onSnapshot(doc(db, 'scrollingMessages', businessId), s => setGlobalCfg(norm(s.exists() ? s.data().footer : null)));
    const b = onSnapshot(doc(db, 'scrollingMessages', businessId + '_devices'), s => setDeviceCfg(norm(s.exists() ? s.data().footer : null)));
    return () => { a(); b(); };
  }, [businessId]);
  useEffect(() => setCfg(scope === 'GLOBAL' ? globalCfg : deviceCfg), [scope, globalCfg, deviceCfg]);
  useEffect(() => {
    const el = previewRef.current; if (!el) return;
    const ro = new ResizeObserver(() => setPw(el.clientWidth)); ro.observe(el); return () => ro.disconnect();
  }, []);

  const patch = (p: Partial<FooterConfig>) => setCfg(c => ({ ...c, ...p }));
  const patchItem = (id: string, p: Partial<FooterItem>) => setCfg(c => ({ ...c, items: c.items.map(i => (i.id === id ? { ...i, ...p } : i)) }));
  const move = (id: string, d: -1 | 1) => setCfg(c => {
    const a = [...c.items]; const i = a.findIndex(x => x.id === id); const j = i + d;
    if (i < 0 || j < 0 || j >= a.length) return c; [a[i], a[j]] = [a[j], a[i]]; return { ...c, items: a };
  });
  const remove = (id: string) => setCfg(c => ({ ...c, items: c.items.filter(i => i.id !== id) }));
  const addText = () => setCfg(c => ({ ...c, items: [...c.items, { id: uid(), type: 'TEXT', text: '', seconds: 10 }] }));

  const upload = async (file: File | undefined, target: 'item' | 'badge') => {
    if (!file) return;
    const isVideo = file.type.startsWith('video/'), isImage = file.type.startsWith('image/');
    if (target === 'badge' ? !isImage : !(isVideo || isImage)) { setNotice(target === 'badge' ? 'Choose an image for the logo.' : 'Choose an image or a video.'); return; }
    setUploading(target); setPct(0); setNotice('');
    try {
      const r = await uploadToCloudinary(file, setPct);
      if (target === 'badge') patch({ badgeImageUrl: r.url });
      else setCfg(c => ({ ...c, items: [...c.items, { id: uid(), type: isVideo ? 'VIDEO' : 'IMAGE', url: r.url, seconds: isVideo ? 15 : 8 }] }));
      setNotice('Uploaded. Press Save to publish.');
    } catch (e: any) { setNotice(e?.message || 'Upload failed.'); }
    finally { setUploading(null); }
  };

  const save = async () => {
    if (scope === 'DEVICES' && !cfg.deviceIds.length) { setNotice('Select at least one display.'); return; }
    setSaving(true); setNotice('');
    try {
      const id = scope === 'GLOBAL' ? businessId : businessId + '_devices';
      const clean = { ...cfg, deviceIds: scope === 'GLOBAL' ? [] : cfg.deviceIds, items: cfg.items.map(i => ({ ...i, seconds: Math.min(600, Math.max(2, Number(i.seconds) || 8)) })) };
      await setDoc(doc(db, 'scrollingMessages', id), { businessId, footer: clean, updatedAt: new Date().toISOString() }, { merge: true });
      setNotice('Footer saved. Screens update within about a minute.');
    } catch (e: any) { setNotice(e?.message || 'Could not save the footer.'); }
    finally { setSaving(false); }
  };

  const previewH = Math.round(pw * 9 / 16);
  return (
    <div className={`rounded-2xl border p-5 space-y-5 ${panel}`}>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="font-bold flex items-center gap-2"><PanelBottom size={18} />Footer band</h2>
          <p className="text-xs text-slate-500">A news-channel style strip: name or logo, rotating images, videos or messages, a clock and a scrolling line.</p>
        </div>
        <button onClick={() => patch({ enabled: !cfg.enabled })} className={`rounded-full px-5 py-2 text-sm font-bold ${cfg.enabled ? 'bg-emerald-600 text-white' : 'bg-slate-700 text-slate-200'}`}>{cfg.enabled ? 'ON · ACTIVE' : 'OFF · PAUSED'}</button>
      </div>

      <div className="flex gap-2">
        <button onClick={() => setScope('GLOBAL')} className={`inline-flex items-center gap-2 px-3 py-2 rounded-lg text-sm ${scope === 'GLOBAL' ? 'bg-rose-600 text-white' : 'bg-slate-500/10'}`}><Globe2 size={15} />All screens</button>
        <button onClick={() => setScope('DEVICES')} className={`inline-flex items-center gap-2 px-3 py-2 rounded-lg text-sm ${scope === 'DEVICES' ? 'bg-rose-600 text-white' : 'bg-slate-500/10'}`}><Monitor size={15} />Selected screens</button>
      </div>
      {scope === 'DEVICES' && (
        <div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
          {devices.map(d => (
            <label key={d.id} className="flex items-center gap-2 rounded-lg border border-slate-500/20 p-3 text-sm">
              <input type="checkbox" checked={cfg.deviceIds.includes(d.id)} onChange={e => patch({ deviceIds: e.target.checked ? [...cfg.deviceIds, d.id] : cfg.deviceIds.filter(x => x !== d.id) })} />
              {d.name}
            </label>
          ))}
        </div>
      )}

      <div>
        <p className="text-sm font-semibold mb-2">Live preview</p>
        <div ref={previewRef} className="relative w-full overflow-hidden rounded-xl border border-slate-500/20" style={{ height: previewH, background: 'linear-gradient(135deg,#3a2a1a,#1b1410)' }}>
          <div className="absolute inset-0 flex items-center justify-center text-slate-400 text-sm">Main content plays here</div>
          {cfg.enabled ? <FooterBand config={cfg} stageSize={{ width: pw, height: previewH }} /> : <div className="absolute bottom-2 left-2 text-xs text-slate-400">Turn the footer ON to preview it</div>}
        </div>
      </div>

      <div className="grid gap-5 lg:grid-cols-2">
        <div className="space-y-4">
          <p className="text-sm font-semibold">Look</p>
          <div className="flex flex-wrap gap-2">
            {PRESETS.map(p => (
              <button key={p.name} onClick={() => patch({ background: p.background, accent: p.accent, textColor: p.textColor })} className="flex items-center gap-2 rounded-lg border border-slate-500/30 px-2.5 py-1.5 text-xs">
                <span className="w-4 h-4 rounded" style={{ background: `linear-gradient(135deg,${p.background} 50%,${p.accent} 50%)` }} />{p.name}
              </button>
            ))}
          </div>
          <div className="grid grid-cols-3 gap-3">
            <label className="text-xs font-semibold">Background<input type="color" value={cfg.background} onChange={e => patch({ background: e.target.value })} className="block w-full h-10 mt-1 rounded" /></label>
            <label className="text-xs font-semibold">Accent<input type="color" value={cfg.accent} onChange={e => patch({ accent: e.target.value })} className="block w-full h-10 mt-1 rounded" /></label>
            <label className="text-xs font-semibold">Text<input type="color" value={cfg.textColor} onChange={e => patch({ textColor: e.target.value })} className="block w-full h-10 mt-1 rounded" /></label>
          </div>
          <div className="grid grid-cols-2 gap-3">
            <label className="text-xs font-semibold">Position<select value={cfg.position} onChange={e => patch({ position: e.target.value as FooterConfig['position'] })} className={field}><option value="BOTTOM">Bottom</option><option value="TOP">Top</option></select></label>
            <label className="text-xs font-semibold">Height · {cfg.height}% of screen<input type="range" min={8} max={35} value={cfg.height} onChange={e => patch({ height: +e.target.value })} className="block w-full mt-3" /></label>
          </div>
          <div className="rounded-xl border border-slate-500/20 p-3 space-y-3">
            <label className="flex items-center gap-2 text-sm font-semibold"><input type="checkbox" checked={cfg.showBadge} onChange={e => patch({ showBadge: e.target.checked })} />Name / logo box (left)</label>
            {cfg.showBadge && <>
              <label className="text-xs font-semibold">Name<input value={cfg.badgeText} onChange={e => patch({ badgeText: e.target.value })} className={field} placeholder="e.g. Sri Venkateswara Swamy Temple" /></label>
              <div className="flex items-center gap-3 text-xs">
                <label className="inline-flex items-center gap-2 rounded-lg border border-slate-500/30 px-3 py-2 cursor-pointer"><ImagePlus size={14} />{cfg.badgeImageUrl ? 'Change logo' : 'Add logo'}<input type="file" accept="image/*" className="hidden" onChange={e => { upload(e.target.files?.[0], 'badge'); e.target.value = ''; }} /></label>
                {cfg.badgeImageUrl && <button onClick={() => patch({ badgeImageUrl: '' })} className="text-rose-500">Remove logo</button>}
                {uploading === 'badge' && <span className="flex items-center gap-1"><Loader2 size={13} className="animate-spin" />{pct}%</span>}
              </div>
            </>}
            <label className="flex items-center gap-2 text-sm font-semibold"><input type="checkbox" checked={cfg.showClock} onChange={e => patch({ showClock: e.target.checked })} />Clock and date (right)</label>
          </div>
          <div className="rounded-xl border border-slate-500/20 p-3 space-y-2">
            <label className="text-xs font-semibold">Scrolling line under the band (optional)<textarea value={cfg.crawlText} onChange={e => patch({ crawlText: e.target.value })} rows={2} className={field} placeholder="e.g. Annadanam daily 12 PM · Special pooja on Ekadasi · Donations accepted at the counter" /></label>
            <label className="text-xs font-semibold">Scroll speed · {cfg.crawlSpeed}<input type="range" min={30} max={250} value={cfg.crawlSpeed} onChange={e => patch({ crawlSpeed: +e.target.value })} className="block w-full mt-2" /></label>
          </div>
        </div>

        <div className="space-y-3">
          <div className="flex items-center justify-between">
            <p className="text-sm font-semibold">Band content (plays in turn)</p>
            <div className="flex gap-2">
              <button onClick={addText} className="inline-flex items-center gap-1 rounded-lg bg-slate-500/10 px-3 py-1.5 text-xs font-semibold"><Type size={13} />Add text</button>
              <label className="inline-flex items-center gap-1 rounded-lg bg-slate-500/10 px-3 py-1.5 text-xs font-semibold cursor-pointer">
                {uploading === 'item' ? <><Loader2 size={13} className="animate-spin" />{pct}%</> : <><Plus size={13} />Image / video</>}
                <input type="file" accept="image/*,video/*" className="hidden" disabled={!!uploading} onChange={e => { upload(e.target.files?.[0], 'item'); e.target.value = ''; }} />
              </label>
            </div>
          </div>
          {cfg.items.length === 0 && <p className="text-xs text-slate-500">Nothing yet: add a message, an image (sponsor banner, pooja timings) or a short video.</p>}
          {cfg.items.map((it, i) => (
            <div key={it.id} className="rounded-xl border border-slate-500/20 p-3 space-y-2">
              <div className="flex items-center gap-2 text-xs">
                <span className="inline-flex items-center gap-1 font-semibold">{it.type === 'TEXT' ? <Type size={13} /> : it.type === 'VIDEO' ? <Film size={13} /> : <ImagePlus size={13} />}{i + 1}. {it.type === 'TEXT' ? 'Message' : it.type === 'VIDEO' ? 'Video' : 'Image'}</span>
                <label className="ml-auto inline-flex items-center gap-1">Show for<input type="number" min={2} max={600} value={it.seconds} onChange={e => patchItem(it.id, { seconds: +e.target.value })} className="w-16 rounded border border-slate-500/30 bg-transparent px-1.5 py-1" />s</label>
                <button onClick={() => move(it.id, -1)} disabled={i === 0} className="p-1 disabled:opacity-30" aria-label="Move up"><ArrowUp size={14} /></button>
                <button onClick={() => move(it.id, 1)} disabled={i === cfg.items.length - 1} className="p-1 disabled:opacity-30" aria-label="Move down"><ArrowDown size={14} /></button>
                <button onClick={() => remove(it.id)} className="p-1 text-rose-500" aria-label="Remove"><Trash2 size={14} /></button>
              </div>
              {it.type === 'TEXT'
                ? <textarea value={it.text || ''} onChange={e => patchItem(it.id, { text: e.target.value })} rows={2} className={field} placeholder="e.g. Darshan timings 6:00 AM – 12:30 PM" />
                : it.type === 'VIDEO'
                  ? <video src={it.url} muted className="h-20 rounded bg-black" />
                  : <img src={it.url} alt="" className="h-20 rounded bg-black/30 object-contain" />}
            </div>
          ))}
          <p className="text-[11px] text-slate-500">Videos play muted inside the band; a video moves on when it ends or after its time, whichever comes first. Wide banners (about 6:1) fit the band best.</p>
        </div>
      </div>

      <div className="flex items-center gap-3">
        <button onClick={save} disabled={saving} className="inline-flex items-center gap-2 rounded-lg bg-rose-600 hover:bg-rose-500 disabled:opacity-50 text-white px-5 py-2.5 text-sm font-bold">{saving ? <Loader2 size={15} className="animate-spin" /> : <Save size={15} />}Save and publish</button>
        {notice && <span className="text-sm text-slate-400">{notice}</span>}
      </div>
    </div>
  );
};
