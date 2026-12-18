import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { describe, expect, it } from 'vitest';
import { AnalystActivity } from './analyst-activity';

const entry = (id: number, username: string, side: 'BUY' | 'SELL') =>
  ({ id, username, side, symbol: 'AAPL', quantity: 1, status: 'EXECUTED', orderType: 'MARKET', limitPrice: null, unitPrice: 10, totalValue: 10, placedWhileClosed: false, rejectionReason: null, happenedAt: '2026-12-08T10:00:00' });

describe('AnalystActivity', () => {
  it('lists who traded what and appends the next page', () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    const fixture = TestBed.createComponent(AnalystActivity);
    const http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();

    http.expectOne('/yall/analytics/activity-log?limit=25').flush({ entries: [entry(5, 'alice', 'BUY'), entry(4, 'bob', 'SELL')], nextBeforeId: 4 });
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    expect(root.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(root.textContent).toContain('Sell');

    fixture.componentInstance.load();
    http.expectOne('/yall/analytics/activity-log?limit=25&beforeId=4').flush({ entries: [entry(3, 'alice', 'SELL')], nextBeforeId: null });
    fixture.detectChanges();
    expect(root.querySelectorAll('tbody tr')).toHaveLength(3);
    expect(root.textContent).toContain('That is every order');

    (root.querySelector('tbody tr') as HTMLElement).click();
    fixture.detectChanges();
    expect(root.querySelector('[role="dialog"]')?.textContent).toContain('Order #5');

    fixture.componentInstance.entries.set([{ ...entry(9, 'carol', 'BUY'), status: 'PENDING', unitPrice: null, totalValue: null, placedWhileClosed: true } as never]);
    fixture.detectChanges();
    expect(root.textContent).toContain('Pending');
    expect(root.textContent).toContain('waiting for open');
  });
});
