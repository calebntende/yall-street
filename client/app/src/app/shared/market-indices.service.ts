import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { isFiniteFinancialValue, isNewerTimestamp } from './financial-update';
import { MarketIndices, RealtimeService } from './realtime.service';

/** Initial snapshot over HTTP, then live updates from /topic/market.indices. */
@Injectable({ providedIn: 'root' })
export class MarketIndicesService {
  private readonly http = inject(HttpClient);
  private readonly realtime = inject(RealtimeService);
  private started = false;
  private retryTimer?: ReturnType<typeof setInterval>;

  readonly data = signal<MarketIndices | null>(null);
  readonly failed = signal(false);
  readonly baselineRevision = signal(0);

  start(): void {
    if (!this.started) {
      this.started = true;
      this.realtime.marketIndices$.subscribe(snapshot => this.accept(snapshot));
      this.realtime.reconnected$.subscribe(() => {
        this.baselineRevision.update(revision => revision + 1);
        this.load();
      });
    }
    this.realtime.connect();
    this.load();
    // Covers a failed first load or a server that had no prices yet; live updates take over afterwards.
    this.retryTimer ??= setInterval(() => {
      if (this.failed() || !this.data()?.indices.some(i => i.value != null)) this.load();
    }, 60_000);
  }

  private load(): void {
    this.http.get<MarketIndices>('/api/market/indices').subscribe({
      next: snapshot => {
        this.accept(snapshot);
        this.failed.set(false);
      },
      error: () => this.failed.set(true),
    });
  }

  private accept(snapshot: MarketIndices): void {
    const current = this.data();
    if (current && !isNewerTimestamp(snapshot.updatedAt, current.updatedAt)) return;
    this.data.set({
      ...snapshot,
      indices: this.preserveValidValues(snapshot.indices, current?.indices ?? []),
      ...(snapshot.ticker ? { ticker: this.preserveValidValues(snapshot.ticker, current?.ticker ?? current?.indices ?? []) } : {}),
    });
  }

  private preserveValidValues<T extends MarketIndices['indices'][number]>(incoming: T[], previous: T[]): T[] {
    const previousBySymbol = new Map(previous.map(quote => [quote.symbol, quote]));
    return incoming.map(quote => {
      const lastValid = previousBySymbol.get(quote.symbol);
      if (isFiniteFinancialValue(quote.value) || !lastValid || !isFiniteFinancialValue(lastValid.value)) return quote;
      return {
        ...quote,
        value: lastValid.value,
        previousClose: lastValid.previousClose,
        change: lastValid.change,
        changePercent: lastValid.changePercent,
        asOf: lastValid.asOf,
        stale: true,
      };
    });
  }
}
