import React from 'react';
import { Check, Palette } from 'lucide-react';
import { CMS_THEMES, CmsTheme } from '../lib/cmsThemes';

function mix(a: string, b: string, t: number) {
  const p = (h: string) => { const n = parseInt(h.slice(1), 16); return [(n >> 16) & 255, (n >> 8) & 255, n & 255]; };
  const x = p(a), y = p(b);
  return '#' + x.map((v, i) => Math.round(v + (y[i] - v) * t).toString(16).padStart(2, '0')).join('');
}

/** A tiny picture of the dashboard in this theme: sidebar, header, a card and a button. */
const Preview: React.FC<{ t: CmsTheme }> = ({ t }) => {
  const surface = mix(t.text, t.bg, 0.935);
  const raised = mix(t.text, t.bg, 0.87);
  const line = mix(t.text, t.bg, 0.79);
  const muted = mix(t.text, t.bg, 0.43);
  return (
    <div className="relative h-32 rounded-xl overflow-hidden flex" style={{ background: t.bg, border: `1px solid ${line}`, fontFamily: t.font ? `"${t.font.family}", sans-serif` : undefined }}>
      <div className="w-14 h-full p-2 space-y-1.5" style={{ background: surface, borderRight: `1px solid ${line}` }}>
        <div className="h-2 rounded" style={{ background: t.accent, width: '70%' }} />
        {[0, 1, 2, 3].map(i => <div key={i} className="h-1.5 rounded" style={{ background: i === 1 ? t.accent : line, opacity: i === 1 ? 0.9 : 1 }} />)}
      </div>
      <div className="flex-1 p-2.5 space-y-2 min-w-0">
        <div className="flex items-center justify-between">
          <span className="text-[11px] font-bold truncate" style={{ color: t.text }}>Dashboard</span>
          <span className="w-4 h-4 rounded-full" style={{ background: t.accent2 || t.accent }} />
        </div>
        <div className="rounded-lg p-2" style={{ background: raised, border: `1px solid ${line}` }}>
          <div className="text-[9px]" style={{ color: muted }}>Screens online</div>
          <div className="text-base font-extrabold leading-tight" style={{ color: t.text }}>8 / 8</div>
        </div>
        <div className="flex gap-1.5">
          <span className="text-[9px] font-bold rounded-md px-2 py-1" style={{ background: t.accent, color: '#fff' }}>Publish</span>
          <span className="text-[9px] font-semibold rounded-md px-2 py-1" style={{ color: t.accent2 || t.accent, border: `1px solid ${line}` }}>Preview</span>
        </div>
      </div>
    </div>
  );
};

export const ThemesView: React.FC<{ current: string; onApply: (id: string) => void }> = ({ current, onApply }) => (
  <div className="p-4 md:p-8 max-w-6xl mx-auto">
    <div className="flex items-center gap-2 mb-1">
      <Palette className="w-5 h-5 text-indigo-400" />
      <h1 className="text-2xl font-bold">Themes</h1>
    </div>
    <p className="text-sm text-slate-400 mb-6">Pick a look for your dashboard. It changes only this browser's CMS, never what the TVs show.</p>
    <div className="grid gap-4 grid-cols-1 sm:grid-cols-2 lg:grid-cols-3">
      {CMS_THEMES.map(t => {
        const active = t.id === current;
        return (
          <button key={t.id} type="button" onClick={() => onApply(t.id)}
            className={`text-left rounded-2xl border p-3 transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 ${active ? 'border-indigo-500 bg-slate-900' : 'border-slate-800 bg-slate-900/60 hover:border-slate-600'}`}>
            <Preview t={t} />
            <div className="mt-3 flex items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="font-semibold text-slate-100">{t.name}</div>
                <div className="text-xs text-slate-400 mt-0.5">{t.note}</div>
              </div>
              {active
                ? <span className="shrink-0 inline-flex items-center gap-1 rounded-full bg-indigo-600 text-white text-[11px] font-bold px-2 py-1"><Check className="w-3 h-3" />In use</span>
                : <span className="shrink-0 rounded-full border border-slate-700 text-slate-300 text-[11px] font-semibold px-2 py-1">Apply</span>}
            </div>
          </button>
        );
      })}
    </div>
  </div>
);
