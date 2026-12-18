import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { PriceFlashDirective } from '../dashboards/price-flash.directive';
import { RollingPrice } from '../stocks/rolling-price';
import { StockService } from '../stocks/stock.service';
import { MarketIndicesService } from './market-indices.service';
import { IndexQuote } from './realtime.service';
import { Sparkline } from './sparkline';

const SPARK_REFRESH_MS = 5 * 60_000;
const SHORT_NAMES: Record<string, string> = { IXIC: 'Nasdaq' };

type Tone = 'up' | 'down' | 'flat';

/** Single-row "US Markets" ticker fed by MarketIndicesService; items that don't fit are reached with the arrows. */
@Component({
  selector: 'app-market-ticker',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, PriceFlashDirective, RollingPrice, Sparkline],
  templateUrl: './market-ticker.html',
  styleUrl: './market-ticker.css',
})
export class MarketTicker {
  private readonly indices = inject(MarketIndicesService);
  private readonly stocks = inject(StockService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly scroller = viewChild<ElementRef<HTMLElement>>('scroller');

  readonly data = this.indices.data;
  readonly failed = this.indices.failed;
  readonly baselineRevision = this.indices.baselineRevision;
  readonly open = computed(() => this.data()?.marketStatus === 'OPEN');
  readonly items = computed(() => (this.data()?.ticker ?? this.data()?.indices ?? []).filter(i => i.value != null));
  /** Sparkline series keyed by proxy symbol; `null` while loading, `[]` when unavailable. */
  readonly sparks = signal<Record<string, number[] | null>>({});
  readonly canScrollPrev = signal(false);
  readonly canScrollNext = signal(false);

  private readonly requested = new Set<string>();

  constructor() {
    this.indices.start();
    effect(() => {
      const symbols = this.items().map(item => item.proxySymbol);
      untracked(() => this.loadSparks(symbols, false));
    });
    const timer = setInterval(() => this.loadSparks(this.items().map(item => item.proxySymbol), true), SPARK_REFRESH_MS);
    this.destroyRef.onDestroy(() => clearInterval(timer));

    // The scroller only exists once data arrives, so (re)attach the observer whenever it appears.
    effect(onCleanup => {
      const element = this.scroller()?.nativeElement;
      this.items();
      if (!element) {
        untracked(() => this.measure());
        return;
      }
      const frame = requestAnimationFrame(() => this.measure());
      let observer: ResizeObserver | undefined;
      if (typeof ResizeObserver !== 'undefined') {
        observer = new ResizeObserver(() => this.measure());
        observer.observe(element);
        if (element.firstElementChild) observer.observe(element.firstElementChild);
      }
      onCleanup(() => { cancelAnimationFrame(frame); observer?.disconnect(); });
    });
  }

  displayName(item: IndexQuote): string { return SHORT_NAMES[item.symbol] ?? item.name; }

  tone(change: number | null): Tone { return change == null || change === 0 ? 'flat' : change > 0 ? 'up' : 'down'; }

  /** Full sentence for screen readers, so direction never depends on color or the animated digits. */
  summary(item: IndexQuote): string {
    const name = this.displayName(item);
    if (item.value == null) return `${name}: unavailable.`;
    const number = (value: number) => new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(Math.abs(value));
    const direction = { up: 'up', down: 'down', flat: 'unchanged' }[this.tone(item.change)];
    const move = item.change == null || item.changePercent == null || this.tone(item.change) === 'flat'
      ? ''
      : ` ${number(item.change)} points, ${number(item.changePercent)} percent`;
    return `${name}: ${number(item.value)}, ${direction}${move}${item.stale ? ', delayed' : ''}. Shown via ${item.proxySymbol} ETF.`;
  }

  sparkLabel(item: IndexQuote): string {
    const trend = { up: 'up', down: 'down', flat: 'flat' }[this.tone(item.change)];
    return `${this.displayName(item)} one-month trend, ${trend} today`;
  }

  scrollBy(direction: -1 | 1): void {
    const element = this.scroller()?.nativeElement;
    if (!element) return;
    const behavior = window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches ? 'auto' : 'smooth';
    // Step roughly one item at a time so a single click reveals the next one.
    const track = element.firstElementChild as HTMLElement | null;
    const count = this.items().length || 1;
    const step = track ? track.scrollWidth / count : element.clientWidth * 0.8;
    element.scrollBy({ left: direction * step, behavior });
  }

  measure(): void {
    const element = this.scroller()?.nativeElement;
    if (!element) {
      this.canScrollPrev.set(false);
      this.canScrollNext.set(false);
      return;
    }
    this.canScrollPrev.set(element.scrollLeft > 1);
    this.canScrollNext.set(element.scrollLeft + element.clientWidth < element.scrollWidth - 1);
  }

  private loadSparks(symbols: string[], refresh: boolean): void {
    for (const symbol of symbols) {
      if (!refresh && this.requested.has(symbol)) continue;
      this.requested.add(symbol);
      this.stocks.history(symbol, '1M').pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: result => this.sparks.update(all => ({ ...all, [symbol]: result.points.map(point => point.value) })),
        // Keep the last good series on a failed refresh; show a flat line only if we never had one.
        error: () => this.sparks.update(all => ({ ...all, [symbol]: all[symbol] ?? [] })),
      });
    }
  }
}
