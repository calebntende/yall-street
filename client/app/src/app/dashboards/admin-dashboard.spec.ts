import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, Subject } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AdminLimitOrder, AdminService } from '../auth/admin.service';
import { AuthService } from '../auth/auth.service';
import { AdminDashboard } from './admin-dashboard';
import { RealtimeService, TradeActivityUpdate } from '../shared/realtime.service';

describe('AdminDashboard metrics', () => {
  let dashboard: AdminDashboard;
  let loadDashboardMetrics: ReturnType<typeof vi.fn>;
  let tradeActivity: Subject<TradeActivityUpdate>;
  let loadRecentTrades: ReturnType<typeof vi.fn>;
  let loadOpenLimitOrders: ReturnType<typeof vi.fn>;
  let loadAlerts: ReturnType<typeof vi.fn>;
  let reconnected: Subject<void>;
  let currentUser: { username: string; email: string; role: 'ADMIN' | 'ANALYST'; lastLoginAt: null };

  beforeEach(() => {
    tradeActivity = new Subject<TradeActivityUpdate>();
    reconnected = new Subject<void>();
    currentUser = { username: 'admin', email: 'admin@example.test', role: 'ADMIN', lastLoginAt: null };
    loadDashboardMetrics = vi.fn(() => of({
      activeUsers: 8,
      activeUsersYesterday: 7,
      ordersToday: 6,
      ordersYesterday: 3,
      tradingVolumeToday: 125.5,
      tradingVolumeYesterday: 100,
    }));
    loadRecentTrades = vi.fn(() => of([]));
    loadOpenLimitOrders = vi.fn(() => of([]));
    loadAlerts = vi.fn(() => of([]));
    TestBed.configureTestingModule({
      imports: [AdminDashboard],
      providers: [
        { provide: AdminService, useValue: {
          loadDashboardMetrics,
          loadRecentTrades,
          loadOpenLimitOrders,
          loadVolumeHistory: vi.fn(() => of([])),
          loadAlerts,
          loadMetricsSnapshot: vi.fn(() => new Subject()),
        } },
        { provide: RealtimeService, useValue: {
          adminTrades: () => tradeActivity.asObservable(),
          adminMetrics: () => new Subject().asObservable(),
          state: () => 'live',
          reconnected$: reconnected,
        } },
        { provide: AuthService, useValue: { clearSession: vi.fn(), user: () => currentUser } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
        provideRouter([]),
      ],
    });
    dashboard = TestBed.runInInjectionContext(() => new AdminDashboard());
  });

  afterEach(() => TestBed.resetTestingModule());

  it('loads the admin dashboard metrics', () => {
    dashboard.loadDashboardMetrics();

    expect(loadDashboardMetrics).toHaveBeenCalledOnce();
    expect(dashboard.metrics?.activeUsers).toBe(8);
  });

  it('renders three metric cards and no trading-volume chart', () => {
    const fixture = TestBed.createComponent(AdminDashboard);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('.metric-card')).toHaveLength(3);
    expect(fixture.nativeElement.querySelector('.volume-chart')).toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('Trading volume');

    fixture.destroy();
  });

  it('hides connection status for administrators while preserving the read-only badge', () => {
    const fixture = TestBed.createComponent(AdminDashboard);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.connection-status')).toBeNull();
    expect(fixture.nativeElement.querySelector('.access-label')?.textContent).toContain('Read-only access');
    fixture.destroy();
  });

  it('keeps connection status visible for Priya when her role is ADMIN', () => {
    currentUser = { username: 'Priya', email: 'unused@example.test', role: 'ADMIN', lastLoginAt: null };
    const fixture = TestBed.createComponent(AdminDashboard);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.connection-status')?.textContent).toContain('LIVE');
    fixture.destroy();
  });

  it('reloads the alert list on reconnect even when the open-alert count is unchanged', () => {
    dashboard.ngOnInit();
    const callsBeforeReconnect = loadAlerts.mock.calls.length;

    reconnected.next();

    expect(loadAlerts).toHaveBeenCalledTimes(callsBeforeReconnect + 1);
    expect(loadRecentTrades).toHaveBeenCalledTimes(2);
    expect(loadOpenLimitOrders).toHaveBeenCalledTimes(2);
    dashboard.ngOnDestroy();
  });

  it('shows open limit order details and a link to the admin order page', () => {
    const order: AdminLimitOrder = {
      username: 'alice',
      orderId: 23,
      side: 'BUY',
      symbol: 'AAPL',
      quantity: 2,
      limitPrice: 95,
      status: 'PENDING',
      submittedAt: '2026-12-03T09:00:00',
    };
    loadOpenLimitOrders.mockReturnValue(of([order]));
    const fixture = TestBed.createComponent(AdminDashboard);
    fixture.detectChanges();

    const panel = fixture.nativeElement.querySelector('.limit-orders-panel') as HTMLElement;
    expect(panel.textContent).toContain('alice');
    expect(panel.textContent).toContain('$95.00');
    expect(panel.querySelector('a[href="/admin/orders/23"]')).not.toBeNull();

    fixture.destroy();
  });

  it('shows execution and settlement timestamps under their matching columns', () => {
    loadRecentTrades.mockReturnValue(of([{
      tradeId: 7,
      orderId: 47,
      accountId: 42,
      userId: 42,
      tradeType: 'BUY',
      stockSymbol: 'AAPL',
      quantity: 1,
      executionPrice: 100,
      totalAmount: 100,
      currency: 'USD',
      executionTimestamp: '2026-12-03T15:00:00Z',
      status: 'EXECUTED',
      settledAt: '2026-12-05T15:00:00Z',
      orderType: 'MARKET',
      limitPrice: null,
    }]));
    const fixture = TestBed.createComponent(AdminDashboard);
    fixture.detectChanges();

    const row = fixture.nativeElement.querySelector('.trade-activity-panel tbody tr') as HTMLTableRowElement;
    expect(row.cells[0].querySelector('a[href="/admin/orders/47"]')?.textContent).toBe('#47');
    expect(row.cells[9].querySelector('time')?.getAttribute('datetime')).toBe('2026-12-03T15:00:00Z');
    expect(row.cells[10].querySelector('time')?.getAttribute('datetime')).toBe('2026-12-05T15:00:00Z');

    fixture.destroy();
  });

  it('shows five recent trades at a time and navigates to the next five', () => {
    loadRecentTrades.mockReturnValue(of(Array.from({ length: 7 }, (_, index) => ({
      tradeId: index + 1,
      orderId: null,
      accountId: 42,
      userId: 42,
      tradeType: 'BUY' as const,
      stockSymbol: `STK${index + 1}`,
      quantity: 1,
      executionPrice: 100,
      totalAmount: 100,
      currency: 'USD',
      executionTimestamp: `2026-12-03T15:00:0${index}Z`,
      status: 'EXECUTED',
      orderType: 'MARKET' as const,
      limitPrice: null,
    }))));
    const fixture = TestBed.createComponent(AdminDashboard);
    fixture.detectChanges();

    const panel = fixture.nativeElement.querySelector('.trade-activity-panel') as HTMLElement;
    expect(panel.querySelectorAll('tbody tr')).toHaveLength(5);
    expect((panel.querySelector('.trade-pagination span') as HTMLElement).textContent.trim()).toBe('1–5 of 7');
    expect((panel.querySelector('[aria-label="Previous recent trades"]') as HTMLButtonElement).disabled).toBe(true);

    (panel.querySelector('[aria-label="Next recent trades"]') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(panel.querySelectorAll('tbody tr')).toHaveLength(2);
    expect((panel.querySelector('tbody tr td.symbol-cell') as HTMLElement).textContent.trim()).toBe('STK2');
    expect((panel.querySelector('.trade-pagination span') as HTMLElement).textContent.trim()).toBe('6–7 of 7');
    expect((panel.querySelector('[aria-label="Next recent trades"]') as HTMLButtonElement).disabled).toBe(true);

    fixture.destroy();
  });

  it('shows percentage comparisons and handles a zero baseline', () => {
    expect(dashboard.changeLabel(6, 3)).toBe('+100.0% vs yesterday');
    expect(dashboard.changeLabel(0, 0)).toBe('0% vs yesterday');
    expect(dashboard.changeLabel(1, 0)).toBe('New vs yesterday');
  });

  it('adds live executions once and keeps the feed in reverse chronological order', () => {
    dashboard.ngOnInit();
    const update: TradeActivityUpdate = {
      eventId: 'event-2',
      eventType: 'TRADE_EXECUTED',
      schemaVersion: 1,
      tradeId: 2,
      orderId: 2,
      accountId: 42,
      userId: 42,
      stockSymbol: 'AAPL',
      tradeType: 'BUY',
      quantity: 2,
      executionPrice: 100,
      totalAmount: 200,
      currency: 'USD',
      executionTimestamp: '2026-12-03T15:00:02Z',
      correlationId: 'client-2',
    };
    tradeActivity.next(update);
    tradeActivity.next(update);
    tradeActivity.next({ ...update, tradeId: 1, executionTimestamp: '2026-12-03T15:00:01Z' });

    expect(dashboard.recentTrades.map(trade => trade.tradeId)).toEqual([2, 1]);
    expect(dashboard.recentTrades[0].orderId).toBe(2);
    expect(dashboard.recentTrades[0].orderType).toBe('MARKET');
    dashboard.ngOnDestroy();
  });

  it('applies newer snapshots, ignores duplicates and stale versions, and never shows negative alerts', () => {
    dashboard.loadDashboardMetrics();
    const snapshot = (version: number, ordersToday: number, openAlerts = 0) => ({
      version, generatedAt: '2026-12-03T15:00:00Z', activeUsers: 8, activeUsersYesterday: 7, ordersToday,
      ordersYesterday: 3, tradingVolumeToday: 125.5, tradingVolumeYesterday: 100, openAlerts,
    });
    const receive = (value: ReturnType<typeof snapshot>) =>
      (dashboard as unknown as { receiveSnapshot(s: unknown): void }).receiveSnapshot(value);

    receive(snapshot(5, 7));
    expect(dashboard.metrics?.ordersToday).toBe(7);
    expect(dashboard.flashClass('orders')).toMatch(/^flash-good-/);
    receive(snapshot(5, 9));
    receive(snapshot(4, 9));
    expect(dashboard.metrics?.ordersToday).toBe(7);
    receive(snapshot(6, 7, -2));
    expect(dashboard.openAlerts).toBe(0);
    dashboard.ngOnDestroy();
  });
});
