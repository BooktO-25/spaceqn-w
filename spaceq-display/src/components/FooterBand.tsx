import React, { useEffect, useMemo, useRef, useState } from 'react';

/**
 * News-channel style footer band: a name/logo box, a rotating content area (images,
 * videos or text cards) and a clock, with an optional scrolling crawl line underneath.
 * Drawn over the main content by the web player, the native player (/player-overlay)
 * and the Feature Editor preview.
 */
export type FooterItem = { id: string; type: 'IMAGE' | 'VIDEO' | 'TEXT'; url?: string; text?: string; seconds: number };
export type FooterConfig = {
  enabled: boolean;
  deviceIds: string[];
  position: 'BOTTOM' | 'TOP';
  height: number;            // % of screen height
  background: string;
  accent: string;
  textColor: string;
  badgeText: string;
  badgeImageUrl: string;
  showBadge: boolean;
  showClock: boolean;
  items: FooterItem[];
  crawlText: string;
  crawlSpeed: number;        // pixels per second
};

export const emptyFooter = (): FooterConfig => ({
  enabled: false, deviceIds: [], position: 'BOTTOM', height: 18,
  background: '#5b0f14', accent: '#f2b705', textColor: '#ffffff',
  badgeText: 'Temple name', badgeImageUrl: '', showBadge: true, showClock: true,
  items: [{ id: 'welcome', type: 'TEXT', text: 'Welcome · Darshan timings 6:00 AM – 12:30 PM, 4:00 PM – 8:30 PM', seconds: 10 }],
  crawlText: '', crawlSpeed: 90,
});

const clamp = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));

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

export const FooterBand: React.FC<{ config: FooterConfig; stageSize: { width: number; height: number } }> = ({ config, stageSize }) => {
  const items = useMemo(() => (config.items || []).filter(i => (i.type === 'TEXT' ? !!i.text?.trim() : !!i.url)), [config.items]);
  const [idx, setIdx] = useState(0);
  const timer = useRef<number | null>(null);
  const current = items.length ? items[idx % items.length] : null;

  // Advance after the item's seconds (a video also advances when it ends).
  useEffect(() => {
    if (timer.current) window.clearTimeout(timer.current);
    if (items.length < 2 || !current) return;
    const secs = clamp(Number(current.seconds) || 8, 2, 600);
    timer.current = window.setTimeout(() => setIdx(i => (i + 1) % items.length), secs * 1000);
    return () => { if (timer.current) window.clearTimeout(timer.current); };
  }, [idx, items.length, current?.id]);
  useEffect(() => { if (idx >= items.length) setIdx(0); }, [items.length, idx]);

  const bandH = Math.round(stageSize.height * clamp(config.height || 18, 6, 40) / 100);
  const crawl = (config.crawlText || '').trim();
  const crawlH = crawl ? Math.round(bandH * 0.3) : 0;
  const mainH = bandH - crawlH;
  const boxW = Math.round(mainH * 2.2);
  const textSize = Math.max(12, Math.round(mainH * 0.3));
  const top = config.position === 'TOP';
  const crawlDuration = crawl ? Math.max(6, (stageSize.width + crawl.length * crawlH * 0.55) / clamp(config.crawlSpeed || 90, 20, 400)) : 0;

  return (
    <div style={{ position: 'absolute', left: 0, right: 0, [top ? 'top' : 'bottom']: 0, height: bandH, zIndex: 65, display: 'flex', flexDirection: 'column', pointerEvents: 'none', fontFamily: 'inherit', boxShadow: top ? '0 6px 18px rgba(0,0,0,.35)' : '0 -6px 18px rgba(0,0,0,.35)' }}>
      <style>{`@keyframes sq-footer-crawl{from{transform:translateX(${stageSize.width}px)}to{transform:translateX(-100%)}}@keyframes sq-footer-in{from{opacity:0;transform:translateY(8%)}to{opacity:1;transform:none}}`}</style>
      <div style={{ height: mainH, display: 'flex', background: config.background, borderTop: top ? 'none' : `${Math.max(2, Math.round(bandH * 0.03))}px solid ${config.accent}`, borderBottom: top ? `${Math.max(2, Math.round(bandH * 0.03))}px solid ${config.accent}` : 'none' }}>
        {config.showBadge && (config.badgeText || config.badgeImageUrl) && (
          <div style={{ width: boxW, flex: 'none', background: config.accent, color: config.background, display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 8, padding: '0 10px', clipPath: 'polygon(0 0,100% 0,88% 100%,0 100%)' }}>
            {config.badgeImageUrl && <img src={config.badgeImageUrl} alt="" style={{ height: mainH * 0.78, maxWidth: boxW * 0.42, objectFit: 'contain' }} />}
            {config.badgeText && <span style={{ fontWeight: 900, fontSize: Math.round(textSize * 0.78), lineHeight: 1.1, textAlign: 'center', paddingRight: boxW * 0.08 }}>{config.badgeText}</span>}
          </div>
        )}
        <div style={{ flex: 1, minWidth: 0, position: 'relative', overflow: 'hidden', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
          {current && (
            <div key={current.id + ':' + idx} style={{ position: 'absolute', inset: 0, display: 'flex', alignItems: 'center', justifyContent: 'center', animation: 'sq-footer-in .5s ease-out' }}>
              {current.type === 'TEXT' && (
                <span style={{ color: config.textColor, fontWeight: 800, fontSize: textSize, lineHeight: 1.15, padding: '0 3%', textAlign: 'center', display: '-webkit-box', WebkitLineClamp: 2, WebkitBoxOrient: 'vertical', overflow: 'hidden' }}>{current.text}</span>
              )}
              {current.type === 'IMAGE' && <img src={current.url} alt="" style={{ width: '100%', height: '100%', objectFit: 'contain' }} />}
              {current.type === 'VIDEO' && (
                <video src={current.url} autoPlay muted playsInline loop={items.length < 2}
                  onEnded={() => setIdx(i => (i + 1) % Math.max(1, items.length))}
                  style={{ width: '100%', height: '100%', objectFit: 'contain' }} />
              )}
            </div>
          )}
        </div>
        {config.showClock && (
          <div style={{ width: Math.round(mainH * 1.9), flex: 'none', display: 'flex', alignItems: 'center', justifyContent: 'center', background: 'rgba(0,0,0,.25)' }}>
            <Clock size={Math.round(textSize * 0.95)} color={config.textColor} />
          </div>
        )}
      </div>
      {crawl && (
        <div style={{ height: crawlH, background: config.accent, color: config.background, overflow: 'hidden', display: 'flex', alignItems: 'center', whiteSpace: 'nowrap' }}>
          <span style={{ display: 'inline-block', fontWeight: 800, fontSize: Math.round(crawlH * 0.62), paddingLeft: 20, animation: `sq-footer-crawl ${crawlDuration}s linear infinite` }}>{crawl}</span>
        </div>
      )}
    </div>
  );
};
