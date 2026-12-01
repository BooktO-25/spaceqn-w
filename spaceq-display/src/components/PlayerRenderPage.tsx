import React, { useEffect, useState } from 'react';
import { PageContent } from '../types';
import { PageContentRenderer } from './PageContentRenderer';

/**
 * /player-render — used only inside the native SpaceQ Player's WebView.
 * The app loads this page once and keeps it alive, then shows CMS-built pages
 * by calling window.__spaceqRender(pageJson). Nothing is fetched here, so a page
 * the player already has keeps rendering when the internet is down.
 */
declare global {
  interface Window {
    __spaceqRender?: (page: PageContent | string | null) => void;
    SpaceQPlayer?: { onReady?: () => void; onRendered?: (ok: boolean) => void };
  }
}

export const PlayerRenderPage: React.FC = () => {
  const [page, setPage] = useState<PageContent | null>(null);
  const [seq, setSeq] = useState(0);

  useEffect(() => {
    window.__spaceqRender = raw => {
      try {
        const next = typeof raw === 'string' ? (JSON.parse(raw) as PageContent) : raw;
        setPage(next);
        setSeq(s => s + 1);
      } catch {
        try { window.SpaceQPlayer?.onRendered?.(false); } catch {}
      }
    };
    try { window.SpaceQPlayer?.onReady?.(); } catch {}
    return () => { delete window.__spaceqRender; };
  }, []);

  // Tell the app once the new page has been painted, so it can swap layers without a blank frame.
  useEffect(() => {
    if (!seq) return;
    const id = requestAnimationFrame(() => requestAnimationFrame(() => {
      try { window.SpaceQPlayer?.onRendered?.(Boolean(page)); } catch {}
    }));
    return () => cancelAnimationFrame(id);
  }, [seq, page]);

  return (
    <div style={{ position: 'fixed', inset: 0, background: '#000', overflow: 'hidden' }}>
      {page && <PageContentRenderer key={seq} page={page} />}
    </div>
  );
};
