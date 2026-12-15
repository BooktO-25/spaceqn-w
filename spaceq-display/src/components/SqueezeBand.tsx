import React, { useEffect, useMemo, useRef, useState } from 'react';

/**
 * Squeeze Band (broadcast-style "L-band"). The main content shrinks into part of the screen
 * and an ad band fills the freed space:
 *   landscape: L (content top-right, band left + bottom) or Reverse L (content top-left)
 *   portrait:  Bottom card (content on top, ad card below) or Sandwich (header + content + band)
 * Always on, or in timed breaks (every N minutes for M seconds, by the wall clock so every
 * screen breaks together). The player moves its content into `content` via onSqueeze.
 */
export type SqueezeItem = { id: string; type: 'IMAGE' | 'TEXT'; contentId?: string; url?: string; title?: string; text?: string; seconds: number };
export type SqueezeConfig = {
  enabled: boolean;
  deviceIds: string[];
  shapeLandscape: 'L' | 'L_REVERSE';
  shapePortrait: 'BOTTOM_CARD' | 'SANDWICH';
  scale: number;              // content size, % of the screen (60–90)
  background: string;
  accent: string;
  textColor: string;
  headerText: string;
  headerImageUrl: string;
  showClock: boolean;
  items: SqueezeItem[];
  mode: 'ALWAYS' | 'BREAKS';
  everyMinutes: number;
  forSeconds: number;
};
export type Rect = { x: number; y: number; w: number; h: number };

export const emptySqueeze = (): SqueezeConfig => ({
  enabled: false, deviceIds: [], shapeLandscape: 'L', shapePortrait: 'BOTTOM_CARD', scale: 78,
  background: '#5b0f14', accent: '#f2b705', textColor: '#ffffff',
  headerText: 'Temple name', headerImageUrl: '', showClock: true,
  items: [{ id: 'welcome', type: 'TEXT', text: 'Sponsored by — your business here', seconds: 10 }],
  mode: 'ALWAYS', everyMinutes: 5, forSeconds: 30,
});

const clamp = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));

/** Where the content goes and where the band parts sit, in fractions of the screen. */
export function squeezeLayout(cfg: SqueezeConfig, portrait: boolean) {
  const s = clamp(cfg.scale || 78, 60, 90) / 100;
  if (!portrait) {
    const rev = cfg.shapeLandscape === 'L_REVERSE';
    return {
      shape: rev ? 'L_REVERSE' : 'L',
      content: { x: rev ? 0 : 1 - s, y: 0, w: s, h: s } as Rect,
      side: { x: rev ? s : 0, y: 0, w: 1 - s, h: s } as Rect,      // name / logo / clock column
      main: { x: 0, y: s, w: 1, h: 1 - s } as Rect,                   // rotating ads
      header: null as Rect | null,
    };
  }
  if (cfg.shapePortrait === 'SANDWICH') {
    const band = (1 - s) / 2;
    return {
      shape: 'SANDWICH',
      content: { x: (1 - s) / 2, y: band, w: s, h: s } as Rect,
      side: null as Rect | null,
      main: { x: 0, y: band + s, w: 1, h: band } as Rect,
      header: { x: 0, y: 0, w: 1, h: band } as Rect,
    };
  }
  return {
    shape: 'BOTTOM_CARD',
    content: { x: (1 - s) / 2, y: 0, w: s, h: s } as Rect,
    side: null as Rect | null,
    main: { x: 0, y: s, w: 1, h: 1 - s } as Rect,
    header: null as Rect | null,
  };
}

/** Timed breaks follow the wall clock: active for forSeconds at the start of every period. */
export function breakActive(cfg: SqueezeConfig, nowMs: number): boolean {
  if (cfg.mode !== 'BREAKS') return true;
  const period = clamp(cfg.everyMinutes || 5, 1, 240) * 60_000;
  const len = Math.min(clamp(cfg.forSeconds || 30, 5, 3600) * 1000, period);
  return nowMs % period < len;
}

const Clock: React.FC<{ size: number; color: string }> = ({ size, color }) => {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => { const t = setInterval(() => setNow(new Date()), 1000); return () => clearInterval(t); }, []);
  return (
    <div style={{ textAlign: 'center', color, lineHeight: 1.1 }}>
      <div style={{ fontSize: size, fontWeight: 800 }}>{now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</div>
      <div style={{ fontSize: size * 0.42, opacity: 0.85 }}>{now.toLocaleDateString([], { day: 'numeric', month: 'short' })}</div>
    </div>
  );
};

const around = (c: Rect): Rect[] => [
  { x: 0, y: 0, w: 1, h: c.y },
  { x: 0, y: c.y + c.h, w: 1, h: 1 - c.y - c.h },
  { x: 0, y: c.y, w: c.x, h: c.h },
  { x: c.x + c.w, y: c.y, w: 1 - c.x - c.w, h: c.h },
];

const px = (r: Rect, W: number, H: number): React.CSSProperties => ({
  position: 'absolute', left: Math.round(r.x * W), top: Math.round(r.y * H),
  width: Math.round((r.x + r.w) * W) - Math.round(r.x * W), height: Math.round((r.y + r.h) * H) - Math.round(r.y * H),
});

export const SqueezeBand: React.FC<{
  config: SqueezeConfig;
  stageSize: { width: number; height: number };
  /** Content rectangle while the band is showing, null when content is full screen. */
  onSqueeze?: (r: Rect | null) => void;
  /** An ad image finished its turn (for play counts). */
  onItemPlayed?: (item: SqueezeItem, ms: number) => void;
  /** Editor preview: ignore timed breaks. */
  forceActive?: boolean;
}> = ({ config, stageSize, onSqueeze, onItemPlayed, forceActive }) => {
  const W = stageSize.width, H = stageSize.height;
  const portrait = H > W;
  const L = useMemo(() => squeezeLayout(config, portrait), [config, portrait]);
  const [active, setActive] = useState(() => forceActive || breakActive(config, Date.now()));
  const items = useMemo(() => (config.items || []).filter(i => (i.type === 'TEXT' ? !!i.text?.trim() : !!i.url)), [config.items]);
  const [idx, setIdx] = useState(0);
  const shownAt = useRef(Date.now());
  const cb = useRef({ onSqueeze, onItemPlayed });
  cb.current = { onSqueeze, onItemPlayed };

  // Break timing.
  useEffect(() => {
    const check = () => setActive(forceActive || breakActive(config, Date.now()));
    check();
    const t = setInterval(check, 1000);
    return () => clearInterval(t);
  }, [config.mode, config.everyMinutes, config.forSeconds, forceActive]);

  // Tell the player where the content goes.
  const key = active ? JSON.stringify(L.content) : 'full';
  useEffect(() => { cb.current.onSqueeze?.(active ? L.content : null); }, [key]);
  useEffect(() => () => { cb.current.onSqueeze?.(null); }, []);

  // Rotate the ads while the band is showing; count each finished image turn.
  const current = items.length ? items[idx % items.length] : null;
  useEffect(() => {
    if (!active || !current) return;
    shownAt.current = Date.now();
    const secs = clamp(Number(current.seconds) || 8, 2, 600);
    const t = setTimeout(() => {
      if (current.type === 'IMAGE') cb.current.onItemPlayed?.(current, Date.now() - shownAt.current);
      setIdx(i => (i + 1) % Math.max(1, items.length));
    }, secs * 1000);
    return () => {
      clearTimeout(t);
      // Band closed (break over) mid-turn: still count what was on screen for 2 s or more.
      const ms = Date.now() - shownAt.current;
      if (current.type === 'IMAGE' && ms >= 2000 && ms < secs * 1000 - 50) cb.current.onItemPlayed?.(current, ms);
    };
  }, [active, idx, current?.id, items.length]);
  useEffect(() => { if (idx >= items.length) setIdx(0); }, [items.length, idx]);

  if (!W || !H) return null;
  const mainH = L.main.h * H;
  const textSize = Math.max(14, Math.round(Math.min(mainH * 0.28, W * 0.045)));
  const fade: React.CSSProperties = { opacity: active ? 1 : 0, transition: 'opacity .6s ease', pointerEvents: 'none' };
  const brand = (size: number) => (
    <>
      {config.headerImageUrl && <img src={config.headerImageUrl} alt="" style={{ maxHeight: size * 2.2, maxWidth: '80%', objectFit: 'contain' }} />}
      {config.headerText && <div style={{ fontWeight: 900, fontSize: size, lineHeight: 1.15, textAlign: 'center', color: config.accent }}>{config.headerText}</div>}
      {config.showClock && <Clock size={Math.round(size * 0.95)} color={config.textColor} />}
    </>
  );

  return (
    <div style={{ position: 'absolute', inset: 0, zIndex: 64, ...fade }}>
      <style>{`@keyframes sq-squeeze-in{from{opacity:0;transform:scale(.97)}to{opacity:1;transform:none}}`}</style>
      {/* Band background on the four sides of the content box (the content shows through the hole). */}
      {around(L.content).map((r, i) => r.w > 0.0005 && r.h > 0.0005 && <div key={i} style={{ ...px(r, W, H), background: config.background }} />)}
      <div style={{ ...px(L.content, W, H), boxShadow: `0 0 0 ${Math.max(2, Math.round(Math.min(W, H) * 0.004))}px ${config.accent}`, background: 'transparent' }} />
      {L.side && (
        <div style={{ ...px(L.side, W, H), display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: Math.round(H * 0.025), padding: '4%' }}>
          {brand(Math.round(Math.min(L.side.w * W * 0.13, H * 0.045)))}
        </div>
      )}
      {L.header && (
        <div style={{ ...px(L.header, W, H), display: 'flex', alignItems: 'center', justifyContent: 'center', gap: Math.round(W * 0.04), padding: '0 4%', borderBottom: `3px solid ${config.accent}` }}>
          {brand(Math.round(Math.min(L.header.h * H * 0.3, W * 0.06)))}
        </div>
      )}
      <div style={{ ...px(L.main, W, H), display: 'flex', alignItems: 'center', justifyContent: 'center', overflow: 'hidden', borderTop: `3px solid ${config.accent}` }}>
        {L.shape === 'BOTTOM_CARD' && (config.headerText || config.showClock) && (
          <div style={{ position: 'absolute', top: '4%', left: '4%', right: '4%', display: 'flex', justifyContent: 'space-between', alignItems: 'center', color: config.accent, fontWeight: 900, fontSize: Math.round(textSize * 0.6) }}>
            <span>{config.headerText}</span>
            {config.showClock && <Clock size={Math.round(textSize * 0.55)} color={config.textColor} />}
          </div>
        )}
        {current && (
          <div key={current.id + ':' + idx} style={{ position: 'absolute', inset: L.shape === 'BOTTOM_CARD' ? '22% 3% 4% 3%' : '5% 2%', display: 'flex', alignItems: 'center', justifyContent: 'center', animation: 'sq-squeeze-in .5s ease-out' }}>
            {current.type === 'TEXT'
              ? <span style={{ color: config.textColor, fontWeight: 800, fontSize: textSize, lineHeight: 1.2, textAlign: 'center', display: '-webkit-box', WebkitLineClamp: 3, WebkitBoxOrient: 'vertical', overflow: 'hidden' }}>{current.text}</span>
              : <img src={current.url} alt="" style={{ width: '100%', height: '100%', objectFit: 'contain' }} />}
          </div>
        )}
      </div>
    </div>
  );
};
