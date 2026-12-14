import { getLayoutTemplate } from './layoutTemplates.js';

/** One screen region for the native player, in fractions of the (rotated) screen. */
export interface ZoneRect { index: number; x: number; y: number; w: number; h: number }

const r4 = (n: number) => Math.round(n * 10000) / 10000;

/**
 * Same geometry as the web player (PlayerView): a layout template's grid areas, a 2x2 grid,
 * or 2-3 panes side by side (landscape) / stacked (portrait) using zoneWeights.
 * Returns [] for a single-pane screen.
 */
export function zoneRects(d: any): ZoneRect[] {
  const mode = d?.layoutMode;
  if (!mode || mode === 'SINGLE') return [];
  const tpl = d.layoutTemplateId ? getLayoutTemplate(d.layoutTemplateId) : undefined;
  if (tpl) {
    const cells = tpl.areas.map(row => row.trim().split(/\s+/));
    const out: ZoneRect[] = [];
    for (let z = 1; z <= tpl.zoneCount; z++) {
      let c0 = Infinity, c1 = -1, r0 = Infinity, r1 = -1;
      cells.forEach((row, r) => row.forEach((name, c) => {
        if (name === `z${z}`) { c0 = Math.min(c0, c); c1 = Math.max(c1, c); r0 = Math.min(r0, r); r1 = Math.max(r1, r); }
      }));
      if (c1 < 0) continue;
      out.push({ index: z - 1, x: r4(c0 / tpl.columns), y: r4(r0 / tpl.rows), w: r4((c1 - c0 + 1) / tpl.columns), h: r4((r1 - r0 + 1) / tpl.rows) });
    }
    return out;
  }
  if (mode === 'GRID_4') {
    return [0, 1, 2, 3].map(i => ({ index: i, x: (i % 2) * 0.5, y: Math.floor(i / 2) * 0.5, w: 0.5, h: 0.5 }));
  }
  const count = mode === 'SPLIT_3' ? 3 : mode === 'SPLIT_2' ? 2 : 0;
  if (!count) return [];
  const weights = Array.from({ length: count }, (_, i) => {
    const w = Number(Array.isArray(d.zoneWeights) ? d.zoneWeights[i] : 1);
    return Number.isFinite(w) && w > 0 ? w : 1;
  });
  const total = weights.reduce((a, b) => a + b, 0);
  const portrait = d.orientation === 'PORTRAIT';
  let at = 0;
  return weights.map((w, i) => {
    const size = w / total;
    const rect = portrait ? { index: i, x: 0, y: r4(at), w: 1, h: r4(size) } : { index: i, x: r4(at), y: 0, w: r4(size), h: 1 };
    at += size;
    return rect;
  });
}
