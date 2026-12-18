import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { Subject, catchError, finalize, of, switchMap } from 'rxjs';
import {
  AnalystAnalyticsService,
  ClientSegmentsResponse,
  RANGE_OPTIONS,
  RangeDays,
  clientTrend,
} from './analyst-analytics.service';
import { InstrumentActivityChart } from './instrument-activity-chart';
import { SegmentBars } from './segment-bars';

@Component({
  selector: 'app-analyst-clients',
  imports: [InstrumentActivityChart, SegmentBars, RouterLink],
  templateUrl: './analyst-clients.html',
  styleUrls: ['./analyst-dashboard.css', './analyst-clients.css'],
})
export class AnalystClients implements OnInit {
  private readonly analytics = inject(AnalystAnalyticsService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly requestedRange = new Subject<RangeDays>();

  readonly rangeOptions = RANGE_OPTIONS;
  readonly days = signal<RangeDays>(30);
  readonly loading = signal(false);
  readonly error = signal(false);
  readonly segments = signal<ClientSegmentsResponse | null>(null);
  readonly selectedRange = computed(() => RANGE_OPTIONS.find(option => option.days === this.days())!);
  readonly activeShare = computed(() => {
    const data = this.segments();
    return data?.totalAccounts ? Math.round((data.activeTraders * 1000) / data.totalAccounts) / 10 : 0;
  });
  readonly trend = computed(() => clientTrend(this.segments()));

  constructor() {
    this.requestedRange.pipe(
      switchMap(days => {
        this.loading.set(true);
        this.error.set(false);
        this.segments.set(null);
        return this.analytics.clientSegments(days).pipe(
          catchError(() => {
            this.error.set(true);
            return of(null);
          }),
          finalize(() => this.loading.set(false)),
        );
      }),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(result => {
      if (result) this.segments.set(result);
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
