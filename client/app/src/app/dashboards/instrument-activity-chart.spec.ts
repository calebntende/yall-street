import { ComponentFixture, TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { InstrumentActivityChart } from './instrument-activity-chart';

describe('InstrumentActivityChart', () => {
  let fixture: ComponentFixture<InstrumentActivityChart>;

  const weekResponse = {
    from: '2026-11-01',
    toExclusive: '2026-11-08',
    series: [{
      symbol: 'AAPL',
      totalExecutions: 3,
      points: [
        { date: '2026-11-01', executionCount: 2 },
        { date: '2026-11-07', executionCount: 1 },
      ],
    }],
  };

  it('draws a smooth line with an area fill and a readable x-axis', () => {
    fixture = TestBed.createComponent(InstrumentActivityChart);
    fixture.componentRef.setInput('days', 7);
    fixture.componentRef.setInput('response', weekResponse);
    fixture.detectChanges();

    const root = fixture.nativeElement as HTMLElement;
    const path = root.querySelector('.activity-line')!.getAttribute('d')!;
    expect(path.startsWith('M')).toBe(true);
    expect(path.match(/C/g)).toHaveLength(6);
    expect(root.querySelector('.activity-area')).not.toBeNull();
    expect(root.querySelectorAll('.x-label').length).toBeGreaterThanOrEqual(4);
    expect(root.querySelector('svg')?.getAttribute('aria-label')).toContain('2026-11-01 to 2026-11-07');
  });

  it('shows every instrument for the hovered day', () => {
    fixture = TestBed.createComponent(InstrumentActivityChart);
    fixture.componentRef.setInput('days', 7);
    fixture.componentRef.setInput('response', weekResponse);
    fixture.detectChanges();

    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelector('.tooltip')).toBeNull();
    root.querySelectorAll<SVGRectElement>('.hit-area')[0].dispatchEvent(new Event('mouseenter'));
    fixture.detectChanges();

    expect(root.querySelector('.tooltip')?.textContent).toContain('AAPL');
    expect(root.querySelector('.tooltip b')?.textContent).toBe('2');
    expect(root.querySelectorAll('.hover-dot')).toHaveLength(1);
  });

  it('groups long ranges into months', () => {
    fixture = TestBed.createComponent(InstrumentActivityChart);
    fixture.componentRef.setInput('days', 1825);
    fixture.componentRef.setInput('response', {
      from: '2021-12-05',
      toExclusive: '2026-12-04',
      series: [{ symbol: 'AAPL', totalExecutions: 2, points: [{ date: '2026-12-03', executionCount: 2 }] }],
    });
    fixture.detectChanges();

    const root = fixture.nativeElement as HTMLElement;
    const buckets = root.querySelector('.activity-line')!.getAttribute('d')!.split('C').length;
    expect(buckets).toBeGreaterThan(55);
    expect(buckets).toBeLessThan(70);
    expect(root.querySelectorAll('.x-label').length).toBeLessThanOrEqual(7);
  });

  it('does not render a chart when there are no executions', () => {
    fixture = TestBed.createComponent(InstrumentActivityChart);
    fixture.componentRef.setInput('response', { from: '2026-11-01', toExclusive: '2026-12-01', series: [] });
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).querySelector('svg')).toBeNull();
  });
});
