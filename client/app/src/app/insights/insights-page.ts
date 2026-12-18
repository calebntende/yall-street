import { DatePipe } from '@angular/common';
import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { RealtimeService } from '../shared/realtime.service';
import { InsightFeed, FeedFilters } from './insight-feed';
import { InsightMetric } from './insight-metric';
import { InsightView, ModelInfo, Overview } from './insights.models';
import { InsightsService, insightsErrorMessage } from './insights.service';
import { NeuralPanel } from './neural-panel';
import { CorrelationHeatmap, HoldingsBars, PerformanceChart, SectorDonut } from './portfolio-charts';
import { WhatIfSimulator } from './what-if';
import { money, pct, riskLabel } from './format';

const UPDATED_FLASH_MS = 4_000;

const HINTS = {
  health: 'Overall portfolio health from 0 to 100, blending diversification, risk and cash balance. Higher is healthier.',
  diversification: 'How spread out your money is across holdings and sectors, 0 to 100. Higher means less concentration.',
  risk: 'Rule-based risk class and score (0-100). Higher scores mean more risk. It is separate from the neural network classification.',
  total: 'Cash plus the current market value of all holdings.',
  volatility: 'Annualised standard deviation of daily portfolio returns. Higher means larger swings.',
  drawdown: 'Largest peak-to-trough fall in portfolio value over the measured history.',
  sharpe: 'Return per unit of volatility above the risk-free rate. Higher is better; it is noisy on short histories.',
  portfolio: 'Portfolio return over the measured period, adjusted for deposits and withdrawals where possible.',
  benchmark: 'Return of the benchmark index over the same period, for comparison.',
};

@Component({
  selector: 'app-insights-page',
  imports: [DatePipe, RouterLink, InsightMetric, InsightFeed, SectorDonut, HoldingsBars, PerformanceChart, CorrelationHeatmap, NeuralPanel, WhatIfSimulator],
  templateUrl: './insights-page.html',
  styleUrl: './insights-page.css',
})
export class InsightsPage implements OnInit, OnDestroy {
  private readonly service = inject(InsightsService);
  protected readonly realtime = inject(RealtimeService);

  protected readonly hints = HINTS;
  protected readonly overview = signal<Overview | null>(null);
  protected readonly model = signal<ModelInfo | null>(null);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly feed = signal<InsightView[]>([]);
  protected readonly feedLoading = signal(true);
  protected readonly feedError = signal<string | null>(null);
  protected readonly filters = signal<FeedFilters>({ category: '', severity: '', status: 'ACTIVE' });
  protected readonly justUpdated = signal(false);

  protected readonly analytics = computed(() => this.overview()?.analytics ?? null);
  protected readonly scores = computed(() => this.analytics()?.scores ?? null);
  protected readonly counts = computed(() => this.overview()?.insightCounts ?? null);
  protected readonly symbols = computed(() => this.analytics()?.holdings.map(h => h.symbol) ?? []);
  protected readonly sectorNames = computed(() => this.analytics()?.sectors.map(s => s.sector) ?? []);
  protected readonly connection = computed(() => {
    switch (this.realtime.state()) {
      case 'live': return { text: 'Live', css: 'live' };
      case 'offline': return { text: 'Offline', css: 'offline' };
      case 'reconnecting': return { text: 'Reconnecting…', css: 'wait' };
      default: return { text: 'Connecting…', css: 'wait' };
    }
  });

  protected readonly money = money;
  protected readonly pct = pct;
  protected readonly riskLabel = riskLabel;

  private readonly subs = new Subscription();
  private flashTimer?: ReturnType<typeof setTimeout>;
  private feedSeq = 0;

  ngOnInit(): void {
    this.realtime.connect();
    this.subs.add(this.realtime.insightsUpdated$.subscribe(() => { this.refresh(); this.flash(); }));
    this.subs.add(this.realtime.reconnected$.subscribe(() => this.refresh()));
    this.loadOverview();
    this.loadFeed();
    this.service.model().subscribe({ next: m => this.model.set(m), error: () => this.model.set(null) });
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
    clearTimeout(this.flashTimer);
  }

  protected reason(key: string): string | undefined {
    return this.analytics()?.unavailable?.[key];
  }

  protected retry(): void {
    this.loading.set(true);
    this.error.set(null);
    this.loadOverview();
  }

  protected setFilters(filters: FeedFilters): void {
    this.filters.set(filters);
    this.loadFeed();
  }

  protected loadFeedAgain(): void {
    this.loadFeed();
  }

  protected markRead(item: InsightView): void {
    this.service.markRead(item.id).subscribe({
      next: updated => { this.replace(updated); this.loadOverview(); },
      error: e => this.feedError.set(insightsErrorMessage(e, 'Could not mark this insight as read.')),
    });
  }

  protected dismiss(item: InsightView): void {
    this.service.dismiss(item.id).subscribe({
      next: updated => { this.replace(updated); this.loadOverview(); },
      error: e => this.feedError.set(insightsErrorMessage(e, 'Could not dismiss this insight.')),
    });
  }

  private refresh(): void {
    this.loadOverview();
    this.loadFeed(false);
  }

  private flash(): void {
    this.justUpdated.set(true);
    clearTimeout(this.flashTimer);
    this.flashTimer = setTimeout(() => this.justUpdated.set(false), UPDATED_FLASH_MS);
  }

  /** Keeps the item in view unless the active status filter no longer matches it. */
  private replace(updated: InsightView): void {
    const status = this.filters().status;
    const keep = status === 'ALL' || updated.status === status;
    this.feed.update(list => keep ? list.map(i => i.id === updated.id ? updated : i) : list.filter(i => i.id !== updated.id));
  }

  private loadOverview(): void {
    this.service.overview().subscribe({
      next: overview => { this.overview.set(overview); this.loading.set(false); this.error.set(null); },
      error: e => { this.loading.set(false); if (!this.overview()) this.error.set(insightsErrorMessage(e, 'Portfolio insights could not be loaded.')); },
    });
  }

  private loadFeed(showSpinner = true): void {
    const seq = ++this.feedSeq;
    if (showSpinner) this.feedLoading.set(true);
    this.feedError.set(null);
    this.service.feed(this.filters()).subscribe({
      next: items => { if (seq === this.feedSeq) { this.feed.set(items); this.feedLoading.set(false); } },
      error: e => { if (seq === this.feedSeq) { this.feedLoading.set(false); this.feedError.set(insightsErrorMessage(e, 'Insights could not be loaded.')); } },
    });
  }
}
