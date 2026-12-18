import { provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { of, Subject } from 'rxjs';
import { describe, expect, it } from 'vitest';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { AdminService } from '../auth/admin.service';
import { AuthService } from '../auth/auth.service';
import { HomeData, HomeService } from '../auth/home.service';
import { OrderHistoryService } from '../orders/order-history.service';
import { StockService } from '../stocks/stock.service';
import { ClientDashboard } from './client-dashboard';
import { MarketIndices, OrderUpdate, PriceTick, RealtimeService } from '../shared/realtime.service';
import { MarketIndicesService } from '../shared/market-indices.service';
import { WatchlistService } from '../stocks/watchlist.service';

const ACCOUNT: HomeData = {
  accountName: 'Individual account',
  cashBalance: 0,
  equityValue: 0,
  currentTotalAccountValue: 0,
  inceptionValue: 0,
  valuationComplete: true,
  currentPositions: Array.from({ length: 12 }, (_, index) => ({
    symbol: `STK${index + 1}`,
    quantity: 1,
    averagePrice: 100,
    currentPrice: 100,
    marketValue: 100,
    dailyChangePercent: 0,
    priceAsOf: null,
  })),
  positionsTruncated: false,
  marketOpen: false,
  accountValueHistory: [],
  intradayAccountValueHistory: [],
  weeklyAccountValueHistory: [],
  weeklySessions: [],
  marketSessionOpen: '',
  marketSessionClose: '',
  marketSessionTradingDay: false,
  marketSessionEarlyClose: false,
  previousCloseAccountValue: null,
  marketDataAsOf: null,
  recentTrades: [],
  marketCarousel: [],
  watchlist: ['SPY', 'QQQ', 'TSLA', 'AMZN'].map(symbol => ({
    symbol,
    currentPrice: 100,
    dailyChangePercent: 1,
    status: 'OPEN',
  })),
  todoMenu: [],
};

describe('ClientDashboard stock links', () => {
  let served: HomeData = ACCOUNT;
  const liveOrders = new Subject<OrderUpdate>();
  const priceTicks = new Subject<PriceTick>();
  const portfolioSnapshots = new Subject<void>();

  it('links each horizon row to its stock and leaves Explore markets unchanged', () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: HomeService, useValue: { load: () => of(served), chartHistory: () => of({ points: [], sessions: [] }) } },
        { provide: OrderHistoryService, useValue: { load: () => of({ content: [] }) } },
        { provide: AuthService, useValue: { clearSession: () => {} } },
        { provide: WatchlistService, useValue: {
          symbols: signal(['SPY', 'QQQ', 'TSLA', 'AMZN']),
          error: signal(''),
          pending: signal(false),
          load: () => of(['SPY', 'QQQ', 'TSLA', 'AMZN']),
          mutationSuccess$: new Subject<string[]>(),
          setWatched: () => of([]),
        } },
        { provide: StockService, useValue: { history: () => of({ points: [] }) } },
        { provide: MarketIndicesService, useValue: {
          data: signal(null),
          failed: signal(false),
          baselineRevision: signal(0),
          start: () => {},
        } },
        { provide: RealtimeService, useValue: {
          orders$: liveOrders,
          portfolioSnapshots$: portfolioSnapshots,
          insights$: new Subject(),
          notifications$: new Subject(),
          reconnected$: new Subject<void>(),
          marketIndices$: new Subject<MarketIndices>(),
          prices: () => priceTicks,
          connect: () => {},
        } },
      ],
    });

    const fixture = TestBed.createComponent(ClientDashboard);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('app-market-ticker')).not.toBeNull();
    const totalCard = fixture.nativeElement.querySelector('.total-card') as HTMLElement;
    expect(totalCard.querySelector('app-rolling-price')).not.toBeNull();
    expect(totalCard.querySelector('app-sparkline')).toBeNull();
    TestBed.inject(HttpTestingController)
      .expectOne('/yall/notifications?page=0&pageSize=20')
      .flush({ notifications: [], unreadCount: 0, hasMore: false, realTimeEnabled: false });
    fixture.detectChanges();

    const links = Array.from(fixture.nativeElement.querySelectorAll('#watchlist .watchlist-row')) as HTMLAnchorElement[];
    expect(links.map(link => link.getAttribute('href'))).toEqual([
      '/stocks/SPY',
      '/stocks/QQQ',
      '/stocks/TSLA',
      '/stocks/AMZN',
    ]);
    expect(links.map(link => link.getAttribute('aria-label'))).toEqual([
      'View SPY stock details',
      'View QQQ stock details',
      'View TSLA stock details',
      'View AMZN stock details',
    ]);
    expect(fixture.nativeElement.querySelector('#watchlist .panel-link').getAttribute('href')).toBe('#watchlist');
    expect(fixture.nativeElement.querySelectorAll('#markets tbody tr')).toHaveLength(5);
    expect(fixture.nativeElement.querySelector('#markets .position-pagination span').textContent.trim()).toBe('1–5 of 12');
    const nextPositions = fixture.nativeElement.querySelector('#markets button[aria-label="Next positions"]') as HTMLButtonElement;
    nextPositions.click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('#markets .position-pagination span').textContent.trim()).toBe('6–10 of 12');
    expect(fixture.nativeElement.querySelector('#markets tbody tr td strong').textContent).toBe('STK6');
    const previousPositions = fixture.nativeElement.querySelector('#markets button[aria-label="Previous positions"]') as HTMLButtonElement;
    previousPositions.click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('#markets tbody tr td strong').textContent).toBe('STK1');

    priceTicks.next({
      symbol: 'SPY',
      price: 101,
      bid: null,
      ask: null,
      volume: null,
      seq: 1,
      ts: '2026-12-03T15:00:00Z',
    });
    fixture.detectChanges();
    expect(fixture.componentInstance.data?.watchlist[0].currentPrice).toBe(101);
    expect(fixture.nativeElement.querySelector('#watchlist .ticker-value strong').classList.contains('flash-up')).toBe(true);

    // A routine reload must not cancel a flash that is still running.
    portfolioSnapshots.next();
    fixture.detectChanges();
    expect(fixture.componentInstance.data?.watchlist[0].currentPrice).toBe(101);
    expect(fixture.nativeElement.querySelector('#watchlist .ticker-value strong').classList.contains('flash-up')).toBe(true);

    priceTicks.next({
      symbol: 'SPY',
      price: 102,
      bid: null,
      ask: null,
      volume: null,
      seq: 2,
      ts: '2026-12-03T15:01:00Z',
    });
    fixture.detectChanges();
    expect(fixture.componentInstance.data?.watchlist[0].currentPrice).toBe(102);

    // A price delivered by a reload (not a tick) must flash again once the previous flash has finished.
    const flashHost = fixture.nativeElement.querySelector('#watchlist .ticker-value strong') as HTMLElement;
    flashHost.dispatchEvent(new Event('animationend'));
    expect(flashHost.classList.contains('flash-up')).toBe(false);
    served = {
      ...ACCOUNT,
      watchlist: ACCOUNT.watchlist.map(item => item.symbol === 'SPY' ? { ...item, currentPrice: 103, priceAsOf: '2026-12-03T15:02:00Z' } : item),
    };
    portfolioSnapshots.next();
    fixture.detectChanges();
    expect(fixture.componentInstance.data?.watchlist[0].currentPrice).toBe(103);
    expect(flashHost.classList.contains('flash-up')).toBe(true);
    served = ACCOUNT;

    priceTicks.next({
      symbol: 'SPY',
      price: 99,
      bid: null,
      ask: null,
      volume: null,
      seq: 3,
      ts: '2026-12-03T15:00:30Z',
    });
    fixture.detectChanges();
    expect(fixture.componentInstance.data?.watchlist[0].currentPrice).toBe(103);

    const update: OrderUpdate = {
      clientOrderId: 'client-order-1',
      orderId: '99',
      status: 'EXECUTED',
      side: 'BUY',
      symbol: 'AAPL',
      quantity: 2,
      unitPrice: 100,
      totalAmount: 200,
      executedAt: '2026-12-03T15:00:00Z',
    };
    liveOrders.next(update);
    liveOrders.next(update);
    fixture.detectChanges();

    expect(fixture.componentInstance.recentOrders).toHaveLength(1);
    expect(fixture.componentInstance.recentOrders[0].status).toBe('EXECUTED');
    expect(fixture.nativeElement.querySelector('#orders').textContent).toContain('Buy AAPL');

    fixture.destroy();
    TestBed.inject(HttpTestingController).verify();
  });

  it('hides the US markets ticker when an admin views a client dashboard', () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: convertToParamMap({ username: 'alice' }) } },
        },
        { provide: HomeService, useValue: { load: () => of(ACCOUNT), chartHistory: () => of({ points: [], sessions: [] }) } },
        { provide: AdminService, useValue: {
          loadClientAccount: () => of({ username: 'alice', accountNumber: '1001', status: 'ACTIVE' }),
          loadClientHome: () => of(ACCOUNT),
          loadClientOrders: () => of({ content: [] }),
          loadClientChartHistory: () => of({ points: [], sessions: [] }),
        } },
        { provide: OrderHistoryService, useValue: { load: () => of({ content: [] }) } },
        { provide: AuthService, useValue: { clearSession: () => {} } },
        { provide: WatchlistService, useValue: {
          symbols: signal(['SPY', 'QQQ', 'TSLA', 'AMZN']),
          error: signal(''),
          pending: signal(false),
          load: () => of(['SPY', 'QQQ', 'TSLA', 'AMZN']),
          mutationSuccess$: new Subject<string[]>(),
          setWatched: () => of([]),
        } },
        { provide: StockService, useValue: { history: () => of({ points: [] }) } },
        { provide: MarketIndicesService, useValue: {
          data: signal(null),
          failed: signal(false),
          baselineRevision: signal(0),
          start: () => {},
        } },
        { provide: RealtimeService, useValue: {
          orders$: liveOrders,
          portfolioSnapshots$: portfolioSnapshots,
          insights$: new Subject(),
          notifications$: new Subject(),
          reconnected$: new Subject<void>(),
          marketIndices$: new Subject<MarketIndices>(),
          prices: () => priceTicks,
          connect: () => {},
        } },
      ],
    });

    const fixture = TestBed.createComponent(ClientDashboard);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('app-market-ticker')).toBeNull();
    fixture.destroy();
  });
});
