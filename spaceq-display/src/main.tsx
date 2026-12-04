import {StrictMode} from 'react';
import {createRoot} from 'react-dom/client';
import App from './App.tsx';
import {KioskDisplay} from './components/KioskDisplay.tsx';
import { RateCardPage } from './components/RateCardPage.tsx';
import { PublicInfoPage } from './components/PublicInfoPage.tsx';
import { PlayerRenderPage } from './components/PlayerRenderPage.tsx';
import { PlayerOverlayPage } from './components/PlayerOverlayPage.tsx';
import { ClientReportPage } from './components/ClientReportPage.tsx';
import './index.css';

// Every physical TV/display opens this exact same fixed path — no device ID,
// no business ID, nothing identifying in the URL at all. The screen itself
// mints and remembers its own pairing code (see KioskDisplay). Everyone else
// (staff managing content) gets the normal admin dashboard.
const path = window.location.pathname.replace(/\/+$/, '');
const isKiosk = path === '/tv';
// Public advertising rate card: intentionally rendered outside AuthProvider,
// so the page works before login and during a signed-in session.
const isRateCard = path === '/rate-card';
// Public QR destination page. It is intentionally outside App/AuthProvider.
const isPublicInfo = path === '/info';
// A separate, unlisted entrance for platform administrators — still
// requires a real login, and still checks the account's actual role from
// Firestore before showing anything (this route grants no privilege by
// itself, it's just a different landing screen for people who already have
// Super Admin access).
const isAdminEntrance = path === '/willgax';
// Native SpaceQ Player: renders CMS-built pages inside the app's WebView.
const isPlayerRender = path === '/player-render';
// Native SpaceQ Player: Feature Editor overlays drawn over its playback.
const isPlayerOverlay = path === '/player-overlay';
// Public live ad report for a client: /report/<token> (no login).
const reportToken = /^\/report\/([a-f0-9]{32})$/.exec(path)?.[1] || '';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    {reportToken ? <ClientReportPage token={reportToken} /> : isPlayerRender ? <PlayerRenderPage /> : isPlayerOverlay ? <PlayerOverlayPage /> : isKiosk ? <KioskDisplay /> : isRateCard ? <RateCardPage /> : isPublicInfo ? <PublicInfoPage /> : <App isAdminEntrance={isAdminEntrance} />}
  </StrictMode>,
);
