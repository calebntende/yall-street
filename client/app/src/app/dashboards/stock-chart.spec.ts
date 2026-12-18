import { ChangeDetectorRef } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { beforeEach, describe, expect, it } from 'vitest';
import { StockChartComponent, StockChartPoint } from './stock-chart';

const SESSIONS = [
  ['2026-11-20', '16:00'], ['2026-11-23', '16:00'], ['2026-11-24', '16:00'], ['2026-11-25', '16:00'], ['2026-11-27', '13:00'],
].map(([day, close]) => ({ open: `${day}T09:30:00-05:00`, close: `${day}T${close}:00-05:00` }));

const LIVE_AT = Date.parse('2026-11-27T10:40:00-05:00');

/** Half-hourly points up to the live time, like real captured data. */
function weekPoints(): StockChartPoint[] {
  const points: StockChartPoint[] = [];
  let value = 100_000;
  for (const session of SESSIONS) {
    for (let time = Date.parse(session.open); time <= Math.min(Date.parse(session.close), LIVE_AT); time += 30 * 60_000) {
      points.push({ timestamp: new Date(time).toISOString(), value: (value += 25) });
    }
  }
  return points;
}

describe('StockChartComponent 1W', () => {
  let fixture: ComponentFixture<StockChartComponent>;
  const root = () => fixture.nativeElement as HTMLElement;

  beforeEach(() => {
    fixture = TestBed.createComponent(StockChartComponent);
    fixture.componentRef.setInput('weekPoints', weekPoints());
    fixture.componentRef.setInput('weekSessions', SESSIONS);
    fixture.componentRef.setInput('selectedRange', '1W');
    fixture.componentRef.setInput('livePoint', { timestamp: '2026-11-27T10:40:00-05:00', value: 100_000 + 25 * 80 });
    fixture.detectChanges();
  });

  it('draws a dense line, not a flat line with a spike', () => {
    const path = root().querySelector('path.chart-line')!.getAttribute('d')!;
    expect(path.split('L').length).toBeGreaterThan(50);
    const ys = Array.from(path.matchAll(/[ML]([\d.]+) ([\d.]+)/g)).map(m => Number(m[2]));
    expect(new Set(ys).size).toBeGreaterThan(10);
  });

  it('renders the gradient fill and the end-point dot', () => {
    expect(root().querySelector('linearGradient#stock-chart-fill')).not.toBeNull();
    expect(root().querySelector('path[fill="url(#stock-chart-fill)"]')!.getAttribute('d')).toContain('Z');
    expect(root().querySelector('circle.chart-endpoint')).not.toBeNull();
  });

  it('shows 5 evenly spaced trading-day labels', () => {
    const labels = Array.from(root().querySelectorAll('.chart-time-axis span'));
    expect(labels.map(l => l.textContent)).toEqual(['Fri', 'Mon', 'Tue', 'Wed', 'Fri']);
    const lefts = labels.map(l => parseFloat((l as HTMLElement).style.left || '0'));
    const gaps = lefts.slice(1).map((left, i) => +(left - lefts[i]).toFixed(1));
    expect(new Set(gaps).size).toBe(1);
  });

  it('draws a dashed baseline and 5 y labels', () => {
    expect(root().querySelector('line.previous-close-line')).not.toBeNull();
    expect(root().querySelectorAll('.chart-y-axis span').length).toBe(5);
  });

  it('header delta matches last minus first of the plotted series', () => {
    const change = 100_000 + 25 * 80 - weekPoints()[0].value;
    const text = root().querySelector('.gain')!.textContent!;
    expect(text).toContain(new Intl.NumberFormat(undefined, { style: 'currency', currency: 'USD' }).format(Math.abs(change)));
    expect(text).toContain('+');
  });

  it('shows an empty state instead of a flat line when there is no data', () => {
    fixture.componentRef.setInput('weekPoints', []);
    fixture.detectChanges();
    expect(root().querySelector('.chart-empty-label')).not.toBeNull();
    expect(root().querySelector('path.chart-line')!.getAttribute('d')).toBe('');
  });
});

describe('StockChartComponent regression', () => {
  it('1D still renders from intraday points with hourly session labels', () => {
    const fixture = TestBed.createComponent(StockChartComponent);
    const intraday = Array.from({ length: 60 }, (_, i) => ({
      timestamp: new Date(Date.parse('2026-11-25T09:30:00-05:00') + i * 60_000).toISOString(), value: 100 + i,
    }));
    fixture.componentRef.setInput('intradayPoints', intraday);
    fixture.componentRef.setInput('marketSessionOpen', '2026-11-25T09:30:00-05:00');
    fixture.componentRef.setInput('marketSessionClose', '2026-11-25T16:00:00-05:00');
    fixture.componentRef.setInput('marketSessionTradingDay', true);
    fixture.componentRef.setInput('livePoint', intraday[intraday.length - 1]);
    fixture.componentRef.setInput('selectedRange', '1D');
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('path.chart-line')!.getAttribute('d')!.split('L').length).toBe(60);
    expect(root.textContent).toContain('Today’s account value');
  });

  it('1M still uses historical points on a calendar axis', () => {
    const fixture = TestBed.createComponent(StockChartComponent);
    const historical = Array.from({ length: 20 }, (_, i) => ({
      timestamp: new Date(Date.parse('2026-11-01T21:00:00Z') + i * 86_400_000).toISOString(), value: 100 + i,
    }));
    fixture.componentRef.setInput('historicalPoints', historical);
    fixture.componentRef.setInput('selectedRange', '1M');
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('path.chart-line')!.getAttribute('d')!.split('L').length).toBe(20);
  });
});

describe('StockChartComponent selection handles', () => {
  const setup = () => {
    const fixture = TestBed.createComponent(StockChartComponent);
    const historical = Array.from({ length: 20 }, (_, i) => ({
      timestamp: new Date(Date.parse('2026-11-01T21:00:00Z') + i * 86_400_000).toISOString(), value: 100 + i,
    }));
    fixture.componentRef.setInput('historicalPoints', historical);
    fixture.componentRef.setInput('selectedRange', '1M');
    fixture.detectChanges();
    const chart = fixture.componentInstance;
    chart.rangeSelection = { startPoint: historical[5], endPoint: historical[10] };
    fixture.debugElement.injector.get(ChangeDetectorRef).markForCheck();
    fixture.detectChanges();
    return { fixture, chart, historical, root: fixture.nativeElement as HTMLElement };
  };
  const key = (el: Element, name: string, shiftKey = false) => el.dispatchEvent(new KeyboardEvent('keydown', { key: name, shiftKey, bubbles: true }));

  it('shows two draggable handles and a reset control for a selection', () => {
    const { root } = setup();
    expect(root.querySelectorAll('.chart-selection-handle').length).toBe(2);
    expect(root.querySelector('.selection-reset')).toBeTruthy();
  });

  it('moves a boundary with the keyboard without crossing the other, and clears on Escape', () => {
    const { fixture, chart, historical, root } = setup();
    const [start, end] = Array.from(root.querySelectorAll('.chart-selection-handle'));
    key(end, 'ArrowRight');
    expect(chart.rangeSelection).toEqual({ startPoint: historical[5], endPoint: historical[11] });
    key(start, 'ArrowRight', true);
    expect(chart.rangeSelection!.startPoint).toBe(historical[5]);
    key(start, 'ArrowLeft');
    expect(chart.rangeSelection).toEqual({ startPoint: historical[11], endPoint: historical[4] });
    key(end, 'Escape');
    fixture.debugElement.injector.get(ChangeDetectorRef).markForCheck();
    fixture.detectChanges();
    expect(chart.rangeSelection).toBeNull();
    expect(root.querySelector('.chart-selection-handle')).toBeNull();
  });

  it('keeps the selection when a handle is pressed, and clears it from the reset button', () => {
    const { fixture, chart, root } = setup();
    root.querySelector('.chart-selection-handle')!.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, button: 0, pointerId: 1 }));
    expect(chart.rangeSelection).not.toBeNull();
    (root.querySelector('.selection-reset') as HTMLButtonElement).click();
    expect(chart.rangeSelection).toBeNull();
  });
});
