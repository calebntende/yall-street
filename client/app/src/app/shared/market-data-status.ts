import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';

export interface MarketDataStatus {
  configured: boolean;
  marketOpen: boolean;
  budgetUsed: number;
  budgetCap: number;
  budgetReached: boolean;
  authFailed: boolean;
  pausedUntil: string | null;
}

/** Local status of the server's market-data feed (not a Fauxnance call, so it costs no budget). */
@Injectable({ providedIn: 'root' })
export class MarketDataStatusService {
  private readonly http = inject(HttpClient);
  readonly status = signal<MarketDataStatus | null>(null);

  readonly banner = computed(() => {
    const status = this.status();
    if (!status) return '';
    if (!status.configured) return 'Market data is not configured. Showing the last stored prices.';
    if (status.authFailed) return 'The market-data key was rejected. Showing the last stored prices.';
    if (status.budgetReached) return `Daily data budget reached (${status.budgetUsed}/${status.budgetCap}). Showing the last prices until tomorrow.`;
    if (status.pausedUntil) return 'Market data is temporarily rate limited. Showing the last prices.';
    if (!status.marketOpen) return 'Market closed. Showing the last close.';
    return '';
  });

  refresh(): void {
    this.http.get<MarketDataStatus>('/yall/market-data/status').subscribe({
      next: status => this.status.set(status),
      error: () => undefined,
    });
  }
}
