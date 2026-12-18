import { HttpClient } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { Subject, of } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MarketIndicesService } from './market-indices.service';
import { IndexQuote, MarketIndices, RealtimeService } from './realtime.service';

const quote = (value: number | null): IndexQuote => ({
  name: 'S&P 500',
  symbol: 'SPX',
  proxySymbol: 'SPY',
  proxy: true,
  value,
  previousClose: 99,
  change: value == null ? null : value - 99,
  changePercent: value == null ? null : (value / 99 - 1) * 100,
  status: value == null ? 'UNAVAILABLE' : 'OPEN',
  stale: false,
  asOf: '2026-12-08T11:59:00Z',
});

const snapshot = (updatedAt: string, value: number | null = 100): MarketIndices => ({
  marketStatus: 'OPEN',
  source: 'test',
  updatedAt,
  indices: [quote(value)],
});

describe('MarketIndicesService', () => {
  afterEach(() => {
    vi.clearAllTimers();
    vi.useRealTimers();
    TestBed.resetTestingModule();
  });

  it('keeps the newest HTTP or STOMP snapshot and marks reconnect data as a baseline', () => {
    vi.useFakeTimers();
    const marketIndices$ = new Subject<MarketIndices>();
    const reconnected$ = new Subject<void>();
    TestBed.configureTestingModule({
      providers: [
        { provide: HttpClient, useValue: { get: () => of(snapshot('2026-12-08T12:00:00Z')) } },
        { provide: RealtimeService, useValue: { marketIndices$, reconnected$, connect: vi.fn() } },
      ],
    });

    const service = TestBed.inject(MarketIndicesService);
    service.start();
    marketIndices$.next(snapshot('2026-12-08T12:00:02Z', 102));
    marketIndices$.next(snapshot('2026-12-08T12:00:01Z', 999));
    marketIndices$.next(snapshot('2026-12-08T12:00:03Z', null));
    expect(service.data()?.updatedAt).toBe('2026-12-08T12:00:03Z');
    expect(service.data()?.indices[0].value).toBe(102);
    expect(service.data()?.indices[0].stale).toBe(true);

    reconnected$.next();
    expect(service.baselineRevision()).toBe(1);
    expect(service.data()?.updatedAt).toBe('2026-12-08T12:00:03Z');
  });
});
