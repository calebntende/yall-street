import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { describe, expect, it } from 'vitest';
import { AnalystClients } from './analyst-clients';

const RESPONSE = {
  from: '2026-11-08',
  toExclusive: '2026-12-08',
  totalAccounts: 3,
  activeTraders: 2,
  totalOrders: 11,
  averageOrdersPerTrader: 5.5,
  accountSize: {
    proposedBands: true,
    bands: [{ label: 'Under $10K', count: 1, sharePercent: 100 }],
    unavailable: 2,
  },
  engagement: [{ label: 'Active (last 30 days)', count: 3, sharePercent: 100 }],
  tradingActivity: [{ label: 'No orders', count: 1, sharePercent: 33.3 }],
  daily: [{ date: '2026-12-07', orders: 8, activeTraders: 2 }],
};

describe('AnalystClients', () => {
  function setup() {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    const fixture = TestBed.createComponent(AnalystClients);
    const http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
    return { fixture, http };
  }

  it('shows the client overview and flags proposed bands and missing value snapshots', () => {
    const { fixture, http } = setup();
    http.expectOne('/yall/analytics/client-segments?days=30').flush(RESPONSE);
    fixture.detectChanges();

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Clients and accounts');
    expect(text).toContain('66.7% placed an order');
    expect(text).toContain('2 accounts have no value snapshot');
    expect(text).toContain('proposed thresholds');
    expect(fixture.componentInstance.trend()?.series.map(series => series.symbol)).toEqual(['Orders', 'Active traders']);
  });

  it('reloads when a different time frame is picked and shows an error with retry', () => {
    const { fixture, http } = setup();
    http.expectOne('/yall/analytics/client-segments?days=30').flush(RESPONSE);
    fixture.componentInstance.selectRange(7);
    http.expectOne('/yall/analytics/client-segments?days=7').flush('fail', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).querySelector('[role="alert"]')?.textContent).toContain('could not be loaded');
  });
});
