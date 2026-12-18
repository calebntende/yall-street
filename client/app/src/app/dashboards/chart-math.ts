export interface ChartSample {
  timestamp: string;
  value: number;
}

export interface SessionWindow {
  open: string;
  close: string;
}

interface SessionMs {
  open: number;
  close: number;
}

const toMs = (sessions: SessionWindow[]): SessionMs[] =>
  sessions.map(session => ({ open: new Date(session.open).getTime(), close: new Date(session.close).getTime() }))
    .filter(session => Number.isFinite(session.open) && Number.isFinite(session.close) && session.close > session.open)
    .sort((left, right) => left.open - right.open);

/** Position in [0, 1] on an axis where every trading session gets equal width and gaps (nights, weekends) are removed. */
export function sessionFraction(timestamp: number, sessions: SessionWindow[]): number {
  const windows = toMs(sessions);
  if (!windows.length) return 0;
  const index = windows.findIndex(session => timestamp <= session.close);
  if (index === -1) return 1;
  const { open, close } = windows[index];
  const within = Math.max(0, Math.min(1, (timestamp - open) / (close - open)));
  return (index + within) / windows.length;
}

/** Points inside a trading session (plus the live point), de-duplicated by time and sorted ascending. */
export function buildSessionSeries(points: ChartSample[], sessions: SessionWindow[], live: ChartSample | null): ChartSample[] {
  const windows = toMs(sessions);
  if (!windows.length) return [];
  const byTime = new Map<number, ChartSample>();
  for (const point of live ? [...points, live] : points) {
    const time = new Date(point.timestamp).getTime();
    if (Number.isFinite(time) && Number.isFinite(point.value) && windows.some(w => time >= w.open && time <= w.close)) byTime.set(time, point);
  }
  return [...byTime.entries()].sort(([left], [right]) => left - right).map(([, point]) => point);
}

/** One label per session, evenly spaced at each session's left edge. */
export function sessionAxisTicks(sessions: SessionWindow[]): { timestamp: number; fraction: number; label: string }[] {
  const windows = toMs(sessions);
  return windows.map((session, index) => ({
    timestamp: session.open,
    fraction: index / windows.length,
    label: new Intl.DateTimeFormat('en-US', { timeZone: 'America/New_York', weekday: 'short' }).format(new Date(session.open)),
  }));
}

/** Y range covering the plotted values and the baseline, padded so the line does not touch the edges. */
export function deriveYDomain(values: number[], reference: number | null): [number, number] {
  const all = reference == null ? [...values] : [...values, reference];
  if (!all.length) return [0, 1];
  const minimum = Math.min(...all);
  const maximum = Math.max(...all);
  const padding = (maximum - minimum) * 0.06 || Math.max(Math.abs(maximum) * 0.001, 0.01);
  return [minimum - padding, maximum + padding];
}

/** `count` evenly spaced tick values from the top of the domain down to the bottom. */
export function yTicks(domain: [number, number], count = 5): number[] {
  const [minimum, maximum] = domain;
  return Array.from({ length: count }, (_, index) => maximum - (index / (count - 1)) * (maximum - minimum));
}
