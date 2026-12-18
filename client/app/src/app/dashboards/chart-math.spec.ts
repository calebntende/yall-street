import { describe, expect, it } from 'vitest';
import { SessionWindow, buildSessionSeries, deriveYDomain, sessionAxisTicks, sessionFraction, yTicks } from './chart-math';

const DAYS: [string, string][] = [
  ['2026-11-20', '-05:00'], ['2026-11-23', '-05:00'], ['2026-11-24', '-05:00'], ['2026-11-25', '-05:00'], ['2026-11-27', '-05:00'],
];
const sessions: SessionWindow[] = DAYS.map(([day, offset], index) => ({
  open: `${day}T09:30:00${offset}`,
  close: `${day}T${index === 4 ? '13:00' : '16:00'}:00${offset}`,
}));

/** Half-hourly points across every session, rising by 1 each step. */
function halfHourly() {
  const points: { timestamp: string; value: number }[] = [];
  let value = 100;
  for (const session of sessions) {
    for (let time = Date.parse(session.open); time <= Date.parse(session.close); time += 30 * 60_000) {
      points.push({ timestamp: new Date(time).toISOString(), value: value++ });
    }
  }
  return points;
}

describe('buildSessionSeries', () => {
  const points = halfHourly();
  const series = buildSessionSeries(points, sessions, null);

  it('is dense: one point per half hour across five sessions', () => {
    expect(series.length).toBe(points.length);
    expect(series.length).toBeGreaterThan(50);
  });

  it('has strictly increasing timestamps', () => {
    const times = series.map(p => Date.parse(p.timestamp));
    expect(times.every((time, i) => i === 0 || time > times[i - 1])).toBe(true);
  });

  it('contains no weekend or closed-day points', () => {
    const days = new Set(series.map(p => new Date(p.timestamp).toLocaleDateString('en-CA', { timeZone: 'America/New_York' })));
    expect([...days]).toEqual(DAYS.map(([day]) => day));
  });

  it('drops points outside the sessions and de-duplicates timestamps', () => {
    const noisy = [{ timestamp: '2026-11-22T12:00:00-05:00', value: 1 }, ...points, points[3]];
    expect(buildSessionSeries(noisy, sessions, null).length).toBe(points.length);
  });

  it('uses the live point as the final value', () => {
    const live = { timestamp: '2026-11-27T10:40:00-05:00', value: 999 };
    const past = points.filter(p => Date.parse(p.timestamp) < Date.parse(live.timestamp));
    const withLive = buildSessionSeries(past, sessions, live);
    expect(withLive[withLive.length - 1]).toEqual(live);
  });

  it('delta equals last minus first', () => {
    expect(series[series.length - 1].value - series[0].value).toBe(points.length - 1);
  });

  it('returns nothing without sessions or data', () => {
    expect(buildSessionSeries(points, [], null)).toEqual([]);
    expect(buildSessionSeries([], sessions, null)).toEqual([]);
  });
});

describe('sessionFraction / sessionAxisTicks', () => {
  it('spaces sessions evenly with no gap over nights or weekends', () => {
    const friClose = sessionFraction(Date.parse(sessions[0].close), sessions);
    const monOpen = sessionFraction(Date.parse(sessions[1].open), sessions);
    expect(friClose).toBeCloseTo(0.2);
    expect(monOpen).toBeCloseTo(0.2);
  });

  it('maps first open to 0 and last close to 1', () => {
    expect(sessionFraction(Date.parse(sessions[0].open), sessions)).toBe(0);
    expect(sessionFraction(Date.parse(sessions[4].close), sessions)).toBe(1);
  });

  it('labels five trading days at even spacing', () => {
    const ticks = sessionAxisTicks(sessions);
    expect(ticks.map(t => t.label)).toEqual(['Fri', 'Mon', 'Tue', 'Wed', 'Fri']);
    expect(ticks.map(t => t.fraction)).toEqual([0, 0.2, 0.4, 0.6, 0.8]);
  });
});

describe('y domain and ticks', () => {
  it('covers the data and the baseline with padding', () => {
    const [low, high] = deriveYDomain([100, 110], 95);
    expect(low).toBeLessThan(95);
    expect(high).toBeGreaterThan(110);
  });

  it('is computed from plotted data, so a narrow series fills the chart', () => {
    const [low, high] = deriveYDomain([100_000, 100_100], 100_000);
    expect(high - low).toBeLessThan(150);
  });

  it('handles a flat series and no data', () => {
    const [low, high] = deriveYDomain([50, 50], 50);
    expect(high).toBeGreaterThan(low);
    expect(deriveYDomain([], null)).toEqual([0, 1]);
  });

  it('produces 5 evenly spaced ticks from top to bottom', () => {
    const ticks = yTicks([0, 100]);
    expect(ticks).toEqual([100, 75, 50, 25, 0]);
  });
});
