import { orderStatusTimes } from './order-status-times';
import { ChangeDetectorRef, Component, ElementRef, OnDestroy, OnInit, ViewChild, inject } from '@angular/core';
import { OrderDraftService } from './order-draft.service';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { HomeData, HomeService, WatchlistItem } from '../auth/home.service';
import { RealtimeService } from '../shared/realtime.service';
import { INSTRUMENT_TYPES, OrderHistoryPage, OrderHistoryRecord, OrderHistoryService, OrderHistoryStatus, OrderSideFilter } from './order-history.service';

@Component({
  selector: 'app-order-history',
  imports: [RouterLink],
  templateUrl: './order-history.html',
  styleUrl: './order-history.css',
})
export class OrderHistory implements OnInit, OnDestroy {
  private readonly api = inject(OrderHistoryService);
  private readonly drafts = inject(OrderDraftService);
  private readonly homeApi = inject(HomeService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly realtime = inject(RealtimeService);
  private readonly realtimeSubscriptions = new Subscription();

  @ViewChild('notesDialog', { static: true }) private notesDialog!: ElementRef<HTMLDialogElement>;

  readonly tabs: { label: string; value: OrderHistoryStatus }[] = [
    { label: 'All', value: 'ALL' },
    { label: 'Pending', value: 'PENDING' },
    { label: 'Filled', value: 'EXECUTED' },
    { label: 'Rejected', value: 'REJECTED' },
    { label: 'Cancelled', value: 'CANCELLED' },
  ];
  readonly instrumentTypes = INSTRUMENT_TYPES;
  symbolFilter = '';
  sideFilter: OrderSideFilter = 'ALL';
  typeFilter = '';
  readonly pageSize = 10;
  readonly portfolioId = 'individual';
  selectedPortfolio = 'individual';
  selectedStatus: OrderHistoryStatus = 'ALL';
  startDate = this.formatDate(this.shiftDate(new Date(), -29));
  endDate = this.formatDate(new Date());
  draftStartDate = this.startDate;
  draftEndDate = this.endDate;
  pageData: OrderHistoryPage | null = null;
  marketData: HomeData | null = null;
  loading = true;
  error = '';
  dateError = '';
  notesOrder: OrderHistoryRecord | null = null;
  notesDraft = '';
  notesError = '';
  savingNotes = false;
  cancellingId: number | null = null;
  cancelError = '';

  ngOnInit(): void {
    this.realtimeSubscriptions.add(this.realtime.orders$.subscribe(() => this.loadOrders()));
    this.realtimeSubscriptions.add(this.realtime.reconnected$.subscribe(() => this.loadOrders()));
    this.realtime.connect();
    this.loadOrders();
    this.homeApi.load().subscribe({
      next: data => { this.marketData = data; this.changeDetector.markForCheck(); },
      error: err => this.handleUnauthorized(err),
    });
  }

  ngOnDestroy(): void {
    this.realtimeSubscriptions.unsubscribe();
  }

  get orders(): OrderHistoryRecord[] { return this.pageData?.content ?? []; }
  get pageCount(): number { return Math.max(1, this.pageData?.totalPages ?? 0); }
  get currentPage(): number { return (this.pageData?.page ?? 0) + 1; }
  get tickers(): WatchlistItem[] { return this.marketData?.watchlist ?? []; }

  startNewOrder(): void {
    this.drafts.clear();
  }

  loadOrders(): void {
    this.loading = true;
    this.error = '';
    this.api.load({
      page: (this.pageData?.page ?? 0),
      pageSize: this.pageSize,
      status: this.selectedStatus,
      startDate: this.startDate,
      endDate: this.endDate,
      symbol: this.symbolFilter,
      side: this.sideFilter,
      instrumentType: this.typeFilter,
    }).subscribe({
      next: data => {
        this.pageData = data;
        this.loading = false;
        this.changeDetector.markForCheck();
      },
      error: err => {
        this.loading = false;
        if (this.handleUnauthorized(err)) return;
        this.error = 'We could not load order history. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  selectStatus(status: OrderHistoryStatus): void {
    if (this.selectedStatus === status) return;
    this.selectedStatus = status;
    this.pageData = null;
    this.loadOrders();
  }

  applyAttributeFilters(): void {
    this.pageData = null;
    this.loadOrders();
  }

  clearAttributeFilters(): void {
    this.symbolFilter = '';
    this.sideFilter = 'ALL';
    this.typeFilter = '';
    this.applyAttributeFilters();
  }

  onPortfolioChange(value: string): void {
    if (value === this.selectedPortfolio) return;
    this.selectedPortfolio = value;
    this.pageData = null;
    this.loadOrders();
  }

  applyDateRange(): void {
    this.dateError = '';
    if (!this.draftStartDate || !this.draftEndDate) {
      this.dateError = 'Choose both a start date and an end date.';
      return;
    }
    if (this.draftStartDate > this.draftEndDate) {
      this.dateError = 'Start date must be on or before the end date.';
      return;
    }
    this.startDate = this.draftStartDate;
    this.endDate = this.draftEndDate;
    this.pageData = null;
    this.loadOrders();
  }

  previousPage(): void {
    if (!this.pageData || this.pageData.page <= 0) return;
    this.pageData = { ...this.pageData, page: this.pageData.page - 1 };
    this.loadOrders();
  }

  nextPage(): void {
    if (!this.pageData || this.pageData.page + 1 >= this.pageData.totalPages) return;
    this.pageData = { ...this.pageData, page: this.pageData.page + 1 };
    this.loadOrders();
  }

  openNotes(order: OrderHistoryRecord): void {
    this.notesOrder = order;
    this.notesDraft = order.notes ?? '';
    this.notesError = '';
    this.notesDialog.nativeElement.showModal();
  }

  closeNotes(): void {
    if (this.savingNotes) return;
    this.notesDialog.nativeElement.close();
    this.notesOrder = null;
    this.notesError = '';
  }

  saveNotes(): void {
    if (!this.notesOrder || this.savingNotes) return;
    this.savingNotes = true;
    this.notesError = '';
    this.api.saveNotes(this.notesOrder.orderId, this.notesDraft).subscribe({
      next: updated => {
        if (this.pageData) {
          this.pageData = {
            ...this.pageData,
            content: this.pageData.content.map(order => order.orderId === updated.orderId ? updated : order),
          };
        }
        this.savingNotes = false;
        this.closeNotes();
        this.changeDetector.markForCheck();
      },
      error: err => {
        this.savingNotes = false;
        if (this.handleUnauthorized(err)) return;
        this.notesError = 'We could not save these notes. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  cancelOrder(order: OrderHistoryRecord): void {
    if (this.cancellingId !== null || order.status !== 'PENDING') return;
    this.cancellingId = order.orderId;
    this.cancelError = '';
    this.api.cancel(order.orderId).subscribe({
      next: () => {
        this.cancellingId = null;
        this.loadOrders();
      },
      error: err => {
        this.cancellingId = null;
        if (this.handleUnauthorized(err)) return;
        this.cancelError = err.status === 409
          ? 'That order can no longer be cancelled.'
          : 'We could not cancel this order. Please try again.';
        this.loadOrders();
      },
    });
  }

  statusLabel(order: { status: string; settled?: boolean }): string {
    if (order.status === 'EXECUTED') return order.settled ? 'Settled' : 'Filled';
    return order.status.charAt(0) + order.status.slice(1).toLowerCase();
  }

  orderDescription(order: OrderHistoryRecord): string {
    return `${order.orderType === 'LIMIT' ? `Limit ${this.money(order.limitPrice)}` : 'Market'} - ${order.side === 'BUY' ? 'Buy' : 'Sell'}`;
  }

  money(value: number | null): string {
    return value == null ? '—' : new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(value);
  }

  quantity(value: number): string {
    return new Intl.NumberFormat('en-US', { maximumFractionDigits: 4 }).format(value);
  }

  statusTimes = orderStatusTimes;

  date(value: string): string {
    return new Intl.DateTimeFormat('en-US', { month: 'short', day: '2-digit', year: 'numeric' }).format(new Date(value));
  }

  tickerChange(item: WatchlistItem): string {
    const value = item.dailyChangePercent;
    return value == null ? '—' : `${value >= 0 ? '+' : ''}${value.toFixed(2)}%`;
  }

  tickerArrow(item: WatchlistItem): string {
    const change = item.dailyChangePercent;
    return change == null ? '·' : change > 0 ? '↑' : change < 0 ? '↓' : '↔';
  }

  signOut(): void {
    this.auth.logout().subscribe({
      next: () => void this.router.navigateByUrl('/login'),
      error: () => void this.router.navigateByUrl('/login'),
    });
  }

  private handleUnauthorized(error: { status?: number }): boolean {
    if (error.status !== 401) return false;
    this.auth.clearSession();
    void this.router.navigateByUrl('/login');
    return true;
  }

  private shiftDate(date: Date, days: number): Date {
    const shifted = new Date(date);
    shifted.setDate(shifted.getDate() + days);
    return shifted;
  }

  private formatDate(date: Date): string {
    const year = date.getFullYear();
    const month = String(date.getMonth() + 1).padStart(2, '0');
    const day = String(date.getDate()).padStart(2, '0');
    return `${year}-${month}-${day}`;
  }
}
