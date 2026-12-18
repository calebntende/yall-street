import { orderStatusTimes } from '../orders/order-status-times';
import { ChangeDetectorRef, Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { AdminClient, AdminOrderDetails, AdminService } from '../auth/admin.service';

@Component({
  selector: 'app-admin-clients',
  imports: [FormsModule],
  templateUrl: './admin-clients.html',
  styleUrl: './admin-dashboard.css',
})
export class AdminClients {
  private readonly adminApi = inject(AdminService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);

  query = '';
  clients: AdminClient[] = [];
  hasSearched = false;
  searching = false;
  searchError = '';
  foundOrder: AdminOrderDetails | null = null;

  // A purely numeric query is an order number; anything else searches client usernames.
  search(): void {
    if (/^\d+$/.test(this.query.trim())) {
      this.searchOrder();
    } else {
      this.searchClients();
    }
  }

  searchOrder(): void {
    this.resetResults();
    const orderId = Number(this.query.trim());
    if (!Number.isSafeInteger(orderId) || orderId < 1) {
      this.searchError = 'Enter a valid order number.';
      return;
    }

    this.searching = true;
    this.adminApi.findOrder(orderId).subscribe({
      next: order => {
        this.foundOrder = order;
        this.searching = false;
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.searching = false;
        if (this.handleAuthFailure(error)) return;
        this.searchError = error.status === 404
          ? 'No order was found with that number.'
          : 'We could not search for this order. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  searchClients(): void {
    const query = this.query.trim();
    this.resetResults();
    if (!query) {
      this.searchError = 'Enter a client username or order number.';
      return;
    }
    this.hasSearched = true;
    this.searching = true;
    this.adminApi.searchClients(query).subscribe({
      next: clients => {
        this.clients = clients;
        this.searching = false;
        this.changeDetector.markForCheck();
      },
      error: error => {
        this.searching = false;
        if (this.handleAuthFailure(error)) return;
        this.searchError = 'We could not search clients. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  private resetResults(): void {
    this.hasSearched = false;
    this.clients = [];
    this.foundOrder = null;
    this.searchError = '';
  }

  openClient(client: AdminClient): void {
    void this.router.navigate(['/admin/clients', client.username]);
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
