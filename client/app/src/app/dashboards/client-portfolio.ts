import { DecimalPipe } from '@angular/common';
import { ChangeDetectorRef, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { PortfolioPosition, PortfolioService } from '../auth/portfolio.service';
import { PriceFlashDirective } from './price-flash.directive';
import { PriceTick, RealtimeService } from '../shared/realtime.service';
import { StockDetail, StockHistoryPoint, StockRange, StockService } from '../stocks/stock.service';
import { ChartSelectionSummary, StockPriceChart } from '../stocks/stock-price-chart';
import { isFiniteFinancialValue, isNewerTimestamp } from '../shared/financial-update';
import { RollingPrice } from '../stocks/rolling-price';

interface Holding extends PortfolioPosition {
  companyName: string;
  detail: StockDetail | null;
  series: StockHistoryPoint[];
}

type ValueMode = 'change' | 'percent' | 'value';

const QUOTE_REFRESH_MS = 30_000;
const MAX_SPARK_POINTS = 600;

@Component({
  selector: 'app-client-portfolio',
  imports: [DecimalPipe, FormsModule, PriceFlashDirective, RollingPrice, StockPriceChart],
  templateUrl: './client-portfolio.html',
  styleUrl: './client-portfolio.css',
})
export class ClientPortfolio implements OnInit, OnDestroy {
  private readonly portfolioApi = inject(PortfolioService);
  private readonly stocks = inject(StockService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly realtime = inject(RealtimeService);
  private readonly subscriptions: Subscription[] = [];
  private readonly quoteSubscriptions = new Map<string, Subscription>();
  private readonly tickSubscriptions = new Map<string, Subscription>();
  private portfolioSubscription?: Subscription;
  private historySubscription?: Subscription;
  private refreshTimer?: ReturnType<typeof setTimeout>;
  private touchStartX = 0;
  private touchStartY = 0;
  private pullRefreshEligible = false;
  private readonly hiddenSymbols = new Set<string>();
  private readonly latestTicks = new Map<string, PriceTick>();
  private readonly baselineSymbols = new Set<string>();

  positions: Holding[] = [];
  priceFlashResetVersion = 0;
  loading = true;
  error = '';
  selectedSymbol = '';
  range: StockRange = '1D';
  history: StockHistoryPoint[] = [];
  historyLoading = false;
  historyError = false;
  valueMode: ValueMode = 'change';
  editMode = false;
  menuOpen = false;
  selectorOpen = false;
  searchOpen = false;
  searchTerm = '';
  compactView = false;
  positionsPage = 0;
  readonly detailRanges: StockRange[] = ['1D', '1W', '1M', '3M', '6M', '1Y', 'ALL'];

  ngOnInit(): void {
    this.subscriptions.push(
      this.realtime.reconnected$.subscribe(() => {
        this.positions.forEach(position => this.baselineSymbols.add(position.symbol));
        this.quoteSubscriptions.forEach(subscription => subscription.unsubscribe());
        this.quoteSubscriptions.clear();
        this.loadPortfolio();
        this.refreshQuotes();
      }),
      this.realtime.portfolioSnapshots$.subscribe(() => this.loadPortfolio()),
      this.realtime.positions$.subscribe(() => this.loadPortfolio()),
    );
    this.realtime.connect();
    this.loadPortfolio();
  }

  ngOnDestroy(): void {
    this.portfolioSubscription?.unsubscribe();
    this.historySubscription?.unsubscribe();
    this.quoteSubscriptions.forEach(subscription => subscription.unsubscribe());
    this.tickSubscriptions.forEach(subscription => subscription.unsubscribe());
    this.subscriptions.forEach(subscription => subscription.unsubscribe());
    clearTimeout(this.refreshTimer);
  }

  loadPortfolio(): void {
    this.portfolioSubscription?.unsubscribe();
    this.loading = true;
    this.error = '';
    this.portfolioSubscription = this.portfolioApi.load().subscribe({
      next: response => {
        const previous = new Map(this.positions.map(position => [position.symbol, position]));
        this.positions = response.positions.map(position => ({
          ...position,
          companyName: previous.get(position.symbol)?.companyName ?? position.symbol,
          detail: previous.get(position.symbol)?.detail ?? null,
          series: previous.get(position.symbol)?.series ?? [],
        }));
        this.positions.forEach(position => {
          if (this.baselineSymbols.size) this.baselineSymbols.add(position.symbol);
        });
        this.loading = false;
        this.positionsPage = Math.min(this.positionsPage, Math.max(0, this.positionPageCount - 1));
        if (!this.displayedPositions.some(position => position.symbol === this.selectedSymbol)) {
          this.selectedSymbol = this.displayedPositions[0]?.symbol ?? '';
          this.loadSelectedHistory();
        }
        this.loadCompanyNames();
        this.syncPriceFeeds();
        this.refreshQuotes();
        this.changeDetector.markForCheck();
      },
      error: err => {
        this.loading = false;
        if (err.status === 401) {
          this.auth.clearSession();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.error = 'We could not load your portfolio. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  private loadCompanyNames(): void {
    this.stocks.companies().subscribe({
      next: companies => {
        const names = new Map(companies.map(company => [company.symbol, company.name]));
        this.positions = this.positions.map(position => ({
          ...position,
          companyName: names.get(position.symbol) ?? position.companyName,
        }));
        this.changeDetector.markForCheck();
      },
      error: () => undefined,
    });
  }

  private syncPriceFeeds(): void {
    const symbols = new Set(this.positions.map(position => position.symbol));
    for (const [symbol, subscription] of this.tickSubscriptions) {
      if (!symbols.has(symbol)) {
        subscription.unsubscribe();
        this.tickSubscriptions.delete(symbol);
      }
    }
    for (const [symbol, subscription] of this.quoteSubscriptions) {
      if (!symbols.has(symbol)) {
        subscription.unsubscribe();
        this.quoteSubscriptions.delete(symbol);
        this.latestTicks.delete(symbol);
        this.baselineSymbols.delete(symbol);
      }
    }
    for (const position of this.positions) {
      if (!this.tickSubscriptions.has(position.symbol)) {
        this.tickSubscriptions.set(position.symbol, this.realtime.prices(position.symbol).subscribe(tick => this.applyTick(tick)));
      }
    }
  }

  private refreshQuotes(): void {
    clearTimeout(this.refreshTimer);
    for (const position of this.positions) {
      if (this.quoteSubscriptions.has(position.symbol)) continue;
      const subscription = this.stocks.detail(position.symbol).subscribe({
        next: detail => {
          const current = this.positions.find(item => item.symbol === detail.symbol);
          if (!current || !isFiniteFinancialValue(detail.price) || !isNewerTimestamp(detail.priceAsOf, current.detail?.priceAsOf)) return;
          const tick = this.latestTicks.get(detail.symbol);
          const accepted = tick && isNewerTimestamp(tick.ts, detail.priceAsOf)
            ? this.withTick(detail, tick)
            : detail;
          if (current.detail && !isNewerTimestamp(accepted.priceAsOf, current.detail.priceAsOf)) return;
          const rebase = !current.detail || this.baselineSymbols.delete(detail.symbol);
          current.detail = accepted;
          current.companyName = detail.companyName || current.companyName;
          if (rebase) this.priceFlashResetVersion++;
          if (!current.series.length) this.loadSparkline(current);
          if (this.selectedSymbol === detail.symbol) this.changeDetector.markForCheck();
          this.changeDetector.markForCheck();
        },
        error: response => {
          if (response.status === 401) this.signedOut();
          this.changeDetector.markForCheck();
        },
      });
      this.quoteSubscriptions.set(position.symbol, subscription);
    }
    this.refreshTimer = setTimeout(() => {
      this.quoteSubscriptions.forEach(subscription => subscription.unsubscribe());
      this.quoteSubscriptions.clear();
      this.refreshQuotes();
    }, QUOTE_REFRESH_MS);
  }

  private loadSparkline(position: Holding): void {
    this.stocks.history(position.symbol, '1D').subscribe({
      next: result => {
        const current = this.positions.find(item => item.symbol === position.symbol);
        if (!current) return;
        current.series = result.points;
        if (current.detail && current.series.at(-1)?.value !== current.detail.price) {
          current.series = [...current.series, { timestamp: current.detail.priceAsOf, value: current.detail.price }];
        }
        this.changeDetector.markForCheck();
      },
      error: response => {
        if (response.status === 401) this.signedOut();
      },
    });
  }

  private applyTick(tick: PriceTick): void {
    const position = this.positions.find(item => item.symbol === tick.symbol);
    if (!position) return;
    if (!isFiniteFinancialValue(tick.price) || !isNewerTimestamp(tick.ts, this.latestTicks.get(tick.symbol)?.ts)) return;
    if (position.detail && !isNewerTimestamp(tick.ts, position.detail.priceAsOf)) return;
    this.latestTicks.set(tick.symbol, tick);
    if (position.detail) {
      position.detail = this.withTick(position.detail, tick);
    }
    if (this.baselineSymbols.delete(tick.symbol)) this.priceFlashResetVersion++;
    position.series.push({ timestamp: tick.ts, value: tick.price });
    if (position.series.length > MAX_SPARK_POINTS) position.series.shift();
    this.changeDetector.markForCheck();
  }

  private withTick(detail: StockDetail, tick: PriceTick): StockDetail {
    const change = tick.price - detail.previousClose;
    return {
      ...detail,
      price: tick.price,
      change,
      changePercent: detail.previousClose ? change / detail.previousClose * 100 : null,
      priceAsOf: tick.ts,
    };
  }

  selectHolding(position: Holding): void {
    this.selectedSymbol = position.symbol;
    this.range = '1D';
    this.loadSelectedHistory();
  }

  private loadSelectedHistory(): void {
    this.historySubscription?.unsubscribe();
    const symbol = this.selectedSymbol;
    if (!symbol) {
      this.history = [];
      this.historyLoading = false;
      return;
    }
    this.historyLoading = true;
    this.historyError = false;
    this.historySubscription = this.stocks.history(symbol, this.range).subscribe({
      next: result => {
        if (symbol !== this.selectedSymbol) return;
        this.history = result.points;
        this.historyLoading = false;
        this.changeDetector.markForCheck();
      },
      error: response => {
        if (response.status === 401) this.signedOut();
        this.historyLoading = false;
        this.historyError = true;
        this.changeDetector.markForCheck();
      },
    });
  }

  onRangeChange(range: StockRange): void {
    this.range = range;
    this.loadSelectedHistory();
  }

  get selected(): Holding | null {
    return this.positions.find(position => position.symbol === this.selectedSymbol) ?? null;
  }

  get visiblePositions(): Holding[] {
    const term = this.searchTerm.trim().toLowerCase();
    return this.positions.filter(position => !this.hiddenSymbols.has(position.symbol)
      && (!term || position.symbol.toLowerCase().includes(term) || position.companyName.toLowerCase().includes(term)));
  }

  get displayedPositions(): Holding[] {
    const start = this.positionsPage * 5;
    return this.visiblePositions.slice(start, start + 5);
  }

  get canPaginatePositions(): boolean {
    return this.visiblePositions.length > 5;
  }

  get positionPageCount(): number {
    return Math.ceil(this.visiblePositions.length / 5);
  }

  get positionRangeLabel(): string {
    const total = this.visiblePositions.length;
    const start = this.positionsPage * 5 + 1;
    return `${start}–${Math.min(start + 4, total)} of ${total}`;
  }

  changePositionsPage(offset: number): void {
    this.positionsPage = Math.max(0, Math.min(this.positionPageCount - 1, this.positionsPage + offset));
    const first = this.displayedPositions[0];
    this.selectedSymbol = first?.symbol ?? '';
    this.loadSelectedHistory();
  }

  onSearchTermChange(term: string): void {
    this.searchTerm = term;
    this.positionsPage = 0;
    const first = this.displayedPositions[0];
    this.selectedSymbol = first?.symbol ?? '';
    this.loadSelectedHistory();
  }

  get dateLabel(): string {
    return new Intl.DateTimeFormat('en-US', { month: 'long', day: 'numeric' }).format(new Date());
  }

  get totalValue(): number | null {
    if (this.positions.some(position => !position.detail)) return null;
    return this.positions.reduce((total, position) => total + (position.detail?.price ?? 0) * position.quantity, 0);
  }

  get todayChange(): number | null {
    if (this.positions.some(position => !position.detail)) return null;
    return this.positions.reduce((total, position) => total + (position.detail?.change ?? 0) * position.quantity, 0);
  }

  get costBasis(): number {
    return this.positions.reduce((total, position) => total + position.quantity * position.averagePrice, 0);
  }

  chartSelection: ChartSelectionSummary | null = null;

  get selectedLivePoint(): StockHistoryPoint | null {
    const detail = this.selected?.detail;
    return detail ? { timestamp: detail.priceAsOf, value: detail.price } : null;
  }

  get selectedTone(): 'positive' | 'negative' | 'neutral' {
    const change = this.selected?.detail?.change ?? 0;
    return change > 0 ? 'positive' : change < 0 ? 'negative' : 'neutral';
  }

  money(value: number | null | undefined): string {
    if (value == null || !Number.isFinite(value)) return '—';
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  signedMoney(value: number | null | undefined): string {
    if (value == null) return '—';
    return `${value > 0 ? '+' : value < 0 ? '−' : ''}${this.money(Math.abs(value))}`;
  }

  compactMoney(value: number | null): string {
    if (value == null) return 'Unavailable';
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', notation: 'compact', maximumFractionDigits: 2 }).format(value);
  }

  weekRange(position: Holding): string {
    const detail = position.detail;
    return detail?.week52Low == null || detail.week52High == null
      ? 'Unavailable'
      : `${this.money(detail.week52Low)} – ${this.money(detail.week52High)}`;
  }

  changeLabel(position: Holding): string {
    const detail = position.detail;
    if (!detail) return '—';
    if (this.valueMode === 'percent') {
      const percent = detail.changePercent;
      return percent == null ? '—' : `${percent > 0 ? '+' : ''}${percent.toFixed(2)}%`;
    }
    if (this.valueMode === 'value') return this.money(detail.price * position.quantity);
    return this.signedMoney(detail.change);
  }

  changeAriaLabel(position: Holding): string {
    const detail = position.detail;
    if (!detail) return `${position.symbol} daily change unavailable`;
    const direction = detail.change > 0 ? 'up' : detail.change < 0 ? 'down' : 'unchanged';
    if (this.valueMode === 'percent') return `${direction} ${Math.abs(detail.changePercent ?? 0).toFixed(2)} percent today`;
    if (this.valueMode === 'value') return `market value ${this.money(detail.price * position.quantity)}`;
    return `${direction} ${this.money(Math.abs(detail.change))} today`;
  }

  changeTone(position: Holding): string {
    const change = position.detail?.change ?? 0;
    return change > 0 ? 'positive' : change < 0 ? 'negative' : 'neutral';
  }

  toggleValueMode(event: Event): void {
    event.stopPropagation();
    const modes: ValueMode[] = ['change', 'percent', 'value'];
    this.valueMode = modes[(modes.indexOf(this.valueMode) + 1) % modes.length];
  }

  sparklinePath(position: Holding): string {
    const values = position.series.map(point => point.value);
    if (position.detail && values.at(-1) !== position.detail.price) values.push(position.detail.price);
    if (values.length < 2) return '';
    const low = Math.min(...values);
    const high = Math.max(...values);
    const spread = high - low || Math.max(high * 0.002, 0.01);
    return values.map((value, index) => {
      const x = index / (values.length - 1) * 100;
      const y = 25 - (value - low) / spread * 20;
      return `${index === 0 ? 'M' : 'L'}${x.toFixed(1)} ${y.toFixed(1)}`;
    }).join(' ');
  }

  sparkReferenceY(position: Holding): number {
    const values = position.series.map(point => point.value);
    if (position.detail) values.push(position.detail.price);
    const low = Math.min(...values, position.detail?.previousClose ?? Infinity);
    const high = Math.max(...values, position.detail?.previousClose ?? -Infinity);
    const spread = high - low || Math.max(high * 0.002, 0.01);
    return 25 - ((position.detail?.previousClose ?? low) - low) / spread * 20;
  }

  sparkFillPath(position: Holding): string {
    const line = this.sparklinePath(position);
    return line ? `${line} L100 30 L0 30 Z` : '';
  }

  trackBySymbol(_index: number, position: Holding): string {
    return position.symbol;
  }

  toggleEdit(): void {
    this.editMode = !this.editMode;
    this.menuOpen = false;
  }

  sortAlphabetically(): void {
    this.positions = [...this.positions].sort((a, b) => a.symbol.localeCompare(b.symbol));
    this.positionsPage = 0;
    this.menuOpen = false;
  }

  moveHolding(symbol: string, offset: number): void {
    const from = this.positions.findIndex(position => position.symbol === symbol);
    const to = Math.max(0, Math.min(this.positions.length - 1, from + offset));
    if (from < 0 || from === to) return;
    const reordered = [...this.positions];
    const [item] = reordered.splice(from, 1);
    reordered.splice(to, 0, item);
    this.positions = reordered;
  }

  onDragStart(event: DragEvent, symbol: string): void {
    event.dataTransfer?.setData('text/plain', symbol);
    if (event.dataTransfer) event.dataTransfer.effectAllowed = 'move';
  }

  onDragOver(event: DragEvent): void {
    if (this.editMode) event.preventDefault();
  }

  onDrop(event: DragEvent, target: string): void {
    if (!this.editMode) return;
    event.preventDefault();
    const source = event.dataTransfer?.getData('text/plain');
    if (!source || source === target) return;
    const from = this.positions.findIndex(position => position.symbol === source);
    const to = this.positions.findIndex(position => position.symbol === target);
    if (from < 0 || to < 0) return;
    const reordered = [...this.positions];
    const [item] = reordered.splice(from, 1);
    reordered.splice(to, 0, item);
    this.positions = reordered;
  }

  onTouchStart(event: TouchEvent): void {
    this.touchStartX = event.changedTouches[0]?.clientX ?? 0;
  }

  onPageTouchStart(event: TouchEvent): void {
    this.touchStartY = event.changedTouches[0]?.clientY ?? 0;
    this.pullRefreshEligible = window.scrollY <= 0;
  }

  onPageTouchEnd(event: TouchEvent): void {
    const endY = event.changedTouches[0]?.clientY ?? this.touchStartY;
    if (this.pullRefreshEligible && endY - this.touchStartY > 80) this.loadPortfolio();
    this.pullRefreshEligible = false;
  }

  onTouchEnd(event: TouchEvent, symbol: string): void {
    const endX = event.changedTouches[0]?.clientX ?? this.touchStartX;
    if (this.editMode && this.touchStartX - endX > 80) this.hideHolding(symbol);
  }

  hideHolding(symbol: string): void {
    this.hiddenSymbols.add(symbol);
    this.positionsPage = Math.min(this.positionsPage, Math.max(0, this.positionPageCount - 1));
    if (this.selectedSymbol === symbol || !this.displayedPositions.some(position => position.symbol === this.selectedSymbol)) {
      this.selectedSymbol = this.displayedPositions[0]?.symbol ?? '';
      this.loadSelectedHistory();
    }
  }

  toggleSearch(): void {
    this.searchOpen = !this.searchOpen;
    if (!this.searchOpen) {
      this.searchTerm = '';
      this.positionsPage = 0;
      if (!this.displayedPositions.some(position => position.symbol === this.selectedSymbol)) {
        this.selectedSymbol = this.displayedPositions[0]?.symbol ?? '';
        this.loadSelectedHistory();
      }
    }
  }

  onSearchKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') this.toggleSearch();
  }

  onHoldingKeydown(event: KeyboardEvent, position: Holding): void {
    if (!this.editMode && (event.key === 'Enter' || event.key === ' ')) {
      event.preventDefault();
      this.selectHolding(position);
    }
  }

  private signedOut(): void {
    this.auth.clearSession();
    void this.router.navigateByUrl('/login');
  }

  signOut(): void {
    this.auth.logout().subscribe({
      next: () => void this.router.navigateByUrl('/login'),
      error: () => void this.router.navigateByUrl('/login'),
    });
  }
}