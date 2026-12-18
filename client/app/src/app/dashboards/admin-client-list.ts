import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { AdminService } from '../auth/admin.service';
import { Position } from '../auth/home.service';
import { INSTRUMENT_TYPES, OrderHistoryPage, OrderSideFilter } from '../orders/order-history.service';

const MAX_POSITIONS = 1000;

@Component({
  selector: 'app-admin-client-list',
  imports: [RouterLink],
  templateUrl: './admin-client-list.html',
  styleUrl: './admin-dashboard.css',
})
export class AdminClientList implements OnInit {
  private readonly adminApi = inject(AdminService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);

  readonly username = inject(ActivatedRoute).snapshot.paramMap.get('username') ?? '';
  readonly kind: 'positions' | 'orders' =
    inject(ActivatedRoute).snapshot.data['kind'] === 'positions' ? 'positions' : 'orders';

  readonly instrumentTypes = INSTRUMENT_TYPES;
  symbolFilter = '';
  sideFilter: OrderSideFilter = 'ALL';
  typeFilter = '';
  positions: Position[] = [];
  pageData: OrderHistoryPage | null = null;
  loading = true;
  error = '';

  get currentPage(): number { return (this.pageData?.page ?? 0) + 1; }
  get pageCount(): number { return Math.max(1, this.pageData?.totalPages ?? 0); }

  ngOnInit(): void {
    if (this.kind === 'positions') this.loadPositions();
    else this.loadOrders(0);
  }

  loadPositions(): void {
    this.loading = true;
    this.error = '';
    this.adminApi.loadClientHome(this.username, false, MAX_POSITIONS).subscribe({
      next: home => {
        this.positions = home.currentPositions;
        this.loading = false;
        this.changeDetector.markForCheck();
      },
      error: error => this.fail(error, 'We could not load this client’s positions. Please try again.'),
    });
  }

  loadOrders(page: number): void {
    this.loading = true;
    this.error = '';
    this.adminApi.loadClientOrders(this.username, page, {
      symbol: this.symbolFilter, side: this.sideFilter, instrumentType: this.typeFilter,
    }).subscribe({
      next: pageData => {
        this.pageData = pageData;
        this.loading = false;
        this.changeDetector.markForCheck();
      },
      error: error => this.fail(error, 'We could not load this client’s trades. Please try again.'),
    });
  }

  clearFilters(): void {
    this.symbolFilter = '';
    this.sideFilter = 'ALL';
    this.typeFilter = '';
    this.loadOrders(0);
  }

  retry(): void {
    if (this.kind === 'positions') this.loadPositions();
    else this.loadOrders(this.pageData?.page ?? 0);
  }

  formatDate(value: string): string {
    return new Intl.DateTimeFormat('en-US', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value));
  }

  formatNumber(value: number | null): string {
    return value == null
      ? '—'
      : new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(value);
  }

  formatQuantity(value: number): string {
    return new Intl.NumberFormat('en-US', { maximumFractionDigits: 4 }).format(value);
  }

  statusLabel(order: { status: string; settled?: boolean }): string {
    if (order.status === 'EXECUTED') return order.settled ? 'Settled' : 'Filled';
    return order.status.charAt(0) + order.status.slice(1).toLowerCase();
  }

  private fail(error: { status?: number }, message: string): void {
    this.loading = false;
    if (error.status === 401 || error.status === 403) {
      this.auth.clearSession();
      void this.router.navigateByUrl('/login');
      return;
    }
    this.error = message;
    this.changeDetector.markForCheck();
  }
}
