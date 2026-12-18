import { orderStatusTimes } from '../orders/order-status-times';
import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { AdminOrderDetails, AdminService } from '../auth/admin.service';

@Component({
  selector: 'app-admin-order-detail',
  imports: [RouterLink],
  templateUrl: './admin-order-detail.html',
  styleUrl: './admin-dashboard.css',
})
export class AdminOrderDetail implements OnInit {
  private readonly adminApi = inject(AdminService);
  private readonly auth = inject(AuthService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);

  order: AdminOrderDetails | null = null;
  loading = true;
  error = '';

  ngOnInit(): void {
    const orderId = Number(this.route.snapshot.paramMap.get('orderId'));
    if (!Number.isSafeInteger(orderId) || orderId < 1) {
      this.loading = false;
      this.error = 'Enter a valid order number.';
      return;
    }

    this.adminApi.findOrder(orderId).subscribe({
      next: order => {
        this.order = order;
        this.loading = false;
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.loading = false;
        if (error.status === 401 || error.status === 403) {
          this.auth.clearSession();
          void this.router.navigateByUrl('/login');
          return;
        }
        this.error = error.status === 404
          ? 'No order was found with that number.'
          : 'We could not load this order. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  formatDate(value: string): string {
    return new Intl.DateTimeFormat('en-US', {
      dateStyle: 'medium',
      timeStyle: 'short',
    }).format(new Date(value));
  }

  formatNumber(value: number | null): string {
    return value == null
      ? '—'
      : new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(value);
  }

  formatQuantity(value: number): string {
    return new Intl.NumberFormat('en-US', { maximumFractionDigits: 4 }).format(value);
  }

  statusTimes = orderStatusTimes;

  statusLabel(order: { status: string; settled?: boolean }): string {
    if (order.status === 'EXECUTED') return order.settled ? 'Settled' : 'Filled';
    return order.status.charAt(0) + order.status.slice(1).toLowerCase();
  }
}
