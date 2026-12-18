import { ChangeDetectorRef, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { Subscription, map, timeout } from 'rxjs';
import { DecimalPipe, NgTemplateOutlet } from '@angular/common';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AdminClientAccount, AdminClientProfile, AdminService } from '../auth/admin.service';
import { AuthService } from '../auth/auth.service';
import { AccountValuePoint, HomeData, HomeService, Position, WatchlistItem } from '../auth/home.service';
import { OrderDraftService } from '../orders/order-draft.service';
import { OrderHistoryRecord, OrderHistoryService } from '../orders/order-history.service';
import { StockChartComponent, StockChartPoint, StockChartRange } from './stock-chart';
import { PriceFlashDirective } from './price-flash.directive';
import { RollingPrice } from '../stocks/rolling-price';
import { Sparkline } from '../shared/sparkline';
import { MarketTicker } from '../shared/market-ticker';
import { SymbolSearch } from '../shared/symbol-search';
import { AiPanel } from '../shared/ai-panel';
import { NotificationCenter } from '../shared/notification-center';
import { StockService } from '../stocks/stock.service';
import { WatchlistService } from '../stocks/watchlist.service';
import { OrderUpdate, PriceTick, RealtimeService } from '../shared/realtime.service';
import { isFiniteFinancialValue, isNewerTimestamp } from '../shared/financial-update';

const SPARK_REFRESH_MS = 60_000;
const POSITION_PAGE_SIZE = 5;
const MAX_POSITION_COUNT = 1000;

@Component({
  selector: 'app-client-dashboard',
  imports: [DecimalPipe, NgTemplateOutlet, RouterLink, StockChartComponent, PriceFlashDirective, RollingPrice, Sparkline, AiPanel, NotificationCenter, SymbolSearch, MarketTicker],
  templateUrl: './client-dashboard.html',
  styleUrl: './client-dashboard.css',
})
export class ClientDashboard implements OnInit, OnDestroy {
  private readonly api = inject(HomeService);
  private readonly drafts = inject(OrderDraftService);
  private readonly orderApi = inject(OrderHistoryService);
  private readonly adminApi = inject(AdminService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  /** Set when an admin is viewing a client's dashboard read-only. */
  readonly viewedClient = this.route.snapshot.paramMap.get('username');
  private readonly changeDetector = inject(ChangeDetectorRef);
  readonly accountLabel = 'Individual account';
  data: HomeData | null = null;
  priceFlashResetVersion = 0;
  private rebaseOnNextLoad = false;
  loading = true;
  error = '';
  selectedRange: StockChartRange = '1D';
  toast = '';
  aiOpen = false;
  livePerformancePoint: AccountValuePoint | null = null;
  chartHistoricalPoints: StockChartPoint[] = [];
  chartIntradayPoints: StockChartPoint[] = [];
  chartWeekPoints: StockChartPoint[] = [];
  chartWeekSessions: { open: string; close: string }[] = [];
  chartLivePoint: StockChartPoint | null = null;
  private readonly refreshIntervalMs = 1_000;
  private readonly requestTimeoutMs = 10_000;
  private readonly maxRetryIntervalMs = 30_000;
  private failedLoads = 0;
  private refreshTimer?: ReturnType<typeof setTimeout>;
  private readonly stocks = inject(StockService);
  private readonly realtime = inject(RealtimeService);
  readonly watchlistState = inject(WatchlistService);
  // undefined = loading, [] = failed (flat gray line)
  sparkSeries: Record<string, number[]> = {};
  private sparkTimer?: ReturnType<typeof setInterval>;
  recentOrders: OrderHistoryRecord[] = [];
  private ordersSub?: Subscription;
  private orderEventsSub?: Subscription;
  private reconnectedSub?: Subscription;
  private portfolioSub?: Subscription;
  private readonly tickSubscriptions = new Map<string, Subscription>();
  private readonly latestTicks = new Map<string, PriceTick>();
  private readonly reconnectBaselineSymbols = new Set<string>();
  private readonly liveOrders = new Map<number, OrderHistoryRecord>();
  private readonly sparkPending = new Set<string>();
  private accountSub?: Subscription;
  private chartHistorySub?: Subscription;
  private readonly sparkSubs = new Set<Subscription>();
  private watchlistSuccessSub?: Subscription;
  chartHistoryLoading = true;
  clientAccount: AdminClientAccount | null = null;
  clientProfile: AdminClientProfile | null = null;
  profileOpen = false;
  profileLoading = false;
  profileError = '';
  accountBusy = false;
  accountError = '';

  ngOnInit(): void {
    if (this.viewedClient) this.loadClientAccount(this.viewedClient);
    else {
      this.watchlistState.load().subscribe({ error: () => this.changeDetector.markForCheck() });
      this.watchlistSuccessSub = this.watchlistState.mutationSuccess$.subscribe(() => this.loadAccount());
      this.orderEventsSub = this.realtime.orders$.subscribe(update => this.receiveOrderUpdate(update));
      this.portfolioSub = this.realtime.portfolioSnapshots$.subscribe(() => {
        this.loadAccount();
        this.loadRecentOrders();
        this.loadChartHistory(this.selectedRange);
      });
      this.reconnectedSub = this.realtime.reconnected$.subscribe(() => {
        this.liveOrders.clear();
        this.currentMarketSymbols().forEach(symbol => this.reconnectBaselineSymbols.add(symbol));
        this.rebaseOnNextLoad = true;
        this.loadAccount();
        this.loadRecentOrders();
      });
      this.realtime.connect();
    }

    this.loadAccount();
    this.loadRecentOrders();
    this.loadChartHistory(this.selectedRange);
    this.sparkTimer = setInterval(() => this.loadSparks(), SPARK_REFRESH_MS);
  }

  ngOnDestroy(): void {
    clearTimeout(this.refreshTimer);
    clearInterval(this.sparkTimer);
    this.ordersSub?.unsubscribe();
    this.orderEventsSub?.unsubscribe();
    this.reconnectedSub?.unsubscribe();
    this.portfolioSub?.unsubscribe();
    // A response arriving after destroy would otherwise re-arm the 1 s poll.
    this.accountSub?.unsubscribe();
    this.tickSubscriptions.forEach(sub => sub.unsubscribe());
    this.chartHistorySub?.unsubscribe();
    this.sparkSubs.forEach(sub => sub.unsubscribe());
    this.watchlistSuccessSub?.unsubscribe();
  }

  get watchlistRows(): WatchlistItem[] {
    const quotes = new Map((this.data?.watchlist ?? []).map(item => [item.symbol, item]));
    return this.watchlistState.symbols().map(symbol => quotes.get(symbol) ?? {
      symbol,
      currentPrice: null,
      dailyChangePercent: null,
      status: 'NO_QUOTE',
      priceAsOf: null,
    });
  }

  removeWatchlist(event: MouseEvent, symbol: string): void {
    event.preventDefault();
    event.stopPropagation();
    this.watchlistState.setWatched(symbol, false).subscribe({
      error: () => this.changeDetector.markForCheck(),
    });
  }

  focusStockSearch(): void {
    document.getElementById('symbol-search')?.focus();
  }

  private loadClientAccount(username: string): void {
    this.adminApi.loadClientAccount(username).subscribe({
      next: account => {
        this.clientAccount = account;
        this.changeDetector.markForCheck();
      },
      error: () => {
        this.accountError = 'We could not load this client’s account details.';
        this.changeDetector.markForCheck();
      },
    });
  }

  toggleProfile(): void {
    this.profileOpen = !this.profileOpen;
    if (!this.profileOpen || this.clientProfile || this.profileLoading || !this.viewedClient) return;
    this.profileLoading = true;
    this.profileError = '';
    this.adminApi.loadClientProfile(this.viewedClient).subscribe({
      next: profile => {
        this.clientProfile = profile;
        this.profileLoading = false;
        this.changeDetector.markForCheck();
      },
      error: () => {
        this.profileLoading = false;
        this.profileError = 'We could not load this client’s personal details.';
        this.changeDetector.markForCheck();
      },
    });
  }

  citizenshipLabel(status: string | null): string {
    const labels: Record<string, string> = {
      US_CITIZEN: 'U.S. citizen',
      PERMANENT_RESIDENT: 'Permanent resident',
      NON_RESIDENT: 'Non-resident',
      OTHER: 'Other',
    };
    return status ? labels[status] ?? status : 'Not on file';
  }

  formatAddress(profile: AdminClientProfile): string {
    const cityState = [profile.city, profile.state].filter(Boolean).join(', ');
    return [profile.streetAddress, [cityState, profile.zipCode].filter(Boolean).join(' ')]
      .filter(Boolean).join(', ') || 'Not on file';
  }

  formatDob(value: string | null): string {
    if (!value) return 'Not on file';
    const [year, month, day] = value.split('-');
    return `${month}/${day}/${year}`;
  }

  toggleAccountDisabled(): void {
    if (!this.viewedClient || !this.clientAccount || this.accountBusy) return;
    this.accountBusy = true;
    this.accountError = '';
    const disabled = this.clientAccount.status === 'ACTIVE';
    this.adminApi.setClientAccountDisabled(this.viewedClient, disabled).subscribe({
      next: account => {
        this.clientAccount = account;
        this.accountBusy = false;
        this.changeDetector.markForCheck();
      },
      error: () => {
        this.accountBusy = false;
        this.accountError = 'We could not update the account status. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  private loadSparks(): void {
    for (const symbol of this.watchlistState.symbols()) {
      if (this.sparkPending.has(symbol)) continue;
      this.sparkPending.add(symbol);
      const sub = new Subscription();
      this.sparkSubs.add(sub);
      sub.add(this.stocks.history(symbol, '1D').subscribe({
        next: result => { this.sparkPending.delete(symbol); this.setSpark(symbol, result.points.map(p => p.value)); },
        error: () => {
          this.sparkPending.delete(symbol);
          this.setSpark(symbol, this.sparkSeries[symbol] ?? []);
          this.sparkSubs.delete(sub);
        },
        complete: () => this.sparkSubs.delete(sub),
      }));
    }
  }

  private setSpark(symbol: string, values: number[]): void {
    this.sparkSeries = { ...this.sparkSeries, [symbol]: values };
    this.changeDetector.markForCheck();
  }

  previousClose(item: WatchlistItem): number | null {
    const denominator = 1 + (item.dailyChangePercent ?? 0) / 100;
    return item.currentPrice != null && item.dailyChangePercent != null && denominator !== 0
      ? item.currentPrice / denominator
      : null;
  }

  sparkLabel(item: WatchlistItem): string {
    const pct = item.dailyChangePercent;
    const trend = pct == null ? 'unavailable' : `${pct >= 0 ? 'up' : 'down'} ${Math.abs(pct).toFixed(2)}%`;
    return `${item.symbol} intraday trend, ${trend}`;
  }

  private loadAccount(): void {
    clearTimeout(this.refreshTimer);
    this.accountSub?.unsubscribe();
    const request = this.viewedClient
      ? this.adminApi.loadClientHome(this.viewedClient, false, MAX_POSITION_COUNT)
      : this.api.load(false, MAX_POSITION_COUNT);
    // Without a timeout one hung request would stop the self-scheduling poll for good.
    this.accountSub = request.pipe(timeout(this.requestTimeoutMs)).subscribe({
      next: data => {
        this.failedLoads = 0;
        // Only the first load and the first load after a reconnect re-baseline; the 1 s poll must not cancel a
        // running flash or suppress the digit roll for the change it just delivered.
        const rebase = this.data === null || this.rebaseOnNextLoad;
        this.rebaseOnNextLoad = false;
        this.data = this.withLatestTicks(data);
        this.positionPage = Math.min(this.positionPage, Math.max(0, this.positionPageCount - 1));
        if (rebase) this.priceFlashResetVersion++;
        if (this.reconnectBaselineSymbols.size) this.currentMarketSymbols().forEach(symbol => this.reconnectBaselineSymbols.add(symbol));
        this.syncPriceFeeds();
        this.error = '';
        this.loading = false;
        if (data.watchlist.some(item => !(item.symbol in this.sparkSeries))) this.loadSparks();
        this.livePerformancePoint = data.currentTotalAccountValue == null || data.equityValue == null || !data.marketDataAsOf
          ? null
          : {
            recordedAt: data.marketDataAsOf,
            cashBalance: data.cashBalance,
            equityValue: data.equityValue,
            totalAccountValue: data.currentTotalAccountValue,
          };
        this.chartLivePoint = this.livePerformancePoint ? {
          timestamp: this.livePerformancePoint.recordedAt,
          value: this.livePerformancePoint.totalAccountValue,
        } : null;
        this.scheduleRefresh(this.refreshIntervalMs);
        this.changeDetector.markForCheck();
      },

      error: err => {
        if (err.status === 401) {
          this.auth.clearSession();
          void this.router.navigateByUrl('/login');
          return;
        }
        if (!this.data) {
          this.loading = false;
          this.error = this.viewedClient
            ? 'We could not load this client’s account. Please try again.'
            : 'We could not load your account. Please try again.';
        }
        this.failedLoads++;
        console.warn('[dashboard] account refresh failed; retrying', { status: err.status ?? 'timeout', failures: this.failedLoads });
        this.scheduleRefresh(Math.min(this.maxRetryIntervalMs, 1_000 * 2 ** this.failedLoads));
        this.changeDetector.markForCheck();
      },
    });
  }

  private scheduleRefresh(delay: number): void {
    clearTimeout(this.refreshTimer);
    this.refreshTimer = setTimeout(() => this.loadAccount(), delay);
  }

  private currentMarketSymbols(): string[] {
    return [...new Set([
      ...(this.data?.currentPositions.map(position => position.symbol) ?? []),
      ...(this.data?.watchlist.map(item => item.symbol) ?? []),
    ])];
  }

  private syncPriceFeeds(): void {
    if (this.viewedClient) return;
    const wanted = new Set(this.currentMarketSymbols());
    for (const [symbol, subscription] of this.tickSubscriptions) {
      if (!wanted.has(symbol)) {
        subscription.unsubscribe();
        this.tickSubscriptions.delete(symbol);
        this.latestTicks.delete(symbol);
        this.reconnectBaselineSymbols.delete(symbol);
      }
    }
    for (const symbol of wanted) {
      if (!this.tickSubscriptions.has(symbol)) {
        this.tickSubscriptions.set(symbol, this.realtime.prices(symbol).subscribe(tick => this.applyTick(tick)));
      }
    }
  }

  private withLatestTicks(snapshot: HomeData): HomeData {
    const currentPositions = snapshot.currentPositions.map(position => {
      const current = this.data?.currentPositions.find(item => item.symbol === position.symbol);
      const validPosition = isFiniteFinancialValue(position.currentPrice) || !isFiniteFinancialValue(current?.currentPrice)
        ? position
        : { ...position, currentPrice: current.currentPrice, marketValue: current.marketValue, priceAsOf: current.priceAsOf };
      const tick = this.latestTicks.get(validPosition.symbol);
      return tick && isNewerTimestamp(tick.ts, validPosition.priceAsOf)
        ? this.withPositionTick(validPosition, tick)
        : validPosition;
    });
    const watchlist = snapshot.watchlist.map(item => {
      const current = this.data?.watchlist.find(entry => entry.symbol === item.symbol);
      const validItem = isFiniteFinancialValue(item.currentPrice) || !isFiniteFinancialValue(current?.currentPrice)
        ? item
        : { ...item, currentPrice: current.currentPrice, dailyChangePercent: current.dailyChangePercent, priceAsOf: current.priceAsOf };
      const tick = this.latestTicks.get(validItem.symbol);
      return tick && isNewerTimestamp(tick.ts, validItem.priceAsOf ?? snapshot.marketDataAsOf)
        ? this.withWatchlistTick(validItem, tick)
        : validItem;
    });
    return { ...snapshot, currentPositions, watchlist };
  }

  private applyTick(tick: PriceTick): void {
    const data = this.data;
    if (!data || !isFiniteFinancialValue(tick.price)) return;
    const previousTick = this.latestTicks.get(tick.symbol);
    if (previousTick && !isNewerTimestamp(tick.ts, previousTick.ts)) return;
    const position = data.currentPositions.find(item => item.symbol === tick.symbol);
    const watchlistItem = data.watchlist.find(item => item.symbol === tick.symbol);
    const currentTimestamps = [position?.priceAsOf, watchlistItem?.priceAsOf ?? data.marketDataAsOf]
      .filter((timestamp): timestamp is string => timestamp != null);
    if (currentTimestamps.some(timestamp => !isNewerTimestamp(tick.ts, timestamp))) return;
    this.latestTicks.set(tick.symbol, tick);
    this.data = {
      ...data,
      currentPositions: position
        ? data.currentPositions.map(item => item.symbol === tick.symbol ? this.withPositionTick(item, tick) : item)
        : data.currentPositions,
      watchlist: watchlistItem
        ? data.watchlist.map(item => item.symbol === tick.symbol ? this.withWatchlistTick(item, tick) : item)
        : data.watchlist,
    };
    if (this.reconnectBaselineSymbols.delete(tick.symbol)) this.priceFlashResetVersion++;
    this.changeDetector.markForCheck();
  }

  private withPositionTick(position: Position, tick: PriceTick): Position {
    const denominator = 1 + (position.dailyChangePercent ?? 0) / 100;
    const previousClose = position.currentPrice != null && position.dailyChangePercent != null && denominator !== 0
      ? position.currentPrice / denominator
      : null;
    const dailyChangePercent = previousClose != null && previousClose !== 0
      ? (tick.price / previousClose - 1) * 100
      : position.dailyChangePercent;
    return {
      ...position,
      currentPrice: tick.price,
      marketValue: tick.price * position.quantity,
      dailyChangePercent,
      priceAsOf: tick.ts,
    };
  }

  private withWatchlistTick(item: WatchlistItem, tick: PriceTick): WatchlistItem {
    const denominator = 1 + (item.dailyChangePercent ?? 0) / 100;
    const previousClose = item.currentPrice != null && item.dailyChangePercent != null && denominator !== 0
      ? item.currentPrice / denominator
      : null;
    return {
      ...item,
      currentPrice: tick.price,
      dailyChangePercent: previousClose != null && previousClose !== 0
        ? (tick.price / previousClose - 1) * 100
        : item.dailyChangePercent,
      priceAsOf: tick.ts,
    };
  }

  money(value: number | null | undefined): string {
    return value == null ? '—' : new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  percent(value: number | null | undefined): string {
    if (value == null) return '—';
    return `${value >= 0 ? '+' : ''}${value.toFixed(2)}%`;
  }

  changeClass(value: number | null | undefined): string {
    return value == null ? 'neutral' : value >= 0 ? 'positive' : 'negative';
  }

  private readonly assetNames: Record<string, string> = {
    VTI: 'Vanguard Total Stock Market ETF', AAPL: 'Apple Inc.', MSFT: 'Microsoft Corp.',
    NVDA: 'NVIDIA Corp.', SPY: 'SPDR S&P 500 ETF', QQQ: 'Invesco QQQ Trust',
    TSLA: 'Tesla Inc.', AMZN: 'Amazon.com Inc.', GOOGL: 'Alphabet Inc.',
  };

  assetName(symbol: string): string {
    return this.assetNames[symbol] ?? symbol;
  }

  onChartRangeChange(range: StockChartRange): void {
    this.selectedRange = range;
    this.loadChartHistory(range);
  }

  private loadChartHistory(range: StockChartRange): void {
    this.chartHistorySub?.unsubscribe();
    this.chartHistoryLoading = true;
    if (range === '1D') this.chartIntradayPoints = [];
    else if (range === '1W') {
      this.chartWeekPoints = [];
      this.chartWeekSessions = [];
    } else this.chartHistoricalPoints = [];
    const history = this.viewedClient
      ? this.adminApi.loadClientChartHistory(this.viewedClient, range)
      : this.api.chartHistory(range);
    this.chartHistorySub = history.subscribe({
      next: result => {
        if (range !== this.selectedRange) return;
        const points = result.points.map(point => ({ timestamp: point.recordedAt, value: point.totalAccountValue }));
        if (range === '1D') this.chartIntradayPoints = points;
        else if (range === '1W') {
          this.chartWeekPoints = points;
          this.chartWeekSessions = result.sessions;
        } else this.chartHistoricalPoints = points;
        this.chartHistoryLoading = false;
        this.changeDetector.markForCheck();
      },
      error: error => {
        if (range !== this.selectedRange) return;
        this.chartHistoryLoading = false;
        if (error.status === 401) {
          this.auth.clearSession();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.changeDetector.markForCheck();
      },
    });
  }

  date(value: string): string {
    return new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', year: 'numeric' }).format(new Date(value));
  }

  newOrder(): void {
    this.drafts.clear();
    void this.router.navigateByUrl('/orders');
  }

  retry(): void {
    this.loading = true;
    this.error = '';
    this.loadAccount();
  }

  orderSide(order: OrderHistoryRecord): string {
    return order.side === 'BUY' ? 'Buy' : 'Sell';
  }

  orderStatusLabel(order: OrderHistoryRecord): string {
    if (order.status === 'EXECUTED') return order.settled ? 'Settled' : 'Executed';
    return order.status.charAt(0) + order.status.slice(1).toLowerCase();
  }

  private loadRecentOrders(): void {
    this.ordersSub?.unsubscribe();
    const orders = this.viewedClient
      ? this.adminApi.loadClientOrders(this.viewedClient, 0).pipe(map(page => ({ ...page, content: page.content.slice(0, 5) })))
      : this.orderApi.load({ page: 0, pageSize: 10, status: 'ALL', startDate: '', endDate: '' });
    this.ordersSub = orders.subscribe({
      next: page => {
        this.recentOrders = this.mergeRecentOrders(page.content);
        this.changeDetector.markForCheck();
      },
      // Keep the last list on a failed refresh; a 401 is handled by the account poll.
      error: () => {},
    });
  }

  private receiveOrderUpdate(update: OrderUpdate): void {
    const orderId = Number(update.orderId);
    if (!Number.isSafeInteger(orderId) || orderId <= 0) return;
    const existing = this.liveOrders.get(orderId);
    const order: OrderHistoryRecord = {
      orderId,
      side: update.side,
      orderType: update.orderType ?? 'MARKET',
      limitPrice: update.limitPrice ?? null,
      status: update.status,
      symbol: update.symbol,
      quantity: update.quantity,
      unitPrice: update.unitPrice,
      totalAmount: update.totalAmount,
      submittedAt: existing?.submittedAt ?? update.executedAt ?? new Date().toISOString(),
      executedAt: update.executedAt,
      rejectionCode: null,
      rejectionReason: null,
      notes: null,
    };
    this.liveOrders.set(orderId, order);
    this.recentOrders = this.mergeRecentOrders(this.recentOrders);
    this.changeDetector.markForCheck();
  }

  private mergeRecentOrders(orders: OrderHistoryRecord[]): OrderHistoryRecord[] {
    const byId = new Map(orders.map(order => [order.orderId, order]));
    this.liveOrders.forEach((order, orderId) => byId.set(orderId, order));
    return [...byId.values()]
      .sort((left, right) => Date.parse(right.executedAt ?? right.submittedAt)
        - Date.parse(left.executedAt ?? left.submittedAt))
      .slice(0, this.viewedClient ? 5 : 10);
  }

  get dailyChange(): number | null {
    const total = this.data?.currentTotalAccountValue, prev = this.data?.previousCloseAccountValue;
    return total == null || prev == null ? null : total - prev;
  }

  get dailyChangePercent(): number | null {
    const prev = this.data?.previousCloseAccountValue;
    return this.dailyChange == null || !prev ? null : (this.dailyChange / prev) * 100;
  }

  trackPosition(_index: number, item: Position): string { return item.symbol; }
  trackWatch(_index: number, item: WatchlistItem): string { return item.symbol; }
  trackOrder(_index: number, item: OrderHistoryRecord): number { return item.orderId; }

 positionPage = 0;

 get displayedPositions(): Position[] {
   const positions = this.data?.currentPositions ?? [];
   return positions.slice(this.positionPage * POSITION_PAGE_SIZE, (this.positionPage + 1) * POSITION_PAGE_SIZE);
 }

 get positionPageCount(): number {
   return Math.ceil((this.data?.currentPositions.length ?? 0) / POSITION_PAGE_SIZE);
 }

 get positionRangeLabel(): string {
   const total = this.data?.currentPositions.length ?? 0;
   if (!total) return '0 positions';
   const start = this.positionPage * POSITION_PAGE_SIZE + 1;
   return `${start}–${Math.min(start + POSITION_PAGE_SIZE - 1, total)} of ${total}`;
 }

 changePositionPage(offset: number): void {
   this.positionPage = Math.max(0, Math.min(this.positionPageCount - 1, this.positionPage + offset));
 }

}
