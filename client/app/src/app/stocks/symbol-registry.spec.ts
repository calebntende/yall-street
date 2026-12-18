import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { REGISTRY_TTL_MS, SymbolRegistry, filterSymbols } from './symbol-registry';
import { CompanySummary } from './stock.service';

const ITEMS: CompanySummary[] = [
  { symbol: 'AAPL', name: 'Apple Inc.', exchange: 'NASDAQ' },
  { symbol: 'MSFT', name: 'Microsoft Corp.', exchange: 'NASDAQ' },
  { symbol: 'SPY', name: 'SPDR S&P 500 ETF', exchange: 'NYSE Arca' },
  { symbol: 'AMZN', name: 'Amazon.com Inc.', exchange: 'NASDAQ' },
];

describe('filterSymbols', () => {
  it('returns nothing for an empty query', () => expect(filterSymbols(ITEMS, '  ')).toEqual([]));

  it('matches by symbol or company name, case-insensitively', () => {
    expect(filterSymbols(ITEMS, 'micro').map(i => i.symbol)).toEqual(['MSFT']);
    expect(filterSymbols(ITEMS, 'aapl').map(i => i.symbol)).toEqual(['AAPL']);
  });

  it('ranks exact and prefix symbol matches first', () => {
    expect(filterSymbols(ITEMS, 'a').map(i => i.symbol)[0]).toBe('AAPL');
    expect(filterSymbols(ITEMS, 'spy')[0].symbol).toBe('SPY');
  });

  it('works with a single character', () => expect(filterSymbols(ITEMS, 'm').length).toBeGreaterThan(0));

  it('limits the number of results', () => expect(filterSymbols(ITEMS, 'a', 2).length).toBe(2));
});

describe('SymbolRegistry', () => {
  let http: HttpTestingController;
  let registry: SymbolRegistry;

  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-11-27T15:00:00Z'));
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    registry = TestBed.inject(SymbolRegistry);
  });

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  it('fetches once and shares the result between callers', () => {
    const results: number[] = [];
    registry.load().subscribe(items => results.push(items.length));
    registry.load().subscribe(items => results.push(items.length));
    http.expectOne('/yall/stocks').flush(ITEMS);
    expect(results).toEqual([4, 4]);
  });

  it('serves the stored copy for 24 hours without any request', () => {
    registry.load().subscribe();
    http.expectOne('/yall/stocks').flush(ITEMS);

    registry.reset();
    vi.setSystemTime(Date.now() + REGISTRY_TTL_MS - 1000);
    let count = 0;
    registry.load().subscribe(items => (count = items.length));
    http.expectNone('/yall/stocks');
    expect(count).toBe(4);
  });

  it('refetches after the 24 hour expiry', () => {
    registry.load().subscribe();
    http.expectOne('/yall/stocks').flush(ITEMS);

    registry.reset();
    vi.setSystemTime(Date.now() + REGISTRY_TTL_MS + 1000);
    registry.load().subscribe();
    http.expectOne('/yall/stocks').flush(ITEMS.slice(0, 1));
  });

  it('falls back to the stale copy when the refresh fails', () => {
    registry.load().subscribe();
    http.expectOne('/yall/stocks').flush(ITEMS);

    registry.reset();
    vi.setSystemTime(Date.now() + REGISTRY_TTL_MS + 1000);
    let count = 0;
    registry.load().subscribe(items => (count = items.length));
    http.expectOne('/yall/stocks').flush('boom', { status: 500, statusText: 'Server Error' });
    expect(count).toBe(4);
  });

  it('errors when there is nothing cached and the request fails', () => {
    let failed = false;
    registry.load().subscribe({ error: () => (failed = true) });
    http.expectOne('/yall/stocks').flush('boom', { status: 500, statusText: 'Server Error' });
    expect(failed).toBe(true);
  });
});
