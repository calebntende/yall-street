import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router } from '@angular/router';
import { NEVER, of } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthService } from '../auth/auth.service';
import { HomeService } from '../auth/home.service';
import { RealtimeService } from '../shared/realtime.service';
import { StockDetail, StockService } from './stock.service';
import { StockDetails } from './stock-details';
import { WatchlistService } from './watchlist.service';

const stockDetail = (fundamentals: Partial<StockDetail> = {}): StockDetail => ({
  symbol: 'AAPL',
  companyName: 'Apple Inc.',
  exchange: 'NASDAQ',
  currency: 'USD',
  price: 100,
  previousClose: 99,
  change: 1,
  changePercent: 1.01,
  priceAsOf: '2026-12-09T15:00:00Z',
  marketOpen: false,
  dataSource: 'FAUXNANCE',
  open: 99,
  dayHigh: 101,
  dayLow: 98,
  week52High: 120,
  week52Low: 80,
  marketCap: null,
  peRatio: null,
  volume: null,
  dividendYield: null,
  quarterlyDividend: null,
  sessionOpen: '2026-12-09T09:30:00-05:00',
  sessionClose: '2026-12-09T16:00:00-05:00',
  cashBalance: 1000,
  sharesOwned: 0,
  ...fundamentals,
});

describe('StockDetails fundamentals refresh', () => {
  afterEach(() => {
    vi.clearAllTimers();
    vi.useRealTimers();
    TestBed.resetTestingModule();
  });

  it('accepts updated fundamentals when the quote timestamp has not changed', () => {
    vi.useFakeTimers();
    const updated = stockDetail({
      marketCap: 1_000_000,
      peRatio: 25,
      volume: 12_345,
      dividendYield: 1.5,
      quarterlyDividend: 0.25,
    });
    TestBed.configureTestingModule({
      providers: [
        { provide: ActivatedRoute, useValue: { paramMap: NEVER } },
        { provide: Router, useValue: { navigateByUrl: vi.fn() } },
        { provide: AuthService, useValue: { clearSession: vi.fn() } },
        { provide: HomeService, useValue: { lastKnown: null } },
        { provide: WatchlistService, useValue: {
          symbols: signal([]),
          pending: signal(false),
          load: () => of([]),
          has: () => false,
          changes$: NEVER,
          mutationSuccess$: NEVER,
          setWatched: () => of([]),
        } },
        { provide: StockService, useValue: { detail: () => of(updated) } },
        {
          provide: RealtimeService,
          useValue: { state: signal('live'), reconnected$: NEVER, positions$: NEVER },
        },
      ],
    });
    const component = TestBed.createComponent(StockDetails).componentInstance;
    component.symbol = 'AAPL';
    component.detail = stockDetail();

    component['pollDetail']();

    expect(component.detail).toMatchObject({
      price: 100,
      priceAsOf: updated.priceAsOf,
      marketCap: 1_000_000,
      peRatio: 25,
      volume: 12_345,
      dividendYield: 1.5,
      quarterlyDividend: 0.25,
    });
  });
});
