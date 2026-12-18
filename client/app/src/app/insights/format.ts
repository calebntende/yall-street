import { INSTRUMENT_COLORS } from '../dashboards/instrument-colors';

/** The shared instrument palette extended for charts that need more categories. */
export const PALETTE = [...INSTRUMENT_COLORS, '#0891b2', '#d97706', '#64748b', '#be185d'];

export const RISK_LABELS: Record<string, string> = { LOW: 'Low', MODERATE: 'Moderate', HIGH: 'High', VERY_HIGH: 'Very high' };

export function riskLabel(value: string | null | undefined): string {
  return value ? RISK_LABELS[value] ?? value : 'Unavailable';
}

export function pct(fraction: number | null | undefined, digits = 1): string {
  return fraction == null || !Number.isFinite(fraction) ? 'Unavailable' : `${(fraction * 100).toFixed(digits)}%`;
}

export function money(value: number | null | undefined): string {
  return value == null || !Number.isFinite(value) ? 'Unavailable' : new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
}

export function num(value: number | null | undefined, digits = 1): string {
  return value == null || !Number.isFinite(value) ? 'Unavailable' : value.toFixed(digits);
}

export function humanize(key: string): string {
  const text = key.replace(/([a-z0-9])([A-Z])/g, '$1 $2').replace(/_/g, ' ').toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/** Maps a 0-1 intensity onto the brand colour mixed into the surface so it works in both themes. */
export function intensityColor(value: number): string {
  const clamped = Math.max(0, Math.min(1, Number.isFinite(value) ? value : 0));
  return `color-mix(in srgb, var(--color-focus) ${Math.round(clamped * 100)}%, var(--color-surface-2))`;
}
