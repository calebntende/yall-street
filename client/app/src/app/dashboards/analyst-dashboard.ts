import { CurrencyPipe, DatePipe, DecimalPipe, NgClass } from '@angular/common';
import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { Subject, catchError, finalize, forkJoin, of, switchMap } from 'rxjs';
import {
  AnalystAnalyticsService,
  ActivityLogEntry,
  activityBadge,
  activityNote,
  ClientSegmentsResponse,
  InstrumentClassResponse,
  InstrumentRankingResponse,
  RANGE_OPTIONS,
  RangeDays,
  clientTrend,
} from './analyst-analytics.service';
import { InstrumentActivityChart } from './instrument-activity-chart';
import { AnalystOrderDialog } from './analyst-order-dialog';
import { SegmentBars } from './segment-bars';

const RECENT_COUNT = 5;

@Component({
  selector: 'app-analyst-dashboard',
  imports: [AnalystOrderDialog, InstrumentActivityChart, SegmentBars, RouterLink, DatePipe, DecimalPipe, CurrencyPipe, NgClass],
  templateUrl: './analyst-dashboard.html',
  styleUrl: './analyst-dashboard.css',
})
export class AnalystDashboard implements OnInit {
  private readonly analytics = inject(AnalystAnalyticsService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly requestedRange = new Subject<RangeDays>();

  readonly rangeOptions = RANGE_OPTIONS;
  readonly days = signal<RangeDays>(30);
  readonly loading = signal(false);
  readonly error = signal(false);
  readonly ranking = signal<InstrumentRankingResponse | null>(null);
  readonly classes = signal<InstrumentClassResponse | null>(null);
  readonly segments = signal<ClientSegmentsResponse | null>(null);
  readonly selectedRange = computed(() => RANGE_OPTIONS.find(option => option.days === this.days())!);
  readonly topClass = computed(() => this.classes()?.classes[0] ?? null);
  readonly trend = computed(() => clientTrend(this.segments()));
  readonly previousOrders = computed(() =>
    this.ranking()?.instruments.reduce((sum, item) => sum + item.previousExecutionCount, 0) ?? 0);
  readonly orderChange = computed(() => {
    const ranking = this.ranking();
    if (!ranking) return null;
    const change = ranking.totalExecutions - this.previousOrders();
    if (change === 0) return { text: 'No change', kind: 'same' };
    return { text: `${change > 0 ? '▲' : '▼'} ${Math.abs(change)}`, kind: change > 0 ? 'up' : 'down' };
  });
  readonly buySell = computed(() => {
    const items = this.ranking()?.instruments ?? [];
    const buy = items.reduce((sum, item) => sum + item.buyCount, 0);
    const sell = items.reduce((sum, item) => sum + item.sellCount, 0);
    const total = buy + sell;
    if (!total) return null;
    const buyPercent = Math.round((buy / total) * 100);
    return { buy, sell, buyPercent, sellPercent: 100 - buyPercent };
  });
  readonly movers = computed(() => {
    const changes = (this.ranking()?.instruments ?? [])
      .map(item => ({ symbol: item.symbol, orders: item.executionCount, before: item.previousExecutionCount, change: item.executionCount - item.previousExecutionCount }));
    return {
      rising: changes.filter(item => item.change > 0).sort((a, b) => b.change - a.change).slice(0, 3),
      falling: changes.filter(item => item.change < 0).sort((a, b) => a.change - b.change).slice(0, 3),
    };
  });
  readonly selected = signal<ActivityLogEntry | null>(null);
  readonly badge = activityBadge;
  readonly note = activityNote;
  readonly recent = signal<ActivityLogEntry[] | null>(null);
  readonly recentFailed = signal(false);

  constructor() {
    this.requestedRange.pipe(
      switchMap(days => {
        this.loading.set(true);
        this.error.set(false);
        this.ranking.set(null);
        this.classes.set(null);
        this.segments.set(null);
        this.recent.set(null);
        this.recentFailed.set(false);
        return forkJoin({
          ranking: this.analytics.instrumentRanking(days),
          // Class and client panels degrade on their own; they must not hide the instrument ranking.
          classes: this.analytics.instrumentClasses(days).pipe(catchError(() => of(null))),
          segments: this.analytics.clientSegments(days).pipe(catchError(() => of(null))),
          log: this.analytics.activityLog(RECENT_COUNT).pipe(catchError(() => of(null))),
        }).pipe(
          catchError(() => {
            this.error.set(true);
            return of(null);
          }),
          finalize(() => this.loading.set(false)),
        );
      }),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(result => {
      if (!result) return;
      this.ranking.set(result.ranking);
      this.classes.set(result.classes);
      this.segments.set(result.segments);
      this.recent.set(result.log?.entries ?? null);
      this.recentFailed.set(!result.log);
    });
  }

  ngOnInit(): void {
    this.requestedRange.next(this.days());
  }

  selectRange(days: RangeDays): void {
    if (this.days() === days) return;
    this.days.set(days);
    this.requestedRange.next(days);
  }

  retry(): void {
    this.requestedRange.next(this.days());
  }
}
