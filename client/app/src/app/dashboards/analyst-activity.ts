import { CurrencyPipe, DatePipe, DecimalPipe, NgClass } from '@angular/common';
import { Component, OnInit, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AnalystOrderDialog } from './analyst-order-dialog';
import { AnalystAnalyticsService, ActivityLogEntry, activityBadge, activityNote } from './analyst-analytics.service';

const PAGE_SIZE = 25;

@Component({
  selector: 'app-analyst-activity',
  imports: [AnalystOrderDialog, RouterLink, DatePipe, DecimalPipe, CurrencyPipe, NgClass],
  templateUrl: './analyst-activity.html',
  styleUrl: './analyst-dashboard.css',
})
export class AnalystActivity implements OnInit {
  private readonly analytics = inject(AnalystAnalyticsService);

  readonly selected = signal<ActivityLogEntry | null>(null);
  readonly badge = activityBadge;
  readonly note = activityNote;
  readonly entries = signal<ActivityLogEntry[]>([]);
  readonly nextBeforeId = signal<number | null>(null);
  readonly loading = signal(false);
  readonly error = signal(false);

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    if (this.loading()) return;
    this.loading.set(true);
    this.error.set(false);
    this.analytics.activityLog(PAGE_SIZE, this.nextBeforeId() ?? undefined).subscribe({
      next: page => {
        this.entries.update(current => [...current, ...page.entries]);
        this.nextBeforeId.set(page.nextBeforeId);
        this.loading.set(false);
      },
      error: () => {
        this.error.set(true);
        this.loading.set(false);
      },
    });
  }
}
