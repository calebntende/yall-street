import { Component, DestroyRef, ElementRef, HostListener, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { Subject, catchError, debounceTime, distinctUntilChanged, map, merge, of, switchMap } from 'rxjs';
import { HighlightPart, SearchResult, SearchService, highlight } from './search.service';
import { WatchlistService } from '../stocks/watchlist.service';

const TICKER = /^[A-Z][A-Z.\-]{0,9}$/;

interface SearchOption extends SearchResult {
  lookup?: boolean;
}

@Component({
  selector: 'app-symbol-search',
  templateUrl: './symbol-search.html',
  styleUrl: './symbol-search.css',
})
export class SymbolSearch {
  private readonly router = inject(Router);
  private readonly searchService = inject(SearchService);
  readonly watchlist = inject(WatchlistService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly typed$ = new Subject<string>();
  private readonly retry$ = new Subject<string>();

  static readonly DEBOUNCE_MS = 250;

  readonly query = signal('');
  readonly state = signal<'idle' | 'loading' | 'ready' | 'error'>('idle');
  readonly dropdownOpen = signal(false);
  readonly activeIndex = signal(-1);
  readonly results = signal<SearchResult[]>([]);
  private readonly settledQuery = signal('');

  readonly showSearchDropdown = computed(() => this.dropdownOpen() && this.query().trim().length >= 1);
  /** A ticker-shaped query with no exact match can still be looked up; the server verifies it. */
  readonly options = computed<SearchOption[]>(() => {
    const input = this.settledQuery().toUpperCase();
    const list: SearchOption[] = [...this.results()];
    const exact = list.some(item => item.symbol === input);
    if (this.state() === 'ready' && !list.length && !exact && TICKER.test(input)) {
      list.push({ symbol: input, name: 'Check the market-data provider', type: null, exchange: null, lookup: true });
    }
    return list;
  });
  readonly activeId = computed(() => (this.activeIndex() >= 0 ? `search-option-${this.activeIndex()}` : null));

  constructor() {
    merge(
      this.typed$.pipe(debounceTime(SymbolSearch.DEBOUNCE_MS), distinctUntilChanged()),
      this.retry$,
    ).pipe(
      switchMap(q => q
        ? this.searchService.search(q).pipe(
          map(results => ({ q, results, failed: false })),
          catchError(() => of({ q, results: [] as SearchResult[], failed: true })))
        : of({ q, results: [] as SearchResult[], failed: false })),
      takeUntilDestroyed(inject(DestroyRef)),
    ).subscribe(({ q, results, failed }) => {
      this.settledQuery.set(q);
      this.results.set(results);
      this.activeIndex.set(-1);
      this.state.set(failed ? 'error' : q ? 'ready' : 'idle');
    });
  }

  parts(text: string): HighlightPart[] {
    return highlight(text, this.settledQuery());
  }

  toggleWatchlist(event: MouseEvent, symbol: string): void {
    event.stopPropagation();
    this.watchlist.toggle(symbol).subscribe({ error: () => undefined });
  }

  onInput(value: string): void {
    this.query.set(value);
    this.dropdownOpen.set(true);
    this.state.set(value.trim() ? 'loading' : 'idle');
    this.typed$.next(value.trim());
  }

  retry(): void {
    this.state.set('loading');
    this.retry$.next(this.query().trim());
  }

  clear(input: HTMLInputElement): void {
    this.onInput('');
    this.dropdownOpen.set(false);
    input.focus();
  }

  onKeydown(event: KeyboardEvent): void {
    const count = this.options().length;
    switch (event.key) {
      case 'ArrowDown':
        event.preventDefault();
        this.dropdownOpen.set(true);
        if (count) this.activeIndex.update(i => (i + 1) % count);
        break;
      case 'ArrowUp':
        event.preventDefault();
        if (count) this.activeIndex.update(i => (i <= 0 ? count - 1 : i - 1));
        break;
      case 'Escape':
        this.dropdownOpen.set(false);
        this.activeIndex.set(-1);
        break;
    }
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: Event): void {
    if (!this.host.nativeElement.contains(event.target as Node)) this.dropdownOpen.set(false);
  }

  chooseSearch(symbol: string): void {
    this.query.set('');
    this.settledQuery.set('');
    this.results.set([]);
    this.state.set('idle');
    this.activeIndex.set(-1);
    this.dropdownOpen.set(false);
    void this.router.navigate(['/stocks', symbol]);
  }

  submitSearch(event: Event): void {
    event.preventDefault();
    const input = this.query().trim();
    if (!input) return;
    const options = this.options();
    const match = options[this.activeIndex()]
      ?? options.find(item => item.symbol.toLowerCase() === input.toLowerCase())
      ?? options[0];
    if (match) {
      this.chooseSearch(match.symbol);
      return;
    }
    // The stock page verifies the ticker with the server and shows not-found itself.
    const ticker = input.toUpperCase();
    if (TICKER.test(ticker)) this.chooseSearch(ticker);
  }
}
