import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, defer, of, shareReplay, tap, throwError } from 'rxjs';
import { CompanySummary } from './stock.service';

const STORAGE_KEY = 'yall.symbol-registry.v1';
export const REGISTRY_TTL_MS = 24 * 60 * 60 * 1000;

interface StoredRegistry {
  savedAt: number;
  items: CompanySummary[];
}

/** Case-insensitive match on symbol or name; symbol prefix matches first. Costs no API calls. */
export function filterSymbols(items: CompanySummary[], query: string, limit = 6): CompanySummary[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return [];
  const rank = (item: CompanySummary) =>
    item.symbol.toLowerCase() === needle ? 0
      : item.symbol.toLowerCase().startsWith(needle) ? 1
        : item.symbol.toLowerCase().includes(needle) ? 2 : 3;
  return items
    .filter(item => item.symbol.toLowerCase().includes(needle) || item.name.toLowerCase().includes(needle))
    .sort((left, right) => rank(left) - rank(right) || left.symbol.localeCompare(right.symbol))
    .slice(0, limit);
}

/** The symbol list is fetched once, kept for 24 hours, and searched locally. */
@Injectable({ providedIn: 'root' })
export class SymbolRegistry {
  private readonly http = inject(HttpClient);
  private shared?: Observable<CompanySummary[]>;

  load(): Observable<CompanySummary[]> {
    this.shared ??= defer(() => {
      const cached = this.read();
      if (cached && Date.now() - cached.savedAt < REGISTRY_TTL_MS) return of(cached.items);
      return this.http.get<CompanySummary[]>('/yall/stocks').pipe(
        tap(items => this.write(items)),
        // A stale list beats no list when the server is unreachable.
        catchError(error => cached ? of(cached.items) : throwError(() => error)),
      );
    }).pipe(shareReplay({ bufferSize: 1, refCount: false }));
    return this.shared;
  }

  /** Forget a failed load so the next call tries again. */
  reset(): void {
    this.shared = undefined;
  }

  private read(): StoredRegistry | null {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      return raw ? JSON.parse(raw) as StoredRegistry : null;
    } catch {
      return null;
    }
  }

  private write(items: CompanySummary[]): void {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({ savedAt: Date.now(), items } satisfies StoredRegistry));
    } catch {
      // Storage may be full or disabled; the in-memory copy still works.
    }
  }
}
