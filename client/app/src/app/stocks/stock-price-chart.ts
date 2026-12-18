import { DatePipe } from '@angular/common';
import { AfterViewInit, ChangeDetectionStrategy, ChangeDetectorRef, Component, ElementRef, EventEmitter, HostListener, Input, OnChanges, OnDestroy, Output, SimpleChanges, inject } from '@angular/core';
import { RangeSelection, SelectionHandle, SelectionRange, SelectionStats, SelectionTone, selectionStats } from '../shared/range-selection';
import { StockHistoryPoint, StockRange } from './stock.service';

interface Tick { x: number; label: string; }
interface PriceTick { y: number; label: string; }
interface Plotted { x: number; y: number; time: number; value: number; }

/** Summary of the user's dragged selection, emitted so hosts can update their price header. */
export interface ChartSelectionSummary {
  startTime: number;
  endTime: number;
  change: number;
  percent: number;
  tone: SelectionTone;
  label: string;
}

export interface SelectionView extends ChartSelectionSummary {
  start: Plotted;
  end: Plotted;
  color: string;
  clipId: string;
  startText: string;
  endText: string;
  changeText: string;
}

let nextChartId = 0;

const HEIGHT = 320;
const PAD = { left: 6, right: 62, top: 16, bottom: 30 };
const GAP_MS = 15 * 60_000;
const MARKET_ZONE = 'America/New_York';
const COLORS = { positive: 'var(--color-positive)', negative: 'var(--color-negative)', neutral: 'var(--color-muted)' } as const;

const formatter = (options: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat('en-US', { timeZone: MARKET_ZONE, ...options });
const FORMATS = {
  hour: formatter({ hour: 'numeric' }),
  weekday: formatter({ weekday: 'short', day: 'numeric' }),
  day: formatter({ month: 'short', day: 'numeric' }),
  month: formatter({ month: 'short', year: 'numeric' }),
  year: formatter({ year: 'numeric' }),
  tipTime: formatter({ month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' }),
  tipDay: formatter({ month: 'short', day: 'numeric', year: 'numeric' }),
};

@Component({
  selector: 'app-stock-price-chart',
  imports: [DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './stock-price-chart.html',
  styleUrl: './stock-price-chart.css',
})
export class StockPriceChart implements AfterViewInit, OnChanges, OnDestroy {
  private readonly host = inject(ElementRef<HTMLElement>);
  private readonly changeDetector = inject(ChangeDetectorRef);

  @Input() points: StockHistoryPoint[] = [];
  @Input() livePoint: StockHistoryPoint | null = null;
  @Input() range: StockRange = '1D';
  @Input() previousClose: number | null = null;
  @Input() sessionOpen = '';
  @Input() sessionClose = '';
  @Input() loading = false;
  @Input() error = false;
  @Input() symbol = '';
  @Output() rangeChange = new EventEmitter<StockRange>();
  @Output() selectionChange = new EventEmitter<ChartSelectionSummary | null>();

  @Input() ranges: StockRange[] = ['1D', '1W', '1M', '3M', '1Y', '5Y', '10Y', 'ALL'];
  readonly height = HEIGHT;
  readonly plotBottom = HEIGHT - PAD.bottom;
  readonly plotTop = PAD.top;
  width = 700;
  plotRight = 700 - PAD.right;
  plotLeft = PAD.left;

  coordinates: Plotted[] = [];
  linePath = '';
  areaPath = '';
  yTicks: PriceTick[] = [];
  xTicks: Tick[] = [];
  referenceY: number | null = null;
  color: string = COLORS.neutral;
  hoverTime: number | null = null;
  selected: SelectionRange | null = null;
  readonly clipId = `spc-selection-${nextChartId++}`;
  private inInputUpdate = false;
  readonly selection = new RangeSelection({
    count: () => this.coordinates.length,
    indexAt: clientX => this.indexAtClientX(clientX),
    changed: range => {
      this.selected = range;
      if (range) this.hoverTime = null;
      const summary = this.selectionView;
      // Parent bindings are mid-check when inputs trigger a clear, so defer to avoid ExpressionChanged errors.
      if (this.inInputUpdate) queueMicrotask(() => this.selectionChange.emit(summary));
      else this.selectionChange.emit(summary);
      this.changeDetector.markForCheck();
    },
  });
  private resizeObserver?: ResizeObserver;
  private series: StockHistoryPoint[] = [];

  ngAfterViewInit(): void {
    const area = this.host.nativeElement.querySelector('.chart-surface') as HTMLElement | null;
    if (!area || typeof ResizeObserver === 'undefined') return;
    this.resizeObserver = new ResizeObserver(entries => {
      const width = entries[0]?.contentRect.width;
      if (width && Math.abs(width - this.width) > 1) {
        this.width = width;
        this.compute();
        this.changeDetector.markForCheck();
      }
    });
    this.resizeObserver.observe(area);
  }

  ngOnChanges(changes?: SimpleChanges): void {
    // Indices are only meaningful for the data they were drawn on.
    this.inInputUpdate = true;
    if (changes && (changes['points'] || changes['range'] || changes['symbol'])) this.selection.clear();
    this.compute();
    if (this.selected && this.selected.end >= this.coordinates.length) this.selection.clear();
    this.inInputUpdate = false;
  }

  @HostListener('document:pointerdown', ['$event'])
  onDocumentPointerDown(event: PointerEvent): void {
    if (this.selected && event.target instanceof Node && !this.host.nativeElement.contains(event.target)) this.selection.clear();
  }

  ngOnDestroy(): void {
    this.selection.clear();
    this.resizeObserver?.disconnect();
  }

  get hover(): (Plotted & { label: string; price: string }) | null {
    if (this.hoverTime == null || !this.coordinates.length) return null;
    const point = this.coordinates[this.nearestIndex(this.hoverTime)];
    const intraday = this.range === '1D' || this.range === '1W';
    const label = (intraday ? FORMATS.tipTime : FORMATS.tipDay).format(point.time) + (intraday ? ' ET' : '');
    return { ...point, label, price: this.money(point.value) };
  }

  get tooltipLeft(): number {
    const hover = this.hover;
    return hover ? Math.max(70, Math.min(this.plotRight - 70, hover.x)) : 0;
  }

  get periodColorName(): 'positive' | 'negative' | 'neutral' {
    return this.color === COLORS.positive ? 'positive' : this.color === COLORS.negative ? 'negative' : 'neutral';
  }

  get hasData(): boolean {
    return this.coordinates.length > 1 || (this.range === '1D' && this.coordinates.length === 1);
  }

  get selectionView(): SelectionView | null {
    const stats = selectionStats(this.coordinates, this.selected);
    if (!stats || !this.selected) return null;
    return this.viewFor(stats, this.selected);
  }

  get selectionHint(): string {
    return this.selected ? '' : 'Drag across the chart to measure a range.';
  }

  /** Label anchor so value labels never run off the plot edge. */
  labelAnchor(x: number): 'start' | 'middle' | 'end' {
    return x < this.plotLeft + 32 ? 'start' : x > this.plotRight - 32 ? 'end' : 'middle';
  }

  labelY(y: number): number {
    return y < this.plotTop + 20 ? y + 22 : y - 12;
  }

  select(range: StockRange): void {
    if (range !== this.range) this.rangeChange.emit(range);
  }

  onPointerDown(event: PointerEvent): void {
    if (!this.coordinates.length) return;
    this.selection.begin(event);
    this.onPointerMove(event);
  }

  onPointerMove(event: PointerEvent): void {
    if (!this.coordinates.length) return;
    if (this.selection.move(event)) return;
    this.hoverTime = this.timeAtClientX(event.clientX);
    this.changeDetector.markForCheck();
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

  resetSelection(): void {
    this.selection.clear();
  }

  clearHover(): void {
    if (this.selection.busy || this.hoverTime == null) return;
    this.hoverTime = null;
    this.changeDetector.markForCheck();
  }

  onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      if (this.selected) this.selection.clear();
      this.clearHover();
      return;
    }
    if ((event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') || !this.coordinates.length) return;
    event.preventDefault();
    const current = this.hoverTime == null ? this.coordinates.length - 1 : this.nearestIndex(this.hoverTime);
    const direction = event.key === 'ArrowLeft' ? -1 : 1;
    const next = event.shiftKey
      ? this.selection.extend(current, direction)
      : Math.max(0, Math.min(this.coordinates.length - 1, current + direction));
    this.hoverTime = this.coordinates[next].time;
    this.changeDetector.markForCheck();
  }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  private timeAtClientX(clientX: number): number {
    const svg = this.host.nativeElement.querySelector('.chart-svg') as SVGSVGElement | null;
    const x = clientX - (svg?.getBoundingClientRect().left ?? 0);
    const [start, end] = this.domain();
    const span = this.plotRight - this.plotLeft;
    const time = start + Math.max(0, Math.min(1, (x - this.plotLeft) / span)) * (end - start);
    return Math.min(time, this.coordinates[this.coordinates.length - 1].time);
  }

  private indexAtClientX(clientX: number): number | null {
    if (!this.coordinates.length) return null;
    return this.nearestIndex(this.timeAtClientX(clientX));
  }

  private viewFor(stats: SelectionStats, range: SelectionRange): SelectionView {
    const intraday = this.range === '1D' || this.range === '1W';
    const fmt = (time: number) => (intraday ? FORMATS.tipTime : FORMATS.tipDay).format(time) + (intraday ? ' ET' : '');
    const sign = stats.change > 0 ? '+' : stats.change < 0 ? '-' : '';
    const label = `${fmt(stats.startTime)} – ${fmt(stats.endTime)}`;
    const changeText = `${sign}${this.money(Math.abs(stats.change))} (${sign}${Math.abs(stats.percent).toFixed(2)}%)`;
    return {
      startTime: stats.startTime, endTime: stats.endTime, change: stats.change, percent: stats.percent, tone: stats.tone, label,
      start: this.coordinates[range.start], end: this.coordinates[range.end],
      color: COLORS[stats.tone], clipId: this.clipId,
      startText: this.money(stats.startValue), endText: this.money(stats.endValue), changeText,
    };
  }

  private nearestIndex(time: number): number {
    let low = 0;
    let high = this.coordinates.length - 1;
    while (low < high) {
      const middle = (low + high) >>> 1;
      if (this.coordinates[middle].time < time) low = middle + 1;
      else high = middle;
    }
    if (low > 0 && time - this.coordinates[low - 1].time <= this.coordinates[low].time - time) return low - 1;
    return low;
  }

  private merged(): StockHistoryPoint[] {
    const points = this.points;
    const live = this.livePoint;
    if (!live || !points.length) return points;
    const lastTime = new Date(points[points.length - 1].timestamp).getTime();
    const liveTime = new Date(live.timestamp).getTime();
    // Ticks outside the fixed 1D session (pre-market, after-hours) must not stretch the axis.
    if (this.range === '1D') {
      const open = new Date(this.sessionOpen).getTime();
      const close = new Date(this.sessionClose).getTime();
      if (Number.isFinite(open) && Number.isFinite(close) && (liveTime < open || liveTime > close)) return points;
    }
    return liveTime > lastTime ? [...points, live] : points;
  }

  private domain(): [number, number] {
    if (this.range === '1D') {
      const open = new Date(this.sessionOpen).getTime();
      const close = new Date(this.sessionClose).getTime();
      if (Number.isFinite(open) && close > open) return [open, close];
    }
    const first = this.coordinates[0]?.time ?? 0;
    const last = this.coordinates[this.coordinates.length - 1]?.time ?? first + 1;
    return [first, last > first ? last : first + 1];
  }

  private compute(): void {
    this.plotRight = this.width - PAD.right;
    this.series = this.merged();
    const values = this.series.map(point => point.value);
    const reference = this.range === '1D' ? this.previousClose : (values[0] ?? null);
    if (this.range === '1D' && reference != null) values.push(reference);
    if (!this.series.length) {
      this.coordinates = []; this.linePath = ''; this.areaPath = ''; this.yTicks = []; this.xTicks = []; this.referenceY = null;
      this.color = COLORS.neutral;
      return;
    }
    const min = Math.min(...values);
    const max = Math.max(...values);
    const pad = (max - min) * 0.1 || max * 0.002 || 0.01;
    const low = min - pad;
    const high = max + pad;
    const yFor = (value: number) => this.plotTop + ((high - value) / (high - low)) * (this.plotBottom - this.plotTop);

    const times = this.series.map(point => new Date(point.timestamp).getTime());
    // Domain depends on coordinates for non-intraday ranges, so seed it from the raw series first.
    this.coordinates = this.series.map((point, index) => ({ x: 0, y: yFor(point.value), time: times[index], value: point.value }));
    const [start, end] = this.domain();
    const span = this.plotRight - this.plotLeft;
    for (const point of this.coordinates) point.x = this.plotLeft + ((point.time - start) / (end - start)) * span;

    const segments = this.segments();
    const trace = (run: Plotted[]) => run.map((p, i) => `${i ? 'L' : 'M'}${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ');
    this.linePath = segments.map(trace).join(' ');
    this.areaPath = segments.map(run => {
      const head = run[0];
      const tail = run[run.length - 1];
      return `${trace(run)} L${tail.x.toFixed(1)} ${this.plotBottom} L${head.x.toFixed(1)} ${this.plotBottom} Z`;
    }).join(' ');
    const last = this.coordinates[this.coordinates.length - 1];
    this.referenceY = this.range === '1D' && reference != null ? yFor(reference) : null;

    const lastValue = last.value;
    const change = reference == null ? 0 : lastValue - reference;
    this.color = change > 0 ? COLORS.positive : change < 0 ? COLORS.negative : COLORS.neutral;

    this.yTicks = Array.from({ length: 5 }, (_, i) => {
      const value = high - (i / 4) * (high - low);
      return { y: yFor(value), label: value.toFixed(2) };
    });
    this.xTicks = this.buildXTicks(start, end, span);
  }

  /** Splits the 1D series where bars are missing so the axis stays fixed and the gap renders as a break. */
  private segments(): Plotted[][] {
    const runs: Plotted[][] = [];
    for (const [index, point] of this.coordinates.entries()) {
      const run = runs[runs.length - 1];
      // The first segment (open anchor to first bar) is always joined; later gaps break the line.
      const gap = this.range === '1D' && index > 1 && point.time - this.coordinates[index - 1].time > GAP_MS;
      if (!run || gap) runs.push([point]);
      else run.push(point);
    }
    return runs;
  }

  private buildXTicks(start: number, end: number, span: number): Tick[] {
    const xFor = (time: number) => this.plotLeft + ((time - start) / (end - start)) * span;
    if (this.range === '1D') {
      const ticks: Tick[] = [];
      const hour = 3_600_000;
      for (let time = Math.ceil(start / hour) * hour; time < end; time += hour) {
        if (time - start < hour / 2) continue;
        ticks.push({ x: xFor(time), label: FORMATS.hour.format(time) });
      }
      return this.thin(ticks);
    }
    const format = this.range === '1W' ? FORMATS.weekday
      : this.range === '1M' || this.range === '3M' ? FORMATS.day
        : this.range === '1Y' || this.range === '6M' ? FORMATS.month : FORMATS.year;
    const count = 5;
    return Array.from({ length: count }, (_, i) => {
      const time = start + ((i + 0.5) / count) * (end - start);
      return { x: xFor(time), label: format.format(time) };
    });
  }

  private thin(ticks: Tick[]): Tick[] {
    const minGap = 64;
    const kept: Tick[] = [];
    for (const tick of ticks) {
      if (!kept.length || tick.x - kept[kept.length - 1].x >= minGap) kept.push(tick);
    }
    return kept;
  }
}
