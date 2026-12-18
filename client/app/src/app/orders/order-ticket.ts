import { Component, EventEmitter, Input, OnChanges, OnInit, Output, SimpleChanges, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpErrorResponse } from '@angular/common/http';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { CompanySummary, StockDetail, StockService } from '../stocks/stock.service';
import { OrderDraft, OrderDraftService, OrderSide, OrderType } from './order-draft.service';
import { TickerChartPanel } from './ticker-chart-panel';
import { TradingCapacityService } from './trading-capacity.service';
import { RealtimeService } from '../shared/realtime.service';

@Component({
  selector: 'app-order-ticket',
  imports: [RouterLink, TickerChartPanel],
  templateUrl: './order-ticket.html',
  styleUrl: './order-ticket.css',
})
export class OrderTicket implements OnInit, OnChanges {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly drafts = inject(OrderDraftService);
  private readonly stocks = inject(StockService);
  private readonly capacity = inject(TradingCapacityService);
  private readonly realtime = inject(RealtimeService);

  constructor() {
    this.realtime.portfolioSnapshots$.pipe(takeUntilDestroyed()).subscribe(snapshot => {
      if (!this.stock) return;
      const position = snapshot.positions.find(item => item.symbol === this.stock?.symbol);
      this.stock = {
        ...this.stock,
        cashBalance: snapshot.account.cashBalance,
        sharesOwned: position?.quantity ?? 0,
      };
      this.stockChange.emit(this.stock);
    });
    this.realtime.positions$.pipe(takeUntilDestroyed()).subscribe(update => {
      if (this.presentationMode !== 'inline' || update.symbol !== this.stock?.symbol) return;
      this.stocks.detail(update.symbol).subscribe({
        next: stock => {
          if (this.stock?.symbol !== stock.symbol) return;
          this.stock = stock;
          this.stockChange.emit(stock);
        },
        error: (response: HttpErrorResponse) => {
          if (response.status === 401) {
            this.auth.clearSession();
            void this.router.navigateByUrl('/login');
          }
        },
      });
    });
  }

  @Input() presentationMode: 'inline' | 'modal' = 'inline';
  @Input() initialSymbol = '';
  @Input() initialSide: OrderSide = 'buy';
  @Input() initialQuantity = 1;
  @Input() initialOrderType: OrderType = 'MARKET';
  @Input() initialLimitPrice: number | null = null;
  @Input() stockSelectionEditable = true;
  @Input() initialStock: StockDetail | null = null;
  @Output() sideChange = new EventEmitter<OrderSide>();
  @Output() stockChange = new EventEmitter<StockDetail>();
  @Output() reviewRequested = new EventEmitter<OrderDraft>();
  @Output() cancelled = new EventEmitter<void>();
  side: 'buy' | 'sell' = 'buy';
  symbol = '';
  quantity = 1;
  quantityInput = '1';
  orderType: OrderType = 'MARKET';
  limitPriceInput = '';
  message = '';
  error = false;
  loadingQuote = false;
  companies: CompanySummary[] = [];
  chartSymbol: string | null = null;
  stock: StockDetail | null = null;

  ngOnInit(): void {
    this.symbol = this.initialStock?.symbol ?? this.initialSymbol;
    this.side = this.initialSide;
    this.quantity = this.initialQuantity;
    this.quantityInput = String(this.initialQuantity);
    this.stock = this.initialStock;
    this.orderType = this.initialOrderType;
    this.limitPriceInput = this.initialLimitPrice === null ? '' : String(this.initialLimitPrice);
    // The inline ticket resumes the saved draft so edits made after review are never lost.
    const saved = this.presentationMode === 'inline' ? this.drafts.load() : null;
    if (saved) {
      this.symbol = saved.symbol;
      this.side = saved.side;
      this.quantity = saved.quantity;
      this.quantityInput = String(saved.quantity);
      this.orderType = saved.orderType;
      this.limitPriceInput = saved.limitPrice === null ? '' : String(saved.limitPrice);
    }
    this.chartSymbol = this.presentationMode === 'inline' && this.symbol ? this.symbol : null;
    if (this.stockSelectionEditable) {
      this.stocks.companies().subscribe({
        next: companies => this.companies = companies,
        error: (response: HttpErrorResponse) => {
          if (response.status === 401) {
            this.auth.clearSession();
            void this.router.navigateByUrl('/login');
          }
        },
      });
    }
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['initialSide'] && !changes['initialSide'].firstChange) this.side = this.initialSide;
    if (changes['initialQuantity'] && !changes['initialQuantity'].firstChange) {
      this.quantity = this.initialQuantity;
      this.quantityInput = String(this.initialQuantity);
    }
    if (changes['initialStock'] && this.initialStock) {
      this.stock = this.initialStock;
      this.symbol = this.initialStock.symbol;
    }
    if (changes['initialSymbol'] && !this.initialStock) this.symbol = this.initialSymbol;
  }

  get maxBuyQuantity(): number | null {
    return this.capacity.calculate(this.stock?.cashBalance ?? null, this.orderPrice, null).maxBuyQuantity;
  }

  get maxSellQuantity(): number | null {
    return this.capacity.calculate(null, null, this.stock?.sharesOwned ?? null).maxSellQuantity;
  }

  get estimatedTotal(): number | null {
    if (!this.stock || !Number.isInteger(this.quantity) || this.quantity < 1
      || this.orderPrice === null) return null;
    return this.quantity * this.orderPrice;
  }

  get orderPrice(): number | null {
    if (this.orderType === 'MARKET') return this.stock?.price ?? null;
    const price = Number(this.limitPriceInput);
    return this.limitPriceInput.trim() && Number.isFinite(price) && price > 0 ? price : null;
  }

  get sharesRemaining(): number {
    return Math.max(0, (this.maxSellQuantity ?? 0) - this.quantity);
  }

  get validationMessage(): string {
    if (!this.symbol.trim()) return 'Enter a stock symbol.';
    if (!Number.isInteger(this.quantity) || this.quantity < 1) return 'Enter a whole-share quantity greater than zero.';
    if (this.orderType === 'LIMIT' && (this.orderPrice === null || !/^\d+(\.\d{1,4})?$/.test(this.limitPriceInput.trim()))) {
      return 'Enter a positive limit price with up to four decimal places.';
    }
    if (!this.stock) return this.presentationMode === 'modal' ? 'Market price is temporarily unavailable.' : '';
    if (!Number.isFinite(this.stock.price) || this.stock.price <= 0) return 'Market price is temporarily unavailable.';
    const maximum = this.side === 'buy' ? this.maxBuyQuantity : this.maxSellQuantity;
    if (maximum === null) return 'Trading capacity is temporarily unavailable.';
    if (this.quantity > maximum) {
      return this.side === 'buy'
        ? `You can buy a maximum of ${maximum} shares.`
        : maximum === 0 ? 'You do not currently own this stock.' : `You currently have ${maximum} shares available to sell.`;
    }
    return '';
  }

  get orderInvalid(): boolean {
    return !this.symbol.trim() || !Number.isInteger(this.quantity) || this.quantity < 1
      || (this.orderType === 'LIMIT' && (this.orderPrice === null || !/^\d+(\.\d{1,4})?$/.test(this.limitPriceInput.trim())))
      || (!!this.stock && !!this.validationMessage);
  }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  setSide(side: 'buy' | 'sell'): void {
    this.side = side;
    this.sideChange.emit(side);
    this.message = '';
    this.error = false;
  }

  setOrderType(orderType: OrderType): void {
    this.orderType = orderType;
    this.message = '';
    this.error = false;
  }

  get limitPriceError(): string {
    return /^\d+(\.\d{1,4})?$/.test(this.limitPriceInput.trim()) && Number(this.limitPriceInput) > 0
      ? '' : 'Enter a positive limit price with up to four decimal places.';
  }

  onTypeKey(event: KeyboardEvent): void {
    if (!['ArrowRight', 'ArrowDown', 'ArrowLeft', 'ArrowUp'].includes(event.key)) return;
    event.preventDefault();
    this.setOrderType(this.orderType === 'MARKET' ? 'LIMIT' : 'MARKET');
    (event.currentTarget as HTMLElement).querySelector<HTMLElement>(`[data-order-type="${this.orderType}"]`)?.focus();
  }

  onLimitPriceInput(event: Event): void {
    this.limitPriceInput = (event.target as HTMLInputElement).value;
  }

  setMaximum(side: OrderSide): void {
    const maximum = side === 'buy' ? this.maxBuyQuantity : this.maxSellQuantity;
    if (maximum === null) return;
    this.setSide(side);
    this.setQuantity(String(maximum));
  }

  setQuantity(value: string): void {
    const digits = value.replace(/\D/g, '');
    this.quantityInput = digits;
    this.quantity = digits ? Number(digits) : NaN;
  }

  get canDecreaseQuantity(): boolean {
    return Number.isInteger(this.quantity) && this.quantity > 1;
  }

  get canIncreaseQuantity(): boolean {
    return Number.isInteger(this.quantity) && this.quantity > 0;
  }

  adjustQuantity(delta: -1 | 1): void {
    if (!Number.isInteger(this.quantity)) return;
    this.setQuantity(String(Math.max(1, this.quantity + delta)));
  }

  stockDetailChanged(stock: StockDetail | null): void {
    this.stock = stock;
    if (stock) {
      this.symbol = stock.symbol;
      this.stockChange.emit(stock);
    }
  }

  reviewOrder(): void {
    const normalizedSymbol = this.symbol.trim().toUpperCase();
    if (!normalizedSymbol || !Number.isInteger(this.quantity) || this.quantity < 1) {
      this.error = true;
      this.message = 'Enter a stock symbol and a whole-share quantity greater than zero.';
      return;
    }

    this.symbol = normalizedSymbol;
    this.error = false;
    this.message = '';
    this.loadingQuote = true;
    this.stocks.detail(normalizedSymbol).subscribe({
      next: stock => {
        this.stock = stock;
        this.stockChange.emit(stock);
        if (this.orderType === 'LIMIT' && (this.orderPrice === null
            || !/^\d+(\.\d{1,4})?$/.test(this.limitPriceInput.trim()))) {
          this.error = true;
          this.message = 'Enter a positive limit price with up to four decimal places.';
          this.loadingQuote = false;
          return;
        }
        if (this.quantity > (this.side === 'buy'
          ? this.capacity.calculate(stock.cashBalance, stock.price, null).maxBuyQuantity ?? 0
          : this.capacity.calculate(null, null, stock.sharesOwned).maxSellQuantity ?? 0)) {
          this.error = true;
          this.message = this.side === 'buy'
            ? `You can buy a maximum of ${this.capacity.calculate(stock.cashBalance, stock.price, null).maxBuyQuantity ?? 0} shares.`
            : `You currently have ${this.capacity.calculate(null, null, stock.sharesOwned).maxSellQuantity ?? 0} shares available to sell.`;
          this.loadingQuote = false;
          return;
        }
        const draft: OrderDraft = {
          side: this.side,
          orderType: this.orderType,
          limitPrice: this.orderType === 'LIMIT' ? this.orderPrice : null,
          symbol: normalizedSymbol,
          quantity: this.quantity,
          estimatedUnitPrice: stock.price,
          companyName: stock.companyName,
        };
        this.loadingQuote = false;
        if (this.presentationMode === 'modal') {
          this.reviewRequested.emit(draft);
        } else {
          this.drafts.save(draft);
          void this.router.navigateByUrl('/orders/review');
        }
      },
      error: (response: HttpErrorResponse) => {
        this.loadingQuote = false;
        if (response.status === 401) {
          this.auth.clearSession();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.error = true;
        this.message = response.status === 404
          ? `No quote is available for ${normalizedSymbol}. Choose a tracked ticker from the suggestions.`
          : response.error?.message || response.error?.detail || 'Could not verify that ticker. Please try again.';
      },
    });
  }

  get companySuggestions(): CompanySummary[] {
    const input = this.symbol.trim().toLowerCase();
    if (!input) return this.companies;
    return this.companies.filter(company => company.symbol.toLowerCase().includes(input)
      || company.name.toLowerCase().includes(input));
  }

  onSymbolInput(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.symbol = input.value.toUpperCase();
    input.value = this.symbol;
    if (this.symbol.trim().toUpperCase() !== this.chartSymbol) this.stock = null;
    const picked = !(event instanceof InputEvent) || event.inputType === 'insertReplacementText';
    if (picked && this.companies.some(company => company.symbol === this.symbol.trim().toUpperCase())) {
      this.loadChart();
    }
  }

  onQuantityInput(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.setQuantity(input.value);
    if (input.value !== this.quantityInput) input.value = this.quantityInput;
  }

  loadChart(event?: Event): void {
    event?.preventDefault();
    const normalized = this.symbol.trim().toUpperCase();
    this.chartSymbol = normalized || null;
  }
}
