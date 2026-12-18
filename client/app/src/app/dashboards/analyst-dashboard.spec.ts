import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { describe, expect, it } from 'vitest';
import { AnalystDashboard } from './analyst-dashboard';

const instrument = (rank: number, symbol: string, executionCount: number, previousExecutionCount: number) => ({
  rank, symbol, executionCount, buyCount: executionCount, sellCount: 0, sharePercent: 50, previousExecutionCount, previousRank: null,
});

describe('AnalystDashboard overview', () => {
  it('summarises orders against the previous period and keeps panels independent', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    const fixture = TestBed.createComponent(AnalystDashboard);
    const http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();

    http.expectOne('/yall/analytics/instrument-ranking?days=30').flush({
      from: '2026-11-08', toExclusive: '2026-12-08', previousFrom: '2026-10-09', totalExecutions: 8,
      instruments: [instrument(1, 'AAPL', 5, 2), instrument(2, 'MSFT', 3, 1)],
    });
    http.expectOne('/yall/analytics/instrument-classes?days=30').flush('fail', { status: 500, statusText: 'Server Error' });
    http.expectOne('/yall/analytics/client-segments?days=30').flush('fail', { status: 500, statusText: 'Server Error' });
    http.expectOne('/yall/analytics/activity-log?limit=5').flush({
      entries: [{ id: 9, username: 'bob', side: 'SELL', symbol: 'XOM', quantity: 2, status: 'EXECUTED', orderType: 'MARKET', limitPrice: null, unitPrice: 100, totalValue: 200, placedWhileClosed: false, rejectionReason: null, happenedAt: '2026-12-08T10:00:00' }],
      nextBeforeId: null,
    });
    fixture.detectChanges();

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(fixture.componentInstance.orderChange()).toEqual({ text: '▲ 5', kind: 'up' });
    expect(text).toContain('Instruments traded');
    expect(text).toContain('SELL 2 XOM');
    expect(text).toContain('Client segments could not be loaded');
  });
});
