import { orderStatusTimes } from '../orders/order-status-times';
import { ChangeDetectorRef, Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { AdminOrderDetails, AdminService } from '../auth/admin.service';

@Component({
  selector: 'app-admin-order-lookup',
  imports: [FormsModule],
  templateUrl: './admin-order-lookup.html',
  styleUrl: './admin-dashboard.css',
})
export class AdminOrderLookup {
  private readonly adminApi = inject(AdminService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);

  orderNumberQuery = '';
  foundOrder: AdminOrderDetails | null = null;
  findingOrder = false;
  orderSearchError = '';

  searchOrder(): void {
    this.foundOrder = null;
    this.orderSearchError = '';
    const orderId = Number(this.orderNumberQuery.trim());
    if (!Number.isSafeInteger(orderId) || orderId < 1) {
      this.orderSearchError = 'Enter a valid order number.';
      return;
    }

    this.findingOrder = true;
    this.adminApi.findOrder(orderId).subscribe({
      next: order => {
        this.foundOrder = order;
        this.findingOrder = false;
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.findingOrder = false;
        if (this.handleAuthFailure(error)) return;
        this.orderSearchError = error.status === 404
          ? 'No order was found with that number.'
          : 'We could not search for this order. Please try again.';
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

  private handleAuthFailure(error: { status?: number }): boolean {
    if (error.status !== 401 && error.status !== 403) return false;
    this.auth.clearSession();
    void this.router.navigateByUrl('/login');
    return true;
  }
}
