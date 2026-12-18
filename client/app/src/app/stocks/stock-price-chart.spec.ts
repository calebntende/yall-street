import { TestBed } from '@angular/core/testing';
import { describe, expect, it, vi } from 'vitest';
import { StockPriceChart } from './stock-price-chart';

describe('StockPriceChart 1D session axis', () => {
  const OPEN = '2024-06-12T09:30:00-04:00';
  const CLOSE = '2024-06-12T16:00:00-04:00';
  const make = (points: { timestamp: string; value: number }[], live: { timestamp: string; value: number } | null = null) => {
    const chart = TestBed.createComponent(StockPriceChart).componentInstance;
    Object.assign(chart, { range: '1D', sessionOpen: OPEN, sessionClose: CLOSE, previousClose: 100, points, livePoint: live });
    chart.ngOnChanges();
    return chart;
  };
  const xAt = (chart: StockPriceChart, iso: string) => chart.coordinates.find(c => c.time === new Date(iso).getTime())!.x;

  it('starts at the left edge at 9:30 ET and ends at the latest bar, not at the right edge', () => {
    const chart = make([
      { timestamp: OPEN, value: 100 },
      { timestamp: '2024-06-12T14:30:00-04:00', value: 102 },
    ]);
    expect(chart.coordinates[0].x).toBe(chart.plotLeft);
    const mid = xAt(chart, '2024-06-12T14:30:00-04:00');
    expect(mid).toBeCloseTo(chart.plotLeft + (5 / 6.5) * (chart.plotRight - chart.plotLeft), 1);
  });

  it('ignores live ticks outside the session (pre-market / after-hours)', () => {
    const chart = make([{ timestamp: OPEN, value: 100 }, { timestamp: '2024-06-12T12:00:00-04:00', value: 101 }],
      { timestamp: '2024-06-12T18:00:00-04:00', value: 150 });
    expect(chart.coordinates.length).toBe(2);
  });

  it('keeps the axis fixed and breaks the line over a missing stretch', () => {
    const chart = make([
      { timestamp: OPEN, value: 100 },
      { timestamp: '2024-06-12T09:35:00-04:00', value: 101 },
      { timestamp: '2024-06-12T09:40:00-04:00', value: 101 },
      { timestamp: '2024-06-12T13:00:00-04:00', value: 102 },
    ]);
    expect(chart.linePath.match(/M/g)?.length).toBe(2);
    expect(chart.coordinates[0].x).toBe(chart.plotLeft);
  });
});

describe('StockPriceChart range selection', () => {
  const OPEN = '2024-06-12T09:30:00-04:00';
  const CLOSE = '2024-06-12T16:00:00-04:00';
  const points = [
    { timestamp: OPEN, value: 100 },
    { timestamp: '2024-06-12T10:30:00-04:00', value: 104 },
    { timestamp: '2024-06-12T12:30:00-04:00', value: 99 },
    { timestamp: '2024-06-12T14:30:00-04:00', value: 110 },
  ];
  const setup = () => {
    const fixture = TestBed.createComponent(StockPriceChart);
    const chart = fixture.componentInstance;
    Object.assign(chart, { range: '1D', sessionOpen: OPEN, sessionClose: CLOSE, previousClose: 100, points });
    chart.ngOnChanges();
    fixture.detectChanges();
    const emitted: unknown[] = [];
    chart.selectionChange.subscribe(value => emitted.push(value));
    return { fixture, chart, emitted };
  };
  const svg = (fixture: ReturnType<typeof setup>['fixture']) => fixture.nativeElement.querySelector('.chart-svg') as SVGSVGElement;
  const fire = (target: Element, type: string, clientX: number) =>
    target.dispatchEvent(new PointerEvent(type, { clientX, pointerId: 1, button: 0, bubbles: true }));

  it('reports the selected range, price change and percent, and colours it by direction', () => {
    const { chart, emitted } = setup();
    chart.selection.extend(1, 1);
    const view = chart.selectionView!;
    expect(view.tone).toBe('negative');
    expect(view.change).toBeCloseTo(-5);
    expect(view.changeText).toBe('-$5.00 (-4.81%)');
    expect(view.label).toContain('10:30');
    expect(view.label).toContain('12:30');
    expect(emitted.at(-1)).toMatchObject({ tone: 'negative', change: -5 });
    chart.selection.extend(2, 1);
    expect(chart.selectionView!.tone).toBe('positive');
  });

  it('renders highlight, dimmed line, two labelled handles and a reset control, then clears', () => {
    const { fixture, chart, emitted } = setup();
    chart.selection.extend(1, 2);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.sel-handle').length).toBe(2);
    expect(el.querySelectorAll('.sel-value').length).toBe(2);
    expect(el.querySelector('.price-line.dimmed')).not.toBeNull();
    expect(el.querySelector('.price-line.selected-line')).not.toBeNull();
    expect(el.querySelector('.selection-summary')!.textContent).toContain('+$');
    (el.querySelector('.selection-reset') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(el.querySelector('.sel-handle')).toBeNull();
    expect(el.querySelector('.selection-summary')).toBeNull();
    expect(emitted.at(-1)).toBeNull();
  });

  it('supports keyboard selection on the chart and on the handles', () => {
    const { fixture, chart } = setup();
    const key = (target: Element, name: string, shiftKey = false) => target.dispatchEvent(new KeyboardEvent('keydown', { key: name, shiftKey, bubbles: true }));
    key(svg(fixture), 'ArrowLeft');
    key(svg(fixture), 'ArrowLeft', true);
    expect(chart.selected).toEqual({ start: 1, end: 2 });
    fixture.detectChanges();
    const end = fixture.nativeElement.querySelectorAll('.sel-handle')[1] as Element;
    key(end, 'ArrowRight');
    expect(chart.selected).toEqual({ start: 1, end: 3 });
    key(end, 'Escape');
    expect(chart.selected).toBeNull();
  });

  it('clears on a click outside the chart but not inside, and when the data changes', () => {
    const { fixture, chart } = setup();
    chart.selection.extend(0, 2);
    fixture.nativeElement.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }));
    expect(chart.selected).not.toBeNull();
    document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }));
    expect(chart.selected).toBeNull();
    chart.selection.extend(0, 2);
    chart.ngOnChanges({ range: { previousValue: '1D', currentValue: '1W', firstChange: false, isFirstChange: () => false } });
    expect(chart.selected).toBeNull();
  });

  it('drags to select with the pointer and keeps the hover tooltip outside a drag', () => {
    const { fixture, chart } = setup();
    const surface = svg(fixture);
    vi.spyOn(surface, 'getBoundingClientRect').mockReturnValue({ left: 0, top: 0, width: chart.width, height: 320, right: chart.width, bottom: 320, x: 0, y: 0, toJSON: () => ({}) });
    const xAt = (i: number) => chart.coordinates[i].x;
    fire(surface, 'pointermove', xAt(1));
    expect(chart.hoverTime).toBe(chart.coordinates[1].time);
    fire(surface, 'pointerdown', xAt(1));
    fire(surface, 'pointermove', xAt(3));
    fire(surface, 'pointerup', xAt(3));
    expect(chart.selected).toEqual({ start: 1, end: 3 });
    expect(chart.hoverTime).toBeNull();
  });
});
