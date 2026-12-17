import React, { useState, useEffect, useRef } from 'react';
import { Playlist, ContentItem } from '../types';
import { Tv } from 'lucide-react';
import { toYouTubeEmbedUrl } from '../lib/youtubeEmbed';
import { optimizeMediaUrl, cacheBustMediaUrl } from '../lib/mediaOptimize';
import { PageContentRenderer } from './PageContentRenderer';

interface PlayerPaneProps {
  playlist?: Playlist;
  contents: ContentItem[];
  /** Reports the currently-showing slide up to a parent that wants to show
   * a status ticker (only the dashboard preview chrome uses this). */
  onStatusChange?: (status: { index: number; total: number; title: string; durationSeconds: number }) => void;
  /** Visual label shown in a small corner badge — used in split layouts so
   * each zone is identifiable at a glance ("Zone 1", "Zone 2", ...). */
  zoneLabel?: string;
  /** Fires whenever a new content item actually becomes the active item —
   * used by the real kiosk to record playback telemetry. Not used by the
   * dashboard preview. */
  onPlaybackStart?: (event: { contentId: string; title: string; durationSeconds: number }) => void;
  /** Fires once for EVERY playlist slot that starts (every zone, and also when the
   * same asset repeats, e.g. a one-item playlist). Used for the per-asset play log. */
  onAssetPlay?: (event: { contentId: string; title: string; durationSeconds: number }) => void;
  /** 0 = muted (default), otherwise 0–1. Browsers may block sound until someone clicks the page. */
  volume?: number;
}

// 1x1 black pixel: stops the browser/WebView drawing its own white play-icon placeholder.
const BLANK_POSTER = 'data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7';

// Signage video must never sit paused or stalled: retry play, and reload after errors/real stalls.
// Returns a cleanup (React 19 callback-ref cleanup). When the slot changes, React removes the
// old <video>; without this cleanup the 'pause' handler restarted the removed video, so every
// past slot kept decoding off-screen until the TV ran out of hardware decoders and went black.
function keepVideoPlaying(v: HTMLVideoElement | null) {
  if (!v) return;
  const ac = new AbortController();
  const on = (ev: string, fn: () => void) => v.addEventListener(ev, fn, { signal: ac.signal });
  const timers = new Set<number>();
  const later = (fn: () => void, ms: number) => {
    const id = window.setTimeout(() => { timers.delete(id); if (v.isConnected) fn(); }, ms);
    timers.add(id);
    return id;
  };
  const play = () => { if (v.isConnected) v.play().catch(() => {}); };
  const reload = () => { try { v.load(); } catch {} play(); };
  let stallTimer: number | undefined;
  on('loadeddata', play);
  on('canplay', play);
  on('pause', () => { if (!v.ended) later(play, 300); });
  on('error', () => { later(reload, 3000); });
  // 'stalled' also fires while playback continues from buffer, so only reload if the
  // picture really stopped moving.
  on('stalled', () => {
    if (stallTimer !== undefined) { window.clearTimeout(stallTimer); timers.delete(stallTimer); }
    const t = v.currentTime;
    stallTimer = later(() => { if (v.currentTime === t) reload(); }, 8000);
  });
  on('playing', () => { if (stallTimer !== undefined) { window.clearTimeout(stallTimer); timers.delete(stallTimer); } });
  return () => {
    ac.abort();
    timers.forEach(id => window.clearTimeout(id));
    timers.clear();
    // Release the decoder and stop the download for the removed video.
    try { v.pause(); v.removeAttribute('src'); v.load(); } catch {}
  };
}

export const PlayerPane: React.FC<PlayerPaneProps> = ({ playlist, contents, onStatusChange, zoneLabel, onPlaybackStart, onAssetPlay, volume = 0 }) => {
  const [currentIndex, setCurrentIndex] = useState(0);
  const [playbackOrder, setPlaybackOrder] = useState<number[]>([]);
  const [orderCursor, setOrderCursor] = useState(0);
  // Increments every time the auto-advance timer fires, so a repeat of the same asset still counts as a new play.
  const [playSeq, setPlaySeq] = useState(0);

  const playlistItems = playlist?.items || [];

  const buildPlaybackOrder = (length: number, shuffle: boolean): number[] => {
    const order = Array.from({ length }, (_, i) => i);
    if (!shuffle) return order;
    for (let i = order.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [order[i], order[j]] = [order[j], order[i]];
    }
    return order;
  };
  const activeIndex = playlistItems.length > 0 ? Math.min(currentIndex, playlistItems.length - 1) : 0;
  const activePlaylistItem = playlistItems[activeIndex];
  const candidateContent = contents.find(c => c.id === activePlaylistItem?.contentId);

  // Keep the last renderable frame alive while Firestore is delivering the
  // newly referenced content. Playlist and content documents arrive on
  // separate listeners, so briefly having no matching ContentItem is normal.
  // Rendering a "Syncing..." screen during that gap causes visible flicker.
  const displayedContentRef = useRef<ContentItem | null>(null);
  const [displayedContent, setDisplayedContent] = useState<ContentItem | null>(null);

  useEffect(() => {
    if (candidateContent) {
      displayedContentRef.current = candidateContent;
      setDisplayedContent(candidateContent);
    } else if (playlistItems.length === 0) {
      displayedContentRef.current = null;
      setDisplayedContent(null);
    }
  }, [candidateContent?.id, candidateContent?.updatedAt, playlistItems.length]);

  // Use the stable displayed content while a new asset is being delivered.
  const activeContent = displayedContent;
  const currentDurationSeconds = Math.max(
    1,
    activePlaylistItem?.customDurationSeconds || activeContent?.durationSeconds || 10
  );

  const framing = activePlaylistItem?.framing;
  const mediaFrameStyle: React.CSSProperties = framing ? {
    objectFit: framing.fit === 'CONTAIN' ? 'contain' : 'cover',
    objectPosition: `${framing.positionX ?? 50}% ${framing.positionY ?? 50}%`,
    transform: `scale(${framing.zoom ?? 1}) rotate(${framing.rotation ?? 0}deg)`,
    transformOrigin: 'center center',
  } : {
    objectFit: 'cover',
    objectPosition: '50% 50%',
  };

  // A playlist document keeps the same ID when its contents are edited. Reset
  // playback whenever the playlist revision or item structure changes so a
  // device can never continue from a stale index/content after an edit.
  const playlistRevision = playlist
    ? `${playlist.id}:${playlist.updatedAt || ''}:${playlist.items.map(i => `${i.id}:${i.contentId}:${i.order}:${i.customDurationSeconds || ''}`).join('|')}`
    : 'empty';

  useEffect(() => {
    const nextOrder = buildPlaybackOrder(playlistItems.length, Boolean(playlist?.shuffle));

    if (playlistItems.length === 0) {
      setPlaybackOrder([]);
      setOrderCursor(0);
      setCurrentIndex(0);
      return;
    }

    // Do not jump back to item #1 every time a playlist document changes.
    // Preserve the currently playing content whenever it still exists in the
    // edited playlist. This makes dashboard edits effectively atomic from the
    // viewer's perspective.
    const previousContentId = playlistItems[currentIndex]?.contentId;
    const preservedIndex = previousContentId
      ? playlistItems.findIndex(item => item.contentId === previousContentId)
      : -1;

    const targetIndex = preservedIndex >= 0 ? preservedIndex : (nextOrder[0] ?? 0);
    const targetCursor = Math.max(0, nextOrder.indexOf(targetIndex));

    setPlaybackOrder(nextOrder);
    setOrderCursor(targetCursor);
    setCurrentIndex(targetIndex);
  }, [playlistRevision]); // eslint-disable-line react-hooks/exhaustive-deps

  // Defensive clamp for deletions/reordering that shrink the playlist while
  // the player is between timers.
  useEffect(() => {
    if (playlistItems.length === 0) {
      setCurrentIndex(0);
      setPlaybackOrder([]);
      setOrderCursor(0);
      return;
    }

    const validOrder = playbackOrder.filter(index => index < playlistItems.length);
    if (validOrder.length !== playlistItems.length) {
      const nextOrder = buildPlaybackOrder(playlistItems.length, Boolean(playlist?.shuffle));
      setPlaybackOrder(nextOrder);
      setOrderCursor(0);
      setCurrentIndex(nextOrder[0] ?? 0);
      return;
    }

    if (currentIndex >= playlistItems.length) {
      setCurrentIndex(validOrder[orderCursor] ?? validOrder[0] ?? 0);
    }
  }, [playlistItems.length, currentIndex, playbackOrder, orderCursor, playlist?.shuffle]);

  // Auto-advance the normal playlist. No campaign insertion or ad rotation.
  useEffect(() => {
    if (playlistItems.length === 0 || playbackOrder.length === 0) return;
    if (playlist?.loop === false && orderCursor >= playbackOrder.length - 1) return;

    const timer = setTimeout(() => {
      setPlaySeq(seq => seq + 1);
      let nextOrder = playbackOrder;
      let nextCursor = orderCursor + 1;
      if (nextCursor >= nextOrder.length) {
        nextOrder = buildPlaybackOrder(playlistItems.length, Boolean(playlist?.shuffle));
        nextCursor = 0;
        setPlaybackOrder(nextOrder);
      }
      const nextIndex = nextOrder[nextCursor];
      if (typeof nextIndex === 'number') {
        setOrderCursor(nextCursor);
        setCurrentIndex(nextIndex);
      }
    }, currentDurationSeconds * 1000);
    return () => clearTimeout(timer);
  }, [orderCursor, playbackOrder, playlistItems.length, currentDurationSeconds, playlist?.loop, playlist?.shuffle]);

  useEffect(() => {
    onStatusChange?.({
      index: activeIndex,
      total: playlistItems.length || 1,
      title: activeContent?.title || 'System Idle',
      durationSeconds: currentDurationSeconds,
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeIndex, activeContent?.id, playlistItems.length, currentDurationSeconds]);

  useEffect(() => {
    if (activeContent?.id) {
      onPlaybackStart?.({
        contentId: activeContent.id,
        title: activeContent.title,
        durationSeconds: currentDurationSeconds,
      });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeContent?.id]);

  // Per-asset play log: one event per slot, using the scheduled item (not the
  // briefly lagging displayed frame) so the right asset is credited.
  const lastCountedRef = useRef<{ seq: number; id: string } | null>(null);
  const slotContentId = activePlaylistItem?.contentId;
  useEffect(() => {
    if (!slotContentId) return;
    const last = lastCountedRef.current;
    if (last && last.seq === playSeq && last.id === slotContentId) return;
    lastCountedRef.current = { seq: playSeq, id: slotContentId };
    const known = candidateContent || displayedContentRef.current;
    onAssetPlay?.({
      contentId: slotContentId,
      title: known && known.id === slotContentId ? known.title : '',
      durationSeconds: currentDurationSeconds,
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [slotContentId, playSeq]);

  const nextPlaylistIndex = playbackOrder.length > 0
    ? playbackOrder[(orderCursor + 1) % playbackOrder.length]
    : undefined;
  const nextItem = typeof nextPlaylistIndex === 'number' ? playlistItems[nextPlaylistIndex] : undefined;
  const nextContent = nextItem ? contents.find(c => c.id === nextItem.contentId) : undefined;

  useEffect(() => {
    if (!nextContent?.url) return;
    const url = cacheBustMediaUrl(
      optimizeMediaUrl(nextContent.url, nextContent.type === 'IMAGE' ? 'IMAGE' : 'VIDEO'),
      nextContent.updatedAt
    );
    try { (window as any).SpaceQNative?.cacheMedia?.(url); } catch {}
  }, [nextContent?.id, nextContent?.url, nextContent?.updatedAt]);

  return (
    <div className="w-full h-full relative flex items-center justify-center bg-slate-950 overflow-hidden">
      {zoneLabel && (
        <div className="absolute top-2 left-2 z-10 px-2 py-0.5 rounded bg-black/50 text-white/70 text-[10px] font-bold tracking-wide zone-label-autohide">
          {zoneLabel}
        </div>
      )}

      {nextContent && (
        <div className="absolute w-px h-px overflow-hidden opacity-0 pointer-events-none" aria-hidden="true">
          {nextContent.type === 'IMAGE' && (
            <img
              src={cacheBustMediaUrl(optimizeMediaUrl(nextContent.url, 'IMAGE'), nextContent.updatedAt)}
              alt=""
              width="1"
              height="1"
            />
          )}
          {nextContent.type === 'VIDEO' && (
            <video
              src={cacheBustMediaUrl(optimizeMediaUrl(nextContent.url, 'VIDEO'), nextContent.updatedAt)}
              preload="auto"
              muted
              playsInline
            />
          )}
        </div>
      )}

      {activeContent ? (
        <div className="w-full h-full flex items-center justify-center relative">
          {activeContent.type === 'TEMPLATE' && activeContent.pageContent && (
            <div key={`${activeContent.id}:${activeContent.updatedAt || activeContent.url}`} className="w-full h-full transition-fade">
              <PageContentRenderer page={activeContent.pageContent} />
            </div>
          )}

          {activeContent.type === 'IMAGE' && (() => {
            const effect = activeContent.transitionEffect || 'FADE';
            const effectClass =
              effect === 'SLIDE' ? 'transition-slide' :
              effect === 'ZOOM' ? 'transition-zoom' :
              effect === 'NONE' ? '' : 'transition-fade';
            return (
              <img
                key={`${activeContent.id}:${activeContent.updatedAt || activeContent.url}`}
                src={cacheBustMediaUrl(optimizeMediaUrl(activeContent.url, 'IMAGE'), activeContent.updatedAt)}
                alt={activeContent.title}
                className={`w-full h-full ${effectClass}`}
                style={{
                  ...mediaFrameStyle,
                  ...(effect === 'ZOOM' ? { animationDuration: `${currentDurationSeconds}s` } : {}),
                }}
              />
            );
          })()}

          {activeContent.type === 'VIDEO' && (
            <video
              key={`${activeContent.id}:${activeContent.updatedAt || activeContent.url}`}
              src={cacheBustMediaUrl(optimizeMediaUrl(activeContent.url, 'VIDEO'), activeContent.updatedAt)}
              autoPlay
              muted={!(volume > 0)}
              onLoadedMetadata={e => {
                const v = e.currentTarget;
                v.volume = Math.min(1, Math.max(0, volume));
                v.muted = !(volume > 0);
                // Browsers refuse autoplay with sound until the page is clicked: fall back to muted.
                if (volume > 0) v.play().catch(() => { v.muted = true; v.play().catch(() => {}); });
              }}
              loop
              playsInline
              preload="auto"
              controls={false}
              disablePictureInPicture
              controlsList="nofullscreen nodownload noremoteplayback"
              tabIndex={-1}
              poster={BLANK_POSTER}
              className="w-full h-full"
              style={{ ...mediaFrameStyle, backgroundColor: '#000' }}
              ref={keepVideoPlaying}
            />
          )}

          {activeContent.type === 'WEBSITE' && (
            <iframe
              key={`${activeContent.id}:${activeContent.updatedAt || activeContent.url}`}
              src={cacheBustMediaUrl(activeContent.url, activeContent.updatedAt)}
              className="w-full h-full border-0"
              title="Website Signage"
            />
          )}

          {activeContent.type === 'YOUTUBE' && (
            toYouTubeEmbedUrl(activeContent.url) ? (
              <iframe
                key={`${activeContent.id}:${activeContent.updatedAt || activeContent.url}`}
                src={cacheBustMediaUrl(toYouTubeEmbedUrl(activeContent.url)!, activeContent.updatedAt)}
                className="w-full h-full border-0 pointer-events-none"
                title="YouTube Signage"
                allow="autoplay; encrypted-media; picture-in-picture"
              />
            ) : (
              <div className="text-center p-8 text-amber-400 space-y-2">
                <Tv className="w-10 h-10 mx-auto text-amber-500/60" />
                <p className="text-sm font-bold">Couldn't read this YouTube link</p>
                <p className="text-xs text-slate-500 break-all max-w-md mx-auto">{activeContent.url}</p>
                <p className="text-[11px] text-slate-500">Paste the normal video URL (e.g. youtube.com/watch?v=... or youtu.be/...)</p>
              </div>
            )
          )}
        </div>
      ) : (
        <div className="text-center p-8 text-slate-400 space-y-2">
          <Tv className="w-12 h-12 mx-auto text-slate-600 animate-pulse" />
          {playlist && playlistItems.length > 0 ? (
            <>
              <p className="text-sm font-bold">Preparing display…</p>
              <p className="text-xs text-slate-500">Waiting for the first media item.</p>
            </>
          ) : (
            <>
              <p className="text-sm font-bold">No Playlist Content Assigned</p>
              <p className="text-xs text-slate-500">Assign a playlist in the SPACEQ dashboard to begin playback.</p>
            </>
          )}
        </div>
      )}
    </div>
  );
};
