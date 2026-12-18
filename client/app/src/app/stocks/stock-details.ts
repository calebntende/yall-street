import { ChangeDetectorRef, Component, OnDestroy, OnInit, effect, inject } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription, distinctUntilChanged, map } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { HomeData, HomeService } from '../auth/home.service';
import { PriceFlashDirective } from '../dashboards/price-flash.directive';
import { OrderSide } from '../orders/order-draft.service';
import { HorizonRow, HorizonSidebar } from './horizon-sidebar';
import { ChartSelectionSummary, StockPriceChart } from './stock-price-chart';
import { StockDetail, StockHistoryPoint, StockRange, StockService } from './stock.service';
import { TradeModal } from './trade-modal';
import { RollingPrice } from './rolling-price';
import { WatchlistService } from './watchlist.service';
import { PriceTick, RealtimeService } from '../shared/realtime.service';
import { isFiniteFinancialValue, isNewerTimestamp } from '../shared/financial-update';

interface Metric { label: string; value: string; }

const UNAVAILABLE = 'Unavailable';
// With a live socket REST is only a periodic snapshot; without one it is the price source again.
const LIVE_REFRESH_MS = 30_000;
const FALLBACK_POLL_MS = 2_000;
const RETRY_MS = 5_000;
const MAX_SPARK_POINTS = 600;
const MARKET_ZONE = 'America/New_York';

@Component({
  selector: 'app-stock-details',
  imports: [StockPriceChart, HorizonSidebar, TradeModal, PriceFlashDirective, RollingPrice],
  templateUrl: './stock-details.html',
  styleUrl: './stock-details.css',
})
export class StockDetails implements OnInit, OnDestroy {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly auth = inject(AuthService);
  private readonly stocks = inject(StockService);
  private readonly home = inject(HomeService);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly realtime = inject(RealtimeService);
  readonly watchlistState = inject(WatchlistService);
  private readonly tickSubs = new Map<string, Subscription>();
  private readonly previousCloses = new Map<string, number>();
  private readonly latestTicks = new Map<string, PriceTick>();
  private readonly watchlistAsOf = new Map<string, string | null>();
  private readonly realtimeSubs: Subscription[] = [];
  private watchlistSub?: Subscription;
  watchlistNotice = '';
  priceFlashResetVersion = 0;
  private readonly reconnectBaselineSymbols = new Set<string>();
  private wasLive = false;

  // Analysts view market data only; they cannot place orders.
  readonly canTrade = this.auth.user?.()?.role !== 'ANALYST';

  constructor() {
    effect(() => {
      const live = this.realtime.state() === 'live';
      // Leaving live: restart the REST polls so they pick up the faster fallback interval.
      if (this.wasLive && !live) { this.pollDetail(); this.pollHome(); }
      this.wasLive = live;
    });
  }

  symbol = '';
  detail: StockDetail | null = null;
  loading = true;
  error: '' | 'notfound' | 'failed' = '';
  range: StockRange = '1D';
  history: StockHistoryPoint[] = [];
  historyLoading = true;
  historyError = false;
  livePoint: StockHistoryPoint | null = null;
  selection: ChartSelectionSummary | null = null;
  horizonRows: HorizonRow[] = [];
  horizonLoading = true;
  horizonError = false;
  tradeSide: OrderSide | null = null;
  private names: Record<string, string> = {};

  private routeSub?: Subscription;
  private detailSub?: Subscription;
  private historySub?: Subscription;
  private homeSub?: Subscription;
  private detailTimer?: ReturnType<typeof setTimeout>;
  private homeTimer?: ReturnType<typeof setTimeout>;
  private readonly sparkSeries = new Map<string, number[]>();
  private readonly sparkRequested = new Set<string>();
  private readonly sparkSubs: Subscription[] = [];
  private watchlist: { symbol: string; price: number | null; percent: number | null }[] = [];

  ngOnInit(): void {
    this.watchlistState.load().subscribe({
      error: () => {
        this.horizonError = true;
        this.changeDetector.markForCheck();
      },
    });
    this.watchlistSub = this.watchlistState.changes$.subscribe(symbols => {
      const current = new Map(this.watchlist.map(item => [item.symbol, item]));
      this.watchlist = symbols.map(symbol => current.get(symbol) ?? { symbol, price: null, percent: null });
      this.syncTicks();
      this.rebuildRows();
      this.changeDetector.markForCheck();
    });
    this.realtimeSubs.push(this.watchlistState.mutationSuccess$.subscribe(() => this.pollHome()));
    this.routeSub = this.route.paramMap.pipe(
      map(params => (params.get('symbol') ?? '').toUpperCase()),
      distinctUntilChanged(),
    ).subscribe(symbol => this.openSymbol(symbol));
    this.stocks.companies().subscribe({
      next: companies => {
        this.names = Object.fromEntries(companies.map(c => [c.symbol, c.name]));
        this.rebuildRows();
        this.changeDetector.markForCheck();
      },
      error: () => undefined,
    });
    if (this.home.lastKnown) this.applyHome(this.home.lastKnown);
    this.pollHome();
    // Fill any gap after a reconnect, and refresh cash and shares after any order.
    const resync = () => {
      this.reconnectBaselineSymbols.add(this.symbol);
      this.watchlist.forEach(item => this.reconnectBaselineSymbols.add(item.symbol));
      this.pollDetail();
      this.pollHome();
    };
    this.realtimeSubs.push(this.realtime.reconnected$.subscribe(resync), this.realtime.positions$.subscribe(resync));
  }

  ngOnDestroy(): void {
    this.routeSub?.unsubscribe();
    this.detailSub?.unsubscribe();
    this.historySub?.unsubscribe();
    this.homeSub?.unsubscribe();
    this.sparkSubs.forEach(sub => sub.unsubscribe());
    this.tickSubs.forEach(sub => sub.unsubscribe());
    this.realtimeSubs.forEach(sub => sub.unsubscribe());
    this.watchlistSub?.unsubscribe();
    clearTimeout(this.detailTimer);
    clearTimeout(this.homeTimer);
  }

  private openSymbol(symbol: string): void {
    this.symbol = symbol;
    this.detail = null;
    this.error = '';
    this.loading = true;
    this.range = '1D';
    this.history = [];
    this.livePoint = null;
    this.tradeSide = null;
    this.loadHistory();
    this.pollDetail();
    this.syncTicks();
    this.rebuildRows();
  }

  private refreshDelay(): number {
    return this.realtime.state() === 'live' ? LIVE_REFRESH_MS : FALLBACK_POLL_MS;
  }

  /** Subscribe only to the symbols on screen: the open stock and the watchlist rows. */
  private syncTicks(): void {
    const wanted = new Set([this.symbol, ...this.watchlist.map(item => item.symbol)].filter(Boolean));
    for (const [symbol, sub] of this.tickSubs) {
      if (!wanted.has(symbol)) { sub.unsubscribe(); this.tickSubs.delete(symbol); }
    }
    for (const symbol of wanted) {
      if (!this.tickSubs.has(symbol)) this.tickSubs.set(symbol, this.realtime.prices(symbol).subscribe(tick => this.onTick(tick)));
    }
  }

  private onTick(tick: PriceTick): void {
    if (!isFiniteFinancialValue(tick.price)) return;
    const previousTick = this.latestTicks.get(tick.symbol);
    if (previousTick && !isNewerTimestamp(tick.ts, previousTick.ts)) return;
    const currentAsOf = [
      tick.symbol === this.symbol ? this.detail?.priceAsOf : null,
      this.watchlistAsOf.get(tick.symbol),
    ].filter((value): value is string => value != null);
    if (currentAsOf.some(value => !isNewerTimestamp(tick.ts, value))) return;
    this.latestTicks.set(tick.symbol, tick);

    if (tick.symbol === this.symbol && this.detail) {
      this.detail = this.withTick(this.detail, tick);
      this.livePoint = { timestamp: tick.ts, value: tick.price };
    }
    const row = this.watchlist.find(item => item.symbol === tick.symbol);
    if (row) {
      const previous = this.previousCloses.get(tick.symbol);
      row.price = tick.price;
      if (previous) row.percent = (tick.price / previous - 1) * 100;
      this.watchlistAsOf.set(tick.symbol, tick.ts);
      this.recordSpark(tick.symbol, tick.price);
      this.rebuildRows();
    }
    if (this.reconnectBaselineSymbols.delete(tick.symbol)) this.priceFlashResetVersion++;
    this.changeDetector.markForCheck();
  }

  private pollDetail(): void {
    clearTimeout(this.detailTimer);
    this.detailSub?.unsubscribe();
    const symbol = this.symbol;
    this.detailSub = this.stocks.detail(symbol).subscribe({
      next: detail => {
        if (symbol !== this.symbol) return;
        if (!isFiniteFinancialValue(detail.price) || !Number.isFinite(Date.parse(detail.priceAsOf))) {
          if (!this.detail) {
            this.loading = false;
            this.error = 'failed';
          }
          this.detailTimer = setTimeout(() => this.pollDetail(), this.refreshDelay());
          this.changeDetector.markForCheck();
          return;
        }
        if (!isNewerTimestamp(detail.priceAsOf, this.detail?.priceAsOf)) {
          this.refreshFundamentals(detail);
          this.detailTimer = setTimeout(() => this.pollDetail(), this.refreshDelay());
          return;
        }
        const tick = this.latestTicks.get(symbol);
        const accepted = tick && !isNewerTimestamp(detail.priceAsOf, tick.ts)
          ? this.withTick(detail, tick)
          : detail;
        if (this.detail && !isNewerTimestamp(accepted.priceAsOf, this.detail.priceAsOf)) {
          this.refreshFundamentals(accepted);
          this.detailTimer = setTimeout(() => this.pollDetail(), this.refreshDelay());
          return;
        }
        // Only a new symbol or a reconnect re-baselines; routine polls must not cancel a flash or suppress the roll.
        const rebase = !this.detail || this.reconnectBaselineSymbols.delete(symbol);
        this.detail = accepted;
        this.loading = false;
        this.error = '';
        this.livePoint = { timestamp: accepted.priceAsOf, value: accepted.price };
        if (rebase) this.priceFlashResetVersion++;
        this.detailTimer = setTimeout(() => this.pollDetail(), this.refreshDelay());
        this.changeDetector.markForCheck();
      },
      error: (response: HttpErrorResponse) => {
        if (symbol !== this.symbol) return;
        if (response.status === 401) { this.signedOut(); return; }
        this.loading = false;
        if (response.status === 404 || response.status === 400) {
          this.detail = null;
          this.error = 'notfound';
          return;
        }
        if (!this.detail) this.error = 'failed';
        this.detailTimer = setTimeout(() => this.pollDetail(), this.detail ? this.refreshDelay() : RETRY_MS);
        this.changeDetector.markForCheck();
      },
    });
  }

  private refreshFundamentals(detail: StockDetail): void {
    if (!this.detail) return;
    this.detail = {
      ...this.detail,
      marketCap: detail.marketCap,
      peRatio: detail.peRatio,
      volume: detail.volume,
      dividendYield: detail.dividendYield,
      quarterlyDividend: detail.quarterlyDividend,
    };
    this.changeDetector.markForCheck();
  }

  private loadHistory(): void {
    this.historySub?.unsubscribe();
    this.historyLoading = true;
    this.historyError = false;
    this.history = [];
    const symbol = this.symbol;
    this.historySub = this.stocks.history(symbol, this.range).subscribe({
      next: result => {
        if (symbol !== this.symbol) return;
        this.history = result.points;
        this.historyLoading = false;
        this.changeDetector.markForCheck();
      },
      error: (response: HttpErrorResponse) => {
        if (response.status === 401) { this.signedOut(); return; }
        this.historyLoading = false;
        this.historyError = true;
        this.changeDetector.markForCheck();
      },
    });
  }

  private pollHome(): void {
    clearTimeout(this.homeTimer);
    this.homeSub?.unsubscribe();
    this.homeSub = this.home.load().subscribe({
      next: data => {
        this.applyHome(data);
        this.homeTimer = setTimeout(() => this.pollHome(), this.refreshDelay());
      },
      error: (response: HttpErrorResponse) => {
        if (response.status === 401) { this.signedOut(); return; }
        this.horizonLoading = false;
        this.horizonError = true;
        this.homeTimer = setTimeout(() => this.pollHome(), RETRY_MS);
        this.changeDetector.markForCheck();
      },
    });
  }

  private applyHome(data: HomeData): void {
    const refreshedWatchlist = data.watchlist.map(item => {
      const currentAsOf = this.watchlistAsOf.get(item.symbol);
      const snapshotAsOf = item.priceAsOf ?? data.marketDataAsOf;
      const canApplySnapshot = !this.watchlistAsOf.has(item.symbol)
        || isNewerTimestamp(snapshotAsOf, currentAsOf);
      if (canApplySnapshot) {
        this.watchlistAsOf.set(item.symbol, snapshotAsOf);
        if (isFiniteFinancialValue(item.currentPrice) && isFiniteFinancialValue(item.dailyChangePercent)
          && 1 + item.dailyChangePercent / 100 !== 0) {
          this.previousCloses.set(item.symbol, item.currentPrice / (1 + item.dailyChangePercent / 100));
        }
      }
      const tick = this.latestTicks.get(item.symbol);
      const keepTick = tick != null && (!canApplySnapshot || !isNewerTimestamp(snapshotAsOf, tick.ts));
      const previousClose = this.previousCloses.get(item.symbol);
      const current = this.watchlist.find(row => row.symbol === item.symbol);
      const price = keepTick ? tick?.price ?? null : canApplySnapshot
        ? isFiniteFinancialValue(item.currentPrice) ? item.currentPrice : current?.price ?? null
        : current?.price ?? item.currentPrice;
      const percent = keepTick && tick && previousClose ? (tick.price / previousClose - 1) * 100
        : canApplySnapshot ? isFiniteFinancialValue(item.dailyChangePercent) ? item.dailyChangePercent : current?.percent ?? null
        : current?.percent ?? item.dailyChangePercent;
      if (keepTick) this.watchlistAsOf.set(item.symbol, tick.ts);
      return { symbol: item.symbol, price, percent };
    });
    const quotesBySymbol = new Map(refreshedWatchlist.map(item => [item.symbol, item]));
    this.watchlist = this.watchlistState.symbols().map(symbol =>
      quotesBySymbol.get(symbol) ?? this.watchlist.find(item => item.symbol === symbol)
      ?? { symbol, price: null, percent: null });
    const firstLoad = this.horizonLoading;
    this.horizonLoading = false;
    this.horizonError = false;
    let rebase = firstLoad;
    for (const item of this.watchlist) {
      this.recordSpark(item.symbol, item.price);
      if (this.reconnectBaselineSymbols.delete(item.symbol)) rebase = true;
    }
    if (rebase) this.priceFlashResetVersion++;
    this.syncTicks();
    this.rebuildRows();
    this.changeDetector.markForCheck();
  }

  private withTick(detail: StockDetail, tick: PriceTick): StockDetail {
    const change = tick.price - detail.previousClose;
    return {
      ...detail,
      price: tick.price,
      change,
      changePercent: detail.previousClose ? (change / detail.previousClose) * 100 : null,
      priceAsOf: tick.ts,
    };
  }

  private recordSpark(symbol: string, price: number | null): void {
    if (!this.sparkRequested.has(symbol)) {
      this.sparkRequested.add(symbol);
      this.sparkSubs.push(this.stocks.history(symbol, '1D').subscribe({
        next: result => {
          const live = this.sparkSeries.get(symbol) ?? [];
          this.sparkSeries.set(symbol, [...result.points.map(p => p.value), ...live]);
          this.rebuildRows();
          this.changeDetector.markForCheck();
        },
        error: () => this.sparkRequested.delete(symbol),
      }));
    }
    if (price == null) return;
    const series = this.sparkSeries.get(symbol) ?? [];
    if (series[series.length - 1] === price) return;
    series.push(price);
    if (series.length > MAX_SPARK_POINTS) series.shift();
    this.sparkSeries.set(symbol, series);
  }

  private rebuildRows(): void {
    this.horizonRows = this.watchlist.map(item => ({
      symbol: item.symbol,
      name: this.names[item.symbol] ?? item.symbol,
      price: item.price,
      previousClose: item.price != null && item.percent != null ? item.price / (1 + item.percent / 100) : null,
      series: this.sparkSeries.get(item.symbol) ?? [],
    }));
  }

  private signedOut(): void {
    this.auth.clearSession();
    void this.router.navigateByUrl('/login');
  }

  onRangeChange(range: StockRange): void {
    this.range = range;
    this.loadHistory();
  }

  retry(): void {
    this.loading = true;
    this.error = '';
    this.pollDetail();
  }

  openTrade(side: OrderSide): void {
    if (this.detail) this.tradeSide = side;
  }

  /** Reconciles stock details (cash, shares) and watchlist/home data once the backend has confirmed an order. */
  onTradeExecuted(): void {
    this.pollDetail();
    this.pollHome();
  }

  closeTrade(): void {
    this.tradeSide = null;
  }

  toggleWatchlist(): void {
    if (!this.detail || this.watchlistState.pending()) return;
    const adding = !this.watchlistState.has(this.detail.symbol);
    this.watchlistState.setWatched(this.detail.symbol, adding).subscribe({
      next: () => {
        this.watchlistNotice = adding
          ? `${this.detail?.symbol} added to your watchlist.`
          : `${this.detail?.symbol} removed from your watchlist.`;
        this.changeDetector.markForCheck();
      },
      error: () => this.changeDetector.markForCheck(),
    });
  }

  removeFromWatchlist(symbol: string): void {
    this.watchlistState.setWatched(symbol, false).subscribe({
      next: () => {
        this.watchlistNotice = `${symbol} removed from your watchlist.`;
        this.changeDetector.markForCheck();
      },
      error: () => this.changeDetector.markForCheck(),
    });
  }

  get tone(): 'positive' | 'negative' | 'neutral' {
    const change = this.detail?.change ?? 0;
    return change > 0 ? 'positive' : change < 0 ? 'negative' : 'neutral';
  }

  get arrow(): string {
    return this.tone === 'positive' ? '▲' : this.tone === 'negative' ? '▼' : '–';
  }

  get dataLabel(): string {
    if (!this.detail) return '';
    return this.detail.dataSource === 'FAUXNANCE_SYNTHETIC'
      ? 'Delayed prices · smoothed between updates'
      : 'Delayed end-of-day prices · may be stale';
  }

  get updatedLabel(): string {
    if (!this.detail) return '';
    const stamp = new Intl.DateTimeFormat('en-US', {
      timeZone: MARKET_ZONE, month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit', second: '2-digit',
    }).format(new Date(this.detail.priceAsOf));
    return `${stamp} ET`;
  }

  get metrics(): Metric[] {
    const d = this.detail;
    if (!d) return [];
    const money = (value: number | null) => value == null ? UNAVAILABLE : this.money(value);
    const compact = (value: number | null, currency = false) => value == null ? UNAVAILABLE
      : new Intl.NumberFormat('en-US', { notation: 'compact', maximumFractionDigits: 2, ...(currency ? { style: 'currency', currency: 'USD' } : {}) }).format(value);
    return [
      { label: 'Open', value: money(d.open) },
      { label: 'Day high', value: money(d.dayHigh) },
      { label: 'Day low', value: money(d.dayLow) },
      { label: 'Previous close', value: money(d.previousClose) },
      { label: 'Market cap', value: compact(d.marketCap, true) },
      { label: 'P/E ratio', value: d.peRatio == null ? UNAVAILABLE : d.peRatio.toFixed(2) },
      { label: 'Volume', value: compact(d.volume) },
      { label: '52-week high', value: money(d.week52High) },
      { label: '52-week low', value: money(d.week52Low) },
      { label: 'Dividend yield', value: d.dividendYield == null ? UNAVAILABLE : `${d.dividendYield.toFixed(2)}%` },
      { label: 'Quarterly dividend', value: money(d.quarterlyDividend) },
    ];
  }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: this.detail?.currency ?? 'USD' }).format(value);
  }

  signedMoney(value: number): string {
    return `${value > 0 ? '+' : value < 0 ? '−' : ''}${this.money(Math.abs(value))}`;
  }

  percent(value: number | null): string {
    return value == null ? '—' : `${Math.abs(value).toFixed(2)}%`;
  }
}
