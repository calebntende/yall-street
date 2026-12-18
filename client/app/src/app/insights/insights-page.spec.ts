import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject, of, throwError } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RealtimeService } from '../shared/realtime.service';
import { InsightView, Overview } from './insights.models';
import { InsightsPage } from './insights-page';
import { InsightsService } from './insights.service';

const insight = (id: number, over: Partial<InsightView> = {}): InsightView => ({
  id, ruleKey: 'CONCENTRATION_HOLDING', category: 'CONCENTRATION', severity: 'WARNING', source: 'RULE_BASED', title: `Insight ${id}`,
  message: 'Message', recommendation: null, metric: 0.4, threshold: 0.3, evidence: { symbol: 'AAPL' }, status: 'ACTIVE', read: false,
  createdAt: '2026-12-07T10:00:00Z', updatedAt: '2026-12-07T10:00:00Z', expiresAt: null, ...over,
});

const overview = (): Overview => ({
  computedAt: '2026-12-07T10:00:00Z',
  analytics: {
    computedAt: '2026-12-07T10:00:00Z', empty: false, totalValue: 10000, cash: 2000, investedValue: 8000, cashWeight: 0.2,
    holdings: [{ symbol: 'AAPL', sector: 'Technology', quantity: 10, value: 8000, weight: 0.8, dailyChangePercent: 1.5, returnSinceCostPercent: null, periodReturnPercent: null }],
    sectors: [{ sector: 'Technology', value: 8000, weight: 0.8 }],
    maxHoldingWeight: 0.8, maxSectorWeight: 0.8, hhi: 0.64, volatility: 0.18, maxDrawdown: null, sharpeRatio: null, averageCorrelation: null,
    portfolioReturn: 0.05, benchmarkReturn: 0.03, benchmarkSymbol: 'SPY', recentReturn: null, performanceBasis: 'Time-weighted', correlation: null, performance: null,
    scores: { healthScore: 72, diversificationScore: null, riskScore: 55, riskClass: 'MODERATE', healthFactors: [], diversificationFactors: [], riskFactors: [], formula: 'health = weighted mean' },
    unavailable: { diversificationScore: 'Needs at least two holdings.', maxDrawdown: 'Not enough history.', sharpeRatio: 'Not enough history.' },
    quality: { holdingsWithHistory: 1, holdingCount: 1, observations: 30, notes: [] },
  },
  neural: { riskModelAvailable: false, anomalyModelAvailable: false, risk: null, anomaly: null, riskInputs: {}, anomalyInputs: {}, missingInputs: [], ruleRiskClass: 'MODERATE', agreesWithRules: null, note: 'Model unavailable', disclosure: null },
  rules: {}, insightCounts: { active: 2, unread: 1, critical: 0, warning: 2, info: 0 },
});

describe('InsightsPage', () => {
  let fixture: ComponentFixture<InsightsPage>;
  let service: { overview: ReturnType<typeof vi.fn>; feed: ReturnType<typeof vi.fn>; markRead: ReturnType<typeof vi.fn>; dismiss: ReturnType<typeof vi.fn>; model: ReturnType<typeof vi.fn>; scenarios: ReturnType<typeof vi.fn> };
  let insights$: Subject<unknown>;

  const el = () => fixture.nativeElement as HTMLElement;
  const card = (title: string) => [...el().querySelectorAll('app-insight-metric')].find(c => c.querySelector('h3')?.textContent?.trim() === title) as HTMLElement;
  const flush = async () => { fixture.detectChanges(); await fixture.whenStable(); fixture.detectChanges(); };

  beforeEach(async () => {
    insights$ = new Subject();
    service = {
      overview: vi.fn(() => of(overview())),
      feed: vi.fn(() => of([insight(1), insight(2, { read: true, source: 'NEURAL_NETWORK', severity: 'CRITICAL' })])),
      markRead: vi.fn((id: number) => of(insight(id, { read: true }))),
      dismiss: vi.fn((id: number) => of(insight(id, { status: 'DISMISSED' }))),
      model: vi.fn(() => of(null)),
      scenarios: vi.fn(() => of([])),
    };
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        { provide: InsightsService, useValue: service },
        { provide: RealtimeService, useValue: { state: signal('live'), connect: vi.fn(), insightsUpdated$: insights$, reconnected$: new Subject<void>() } },
      ],
    });
    fixture = TestBed.createComponent(InsightsPage);
    await flush();
  });
  afterEach(() => vi.useRealTimers());

  it('renders metric cards with values and shows Unavailable with the backend reason for null metrics', () => {
    expect(card('Health score').textContent).toContain('72.0 / 100');
    expect(card('Total value').textContent).toContain('$10,000.00');
    expect(card('Volatility (annualised)').textContent).toContain('18.0%');
    expect(card('Risk (rule-based)').textContent).toContain('Moderate');
    const diversification = card('Diversification score');
    expect(diversification.textContent).toContain('Unavailable');
    expect(diversification.textContent).toContain('Needs at least two holdings.');
    expect(card('Max drawdown').textContent).toContain('Not enough history.');
    expect(card('SPY return').textContent).toContain('3.0%');
  });

  it('labels feed items by severity and source', () => {
    const text = el().querySelector('app-insight-feed')!.textContent!;
    expect(text).toContain('Rule-based');
    expect(text).toContain('Neural network');
    expect(text).toContain('Critical');
  });

  it('refetches the feed with the chosen filters', async () => {
    const category = el().querySelector('select') as HTMLSelectElement;
    category.value = 'CASH';
    category.dispatchEvent(new Event('change'));
    await flush();
    expect(service.feed).toHaveBeenLastCalledWith({ category: 'CASH', severity: '', status: 'ACTIVE' });

    const status = el().querySelectorAll('app-insight-feed select')[2] as HTMLSelectElement;
    status.value = 'ALL';
    status.dispatchEvent(new Event('change'));
    await flush();
    expect(service.feed).toHaveBeenLastCalledWith({ category: 'CASH', severity: '', status: 'ALL' });
  });

  it('marks an insight read and dismisses another through the service', async () => {
    const buttons = [...el().querySelectorAll('.item .link')] as HTMLButtonElement[];
    buttons.find(b => b.textContent!.trim() === 'Mark read')!.click();
    expect(service.markRead).toHaveBeenCalledWith(1);
    await flush();
    buttons.find(b => b.textContent!.trim() === 'Dismiss')!.click();
    expect(service.dismiss).toHaveBeenCalledWith(1);
    await flush();
    // Dismissed items leave the ACTIVE view.
    expect(el().querySelectorAll('.item').length).toBe(1);
  });

  it('refetches overview and feed when the server announces INSIGHTS_UPDATED', () => {
    const overviewCalls = service.overview.mock.calls.length;
    const feedCalls = service.feed.mock.calls.length;
    insights$.next({ type: 'INSIGHTS_UPDATED', computedAt: '2026-12-07T10:05:00Z', newCount: 1, trigger: 'TRADE' });
    fixture.detectChanges();
    expect(service.overview.mock.calls.length).toBe(overviewCalls + 1);
    expect(service.feed.mock.calls.length).toBe(feedCalls + 1);
    expect(el().querySelector('.updated')!.textContent).toContain('Updated');
  });

  it('shows an error with retry when the overview fails', async () => {
    service.overview.mockReturnValue(throwError(() => ({ status: 500 })));
    const failing = TestBed.createComponent(InsightsPage);
    failing.detectChanges();
    await failing.whenStable();
    failing.detectChanges();
    expect(failing.nativeElement.querySelector('[role="alert"]').textContent).toContain('could not be loaded');
  });
});
