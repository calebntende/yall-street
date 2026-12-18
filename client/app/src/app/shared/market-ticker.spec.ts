import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { of, throwError } from 'rxjs';
import { describe, expect, it } from 'vitest';
import { StockService } from '../stocks/stock.service';
import { MarketIndicesService } from './market-indices.service';
import { IndexQuote, MarketIndices } from './realtime.service';
import { MarketTicker } from './market-ticker';

const quote = (symbol: string, name: string, value: number | null, change: number | null, percent: number | null): IndexQuote => ({
  name, symbol, proxySymbol: `${symbol}X`, proxy: true, value, previousClose: null, change, changePercent: percent,
  status: value == null ? 'UNAVAILABLE' : 'OPEN', stale: false, asOf: null,
});

const SNAPSHOT: MarketIndices = {
  marketStatus: 'OPEN',
  source: 'Values are shown via ETF proxies.',
  updatedAt: null,
  indices: [
    quote('SPX', 'S&P 500', 500.1, 2.5, 0.5),
    quote('DJI', 'Dow 30', 400, -4, -1),
    quote('IXIC', 'Nasdaq Composite', 300, 0, 0),
    quote('RUT', 'Russell 2000', null, null, null),
  ],
  ticker: [
    quote('SPX', 'S&P 500', 500.1, 2.5, 0.5),
    quote('DJI', 'Dow 30', 400, -4, -1),
    quote('IXIC', 'Nasdaq Composite', 300, 0, 0),
    quote('RUT', 'Russell 2000', null, null, null),
    quote('GOLD', 'Gold', 210, 1, 0.4),
  ],
};

function render(data: MarketIndices | null, failed = false, history: () => unknown = () => of({ points: [{ value: 1 }, { value: 2 }] })) {
  TestBed.configureTestingModule({
    providers: [
      { provide: MarketIndicesService, useValue: { data: signal(data), failed: signal(failed), baselineRevision: signal(0), start: () => {} } },
      { provide: StockService, useValue: { history } },
    ],
  });
  const fixture = TestBed.createComponent(MarketTicker);
  fixture.detectChanges();
  return fixture.nativeElement as HTMLElement;
}

describe('MarketTicker', () => {
  it('shows the market status and every ticker item in one row with accessible summaries', () => {
    const el = render(SNAPSHOT);
    expect(el.querySelector('.market-status')!.textContent).toContain('Market open');
    expect(el.querySelector('.index-grid')).toBeNull();
    const items = el.querySelectorAll('.ticker-item');
    expect(items.length).toBe(4);
    expect(items[0].querySelector('.visually-hidden')!.textContent).toContain('S&P 500: 500.10, up 2.50 points, 0.50 percent');
    expect(items[1].querySelector('.visually-hidden')!.textContent).toContain('down 4.00 points');
    expect(items[2].getAttribute('data-tone')).toBe('flat');
  });

  it('renders signed changes and tones without relying on color', () => {
    const items = render(SNAPSHOT).querySelectorAll('.ticker-item');
    expect(items[0].getAttribute('data-tone')).toBe('up');
    expect(items[0].querySelector('.ticker-change')!.textContent).toContain('+2.50');
    expect(items[1].querySelector('.ticker-change')!.textContent).toContain('−4.00');
    expect(items[1].querySelector('.ticker-change')!.textContent).toContain('−1.00%');
  });

  it('omits securities without a quote', () => {
    const el = render(SNAPSHOT);
    expect(el.textContent).not.toContain('Unavailable');
    expect(el.querySelectorAll('.ticker-item').length).toBe(4);
  });

  it('shows loading and unavailable states', () => {
    expect(render(null).querySelector('.markets-state')!.textContent).toContain('Loading markets');
    TestBed.resetTestingModule();
    const failed = render(null, true).querySelector('.markets-state')!;
    expect(failed.getAttribute('role')).toBe('alert');
  });

  it('falls back to a flat sparkline when history fails', () => {
    const el = render(SNAPSHOT, false, () => throwError(() => new Error('down')));
    expect(el.querySelectorAll('.ticker-item app-sparkline .flat').length).toBe(4);
  });
});
