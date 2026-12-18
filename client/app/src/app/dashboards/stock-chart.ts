import { AfterViewInit, ChangeDetectionStrategy, ChangeDetectorRef, Component, ElementRef, EventEmitter, HostListener, Input, OnChanges, OnDestroy, Output, SimpleChanges, inject } from '@angular/core';
import { SessionWindow, buildSessionSeries, deriveYDomain, sessionAxisTicks, sessionFraction, yTicks } from './chart-math';

export type StockChartRange = '1D' | '1W' | '1M' | '3M' | '6M' | 'YTD' | '1Y' | '5Y' | '10Y' | 'ALL';

export interface StockChartPoint {
  timestamp: string;
  value: number;
}

type ChartSelection = { startPoint: StockChartPoint; endPoint: StockChartPoint };
type ChartCoordinate = { x: number; y: number };
type AxisTick = { timestamp: number; x: number; label: string; showLabel: boolean };
type AxisFormat = 'hour' | 'weekday' | 'date' | 'month' | 'year';
type TickStep = number | 'month' | 'year';

const RANGE_CONFIG: Record<StockChartRange, {
  durationDays?: number;
  durationMonths?: number;
  tickStep: TickStep;
  axisFormat: AxisFormat;
  yearTickInterval?: number;
}> = {
  '1D': { tickStep: 1, axisFormat: 'hour' },
  '1W': { durationDays: 7, tickStep: 1, axisFormat: 'weekday' },
  '1M': { durationMonths: 1, tickStep: 7, axisFormat: 'date' },
  '3M': { durationMonths: 3, tickStep: 14, axisFormat: 'date' },
  '6M': { durationDays: 182, tickStep: 'month', axisFormat: 'month' },
  YTD: { tickStep: 'month', axisFormat: 'month' },
  '1Y': { durationDays: 365, tickStep: 'month', axisFormat: 'month' },
  '5Y': { durationDays: 1825, tickStep: 'year', axisFormat: 'year', yearTickInterval: 1 },
  '10Y': { durationDays: 3650, tickStep: 'year', axisFormat: 'year', yearTickInterval: 2 },
  ALL: { tickStep: 'year', axisFormat: 'year' },
};

const CHART_COLORS = {
  positive: 'var(--color-positive)',
  negative: 'var(--color-negative)',
  neutral: 'var(--color-muted)',
  inspection: 'var(--color-inspection)',
} as const;

const RANGE_OPTIONS = Object.keys(RANGE_CONFIG) as StockChartRange[];
const VIEWBOX_WIDTH = 700;
const VIEWBOX_HEIGHT = 240;
const PLOT_TOP = 24;
const PLOT_BOTTOM = 200;

@Component({
  selector: 'app-stock-chart',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [],
  templateUrl: './stock-chart.html',
  styleUrl: './stock-chart.css',
})
export class StockChartComponent implements AfterViewInit, OnChanges, OnDestroy {
  private readonly elementRef = inject(ElementRef<HTMLElement>);
  private readonly changeDetector = inject(ChangeDetectorRef);

  @Input() historicalPoints: StockChartPoint[] = [];
  @Input() intradayPoints: StockChartPoint[] = [];
  @Input() weekPoints: StockChartPoint[] = [];
  @Input() weekSessions: SessionWindow[] = [];
  @Input() livePoint: StockChartPoint | null = null;
  @Input() selectedRange: StockChartRange = '1D';
  @Input() historyLoading = false;
  @Input() marketSessionOpen = '';
  @Input() marketSessionClose = '';
  @Input() marketSessionTradingDay = false;
  @Input() previousCloseValue: number | null = null;
  @Output() selectedRangeChange = new EventEmitter<StockChartRange>();

  readonly ranges = RANGE_OPTIONS;
  hoverTimestamp: string | null = null;
  rangeSelection: ChartSelection | null = null;
  plotWidth = 640;
  private resizeObserver?: ResizeObserver;
  private pointerActive = false;
  private pointerDragged = false;
  private pointerId: number | null = null;
  private pointerOriginX = 0;
  private rangeAnchorPoint: StockChartPoint | null = null;
  private pendingPointerX: number | null = null;
  private pointerFrame?: number;
  private readonly initialNow = Date.now();
  private inspectionXDomain: [number, number] | null = null;
  private inspectionYDomain: [number, number] | null = null;

  ngAfterViewInit(): void {
    const area = this.elementRef.nativeElement.querySelector('.chart-area-wrap') as HTMLElement | null;
    if (!area || typeof ResizeObserver === 'undefined') return;
    this.resizeObserver = new ResizeObserver(entries => {
      const width = entries[0]?.contentRect.width;
      if (width && Math.abs(width - this.plotWidth) > 1) {
        this.plotWidth = width;
        this.changeDetector.markForCheck();
      }
    });
    this.resizeObserver.observe(area);
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['selectedRange'] && !changes['selectedRange'].firstChange) this.clearInspection();
  }

  ngOnDestroy(): void {
    this.resizeObserver?.disconnect();
    if (this.pointerFrame != null) cancelAnimationFrame(this.pointerFrame);
  }

  selectRange(range: StockChartRange): void {
    if (range === this.selectedRange) return;
    this.clearInspection();
    this.selectedRange = range;
    this.selectedRangeChange.emit(range);
  }

  @HostListener('document:keydown', ['$event'])
  onDocumentKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape' && this.interactionMode !== 'idle') this.clearInspection();
  }

  @HostListener('document:pointerdown', ['$event'])
  onDocumentPointerdown(event: PointerEvent): void {
    const surface = this.elementRef.nativeElement.querySelector('.chart-interaction-surface');
    const target = event.target;
    if (!(target instanceof Node) || surface?.contains(target)) return;
    // Handles and the reset button live beside the SVG but belong to the selection.
    if (target instanceof Element && target.closest('.chart-selection-handle, .selection-reset')) return;
    this.clearInspection();
  }

  /** Press on a boundary handle: keep the opposite end fixed and drag this one. */
  onHandlePointerDown(event: PointerEvent, handle: 'start' | 'end'): void {
    const selection = this.rangeSelection;
    if (event.button !== 0 || !selection) return;
    const [earlier, later] = this.orderedSelection(selection);
    event.preventDefault();
    event.stopPropagation();
    this.rangeAnchorPoint = handle === 'start' ? later : earlier;
    this.pointerActive = true;
    this.pointerDragged = true;
    this.pointerId = event.pointerId;
    this.pointerOriginX = event.clientX;
    try { (event.currentTarget as Element).setPointerCapture(event.pointerId); } catch { /* Pointer may already be released. */ }
  }

  onHandleKeydown(event: KeyboardEvent, handle: 'start' | 'end'): void {
    const selection = this.rangeSelection;
    if (!selection) return;
    if (event.key === 'Escape') { event.preventDefault(); this.clearInspection(); return; }
    const delta = event.key === 'ArrowLeft' || event.key === 'ArrowDown' ? -1 : event.key === 'ArrowRight' || event.key === 'ArrowUp' ? 1 : 0;
    if (!delta && event.key !== 'Home' && event.key !== 'End') return;
    event.preventDefault();
    const points = this.chartPoints;
    const [earlier, later] = this.orderedSelection(selection);
    const moving = handle === 'start' ? earlier : later;
    const fixed = handle === 'start' ? later : earlier;
    const index = this.nearestPointIndex(points, this.timestamp(moving));
    const step = (event.shiftKey ? 10 : 1) * delta;
    const target = event.key === 'Home' ? 0 : event.key === 'End' ? points.length - 1 : index + step;
    const next = points[Math.max(0, Math.min(points.length - 1, target))];
    // A handle stays on its own side of the other boundary when moved by keyboard.
    if (!next || next.timestamp === fixed.timestamp || (handle === 'start' ? this.timestamp(next) > this.timestamp(fixed) : this.timestamp(next) < this.timestamp(fixed))) return;
    this.rangeSelection = { startPoint: fixed, endPoint: next };
    this.changeDetector.markForCheck();
  }

  resetSelection(): void {
    this.clearInspection();
  }

  private orderedSelection(selection: ChartSelection): [StockChartPoint, StockChartPoint] {
    return this.timestamp(selection.startPoint) <= this.timestamp(selection.endPoint)
      ? [selection.startPoint, selection.endPoint] : [selection.endPoint, selection.startPoint];
  }

  onChartPointerDown(event: PointerEvent): void {
    if (event.button !== 0 || !this.chartPoints.length) return;
    const point = this.pointAtClientX(event.clientX, true);
    if (!point) return;

    event.preventDefault();
    const svg = event.currentTarget as SVGSVGElement;
    this.pointerActive = true;
    this.pointerDragged = false;
    this.pointerId = event.pointerId;
    this.pointerOriginX = event.clientX;
    this.rangeAnchorPoint = point;
    this.rangeSelection = null;
    this.hoverTimestamp = null;
    this.inspectionXDomain = this.selectedRange === '1D' ? null : this.calculateXDomain();
    this.inspectionYDomain = this.deriveYDomain();
    this.hoverTimestamp = this.pointAtClientX(event.clientX, false)?.timestamp ?? null;
    try { svg.setPointerCapture(event.pointerId); } catch { /* The browser may have released the pointer already. */ }
    this.changeDetector.markForCheck();
  }

  onChartPointerMove(event: PointerEvent): void {
    this.pendingPointerX = event.clientX;
    if (this.pointerFrame != null) return;
    this.pointerFrame = requestAnimationFrame(() => {
      this.pointerFrame = undefined;
      if (this.pendingPointerX == null) return;
      this.updateChartPointer(this.pendingPointerX);
      this.pendingPointerX = null;
      this.changeDetector.markForCheck();
    });
  }

  onChartPointerUp(event: PointerEvent): void {
    if (!this.pointerActive || event.pointerId !== this.pointerId) return;
    if (this.pointerFrame != null) {
      cancelAnimationFrame(this.pointerFrame);
      this.pointerFrame = undefined;
    }
    this.updateChartPointer(event.clientX);
    const svg = event.currentTarget as Element;
    try {
      if (svg.hasPointerCapture(event.pointerId)) svg.releasePointerCapture(event.pointerId);
    } catch { /* The browser may have lost pointer capture on window blur. */ }
    this.pointerActive = false;
    this.pointerId = null;
    this.rangeAnchorPoint = null;
    if (!this.pointerDragged) {
      this.rangeSelection = null;
      const visiblePoint = this.pointAtClientX(event.clientX, false);
      this.hoverTimestamp = visiblePoint?.timestamp ?? null;
      if (!visiblePoint) {
        this.inspectionXDomain = null;
        this.inspectionYDomain = null;
      }
    }
    this.changeDetector.markForCheck();
  }

  onChartPointerCancel(event: PointerEvent): void {
    if (event.pointerId !== this.pointerId) return;
    this.pointerActive = false;
    this.pointerId = null;
    this.rangeAnchorPoint = null;
    if (!this.pointerDragged) {
      this.hoverTimestamp = null;
      this.inspectionXDomain = null;
      this.inspectionYDomain = null;
    }
    this.changeDetector.markForCheck();
  }

  onChartPointerLeave(): void {
    if (this.pointerActive || this.rangeSelection) return;
    this.hoverTimestamp = null;
    this.inspectionXDomain = null;
    this.inspectionYDomain = null;
    this.changeDetector.markForCheck();
  }

  private updateChartPointer(clientX: number): void {
    if (this.pointerActive && !this.pointerDragged && Math.abs(clientX - this.pointerOriginX) >= 4) {
      this.pointerDragged = true;
    }
    const point = this.pointAtClientX(clientX, this.pointerActive && this.pointerDragged);
    if (this.pointerDragged && this.rangeAnchorPoint && point) {
      this.rangeSelection = { startPoint: this.rangeAnchorPoint, endPoint: point };
      this.hoverTimestamp = null;
      return;
    }
    if (!this.rangeSelection) {
      if (point && !this.hoverTimestamp) {
        this.inspectionXDomain = this.selectedRange === '1D' ? null : this.calculateXDomain();
        this.inspectionYDomain = this.deriveYDomain();
      }
      this.hoverTimestamp = point?.timestamp ?? null;
      if (!point) {
        this.inspectionXDomain = null;
        this.inspectionYDomain = null;
      }
    }
  }

  private pointAtClientX(clientX: number, clampToAvailable: boolean): StockChartPoint | null {
    const svg = this.elementRef.nativeElement.querySelector('.chart-interaction-surface') as SVGSVGElement | null;
    if (!svg) return null;
    const bounds = svg.getBoundingClientRect();
    if (!bounds.width) return null;
    const relativeX = Math.max(0, Math.min(1, (clientX - bounds.left) / bounds.width));
    const [domainStart, domainEnd] = this.xDomain;
    const pointerTime = domainStart + relativeX * (domainEnd - domainStart);
    const points = this.chartPoints;
    if (!points.length) return null;
    if (this.selectedRange === '1W') {
      const fractions = points.map(point => sessionFraction(this.timestamp(point), this.weekSessions));
      let nearest = 0;
      fractions.forEach((fraction, index) => {
        if (Math.abs(fraction - relativeX) < Math.abs(fractions[nearest] - relativeX)) nearest = index;
      });
      return points[nearest];
    }
    const latestTime = this.timestamp(points[points.length - 1]);
    if (this.selectedRange === '1D' && !clampToAvailable && pointerTime > latestTime) return null;
    return points[this.nearestPointIndex(points, pointerTime)];
  }

  private nearestPointIndex(points: StockChartPoint[], time: number): number {
    let low = 0;
    let high = points.length;
    while (low < high) {
      const middle = (low + high) >>> 1;
      if (this.timestamp(points[middle]) < time) low = middle + 1;
      else high = middle;
    }
    if (low === 0) return 0;
    if (low === points.length) return points.length - 1;
    return time - this.timestamp(points[low - 1]) <= this.timestamp(points[low]) - time ? low - 1 : low;
  }

  private clearInspection(): void {
    const svg = this.elementRef.nativeElement.querySelector('.chart-interaction-surface') as SVGSVGElement | null;
    if (svg && this.pointerId != null) {
      try {
        if (svg.hasPointerCapture(this.pointerId)) svg.releasePointerCapture(this.pointerId);
      } catch { /* Capture may already have been released. */ }
    }
    if (this.pointerFrame != null) cancelAnimationFrame(this.pointerFrame);
    this.pointerFrame = undefined;
    this.pendingPointerX = null;
    this.rangeSelection = null;
    this.hoverTimestamp = null;
    this.pointerActive = false;
    this.pointerDragged = false;
    this.pointerId = null;
    this.rangeAnchorPoint = null;
    this.inspectionXDomain = null;
    this.inspectionYDomain = null;
    this.changeDetector.markForCheck();
  }

  get chartPoints(): StockChartPoint[] {
    const points = this.availablePoints;
    if (!this.rangeSelection) return points;
    const byTimestamp = new Map<number, StockChartPoint>();
    byTimestamp.set(this.timestamp(this.rangeSelection.startPoint), this.rangeSelection.startPoint);
    byTimestamp.set(this.timestamp(this.rangeSelection.endPoint), this.rangeSelection.endPoint);
    for (const point of points) {
      if (!byTimestamp.has(this.timestamp(point))) byTimestamp.set(this.timestamp(point), point);
    }
    return [...byTimestamp.values()].sort((left, right) => this.timestamp(left) - this.timestamp(right));
  }

  private get availablePoints(): StockChartPoint[] {
    if (this.selectedRange === '1W') {
      const series = buildSessionSeries(this.weekPoints, this.weekSessions, this.livePoint);
      return series.length > 1 ? series : [];
    }
    const now = this.chartNow;
    const open = this.selectedRange === '1D'
      ? this.timestampFrom(this.marketSessionOpen)
      : this.selectedRange === 'ALL' ? Number.NEGATIVE_INFINITY : this.rangeStart(now);
    const close = this.selectedRange === '1D' ? Math.min(this.timestampFrom(this.marketSessionClose), now) : now;
    const source = this.selectedRange === '1D' ? this.intradayPoints : this.historicalPoints;
    const byTimestamp = new Map<number, StockChartPoint>();
    for (const point of source) {
      const timestamp = this.timestamp(point);
      if (timestamp >= open && timestamp <= close) byTimestamp.set(timestamp, point);
    }
    if (this.livePoint) {
      const timestamp = this.timestamp(this.livePoint);
      if (timestamp >= open && timestamp <= close) byTimestamp.set(timestamp, this.livePoint);
    }
    return [...byTimestamp.values()].sort((left, right) => this.timestamp(left) - this.timestamp(right));
  }

  private timestamp(point: StockChartPoint): number {
    return new Date(point.timestamp).getTime();
  }

  private timestampFrom(value: string): number {
    const time = new Date(value).getTime();
    return Number.isFinite(time) ? time : 0;
  }

  private get chartNow(): number {
    if (this.livePoint) return this.timestamp(this.livePoint);
    if (this.historicalPoints.length) return this.timestamp(this.historicalPoints[this.historicalPoints.length - 1]);
    if (this.intradayPoints.length) return this.timestamp(this.intradayPoints[this.intradayPoints.length - 1]);
    return this.initialNow;
  }

  get interactionMode(): 'idle' | 'hover' | 'range' {
    if (this.rangeSelection) return 'range';
    if (this.hoverTimestamp) return 'hover';
    return 'idle';
  }

  private get selectedPoints(): [StockChartPoint, StockChartPoint] | null {
    return this.rangeSelection ? [this.rangeSelection.startPoint, this.rangeSelection.endPoint] : null;
  }

  get periodReference(): number | null {
    if (this.selectedRange === '1D') return this.previousCloseValue;
    return this.availablePoints[0]?.value ?? null;
  }

  get periodPerformance(): { change: number; percent: number; color: string } | null {
    const points = this.availablePoints;
    const reference = this.periodReference;
    if (!points.length || reference == null) return null;
    if (this.selectedRange !== '1D' && points.length < 2) return null;
    const change = points[points.length - 1].value - reference;
    const percent = reference === 0 ? 0 : (change / reference) * 100;
    return { change, percent, color: this.colorForChange(change) };
  }

  get rangePerformance(): { change: number; percent: number; color: string } | null {
    const points = this.selectedPoints;
    if (!points) return null;
    const [start, end] = this.timestamp(points[0]) <= this.timestamp(points[1])
      ? points : [points[1], points[0]];
    const change = end.value - start.value;
    const percent = start.value === 0 ? 0 : (change / start.value) * 100;
    return { change, percent, color: this.colorForChange(change) };
  }

  private colorForChange(change: number): string {
    return change > 0 ? CHART_COLORS.positive : change < 0 ? CHART_COLORS.negative : CHART_COLORS.neutral;
  }

  get chartTitle(): string {
    return this.selectedRange === '1D' ? 'Today’s account value' : 'Portfolio value';
  }

  get performanceLabel(): string {
    const performance = this.periodPerformance;
    if (!performance) return 'Not enough data for this period.';
    const change = this.signedMoney(performance.change);
    return `${change} (${this.signedPercent(performance.percent)})`;
  }

  get periodColor(): string {
    return this.periodPerformance?.color ?? CHART_COLORS.neutral;
  }

  get interactionColor(): string {
    return this.interactionMode === 'hover' ? CHART_COLORS.inspection : this.rangePerformance?.color ?? this.periodColor;
  }

  private get xDomain(): [number, number] {
    if (this.selectedRange !== '1D' && this.inspectionXDomain) return this.inspectionXDomain;
    return this.calculateXDomain();
  }

  private calculateXDomain(): [number, number] {
    if (this.selectedRange === '1D') {
      const open = this.timestampFrom(this.marketSessionOpen);
      const close = this.timestampFrom(this.marketSessionClose);
      return [open, close > open ? close : open + 6.5 * 60 * 60_000];
    }
    const now = this.chartNow;
    if (this.selectedRange === 'ALL') {
      const first = this.historicalPoints.length
        ? Math.min(...this.historicalPoints.map(point => this.timestamp(point))) : now;
      return [first, now];
    }
    const start = this.rangeStart(now);
    return [start, now];
  }

  private rangeStart(now: number): number {
    const date = new Date(now);
    if (this.selectedRange === 'YTD') return new Date(date.getFullYear(), 0, 1).getTime();
    const config = RANGE_CONFIG[this.selectedRange];
    if (config.durationMonths != null) {
      const dayOfMonth = date.getDate();
      date.setDate(1);
      date.setMonth(date.getMonth() - config.durationMonths);
      const lastDayOfTargetMonth = new Date(date.getFullYear(), date.getMonth() + 1, 0).getDate();
      date.setDate(Math.min(dayOfMonth, lastDayOfTargetMonth));
      return date.getTime();
    }
    return config.durationDays == null ? now : now - config.durationDays * 86400_000;
  }

  private get xCoordinateDomain(): [number, number] {
    return this.xDomain;
  }

  private xFor(timestamp: string): number {
    if (this.selectedRange === '1W') {
      return sessionFraction(new Date(timestamp).getTime(), this.weekSessions) * VIEWBOX_WIDTH;
    }
    const [start, end] = this.xCoordinateDomain;
    const time = new Date(timestamp).getTime();
    return end <= start ? VIEWBOX_WIDTH / 2 : Math.max(0, Math.min(VIEWBOX_WIDTH, ((time - start) / (end - start)) * VIEWBOX_WIDTH));
  }

  private deriveYDomain(): [number, number] {
    const values = this.chartPoints.map(point => point.value);
    return deriveYDomain(values, this.periodReference);
  }

  private get yDomain(): [number, number] {
    return this.inspectionYDomain ?? this.deriveYDomain();
  }

  get chartCoordinates(): ChartCoordinate[] {
    const points = this.chartPoints;
    const [minimum, maximum] = this.yDomain;
    const range = maximum - minimum || 1;
    return points.map(point => ({
      x: this.xFor(point.timestamp),
      y: PLOT_TOP + ((maximum - point.value) / range) * (PLOT_BOTTOM - PLOT_TOP),
    }));
  }

  get chartPath(): string {
    const points = this.chartCoordinates;
    if (!points.length) return '';
    return points.slice(1).reduce((path, point) => `${path} L${point.x.toFixed(2)} ${point.y.toFixed(2)}`,
      `M${points[0].x.toFixed(2)} ${points[0].y.toFixed(2)}`);
  }

  get chartArea(): string {
    const points = this.chartCoordinates;
    if (!points.length) return '';
    return `${this.chartPath} L${points[points.length - 1].x.toFixed(2)} ${PLOT_BOTTOM} L${points[0].x.toFixed(2)} ${PLOT_BOTTOM} Z`;
  }

  get horizontalTicks(): number[] {
    return Array.from({ length: 5 }, (_, index) => PLOT_TOP + (index / 4) * (PLOT_BOTTOM - PLOT_TOP));
  }

  get priceLabels(): number[] {
    return yTicks(this.yDomain);
  }

  get priceLabelPositions(): number[] {
    return this.horizontalTicks.map(y => y / VIEWBOX_HEIGHT * 100);
  }

  get referenceY(): number | null {
    const reference = this.periodReference;
    if (reference == null) return null;
    const [minimum, maximum] = this.yDomain;
    return PLOT_TOP + ((maximum - reference) / (maximum - minimum || 1)) * (PLOT_BOTTOM - PLOT_TOP);
  }

  get sessionGridlines(): number[] {
    return this.selectedRange === '1D' ? this.sessionTimes.map(time => this.xFor(new Date(time).toISOString())) : [];
  }

  private get sessionTimes(): number[] {
    if (!this.marketSessionOpen || !this.marketSessionClose || !this.marketSessionTradingDay) return [];
    const open = this.timestampFrom(this.marketSessionOpen);
    const close = this.timestampFrom(this.marketSessionClose);
    const hour = 60 * 60_000;
    const times = [open];
    for (let time = Math.floor(open / hour) * hour + hour; time < close; time += hour) times.push(time);
    if (times[times.length - 1] !== close) times.push(close);
    return times;
  }

  get xAxisTicks(): AxisTick[] {
    if (this.selectedRange === '1W') {
      return sessionAxisTicks(this.weekSessions).map(tick => ({
        timestamp: tick.timestamp, x: tick.fraction * VIEWBOX_WIDTH, label: tick.label, showLabel: true,
      }));
    }
    const [start, end] = this.xDomain;
    if (end <= start) return [];
    const candidates = this.selectedRange === '1D' ? this.sessionTimes : this.calendarTicks(start, end);
    if (!candidates.length) return [];
    const maxLabels = Math.max(2, Math.floor(this.plotWidth / 82));
    const stride = Math.max(1, Math.ceil((candidates.length - 1) / (maxLabels - 1)));
    const lastIndex = candidates.length - 1;
    return candidates.map((time, index) => ({
      timestamp: time,
      x: this.xFor(new Date(time).toISOString()),
      label: this.formatAxisTime(time),
      showLabel: (index === 0 || index === lastIndex || index % stride === 0)
        && !(this.selectedRange === '1D' && index === 1),
    }));
  }

  private calendarTicks(start: number, end: number): number[] {
    const dates: Date[] = [];
    const spanYears = (end - start) / (365.25 * 86400_000);
    if (this.selectedRange === 'ALL' && spanYears < 1) {
      const monthCursor = new Date(start);
      monthCursor.setDate(1);
      monthCursor.setHours(0, 0, 0, 0);
      monthCursor.setMonth(monthCursor.getMonth() + 1);
      dates.push(new Date(start));
      while (monthCursor.getTime() < end) {
        dates.push(new Date(monthCursor));
        monthCursor.setMonth(monthCursor.getMonth() + 1);
      }
      dates.push(new Date(end));
      return dates.map(date => date.getTime());
    }
    const first = new Date(start);
    first.setHours(0, 0, 0, 0);
    const last = new Date(end);
    const cursor = new Date(first);
    const step = this.tickStepDays();
    dates.push(new Date(start));

    if (step === 'year') {
      const years = this.yearTickInterval(spanYears);
      cursor.setMonth(0, 1);
      cursor.setHours(0, 0, 0, 0);
      cursor.setFullYear(Math.ceil(cursor.getFullYear() / years) * years);
      while (cursor.getTime() < end) {
        if (cursor.getTime() > start) dates.push(new Date(cursor));
        cursor.setFullYear(cursor.getFullYear() + years);
      }
    } else if (step === 'month') {
      cursor.setDate(1);
      cursor.setMonth(cursor.getMonth() + 1);
      while (cursor.getTime() < end) {
        dates.push(new Date(cursor));
        cursor.setMonth(cursor.getMonth() + 1);
      }
    } else {
      cursor.setDate(cursor.getDate() + step);
      while (cursor.getTime() < end) {
        dates.push(new Date(cursor));
        cursor.setDate(cursor.getDate() + step);
      }
    }
    if (dates[dates.length - 1].getTime() !== end) dates.push(last);
    return dates.map(date => date.getTime());
  }

  private tickStepDays(): number | 'month' | 'year' {
    return RANGE_CONFIG[this.selectedRange].tickStep;
  }

  private yearTickInterval(spanYears: number): number {
    const configuredInterval = RANGE_CONFIG[this.selectedRange].yearTickInterval;
    if (configuredInterval != null) return configuredInterval;
    const targetCount = Math.max(2, Math.floor(this.plotWidth / 82));
    const desired = Math.max(1, Math.ceil(spanYears / targetCount));
    const nice = [1, 2, 5, 10, 20, 50, 100];
    return nice.find(step => step >= desired) ?? Math.ceil(desired / 100) * 100;
  }

  private formatAxisTime(time: number): string {
    const date = new Date(time);
    if (this.selectedRange === '1D') {
      return new Intl.DateTimeFormat('en-US', {
        timeZone: 'America/New_York', hour: 'numeric', minute: '2-digit',
      }).format(date);
    }
    const axisFormat = this.selectedRange === 'ALL' && (this.xDomain[1] - this.xDomain[0]) < 365 * 86400_000
      ? 'month' : RANGE_CONFIG[this.selectedRange].axisFormat;
    const options: Intl.DateTimeFormatOptions = axisFormat === 'weekday'
      ? { weekday: 'short' }
      : axisFormat === 'date'
        ? { month: 'short', day: 'numeric' }
        : axisFormat === 'year'
          ? { year: 'numeric' }
          : { month: 'short' };
    return new Intl.DateTimeFormat(undefined, options).format(date);
  }

  get hoverPoint(): StockChartPoint | null {
    if (!this.hoverTimestamp) return null;
    const points = this.chartPoints;
    return points.length ? points[this.nearestPointIndex(points, new Date(this.hoverTimestamp).getTime())] : null;
  }

  private coordinateFor(timestamp: string): ChartCoordinate | null {
    const points = this.chartPoints;
    if (!points.length) return null;
    return this.chartCoordinates[this.nearestPointIndex(points, new Date(timestamp).getTime())] ?? null;
  }

  get hoverCoordinate(): ChartCoordinate | null {
    return this.hoverPoint ? this.coordinateFor(this.hoverPoint.timestamp) : null;
  }

  get rangeCoordinates(): [ChartCoordinate, ChartCoordinate] | null {
    if (!this.rangeSelection) return null;
    const start = this.coordinateFor(this.rangeSelection.startPoint.timestamp);
    const end = this.coordinateFor(this.rangeSelection.endPoint.timestamp);
    return start && end ? [start, end] : null;
  }

  get selectionClip(): { x: number; width: number } | null {
    const points = this.rangeCoordinates;
    if (!points) return null;
    return {
      x: Math.min(points[0].x, points[1].x),
      width: Math.max(1, Math.abs(points[1].x - points[0].x)),
    };
  }

  get selectedPointLabels(): { x: number; y: number; text: string }[] {
    if (this.interactionMode === 'hover' && this.hoverPoint && this.hoverCoordinate) {
      return [{ ...this.hoverCoordinate, text: this.money(this.hoverPoint.value) }];
    }
    const points = this.selectedPoints;
    const coordinates = this.rangeCoordinates;
    if (this.interactionMode !== 'range' || !points || !coordinates) return [];
    return points.map((point, index) => ({ ...coordinates[index], text: this.money(point.value) }));
  }

  get interactionTimeLabel(): string {
    if (this.interactionMode === 'hover' && this.hoverPoint) return this.formatLocalTimestamp(this.hoverPoint.timestamp);
    const points = this.selectedPoints;
    if (!points) return '';
    const earlier = this.timestamp(points[0]) <= this.timestamp(points[1]) ? points[0] : points[1];
    const later = earlier === points[0] ? points[1] : points[0];
    return `${this.formatLocalTimestamp(earlier.timestamp)} – ${this.formatLocalTimestamp(later.timestamp)}`;
  }

  get rangeChangeLabel(): string {
    const performance = this.rangePerformance;
    return performance ? this.signedMoney(performance.change) : '';
  }

  get rangePercentLabel(): string {
    const performance = this.rangePerformance;
    return performance ? this.signedPercent(performance.percent) : '';
  }

  private formatLocalTimestamp(timestamp: string): string {
    return new Intl.DateTimeFormat(undefined, {
      month: 'short', day: 'numeric', year: 'numeric', hour: 'numeric', minute: '2-digit',
    }).format(new Date(timestamp));
  }

  private money(value: number): string {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency: 'USD' }).format(value);
  }

  formatPrice(value: number): string {
    return this.money(value);
  }

  private signedMoney(value: number): string {
    const sign = value > 0 ? '+' : value < 0 ? '−' : '';
    return `${sign}${this.money(Math.abs(value))}`;
  }

  private signedPercent(value: number): string {
    const sign = value > 0 ? '+' : value < 0 ? '−' : '';
    return `${sign}${Math.abs(value).toFixed(2)}%`;
  }

  get colorForChart(): string {
    return this.interactionMode === 'range' ? this.rangePerformance?.color ?? CHART_COLORS.neutral : this.periodColor;
  }

  get emptyMessage(): string {
    if (this.historyLoading) return 'Loading account history…';
    return this.selectedRange === '1D' && !this.marketSessionTradingDay
      ? 'The exchange is closed today.'
      : 'No historical data available for this period.';
  }

  get chartTop(): number { return PLOT_TOP; }
  get chartBottom(): number { return PLOT_BOTTOM; }
  get chartViewWidth(): number { return VIEWBOX_WIDTH; }
  get priceLabelTopPositions(): number[] { return this.horizontalTicks.map(y => y / VIEWBOX_HEIGHT * 100); }
  get idleEndpoint(): ChartCoordinate | null {
    const points = this.chartCoordinates;
    return this.interactionMode === 'idle' && points.length ? points[points.length - 1] : null;
  }

  get inspectionColor(): string { return CHART_COLORS.inspection; }
  get inspectionPriceY(): number { return PLOT_TOP - 6; }
  inspectionLabelAnchor(x: number): 'start' | 'middle' | 'end' {
    return x < 72 ? 'start' : x > VIEWBOX_WIDTH - 72 ? 'end' : 'middle';
  }
}
