import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { RealtimeService } from '../shared/realtime.service';
import { Observable, Subject, catchError, finalize, of, shareReplay, tap, throwError } from 'rxjs';

@Injectable({ providedIn: 'root' })
export class WatchlistService {
  private readonly http = inject(HttpClient);
  private readonly realtime = inject(RealtimeService);
  private readonly changes = new Subject<string[]>();
  private readonly mutationSuccess = new Subject<string[]>();
  private loaded = false;
  private loadRequest?: Observable<string[]>;
  private generation = 0;

  readonly symbols = signal<string[]>([]);
  readonly loading = signal(false);
  readonly pending = signal(false);
  readonly error = signal('');
  readonly changes$ = this.changes.asObservable();
  readonly mutationSuccess$ = this.mutationSuccess.asObservable();

  constructor() {
    // Refetch through the existing endpoint after an outage; an in-flight edit is left to finish first.
    this.realtime.reconnected$.subscribe(() => {
      if (!this.loaded || this.pending()) return;
      const generation = this.generation;
      this.http.get<string[]>('/yall/watchlist').subscribe({
        next: symbols => { if (generation === this.generation && !this.pending()) this.setSymbols(symbols); },
        error: () => undefined,
      });
    });
  }

  has(symbol: string): boolean {
    return this.symbols().includes(symbol.toUpperCase());
  }

  load(): Observable<string[]> {
    if (this.loaded) return of(this.symbols());
    if (this.loadRequest) return this.loadRequest;

    const generation = this.generation;
    this.loading.set(true);
    this.error.set('');
    this.loadRequest = this.http.get<string[]>('/yall/watchlist').pipe(
      tap(symbols => {
        if (generation !== this.generation) return;
        this.loaded = true;
        this.setSymbols(symbols);
      }),
      catchError(error => {
        if (generation === this.generation) this.error.set('Watchlist is unavailable right now.');
        return throwError(() => error);
      }),
      finalize(() => {
        if (generation === this.generation) {
          this.loading.set(false);
          this.loadRequest = undefined;
        }
      }),
      shareReplay({ bufferSize: 1, refCount: false }),
    );
    return this.loadRequest;
  }

  toggle(symbol: string): Observable<string[]> {
    return this.setWatched(symbol, !this.has(symbol));
  }

  setWatched(symbol: string, watched: boolean): Observable<string[]> {
    const normalized = symbol.trim().toUpperCase();
    const current = this.symbols();
    const alreadyWatched = current.includes(normalized);
    if (this.pending() || alreadyWatched === watched) return of(current);

    const previous = current;
    const generation = this.generation;
    this.pending.set(true);
    this.error.set('');
    this.setSymbols(watched
      ? [normalized, ...current.filter(item => item !== normalized)].slice(0, 4)
      : current.filter(item => item !== normalized));

    const request = watched
      ? this.http.post<string[]>('/yall/watchlist', { symbol: normalized })
      : this.http.delete<string[]>(`/yall/watchlist/${encodeURIComponent(normalized)}`);
    return request.pipe(
      tap(symbols => {
        if (generation !== this.generation) return;
        this.setSymbols(symbols);
        this.mutationSuccess.next(symbols);
      }),
      catchError(error => {
        if (generation === this.generation) {
          this.setSymbols(previous);
          this.error.set('Watchlist could not be updated. Please try again.');
        }
        return throwError(() => error);
      }),
      finalize(() => {
        if (generation === this.generation) this.pending.set(false);
      }),
    );
  }

  clear(): void {
    this.generation++;
    this.loaded = false;
    this.loadRequest = undefined;
    this.symbols.set([]);
    this.loading.set(false);
    this.pending.set(false);
    this.error.set('');
    this.changes.next([]);
  }

  private setSymbols(symbols: string[]): void {
    const normalized = symbols.map(symbol => symbol.toUpperCase());
    this.symbols.set(normalized);
    this.changes.next(normalized);
  }
}
