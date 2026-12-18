import { ChangeDetectorRef, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { AuthService, shouldShowRealtimeStatus } from '../auth/auth.service';
import { AdminAlert, AdminDashboardMetrics, AdminLimitOrder, AdminService, AdminTrade } from '../auth/admin.service';
import { RollingPrice } from '../stocks/rolling-price';
import { AdminMetricsSnapshot, TradeActivityUpdate, RealtimeService } from '../shared/realtime.service';

const METRICS_REFRESH_MS = 5_000;
const RECENT_TRADES_PAGE_SIZE = 5;

export type MetricKey = 'activeUsers' | 'orders' | 'alerts';
type FlashTone = 'good' | 'bad' | 'neutral';
export type ConnectionLabel = 'LIVE' | 'RECONNECTING' | 'AUTO-REFRESH';

const FLASH_MS = 1_300;

@Component({
  selector: 'app-admin-dashboard',
  imports: [RollingPrice, RouterLink],
  templateUrl: './admin-dashboard.html',
  styleUrl: './admin-dashboard.css',
})
export class AdminDashboard implements OnInit, OnDestroy {
  private readonly adminApi = inject(AdminService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly realtime = inject(RealtimeService);

  readonly showConnectionStatus = shouldShowRealtimeStatus(this.auth.user());
  metrics: AdminDashboardMetrics | null = null;
  metricsLoading = true;
  metricsError = '';
  alerts: AdminAlert[] = [];
  alertsLoaded = false;
  recentTrades: AdminTrade[] = [];
  recentTradesPage = 0;
  tradesLoading = true;
  tradesError = '';
  openLimitOrders: AdminLimitOrder[] = [];
  limitOrdersLoading = true;
  limitOrdersError = '';
  openAlerts: number | null = null;
  flashes: Partial<Record<MetricKey, { tone: FlashTone; n: number }>> = {};
  private flashTimers: Partial<Record<MetricKey, ReturnType<typeof setTimeout>>> = {};
  private lastSnapshotVersion = 0;
  private metricsRefreshTimer?: ReturnType<typeof setTimeout>;
  private metricsSub?: Subscription;
  private snapshotSub?: Subscription;
  private metricsFeedSub?: Subscription;
  private alertsSub?: Subscription;
  private recentTradesSub?: Subscription;
  private openLimitOrdersSub?: Subscription;
  private tradeActivitySub?: Subscription;
  private reconnectedSub?: Subscription;

  ngOnInit(): void {
    this.tradeActivitySub = this.realtime.adminTrades().subscribe(trade => this.receiveTrade(trade));
    this.metricsFeedSub = this.realtime.adminMetrics().subscribe(snapshot => this.receiveSnapshot(snapshot));
    this.reconnectedSub = this.realtime.reconnected$.subscribe(() => {
      this.loadRecentTrades();
      this.loadOpenLimitOrders();
      this.loadAlerts();
      this.loadSnapshot(true);
    });
    this.loadDashboardMetrics();
    this.loadSnapshot(true);
    this.loadAlerts();
    this.scheduleMetricsRefresh();
    this.loadRecentTrades();
    this.loadOpenLimitOrders();
  }

  ngOnDestroy(): void {
    clearTimeout(this.metricsRefreshTimer);
    Object.values(this.flashTimers).forEach(timer => clearTimeout(timer));
    this.metricsSub?.unsubscribe();
    this.snapshotSub?.unsubscribe();
    this.metricsFeedSub?.unsubscribe();
    this.alertsSub?.unsubscribe();
    this.recentTradesSub?.unsubscribe();
    this.openLimitOrdersSub?.unsubscribe();
    this.tradeActivitySub?.unsubscribe();
    this.reconnectedSub?.unsubscribe();
  }

  private loadAlerts(): void {
    this.alertsSub?.unsubscribe();
    this.alertsSub = this.adminApi.loadAlerts().subscribe({
      next: alerts => {
        this.alerts = alerts;
        this.alertsLoaded = true;
        this.setOpenAlerts(alerts.length);
        this.changeDetector.markForCheck();
      },
      error: () => {},
    });
  }

  private loadRecentTrades(): void {
    this.recentTradesSub?.unsubscribe();
    this.recentTradesSub = this.adminApi.loadRecentTrades().subscribe({
      next: trades => {
        this.mergeTrades(trades);
        this.tradesLoading = false;
        this.tradesError = '';
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.tradesLoading = false;
        if (this.handleAuthFailure(error)) return;
        this.tradesError = 'We could not load recent trades.';
        this.changeDetector.markForCheck();
      },
    });
  }

  private loadOpenLimitOrders(): void {
    this.openLimitOrdersSub?.unsubscribe();
    this.openLimitOrdersSub = this.adminApi.loadOpenLimitOrders().subscribe({
      next: orders => {
        this.openLimitOrders = orders;
        this.limitOrdersLoading = false;
        this.limitOrdersError = '';
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.limitOrdersLoading = false;
        if (this.handleAuthFailure(error)) return;
        this.limitOrdersError = 'We could not load open limit orders.';
        this.changeDetector.markForCheck();
      },
    });
  }

  retryOpenLimitOrders(): void {
    this.limitOrdersLoading = true;
    this.limitOrdersError = '';
    this.loadOpenLimitOrders();
  }

  private receiveTrade(event: TradeActivityUpdate): void {
    const trade: AdminTrade = {
      tradeId: event.tradeId,
      orderId: event.orderId,
      accountId: event.accountId,
      userId: event.userId,
      tradeType: event.tradeType,
      stockSymbol: event.stockSymbol,
      quantity: event.quantity,
      executionPrice: event.executionPrice,
      totalAmount: event.totalAmount,
      currency: event.currency,
      executionTimestamp: event.executionTimestamp,
      status: 'EXECUTED',
      orderType: event.orderType ?? 'MARKET',
      limitPrice: event.limitPrice ?? null,
    };
    this.mergeTrades([trade]);
    this.changeDetector.markForCheck();
  }

  private mergeTrades(trades: AdminTrade[]): void {
    const byId = new Map(this.recentTrades.map(trade => [trade.tradeId, trade]));
    trades.forEach(trade => byId.set(trade.tradeId, trade));
    this.recentTrades = [...byId.values()]
      .sort((left, right) => Date.parse(right.executionTimestamp) - Date.parse(left.executionTimestamp))
      .slice(0, 50);
    this.recentTradesPage = Math.min(this.recentTradesPage, this.recentTradesPageCount - 1);
  }

  get displayedRecentTrades(): AdminTrade[] {
    const start = this.recentTradesPage * RECENT_TRADES_PAGE_SIZE;
    return this.recentTrades.slice(start, start + RECENT_TRADES_PAGE_SIZE);
  }

  get recentTradesPageCount(): number {
    return Math.ceil(this.recentTrades.length / RECENT_TRADES_PAGE_SIZE);
  }

  get recentTradesRangeLabel(): string {
    if (!this.recentTrades.length) return '0 trades';
    const start = this.recentTradesPage * RECENT_TRADES_PAGE_SIZE + 1;
    return `${start}–${Math.min(start + RECENT_TRADES_PAGE_SIZE - 1, this.recentTrades.length)} of ${this.recentTrades.length}`;
  }

  changeRecentTradesPage(offset: number): void {
    this.recentTradesPage = Math.max(
      0,
      Math.min(this.recentTradesPageCount - 1, this.recentTradesPage + offset),
    );
  }

  tradeStatus(trade: AdminTrade): string {
    const settled = trade.settledAt ? Date.parse(trade.settledAt) <= Date.now() : trade.status === 'SETTLED';
    return settled ? 'Settled' : 'Executed';
  }

  tradeTime(value: string): string {
    return new Date(value).toLocaleString('en-US', {
      month: 'short',
      day: 'numeric',
      hour: 'numeric',
      minute: '2-digit',
    });
  }

  alertTime(value: string): string {
    return new Date(value).toLocaleTimeString('en-US', { hour: 'numeric', minute: '2-digit' });
  }

  private scheduleMetricsRefresh(): void {
    clearTimeout(this.metricsRefreshTimer);
    this.metricsRefreshTimer = setTimeout(() => this.poll(), METRICS_REFRESH_MS);
  }

  private poll(): void {
    this.loadOpenLimitOrders();
    if (this.realtime.state() === 'live') {
      this.scheduleMetricsRefresh();
      return;
    }
    this.refreshMetricsQuietly();
    this.loadAlerts();
    this.scheduleMetricsRefresh();
  }

  get connection(): ConnectionLabel {
    const state = this.realtime.state();
    if (state === 'live') return 'LIVE';
    return state === 'offline' ? 'AUTO-REFRESH' : 'RECONNECTING';
  }

  get connectionDetail(): string {
    return {
      'LIVE': 'Receiving real-time updates',
      'RECONNECTING': 'Restoring connection',
      'AUTO-REFRESH': 'Refreshes every 5 seconds',
    }[this.connection];
  }

  private refreshMetricsQuietly(): void {
    this.metricsSub?.unsubscribe();
    this.metricsSub = this.adminApi.loadDashboardMetrics().subscribe({
      next: metrics => this.applyMetrics(metrics),
      error: error => { this.handleAuthFailure(error); },
    });
  }

  private loadSnapshot(force: boolean): void {
    this.snapshotSub?.unsubscribe();
    this.snapshotSub = this.adminApi.loadMetricsSnapshot().subscribe({
      next: snapshot => this.receiveSnapshot(snapshot, force),
      error: error => { this.handleAuthFailure(error); },
    });
  }

  /** Snapshots are authoritative; stale or duplicate versions are ignored, and a restart (lower version) is accepted via `force`. */
  private receiveSnapshot(snapshot: AdminMetricsSnapshot, force = false): void {
    if (!force && snapshot.version <= this.lastSnapshotVersion) return;
    this.lastSnapshotVersion = snapshot.version;
    this.applyMetrics({
      activeUsers: snapshot.activeUsers,
      activeUsersYesterday: snapshot.activeUsersYesterday,
      ordersToday: snapshot.ordersToday,
      ordersYesterday: snapshot.ordersYesterday,
      tradingVolumeToday: snapshot.tradingVolumeToday,
      tradingVolumeYesterday: snapshot.tradingVolumeYesterday,
    });
    const alertsChanged = this.setOpenAlerts(snapshot.openAlerts);
    if (alertsChanged && !force) this.loadAlerts();
  }

  private applyMetrics(next: AdminDashboardMetrics): void {
    const previous = this.metrics;
    if (previous && previous.activeUsers === next.activeUsers && previous.ordersToday === next.ordersToday
      && previous.tradingVolumeToday === next.tradingVolumeToday
      && previous.activeUsersYesterday === next.activeUsersYesterday
      && previous.ordersYesterday === next.ordersYesterday
      && previous.tradingVolumeYesterday === next.tradingVolumeYesterday) return;
    if (previous) {
      this.flash('activeUsers', next.activeUsers - previous.activeUsers, 'good', 'neutral');
      this.flash('orders', next.ordersToday - previous.ordersToday, 'good', 'neutral');
    }
    this.metrics = next;
    this.changeDetector.markForCheck();
  }

  private setOpenAlerts(count: number): boolean {
    const next = Math.max(0, count);
    const previous = this.openAlerts;
    if (previous === next) return false;
    if (previous !== null) this.flash('alerts', next - previous, 'bad', 'good');
    this.openAlerts = next;
    this.changeDetector.markForCheck();
    return true;
  }

  private flash(key: MetricKey, delta: number, up: FlashTone, down: FlashTone): void {
    if (delta === 0) return;
    clearTimeout(this.flashTimers[key]);
    this.flashes = { ...this.flashes, [key]: { tone: delta > 0 ? up : down, n: (this.flashes[key]?.n ?? 0) + 1 } };
    this.flashTimers[key] = setTimeout(() => {
      const { [key]: _removed, ...rest } = this.flashes;
      this.flashes = rest;
      this.changeDetector.markForCheck();
    }, FLASH_MS);
  }

  /** Alternating class names restart the CSS fade for back-to-back changes. */
  flashClass(key: MetricKey): string {
    const flash = this.flashes[key];
    return flash ? `flash-${flash.tone}-${flash.n % 2}` : '';
  }

  loadDashboardMetrics(): void {
    this.metricsLoading = true;
    this.metricsError = '';
    this.adminApi.loadDashboardMetrics().subscribe({
      next: metrics => {
        this.applyMetrics(metrics);
        this.metricsLoading = false;
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.metricsLoading = false;
        if (this.handleAuthFailure(error)) return;
        this.metricsError = 'We could not load admin metrics. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  changeLabel(current: number, previous: number): string {
    if (previous === 0) return current === 0 ? '0% vs yesterday' : 'New vs yesterday';
    const change = ((current - previous) / previous) * 100;
    return `${change > 0 ? '+' : ''}${change.toFixed(1)}% vs yesterday`;
  }

  changeTone(current: number, previous: number, lowerIsBetter = false): string {
    if (current === previous) return 'neutral';
    const increased = current > previous;
    return increased === !lowerIsBetter ? 'positive' : 'negative';
  }

  formatCurrency(value: number): string {
    return new Intl.NumberFormat('en-US', {
      style: 'currency',
      currency: 'USD',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(value);
  }

  formatCount(value: number): string {
    return new Intl.NumberFormat('en-US').format(value);
  }

  formatQuantity(value: number): string {
    return new Intl.NumberFormat('en-US', { maximumFractionDigits: 4 }).format(value);
  }

  orderTime(value: string): string {
    return new Date(value).toLocaleString('en-US', {
      month: 'short',
      day: 'numeric',
      hour: 'numeric',
      minute: '2-digit',
    });
  }

  private handleAuthFailure(error: { status?: number }): boolean {
    if (error.status !== 401 && error.status !== 403) return false;
    this.auth.clearSession();
    void this.router.navigateByUrl('/login');
    return true;
  }
}
