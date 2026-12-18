import { Component, DestroyRef, ElementRef, EventEmitter, HostListener, Output, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { Subject, catchError, forkJoin, map, of, switchMap, tap } from 'rxjs';
import { RangeSelection, SelectionHandle, SelectionRange, selectionStats } from '../shared/range-selection';
import { StockDetail, StockHistoryPoint, StockRange, StockService } from '../stocks/stock.service';
import { RealtimeService } from '../shared/realtime.service';
import { isFiniteFinancialValue, isNewerTimestamp } from '../shared/financial-update';

export type PanelRange = '1D' | '5D' | '1M' | '6M' | 'YTD' | '1Y' | '5Y' | 'MAX';
export const PANEL_RANGES: PanelRange[] = ['1D', '5D', '1M', '6M', 'YTD', '1Y', '5Y', 'MAX'];
export const POLL_MS = 20_000;

const API_RANGE: Record<PanelRange, StockRange> = {
  '1D': '1D', '5D': '1W', '1M': '1M', '6M': '6M', YTD: '1Y', '1Y': '1Y', '5Y': '5Y', MAX: 'ALL',
};

const WIDTH = 600;
const HEIGHT = 220;
const PAD = { top: 12, bottom: 12 };

interface Request { symbol: string; range: PanelRange; silent: boolean }
interface Loaded { detail: StockDetail; points: StockHistoryPoint[] }
export type PanelStatus = 'idle' | 'loading' | 'ready' | 'notFound' | 'error';

@Component({
  selector: 'app-ticker-chart-panel',
  templateUrl: './ticker-chart-panel.html',
  styleUrl: './ticker-chart-panel.css',
})
export class TickerChartPanel {
  private readonly stocks = inject(StockService);
  private readonly realtime = inject(RealtimeService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly symbol = input<string | null>(null);
  @Output() detailChange = new EventEmitter<StockDetail | null>();

  readonly ranges = PANEL_RANGES;
  readonly width = WIDTH;
  readonly height = HEIGHT;
  readonly range = signal<PanelRange>('1D');
  readonly status = signal<PanelStatus>('idle');
  readonly detail = signal<StockDetail | null>(null);
  readonly points = signal<StockHistoryPoint[]>([]);
  readonly hoverIndex = signal<number | null>(null);
  readonly selected = signal<SelectionRange | null>(null);
  readonly selection = new RangeSelection({
    count: () => this.coords().length,
    indexAt: clientX => this.indexAtClientX(clientX),
    changed: range => {
      this.selected.set(range);
      if (range) this.hoverIndex.set(null);
    },
  });

  private readonly requests = new Subject<Request>();

  readonly visiblePoints = computed(() => {
    const all = this.points();
    if (this.range() !== 'YTD') return all;
    const yearStart = new Date(new Date().getFullYear(), 0, 1).getTime();
    const sliced = all.filter(point => new Date(point.timestamp).getTime() >= yearStart);
    return sliced.length > 1 ? sliced : all;
  });

  readonly reference = computed(() => {
    const detail = this.detail();
    const points = this.visiblePoints();
    if (this.range() === '1D') return detail?.previousClose ?? null;
    return points.length ? points[0].value : null;
  });

  private readonly domain = computed(() => {
    const values = this.visiblePoints().map(point => point.value);
    const reference = this.reference();
    if (reference !== null) values.push(reference);
    const min = Math.min(...values);
    const max = Math.max(...values);
    const pad = (max - min || max * 0.01 || 1) * 0.08;
    return { min: min - pad, max: max + pad };
  });

  private readonly times = computed(() => this.visiblePoints().map(point => new Date(point.timestamp).getTime()));

  readonly coords = computed(() => {
    const points = this.visiblePoints();
    const times = this.times();
    const { min, max } = this.domain();
    const start = times[0];
    const span = (times[times.length - 1] - start) || 1;
    return points.map((point, index) => ({
      x: times.length > 1 ? ((times[index] - start) / span) * WIDTH : WIDTH,
      y: this.scaleY(point.value, min, max),
    }));
  });

  readonly linePath = computed(() => this.coords().map((c, i) => `${i ? 'L' : 'M'}${c.x.toFixed(1)},${c.y.toFixed(1)}`).join(' '));
  readonly areaPath = computed(() => {
    const coords = this.coords();
    if (!coords.length) return '';
    return `${this.linePath()} L${coords[coords.length - 1].x.toFixed(1)},${HEIGHT} L${coords[0].x.toFixed(1)},${HEIGHT} Z`;
  });
  readonly referenceY = computed(() => {
    const reference = this.reference();
    const { min, max } = this.domain();
    return reference === null ? null : this.scaleY(reference, min, max);
  });
  readonly lastPoint = computed(() => this.coords().at(-1) ?? null);

  readonly hover = computed(() => {
    const index = this.hoverIndex();
    const point = index === null ? null : this.visiblePoints()[index];
    const coord = index === null ? null : this.coords()[index];
    return point && coord ? { point, coord } : null;
  });

  readonly selectionView = computed(() => {
    const range = this.selected();
    const points = this.visiblePoints();
    const stats = selectionStats(this.times().map((time, i) => ({ time, value: points[i].value })), range);
    const coords = this.coords();
    if (!stats || !range) return null;
    const sign = stats.change > 0 ? '+' : stats.change < 0 ? '-' : '';
    return {
      ...stats,
      start: coords[range.start], end: coords[range.end],
      startIso: points[range.start].timestamp, endIso: points[range.end].timestamp,
      changeText: `${sign}${this.money(Math.abs(stats.change))}`,
      percentText: `${sign}${Math.abs(stats.percent).toFixed(2)}%`,
    };
  });

  readonly up = computed(() => (this.detail()?.change ?? 0) >= 0);
  readonly summary = computed(() => {
    const detail = this.detail();
    const points = this.visiblePoints();
    if (!detail || !points.length) return '';
    const values = points.map(point => point.value);
    return `${detail.companyName} ${this.range()} chart. Latest price ${this.money(detail.price)}, `
      + `${this.up() ? 'up' : 'down'} ${this.money(Math.abs(detail.change))} today. `
      + `Range low ${this.money(Math.min(...values))}, high ${this.money(Math.max(...values))}, ${points.length} data points.`;
  });

  constructor() {
    this.requests.pipe(
      switchMap(request => {
        if (!request.silent) {
          this.status.set('loading');
          this.hoverIndex.set(null);
          this.selection.clear();
        }
        return forkJoin({
          detail: this.stocks.detail(request.symbol),
          history: this.stocks.history(request.symbol, API_RANGE[request.range]),
        }).pipe(
          map(({ detail, history }): Loaded => ({ detail, points: history.points })),
          tap(loaded => {
            this.detail.set(loaded.detail);
            this.points.set(loaded.points);
            this.status.set('ready');
            this.detailChange.emit(loaded.detail);
          }),
          catchError((response: HttpErrorResponse) => {
            if (request.silent) return of(null);
            this.detail.set(null);
            this.points.set([]);
            this.status.set([400, 404].includes(response.status) ? 'notFound' : 'error');
            this.detailChange.emit(null);
            return of(null);
          }),
        );
      }),
      takeUntilDestroyed(),
    ).subscribe();

    toObservable(this.symbol).pipe(
      takeUntilDestroyed(),
    ).subscribe(symbol => {
      this.selection.clear();
      if (!symbol) {
        this.detail.set(null);
        this.points.set([]);
        this.status.set('idle');
        this.detailChange.emit(null);
        return;
      }
      this.load(false);
    });

    toObservable(this.symbol).pipe(
      switchMap(symbol => symbol ? this.realtime.prices(symbol) : of(null)),
      takeUntilDestroyed(),
    ).subscribe(tick => {
      const current = this.detail();
      if (!tick || !current || tick.symbol !== current.symbol || !isFiniteFinancialValue(tick.price)
        || !isNewerTimestamp(tick.ts, current.priceAsOf)) return;
      const change = tick.price - current.previousClose;
      const detail = {
        ...current,
        price: tick.price,
        change,
        changePercent: current.previousClose ? (change / current.previousClose) * 100 : null,
        priceAsOf: tick.ts,
      };
      this.detail.set(detail);
      this.detailChange.emit(detail);
    });

    effect(onCleanup => {
      const open = this.detail()?.marketOpen && this.status() === 'ready';
      if (!open) return;
      const timer = setInterval(() => {
        if (typeof document === 'undefined' || !document.hidden) untracked(() => this.load(true));
      }, POLL_MS);
      onCleanup(() => clearInterval(timer));
    });
  }

  selectRange(range: PanelRange): void {
    if (range === this.range()) return;
    this.range.set(range);
    this.hoverIndex.set(null);
    this.selection.clear();
    if (this.symbol()) this.load(false);
  }

  retry(): void {
    this.load(false);
  }

  onTabKey(event: KeyboardEvent): void {
    const step = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
    if (!step) return;
    event.preventDefault();
    const next = (this.ranges.indexOf(this.range()) + step + this.ranges.length) % this.ranges.length;
    this.selectRange(this.ranges[next]);
    queueMicrotask(() => (event.currentTarget as HTMLElement).querySelector<HTMLElement>('[aria-selected=true]')?.focus());
  }

  onPointerDown(event: PointerEvent): void {
    this.selection.begin(event);
    this.onPointerMove(event);
  }

  onPointerMove(event: PointerEvent): void {
    if (!this.coords().length || this.selection.move(event)) return;
    const best = this.indexAtClientX(event.clientX);
    if (best !== null) this.hoverIndex.set(best);
  }

  onPointerUp(event: PointerEvent): void {
    this.selection.end(event);
  }

  onPointerCancel(event: PointerEvent): void {
    this.selection.cancel(event);
  }

  onHandleDown(event: PointerEvent, handle: SelectionHandle): void {
    this.selection.beginHandle(event, handle);
  }

  onHandleKeydown(event: KeyboardEvent, handle: SelectionHandle): void {
    if (this.selection.handleKey(event, handle)) event.stopPropagation();
  }

  /** Arrow keys move the cursor; Shift+arrow extends a selection from it; Escape clears. */
  onChartKeydown(event: KeyboardEvent): void {
    const coords = this.coords();
    if (event.key === 'Escape') {
      this.selection.clear();
      this.hoverIndex.set(null);
      return;
    }
    if ((event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') || !coords.length) return;
    event.preventDefault();
    const current = this.hoverIndex() ?? coords.length - 1;
    const direction = event.key === 'ArrowLeft' ? -1 : 1;
    const next = event.shiftKey
      ? this.selection.extend(current, direction)
      : Math.max(0, Math.min(coords.length - 1, current + direction));
    this.hoverIndex.set(next);
  }

  resetSelection(): void {
    this.selection.clear();
  }

  @HostListener('document:pointerdown', ['$event'])
  onDocumentPointerDown(event: PointerEvent): void {
    if (this.selected() && event.target instanceof Node && !this.host.nativeElement.contains(event.target)) this.selection.clear();
  }

  clearHover(): void {
    if (!this.selection.busy) this.hoverIndex.set(null);
  }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  signed(value: number): string {
    return `${value >= 0 ? '+' : '-'}${this.money(Math.abs(value))}`;
  }

  formatTime(iso: string, withDate = false): string {
    const date = new Date(iso);
    const options: Intl.DateTimeFormatOptions = this.range() === '1D' && !withDate
      ? { hour: 'numeric', minute: '2-digit' }
      : { month: 'short', day: 'numeric', year: 'numeric', ...(this.range() === '5D' ? { hour: 'numeric', minute: '2-digit' } : {}) };
    return new Intl.DateTimeFormat('en-US', { ...options, timeZone: 'America/New_York' }).format(date);
  }

  statusLine(detail: StockDetail): string {
    const date = new Date(detail.priceAsOf);
    const day = new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', timeZone: 'America/New_York' }).format(date);
    const time = new Intl.DateTimeFormat('en-US', { hour: 'numeric', minute: '2-digit', timeZone: 'America/New_York' }).format(date);
    return detail.marketOpen ? `Live · ${day}, ${time}` : `Closed: ${day}, ${time}`;
  }

  private indexAtClientX(clientX: number): number | null {
    const coords = this.coords();
    if (!coords.length) return null;
    const svg = this.host.nativeElement.querySelector('svg');
    const rect = svg?.getBoundingClientRect();
    const x = ((clientX - (rect?.left ?? 0)) / (rect?.width || 1)) * WIDTH;
    let best = 0;
    for (let i = 1; i < coords.length; i++) {
      if (Math.abs(coords[i].x - x) < Math.abs(coords[best].x - x)) best = i;
    }
    return best;
  }

  private load(silent: boolean): void {
    const symbol = this.symbol();
    if (symbol) this.requests.next({ symbol, range: this.range(), silent });
  }

  private scaleY(value: number, min: number, max: number): number {
    return PAD.top + (1 - (value - min) / ((max - min) || 1)) * (HEIGHT - PAD.top - PAD.bottom);
  }
}
