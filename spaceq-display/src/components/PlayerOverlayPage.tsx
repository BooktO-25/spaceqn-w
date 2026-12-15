import React, { useEffect, useState } from 'react';
import { FeatureOverlays, NO_OVERLAYS, OverlayConfigs } from './FeatureOverlays';

/**
 * /player-overlay — used only by the native SpaceQ Player. It sits in a transparent
 * WebView on top of the video/image and draws the Feature Editor overlays (ticker,
 * frame, cube, mascot, QR). The app sends the settings from its manifest with
 * window.__spaceqOverlay(json); nothing is fetched here, so it keeps running offline.
 */
type Payload = OverlayConfigs & { qrUrl?: string };
declare global {
  interface Window {
    __spaceqOverlay?: (raw: Payload | string | null) => void;
    /** Native player bridge (SpaceQ Player v1.2.40+). */
    SpaceQOverlay?: { squeeze?: (x: number, y: number, w: number, h: number) => void; bandPlayed?: (contentId: string, title: string, ms: number) => void };
  }
}

// Defined at load (not in an effect) so the app can call it the moment the page finishes loading.
let latest: Payload = { ...NO_OVERLAYS, qrUrl: '' };
const listeners = new Set<(p: Payload) => void>();
window.__spaceqOverlay = raw => {
  try {
    const p = (typeof raw === 'string' ? JSON.parse(raw) : raw) || {};
    latest = { scrolling: p.scrolling || null, frame: p.frame || null, cube: p.cube || null, mascot: p.mascot || null, qr: p.qr || null, footer: p.footer || null, squeeze: p.squeeze || null, qrUrl: typeof p.qrUrl === 'string' ? p.qrUrl : '' };
    listeners.forEach(l => l(latest));
  } catch { /* keep the last good overlays */ }
};

export const PlayerOverlayPage: React.FC = () => {
  const [payload, setPayload] = useState<Payload>(latest);
  const [size, setSize] = useState({ width: window.innerWidth, height: window.innerHeight });

  useEffect(() => {
    listeners.add(setPayload);
    setPayload(latest);
    const onResize = () => setSize({ width: window.innerWidth, height: window.innerHeight });
    window.addEventListener('resize', onResize);
    // Transparent page: the player's video shows through everywhere the overlays don't draw.
    const st = document.createElement('style');
    st.textContent = 'html,body,#root{background:transparent!important;margin:0;overflow:hidden}';
    document.head.appendChild(st);
    return () => { listeners.delete(setPayload); window.removeEventListener('resize', onResize); st.remove(); };
  }, []);

  return (
    <div style={{ position: 'fixed', inset: 0, overflow: 'hidden', pointerEvents: 'none', color: '#fff' }}>
      <FeatureOverlays configs={payload} qrUrl={payload.qrUrl || ''} stageSize={size}
        onSqueeze={r => { try { r ? window.SpaceQOverlay?.squeeze?.(r.x, r.y, r.w, r.h) : window.SpaceQOverlay?.squeeze?.(0, 0, 1, 1); } catch { /* old player */ } }}
        onBandPlayed={(it, ms) => { if (it.contentId) try { window.SpaceQOverlay?.bandPlayed?.(it.contentId, it.title || '', ms); } catch { /* old player */ } }} />
    </div>
  );
};
