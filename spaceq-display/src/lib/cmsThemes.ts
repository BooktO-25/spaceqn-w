/**
 * CMS colour themes. The dashboard is styled with Tailwind's slate/gray (surfaces, text)
 * and rose (brand) plus indigo/blue/violet/purple (accents). Error banners keep their red. Tailwind v4 reads every colour from a CSS
 * variable, so a theme simply redefines those variables (plus the font and an optional
 * background effect) under html[data-cms-theme]. No component changes needed.
 *
 * Only the dashboard (App) applies a theme; the TV players never do.
 */
export interface CmsTheme {
  id: string;
  name: string;
  note: string;            // one line shown on the card
  bg: string;              // darkest surface (slate-950)
  text: string;            // lightest text (slate-50)
  accent: string;          // main accent (indigo/blue/violet/purple 500)
  accent2?: string;        // second accent for highlights (sky/cyan)
  font?: { family: string; url: string };
  effect?: string;         // extra CSS (background patterns, glows)
}

const PATTERN_ARABESQUE = `url("data:image/svg+xml,${encodeURIComponent(
  '<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64"><g fill="none" stroke="#d9a441" stroke-width="1"><path d="M32 6l7 12 13-4-4 13 12 7-12 7 4 13-13-4-7 12-7-12-13 4 4-13-12-7 12-7-4-13 13 4z"/><circle cx="32" cy="32" r="7"/></g></svg>',
)}")`;

export const CMS_THEMES: CmsTheme[] = [
  { id: 'default', name: 'SpaceQ Classic', note: 'The original slate and indigo look.', bg: '#020617', text: '#f8fafc', accent: '#6366f1' },
  {
    id: 'night-green', name: 'Night Green', note: 'Music-app dark: deep black with a fresh green accent.',
    bg: '#0a0a0a', text: '#f5f5f5', accent: '#1db954', accent2: '#1ed760',
    font: { family: 'Figtree', url: 'https://fonts.googleapis.com/css2?family=Figtree:wght@400;500;600;700;800&display=swap' },
  },
  {
    id: 'arabian-nights', name: 'Arabian Nights', note: 'Midnight teal, warm gold and a geometric star pattern.',
    bg: '#06201f', text: '#fbf3e0', accent: '#d9a441', accent2: '#2bb3a3',
    font: { family: 'Cairo', url: 'https://fonts.googleapis.com/css2?family=Cairo:wght@400;500;600;700;800&display=swap' },
    effect: `html[data-cms-theme="arabian-nights"] body::after{content:"";position:fixed;inset:0;pointer-events:none;z-index:60;opacity:.05;background-image:${PATTERN_ARABESQUE};background-size:64px 64px}`,
  },
  {
    id: 'cyberpunk', name: 'Cyberpunk', note: 'Neon magenta and cyan on deep violet, with scanlines.',
    bg: '#0b0118', text: '#f2f0ff', accent: '#ff2a6d', accent2: '#05d9e8',
    font: { family: 'Rajdhani', url: 'https://fonts.googleapis.com/css2?family=Rajdhani:wght@500;600;700&display=swap' },
    effect: `html[data-cms-theme="cyberpunk"] body::after{content:"";position:fixed;inset:0;pointer-events:none;z-index:60;opacity:.06;background:repeating-linear-gradient(0deg,#05d9e8 0 1px,transparent 1px 4px)}
html[data-cms-theme="cyberpunk"] [class*="bg-indigo-6"],html[data-cms-theme="cyberpunk"] [class*="bg-blue-6"]{box-shadow:0 0 14px rgba(255,42,109,.55)}
html[data-cms-theme="cyberpunk"] h1,html[data-cms-theme="cyberpunk"] h2{text-shadow:0 0 10px rgba(5,217,232,.45);letter-spacing:.02em}`,
  },
  {
    id: 'alien-green', name: 'Alien Green', note: 'Black and white with a glowing lime-green accent.',
    bg: '#050805', text: '#f4fff0', accent: '#7cdb16', accent2: '#b6ff4d',
    font: { family: 'Exo 2', url: 'https://fonts.googleapis.com/css2?family=Exo+2:wght@400;500;600;700;800&display=swap' },
    effect: `html[data-cms-theme="alien-green"] [class*="bg-indigo-6"],html[data-cms-theme="alien-green"] [class*="bg-blue-6"]{box-shadow:0 0 16px rgba(124,219,22,.5)}
html[data-cms-theme="alien-green"] body::after{content:"";position:fixed;inset:0;pointer-events:none;z-index:60;background:radial-gradient(60% 50% at 50% 0%,rgba(124,219,22,.07),transparent 70%)}`,
  },
  {
    id: 'armor-red', name: 'Armor Red', note: 'Hot-rod red and gold plating on near-black.',
    bg: '#120405', text: '#fff6e8', accent: '#d7263d', accent2: '#f5b700',
    font: { family: 'Oxanium', url: 'https://fonts.googleapis.com/css2?family=Oxanium:wght@400;500;600;700&display=swap' },
    effect: `html[data-cms-theme="armor-red"] [class*="border-slate-8"],html[data-cms-theme="armor-red"] [class*="border-slate-7"]{border-color:rgba(245,183,0,.22)!important}
html[data-cms-theme="armor-red"] [class*="bg-indigo-6"],html[data-cms-theme="armor-red"] [class*="bg-blue-6"]{box-shadow:inset 0 -2px 0 #f5b700}`,
  },
  {
    id: 'race-day', name: 'Race Day', note: 'Carbon black, racing red and a chequered-flag edge.',
    bg: '#0f0f15', text: '#ffffff', accent: '#e10600', accent2: '#ffffff',
    font: { family: 'Titillium Web', url: 'https://fonts.googleapis.com/css2?family=Titillium+Web:wght@400;600;700;900&display=swap' },
    effect: `html[data-cms-theme="race-day"] body::before{content:"";position:fixed;left:0;right:0;top:0;height:4px;z-index:70;pointer-events:none;background:repeating-linear-gradient(90deg,#fff 0 8px,#111 8px 16px)}
html[data-cms-theme="race-day"] body::after{content:"";position:fixed;inset:0;pointer-events:none;z-index:60;opacity:.035;background:repeating-linear-gradient(115deg,#fff 0 2px,transparent 2px 22px)}
html[data-cms-theme="race-day"] h1,html[data-cms-theme="race-day"] h2{font-style:italic;font-weight:900}`,
  },
  {
    id: 'hud-blue', name: 'HUD Blue', note: 'An AI-assistant heads-up display: cyan glow on deep navy.',
    bg: '#020b18', text: '#e6fbff', accent: '#00b4ff', accent2: '#3ff3ff',
    font: { family: 'Rajdhani', url: 'https://fonts.googleapis.com/css2?family=Rajdhani:wght@500;600;700&display=swap' },
    effect: `html[data-cms-theme="hud-blue"] body::after{content:"";position:fixed;inset:0;pointer-events:none;z-index:60;opacity:.06;background-image:linear-gradient(#3ff3ff 1px,transparent 1px),linear-gradient(90deg,#3ff3ff 1px,transparent 1px);background-size:40px 40px}
html[data-cms-theme="hud-blue"] [class*="rounded-2xl"][class*="border"],html[data-cms-theme="hud-blue"] [class*="rounded-xl"][class*="border"]{box-shadow:0 0 0 1px rgba(63,243,255,.12),0 0 18px rgba(0,180,255,.08)}
html[data-cms-theme="hud-blue"] [class*="bg-indigo-6"],html[data-cms-theme="hud-blue"] [class*="bg-blue-6"]{box-shadow:0 0 14px rgba(0,180,255,.55)}`,
  },
];

const STOPS = [50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 950];

function hex(h: string): [number, number, number] {
  const n = parseInt(h.replace('#', ''), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}
function mix(a: string, b: string, t: number): string {
  const x = hex(a), y = hex(b);
  return '#' + x.map((v, i) => Math.round(v + (y[i] - v) * t).toString(16).padStart(2, '0')).join('');
}

/** Surfaces and text: from the lightest text (50) to the darkest background (950). */
function neutralRamp(text: string, bg: string): string[] {
  const t = [0, 0.07, 0.16, 0.28, 0.43, 0.57, 0.69, 0.79, 0.87, 0.935, 1];
  return t.map(v => mix(text, bg, v));
}
/** Accent: tints above 500, shades below. */
function accentRamp(c: string): string[] {
  return [
    mix(c, '#ffffff', 0.9), mix(c, '#ffffff', 0.78), mix(c, '#ffffff', 0.6), mix(c, '#ffffff', 0.4), mix(c, '#ffffff', 0.2),
    c,
    mix(c, '#000000', 0.12), mix(c, '#000000', 0.28), mix(c, '#000000', 0.44), mix(c, '#000000', 0.58), mix(c, '#000000', 0.72),
  ];
}

export function themeCss(t: CmsTheme): string {
  if (t.id === 'default') return '';
  const sel = `html[data-cms-theme="${t.id}"]`;
  const neutral = neutralRamp(t.text, t.bg);
  const acc = accentRamp(t.accent);
  const acc2 = accentRamp(t.accent2 || t.accent);
  const vars: string[] = [];
  for (const fam of ['slate', 'gray', 'zinc', 'neutral']) STOPS.forEach((s, i) => vars.push(`--color-${fam}-${s}:${neutral[i]}`));
  for (const fam of ['rose', 'pink', 'indigo', 'blue', 'violet', 'purple']) STOPS.forEach((s, i) => vars.push(`--color-${fam}-${s}:${acc[i]}`));
  for (const fam of ['sky', 'cyan']) STOPS.forEach((s, i) => vars.push(`--color-${fam}-${s}:${acc2[i]}`));
  if (t.font) { vars.push(`--font-sans:"${t.font.family}",ui-sans-serif,system-ui,sans-serif`); vars.push(`--default-font-family:"${t.font.family}",ui-sans-serif,system-ui,sans-serif`); }
  return `${sel}{${vars.join(';')};color-scheme:dark}
${sel} body{background:${t.bg};${t.font ? `font-family:"${t.font.family}",ui-sans-serif,system-ui,sans-serif;` : ''}}
${sel} [class*="bg-rose-500/10"],${sel} [class*="bg-rose-500/20"],${sel} [class*="border-rose-500/20"],${sel} [class*="bg-rose-950"]{--color-rose-300:#fda4af;--color-rose-400:#fb7185;--color-rose-500:#f43f5e;--color-rose-600:#e11d48}
${sel} ::selection{background:${t.accent};color:#fff}
${sel} *{scrollbar-color:${neutral[7]} ${t.bg}}
${t.effect || ''}`;
}

const KEY = 'spaceq.cmsTheme';
export function savedThemeId(): string {
  try { const v = localStorage.getItem(KEY); return CMS_THEMES.some(t => t.id === v) ? (v as string) : 'default'; } catch { return 'default'; }
}

/** Apply (or clear) a theme on the page. Returns a cleanup that restores the default look. */
export function applyCmsTheme(id: string): () => void {
  const t = CMS_THEMES.find(x => x.id === id) || CMS_THEMES[0];
  try { localStorage.setItem(KEY, t.id); } catch { /* private mode */ }
  const root = document.documentElement;
  let style = document.getElementById('cms-theme-style') as HTMLStyleElement | null;
  if (!style) { style = document.createElement('style'); style.id = 'cms-theme-style'; document.head.appendChild(style); }
  style.textContent = themeCss(t);
  if (t.id === 'default') root.removeAttribute('data-cms-theme'); else root.setAttribute('data-cms-theme', t.id);
  if (t.font && !document.querySelector(`link[data-cms-font="${t.id}"]`)) {
    const l = document.createElement('link');
    l.rel = 'stylesheet'; l.href = t.font.url; l.dataset.cmsFont = t.id;
    document.head.appendChild(l);
  }
  return () => { root.removeAttribute('data-cms-theme'); if (style) style.textContent = ''; };
}
