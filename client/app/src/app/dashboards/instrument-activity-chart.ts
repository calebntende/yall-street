import { Component, Input, OnChanges } from '@angular/core';
import { InstrumentActivityResponse } from './analyst-analytics.service';
import { INSTRUMENT_COLORS } from './instrument-colors';

interface ChartLine {
  symbol: string;
  totalExecutions: number;
  color: string;
  path: string;
  areaPath: string;
  values: number[];
  points: { x: number; y: number }[];
}

interface ChartTick {
  position: number;
  label: string;
}

interface TooltipRow {
  symbol: string;
  color: string;
  count: number;
}

const WIDTH = 760;
const HEIGHT = 290;
const PLOT = { left: 44, right: 740, top: 18, bottom: 244 };
const DAY_MS = 86_400_000;
const TARGET_X_LABELS = 6;

@Component({
  selector: 'app-instrument-activity-chart',
  templateUrl: './instrument-activity-chart.html',
  styleUrl: './instrument-activity-chart.css',
})
export class InstrumentActivityChart implements OnChanges {
  @Input() response: InstrumentActivityResponse | null = null;
  @Input() days = 30;
  @Input() subject = 'top instruments';

  readonly width = WIDTH;
  readonly height = HEIGHT;
  readonly plot = PLOT;
  lines: ChartLine[] = [];
  bucketLabels: string[] = [];
  yTicks: ChartTick[] = [];
  xTicks: ChartTick[] = [];
  hoverIndex: number | null = null;
  hasData = false;
  bucketUnit = 'day';
  ariaLabel = 'Completed orders over time by instrument';
  private columnWidth = 0;

  ngOnChanges(): void {
    this.hoverIndex = null;
    this.buildChart();
  }

  hover(index: number | null): void {
    this.hoverIndex = index;
  }

  get hoverX(): number | null {
    return this.hoverIndex === null ? null : this.lines[0]?.points[this.hoverIndex].x ?? null;
  }

  get columns(): { x: number; width: number }[] {
    return this.bucketLabels.map((_, index) => {
      const x = this.lines[0].points[index].x;
      return { x: Math.max(PLOT.left, x - this.columnWidth / 2), width: this.columnWidth };
    });
  }

  get tooltipRows(): TooltipRow[] {
    if (this.hoverIndex === null) return [];
    const index = this.hoverIndex;
    return this.lines
      .map(line => ({ symbol: line.symbol, color: line.color, count: line.values[index] }))
      .sort((a, b) => b.count - a.count || a.symbol.localeCompare(b.symbol));
  }

  get tooltipLabel(): string {
    return this.hoverIndex === null ? '' : this.bucketLabels[this.hoverIndex];
  }

  get tooltipLeft(): number {
    return this.hoverX === null ? 0 : (this.hoverX / WIDTH) * 100;
  }

  get tooltipFlipped(): boolean {
    return this.tooltipLeft > 62;
  }

  private reset(): void {
    this.hasData = false;
    this.lines = [];
    this.bucketLabels = [];
    this.yTicks = [];
    this.xTicks = [];
  }

  private buildChart(): void {
    const response = this.response;
    if (!response?.series.length) return this.reset();

    const dates = this.datesBetween(response.from, response.toExclusive);
    const bucketSize = this.days <= 30 ? 1 : this.days <= 180 ? 7 : 30;
    const bucketCount = Math.ceil(dates.length / bucketSize);
    if (bucketCount < 2) return this.reset();

    this.bucketUnit = bucketSize === 1 ? 'day' : bucketSize === 7 ? 'week' : 'month';
    this.bucketLabels = Array.from({ length: bucketCount }, (_, index) =>
      this.formatDate(dates[index * bucketSize]));

    const counts = response.series.map(series => {
      const byDate = new Map(series.points.map(point => [point.date, point.executionCount]));
      const totals = new Array<number>(bucketCount).fill(0);
      dates.forEach((date, index) => {
        totals[Math.floor(index / bucketSize)] += byDate.get(date) ?? 0;
      });
      return totals;
    });

    const { max: yMax, ticks } = this.niceScale(Math.max(1, ...counts.flat()));
    const plotWidth = PLOT.right - PLOT.left;
    const plotHeight = PLOT.bottom - PLOT.top;
    const xAt = (index: number) => PLOT.left + (index / (bucketCount - 1)) * plotWidth;
    const yAt = (value: number) => PLOT.bottom - (value / yMax) * plotHeight;
    this.columnWidth = plotWidth / (bucketCount - 1);

    this.lines = response.series.map((series, seriesIndex) => {
      const values = counts[seriesIndex];
      const points = values.map((value, index) => ({ x: xAt(index), y: yAt(value) }));
      const path = this.smoothPath(points);
      return {
        symbol: series.symbol,
        totalExecutions: series.totalExecutions,
        color: INSTRUMENT_COLORS[seriesIndex % INSTRUMENT_COLORS.length],
        values,
        points,
        path,
        areaPath: `${path} L${points[points.length - 1].x.toFixed(1)} ${PLOT.bottom} L${points[0].x.toFixed(1)} ${PLOT.bottom} Z`,
      };
    });

    this.yTicks = ticks.map(value => ({ position: yAt(value), label: String(value) }));
    this.xTicks = this.xTickIndices(bucketCount).map(index => ({
      position: xAt(index),
      label: this.bucketLabels[index],
    }));
    this.ariaLabel = `Completed orders per ${this.bucketUnit}, ${response.from} to ${dates[dates.length - 1]}, ${this.subject}`;
    this.hasData = true;
  }

  /** Whole-number axis with a round step, e.g. 0, 5, 10, 15 instead of 0, 8, 15. */
  private niceScale(maximum: number): { max: number; ticks: number[] } {
    const rawStep = maximum / 4;
    const magnitude = 10 ** Math.floor(Math.log10(Math.max(rawStep, 1)));
    const step = Math.max(1, [1, 2, 5, 10].map(factor => factor * magnitude).find(value => value >= rawStep)!);
    const top = Math.ceil(maximum / step) * step;
    return { max: top, ticks: Array.from({ length: top / step + 1 }, (_, index) => index * step) };
  }

  /** Evenly spaced labels, always including the first and last bucket without crowding. */
  private xTickIndices(bucketCount: number): number[] {
    const step = Math.max(1, Math.ceil((bucketCount - 1) / (TARGET_X_LABELS - 1)));
    const indices: number[] = [];
    for (let index = 0; index < bucketCount; index += step) indices.push(index);
    const last = bucketCount - 1;
    if (indices[indices.length - 1] !== last) {
      if (last - indices[indices.length - 1] < step / 2) indices.pop();
      indices.push(last);
    }
    return indices;
  }

  /** Monotone cubic curve: smooth, but never dips below zero or overshoots a peak. */
  private smoothPath(points: { x: number; y: number }[]): string {
    const count = points.length;
    const slopes: number[] = [];
    for (let i = 0; i < count - 1; i++) {
      slopes.push((points[i + 1].y - points[i].y) / (points[i + 1].x - points[i].x));
    }
    const tangents = points.map((_, i) => {
      if (i === 0) return slopes[0];
      if (i === count - 1) return slopes[count - 2];
      return slopes[i - 1] * slopes[i] <= 0 ? 0 : (slopes[i - 1] + slopes[i]) / 2;
    });
    for (let i = 0; i < count - 1; i++) {
      if (slopes[i] === 0) {
        tangents[i] = 0;
        tangents[i + 1] = 0;
        continue;
      }
      const a = tangents[i] / slopes[i];
      const b = tangents[i + 1] / slopes[i];
      const length = Math.hypot(a, b);
      if (length > 3) {
        tangents[i] = (3 * a * slopes[i]) / length;
        tangents[i + 1] = (3 * b * slopes[i]) / length;
      }
    }

    let path = `M${points[0].x.toFixed(1)} ${points[0].y.toFixed(1)}`;
    for (let i = 0; i < count - 1; i++) {
      const dx = (points[i + 1].x - points[i].x) / 3;
      path += ` C${(points[i].x + dx).toFixed(1)} ${(points[i].y + tangents[i] * dx).toFixed(1)}`
        + ` ${(points[i + 1].x - dx).toFixed(1)} ${(points[i + 1].y - tangents[i + 1] * dx).toFixed(1)}`
        + ` ${points[i + 1].x.toFixed(1)} ${points[i + 1].y.toFixed(1)}`;
    }
    return path;
  }

  private datesBetween(from: string, toExclusive: string): string[] {
    const start = Date.parse(`${from}T00:00:00Z`);
    const end = Date.parse(`${toExclusive}T00:00:00Z`);
    if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) return [];

    const dates: string[] = [];
    for (let timestamp = start; timestamp < end; timestamp += DAY_MS) {
      dates.push(new Date(timestamp).toISOString().slice(0, 10));
    }
    return dates;
  }

  private formatDate(date: string): string {
    return new Intl.DateTimeFormat(undefined, {
      month: 'short',
      ...(this.days >= 180 ? {} : { day: 'numeric' }),
      ...(this.days >= 180 ? { year: '2-digit' } : {}),
      timeZone: 'UTC',
    }).format(new Date(`${date}T12:00:00Z`));
  }
}
