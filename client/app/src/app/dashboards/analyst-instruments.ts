import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { Subject, catchError, finalize, forkJoin, of, switchMap } from 'rxjs';
import {
  AnalystAnalyticsService,
  InstrumentClassResponse,
  InstrumentActivityResponse,
  InstrumentRankingResponse,
  RANGE_OPTIONS,
  RangeDays,
  RankedInstrument,
} from './analyst-analytics.service';
import { InstrumentActivityChart } from './instrument-activity-chart';
import { InstrumentRankingChart } from './instrument-ranking-chart';

const TOP_COUNT = 5;

@Component({
  selector: 'app-analyst-instruments',
  imports: [InstrumentActivityChart, InstrumentRankingChart, RouterLink],
  templateUrl: './analyst-instruments.html',
  styleUrl: './analyst-dashboard.css',
})
export class AnalystInstruments implements OnInit {
  private readonly analytics = inject(AnalystAnalyticsService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly requestedRange = new Subject<RangeDays>();

  readonly rangeOptions = RANGE_OPTIONS;
  readonly days = signal<RangeDays>(30);
  readonly loading = signal(false);
  readonly error = signal(false);
  readonly showFullRanking = signal(false);
  readonly ranking = signal<InstrumentRankingResponse | null>(null);
  readonly activity = signal<InstrumentActivityResponse | null>(null);
  readonly classes = signal<InstrumentClassResponse | null>(null);
  readonly selectedRange = computed(() => RANGE_OPTIONS.find(option => option.days === this.days())!);
  readonly topInstruments = computed(() => this.ranking()?.instruments.slice(0, TOP_COUNT) ?? []);
  // Classes reuse the instrument bar chart, which only needs rank, label, counts and share.
  readonly classBars = computed<RankedInstrument[]>(() =>
    (this.classes()?.classes ?? []).map(item => ({
      rank: item.rank,
      symbol: item.assetClass,
      executionCount: item.executionCount,
      buyCount: item.buyCount,
      sellCount: item.sellCount,
      sharePercent: item.sharePercent,
      previousExecutionCount: item.previousExecutionCount,
      previousRank: null,
    })));

  constructor() {
    this.requestedRange.pipe(
      switchMap(days => {
        this.loading.set(true);
        this.error.set(false);
        this.ranking.set(null);
        this.activity.set(null);
        this.classes.set(null);
        return forkJoin({
          // Class and segment panels degrade on their own; they must not hide the instrument ranking.
          classes: this.analytics.instrumentClasses(days).pipe(catchError(() => of(null))),
          ranking: this.analytics.instrumentRanking(days),
          activity: this.analytics.instrumentActivity(days),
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
      this.activity.set(result.activity);
      this.classes.set(result.classes);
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

  toggleFullRanking(): void {
    this.showFullRanking.update(open => !open);
  }

  retry(): void {
    this.requestedRange.next(this.days());
  }

  movement(instrument: RankedInstrument): { text: string; kind: 'up' | 'down' | 'new' | 'same' } {
    if (instrument.previousRank === null) return { text: 'New', kind: 'new' };
    const change = instrument.previousRank - instrument.rank;
    if (change > 0) return { text: `▲ ${change}`, kind: 'up' };
    if (change < 0) return { text: `▼ ${-change}`, kind: 'down' };
    return { text: '–', kind: 'same' };
  }
}
