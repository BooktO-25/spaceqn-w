import React, { useEffect, useRef, useState } from 'react';
import { collection, doc, onSnapshot, query, setDoc, where } from 'firebase/firestore';
import { db } from '../lib/firebase';
import { uploadToCloudinary } from '../lib/cloudinary';
import { Device } from '../types';
import { ArrowDown, ArrowUp, Globe2, ImagePlus, Loader2, Minimize2, Monitor, Save, Trash2, Type } from 'lucide-react';
import { SqueezeBand, SqueezeConfig, SqueezeItem, emptySqueeze, squeezeLayout } from './SqueezeBand';

type Scope = 'GLOBAL' | 'DEVICES';
const PRESETS = [
  { name: 'Temple maroon & gold', background: '#5b0f14', accent: '#f2b705', textColor: '#ffffff' },
  { name: 'Saffron', background: '#b34700', accent: '#ffe08a', textColor: '#ffffff' },
  { name: 'Royal blue', background: '#0b2a6b', accent: '#ffcc33', textColor: '#ffffff' },
  { name: 'Broadcast black', background: '#111111', accent: '#e10600', textColor: '#ffffff' },
];
const uid = () => Math.random().toString(36).slice(2, 10);

/** Feature Editor → Squeeze Band (L-band). */
export const SqueezeEditor: React.FC<{ businessId: string; devices: Device[]; darkMode: boolean }> = ({ businessId, devices, darkMode }) => {
  const [scope, setScope] = useState<Scope>('GLOBAL');
  const [globalCfg, setGlobalCfg] = useState<SqueezeConfig>(emptySqueeze());
  const [deviceCfg, setDeviceCfg] = useState<SqueezeConfig>(emptySqueeze());
  const [cfg, setCfg] = useState<SqueezeConfig>(emptySqueeze());
  const [images, setImages] = useState<{ id: string; title: string; url: string }[]>([]);
  const [picking, setPicking] = useState(false);
  const [previewPortrait, setPreviewPortrait] = useState(false);
  const [saving, setSaving] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [pct, setPct] = useState(0);
  const [notice, setNotice] = useState('');
  const previewRef = useRef<HTMLDivElement>(null);
  const [pw, setPw] = useState(640);
  const panel = darkMode ? 'bg-slate-900 border-slate-800 text-slate-100' : 'bg-white border-gray-200 text-gray-900';
  const field = 'block w-full mt-1 rounded-lg bg-transparent border border-slate-500/30 p-2 text-sm';

  useEffect(() => {
    if (!businessId) return;
    const norm = (v: any): SqueezeConfig => ({ ...emptySqueeze(), ...(v || {}), items: Array.isArray(v?.items) ? v.items : emptySqueeze().items });
    const a = onSnapshot(doc(db, 'scrollingMessages', businessId), s => setGlobalCfg(norm(s.exists() ? s.data().squeeze : null)));
    const b = onSnapshot(doc(db, 'scrollingMessages', businessId + '_devices'), s => setDeviceCfg(norm(s.exists() ? s.data().squeeze : null)));
    const c = onSnapshot(query(collection(db, 'contents'), where('businessId', '==', businessId)), s =>
      setImages(s.docs.map(d => ({ id: d.id, ...(d.data() as any) })).filter((x: any) => x.type === 'IMAGE' && x.url).map((x: any) => ({ id: x.id, title: x.title || 'Image', url: x.url }))));
    return () => { a(); b(); c(); };
  }, [businessId]);
  useEffect(() => setCfg(scope === 'GLOBAL' ? globalCfg : deviceCfg), [scope, globalCfg, deviceCfg]);
  useEffect(() => {
    const el = previewRef.current; if (!el) return;
    const ro = new ResizeObserver(() => setPw(el.clientWidth)); ro.observe(el); return () => ro.disconnect();
  }, []);

  const patch = (p: Partial<SqueezeConfig>) => setCfg(c => ({ ...c, ...p }));
  const patchItem = (id: string, p: Partial<SqueezeItem>) => setCfg(c => ({ ...c, items: c.items.map(i => (i.id === id ? { ...i, ...p } : i)) }));
  const move = (id: string, d: -1 | 1) => setCfg(c => {
    const a = [...c.items]; const i = a.findIndex(x => x.id === id); const j = i + d;
    if (i < 0 || j < 0 || j >= a.length) return c; [a[i], a[j]] = [a[j], a[i]]; return { ...c, items: a };
  });

  const uploadLogo = async (file?: File) => {
    if (!file) return;
    if (!file.type.startsWith('image/')) { setNotice('Choose an image for the logo.'); return; }
    setUploading(true); setPct(0);
    try { const r = await uploadToCloudinary(file, setPct); patch({ headerImageUrl: r.url }); setNotice('Logo uploaded. Press Save to publish.'); }
    catch (e: any) { setNotice(e?.message || 'Upload failed.'); }
    finally { setUploading(false); }
  };

  const save = async () => {
    if (scope === 'DEVICES' && !cfg.deviceIds.length) { setNotice('Select at least one display.'); return; }
    setSaving(true); setNotice('');
    try {
      const id = scope === 'GLOBAL' ? businessId : businessId + '_devices';
      const clean = { ...cfg, deviceIds: scope === 'GLOBAL' ? [] : cfg.deviceIds, items: cfg.items.map(i => ({ ...i, seconds: Math.min(600, Math.max(2, Number(i.seconds) || 8)) })) };
      await setDoc(doc(db, 'scrollingMessages', id), { businessId, squeeze: clean, updatedAt: new Date().toISOString() }, { merge: true });
      setNotice('Squeeze Band saved. Screens update within about a minute.');
    } catch (e: any) { setNotice(e?.message || 'Could not save.'); }
    finally { setSaving(false); }
  };

  const pvW = previewPortrait ? Math.min(pw, 300) : pw;
  const pvH = previewPortrait ? Math.round(pvW * 16 / 9) : Math.round(pvW * 9 / 16);
  const c = squeezeLayout(cfg, previewPortrait).content;

  return (
    <div className={`rounded-2xl border p-5 space-y-5 ${panel}`}>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="font-bold flex items-center gap-2"><Minimize2 size={18} />Squeeze Band (L-band)</h2>
          <p className="text-xs text-slate-500">Like a sports broadcast: the content shrinks into a corner and your ad band fills the space. Nothing is covered.</p>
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
              {d.name} <span className="text-[11px] text-slate-500">{d.orientation === 'PORTRAIT' ? 'vertical' : 'horizontal'}</span>
            </label>
          ))}
        </div>
      )}

      <div>
        <div className="flex items-center justify-between mb-2">
          <p className="text-sm font-semibold">Live preview</p>
          <div className="flex gap-1 text-xs">
            <button onClick={() => setPreviewPortrait(false)} className={`px-3 py-1 rounded-lg ${!previewPortrait ? 'bg-rose-600 text-white' : 'bg-slate-500/10'}`}>Horizontal screen</button>
            <button onClick={() => setPreviewPortrait(true)} className={`px-3 py-1 rounded-lg ${previewPortrait ? 'bg-rose-600 text-white' : 'bg-slate-500/10'}`}>Vertical screen</button>
          </div>
        </div>
        <div ref={previewRef} className="w-full">
          <div className="relative overflow-hidden rounded-xl border border-slate-500/20 mx-auto bg-black" style={{ width: pvW, height: pvH }}>
            <div className="absolute flex items-center justify-center text-slate-300 text-xs font-semibold transition-all duration-500"
              style={cfg.enabled ? { left: `${c.x * 100}%`, top: `${c.y * 100}%`, width: `${c.w * 100}%`, height: `${c.h * 100}%`, background: 'linear-gradient(135deg,#3a4a6a,#1a2236)' } : { inset: 0, background: 'linear-gradient(135deg,#3a4a6a,#1a2236)' }}>
              Main content keeps playing here
            </div>
            {cfg.enabled && <SqueezeBand config={cfg} stageSize={{ width: pvW, height: pvH }} forceActive />}
          </div>
        </div>
      </div>

      <div className="grid gap-5 lg:grid-cols-2">
        <div className="space-y-4">
          <p className="text-sm font-semibold">Shape</p>
          <div className="grid grid-cols-2 gap-3">
            <label className="text-xs font-semibold">Horizontal screens<select value={cfg.shapeLandscape} onChange={e => patch({ shapeLandscape: e.target.value as SqueezeConfig['shapeLandscape'] })} className={field}>
              <option value="L">L: content top-right, band left + bottom</option>
              <option value="L_REVERSE">Reverse L: content top-left, band right + bottom</option>
            </select></label>
            <label className="text-xs font-semibold">Vertical screens<select value={cfg.shapePortrait} onChange={e => patch({ shapePortrait: e.target.value as SqueezeConfig['shapePortrait'] })} className={field}>
              <option value="BOTTOM_CARD">Bottom card: content on top, ad card below</option>
              <option value="SANDWICH">Sandwich: name on top, content, ads below</option>
            </select></label>
          </div>
          <label className="text-xs font-semibold block">Content size while squeezed · {cfg.scale}%<input type="range" min={60} max={90} value={cfg.scale} onChange={e => patch({ scale: +e.target.value })} className="block w-full mt-2" /></label>

          <p className="text-sm font-semibold">When</p>
          <div className="flex gap-2">
            <button onClick={() => patch({ mode: 'ALWAYS' })} className={`px-3 py-2 rounded-lg text-sm ${cfg.mode === 'ALWAYS' ? 'bg-rose-600 text-white' : 'bg-slate-500/10'}`}>Always on</button>
            <button onClick={() => patch({ mode: 'BREAKS' })} className={`px-3 py-2 rounded-lg text-sm ${cfg.mode === 'BREAKS' ? 'bg-rose-600 text-white' : 'bg-slate-500/10'}`}>Timed breaks</button>
          </div>
          {cfg.mode === 'BREAKS' && (
            <div className="grid grid-cols-2 gap-3">
              <label className="text-xs font-semibold">Every (minutes)<input type="number" min={1} max={240} value={cfg.everyMinutes} onChange={e => patch({ everyMinutes: +e.target.value })} className={field} /></label>
              <label className="text-xs font-semibold">For (seconds)<input type="number" min={5} max={3600} value={cfg.forSeconds} onChange={e => patch({ forSeconds: +e.target.value })} className={field} /></label>
              <p className="col-span-2 text-[11px] text-slate-500">All screens break at the same moment (by the clock). Content returns to full screen after each break.</p>
            </div>
          )}

          <p className="text-sm font-semibold">Look</p>
          <div className="flex flex-wrap gap-2">
            {PRESETS.map(p => (
              <button key={p.name} onClick={() => patch({ background: p.background, accent: p.accent, textColor: p.textColor })} className="flex items-center gap-2 rounded-lg border border-slate-500/30 px-2.5 py-1.5 text-xs">
                <span className="w-4 h-4 rounded" style={{ background: `linear-gradient(135deg,${p.background} 50%,${p.accent} 50%)` }} />{p.name}
              </button>
            ))}
          </div>
          <div className="grid grid-cols-3 gap-3">
            <label className="text-xs font-semibold">Band<input type="color" value={cfg.background} onChange={e => patch({ background: e.target.value })} className="block w-full h-10 mt-1 rounded" /></label>
            <label className="text-xs font-semibold">Accent<input type="color" value={cfg.accent} onChange={e => patch({ accent: e.target.value })} className="block w-full h-10 mt-1 rounded" /></label>
            <label className="text-xs font-semibold">Text<input type="color" value={cfg.textColor} onChange={e => patch({ textColor: e.target.value })} className="block w-full h-10 mt-1 rounded" /></label>
          </div>
          <label className="text-xs font-semibold block">Name (temple / venue)<input value={cfg.headerText} onChange={e => patch({ headerText: e.target.value })} className={field} /></label>
          <div className="flex items-center gap-3 text-xs">
            <label className="inline-flex items-center gap-2 rounded-lg border border-slate-500/30 px-3 py-2 cursor-pointer"><ImagePlus size={14} />{cfg.headerImageUrl ? 'Change logo' : 'Add logo'}<input type="file" accept="image/*" className="hidden" onChange={e => { uploadLogo(e.target.files?.[0]); e.target.value = ''; }} /></label>
            {cfg.headerImageUrl && <button onClick={() => patch({ headerImageUrl: '' })} className="text-rose-500">Remove logo</button>}
            {uploading && <span className="flex items-center gap-1"><Loader2 size={13} className="animate-spin" />{pct}%</span>}
            <label className="ml-auto flex items-center gap-2"><input type="checkbox" checked={cfg.showClock} onChange={e => patch({ showClock: e.target.checked })} />Clock</label>
          </div>
        </div>

        <div className="space-y-3">
          <div className="flex items-center justify-between">
            <p className="text-sm font-semibold">Ads in the band (play in turn)</p>
            <div className="flex gap-2">
              <button onClick={() => setCfg(c => ({ ...c, items: [...c.items, { id: uid(), type: 'TEXT', text: '', seconds: 10 }] }))} className="inline-flex items-center gap-1 rounded-lg bg-slate-500/10 px-3 py-1.5 text-xs font-semibold"><Type size={13} />Add text</button>
              <button onClick={() => setPicking(p => !p)} className="inline-flex items-center gap-1 rounded-lg bg-slate-500/10 px-3 py-1.5 text-xs font-semibold"><ImagePlus size={13} />Add image from Media Assets</button>
            </div>
          </div>
          {picking && (
            <div className="rounded-xl border border-slate-500/20 p-2 max-h-64 overflow-y-auto grid grid-cols-3 gap-2">
              {images.length === 0 && <p className="col-span-3 text-xs text-slate-500 p-2">No images yet. Upload sponsor images in Media Assets first.</p>}
              {images.map(im => (
                <button key={im.id} onClick={() => { setCfg(c => ({ ...c, items: [...c.items, { id: uid(), type: 'IMAGE', contentId: im.id, url: im.url, title: im.title, seconds: 10 }] })); setPicking(false); }} className="text-left rounded-lg border border-slate-500/20 p-1 hover:border-rose-500">
                  <img src={im.url} alt="" className="w-full h-16 object-contain bg-black/30 rounded" />
                  <span className="block text-[11px] truncate mt-1">{im.title}</span>
                </button>
              ))}
            </div>
          )}
          {cfg.items.map((it, i) => (
            <div key={it.id} className="rounded-xl border border-slate-500/20 p-3 space-y-2">
              <div className="flex items-center gap-2 text-xs">
                <span className="font-semibold truncate">{i + 1}. {it.type === 'TEXT' ? 'Message' : it.title || 'Image'}</span>
                <label className="ml-auto inline-flex items-center gap-1">Show for<input type="number" min={2} max={600} value={it.seconds} onChange={e => patchItem(it.id, { seconds: +e.target.value })} className="w-16 rounded border border-slate-500/30 bg-transparent px-1.5 py-1" />s</label>
                <button onClick={() => move(it.id, -1)} disabled={i === 0} className="p-1 disabled:opacity-30" aria-label="Move up"><ArrowUp size={14} /></button>
                <button onClick={() => move(it.id, 1)} disabled={i === cfg.items.length - 1} className="p-1 disabled:opacity-30" aria-label="Move down"><ArrowDown size={14} /></button>
                <button onClick={() => setCfg(c => ({ ...c, items: c.items.filter(x => x.id !== it.id) }))} className="p-1 text-rose-500" aria-label="Remove"><Trash2 size={14} /></button>
              </div>
              {it.type === 'TEXT'
                ? <textarea value={it.text || ''} onChange={e => patchItem(it.id, { text: e.target.value })} rows={2} className={field} placeholder="e.g. Today's annadanam sponsored by Sri Lakshmi Jewellers" />
                : <img src={it.url} alt="" className="h-20 rounded bg-black/30 object-contain" />}
            </div>
          ))}
          <p className="text-[11px] text-slate-500">Images come from Media Assets, so each sponsor's plays are counted in Metrics and on their client report. Wide images fit the bottom band best; text messages need no design.</p>
        </div>
      </div>

      <div className="flex items-center gap-3">
        <button onClick={save} disabled={saving} className="inline-flex items-center gap-2 rounded-lg bg-rose-600 hover:bg-rose-500 disabled:opacity-50 text-white px-5 py-2.5 text-sm font-bold">{saving ? <Loader2 size={15} className="animate-spin" /> : <Save size={15} />}Save and publish</button>
        {notice && <span className="text-sm text-slate-400">{notice}</span>}
      </div>
    </div>
  );
};
