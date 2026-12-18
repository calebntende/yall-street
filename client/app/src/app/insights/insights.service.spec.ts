import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { InsightsService, insightsErrorMessage } from './insights.service';

describe('InsightsService', () => {
  let service: InsightsService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(InsightsService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('requests the overview', () => {
    service.overview().subscribe();
    const req = http.expectOne('/yall/insights/overview');
    expect(req.request.method).toBe('GET');
    req.flush({});
  });

  it('sends only the selected feed filters and defaults status to ACTIVE', () => {
    service.feed().subscribe();
    let req = http.expectOne(r => r.url === '/yall/insights/feed');
    expect(req.request.params.keys().sort()).toEqual(['status']);
    expect(req.request.params.get('status')).toBe('ACTIVE');
    req.flush([]);

    service.feed({ category: 'CASH', severity: 'WARNING', status: 'ALL' }).subscribe();
    req = http.expectOne(r => r.url === '/yall/insights/feed');
    expect(req.request.params.get('category')).toBe('CASH');
    expect(req.request.params.get('severity')).toBe('WARNING');
    expect(req.request.params.get('status')).toBe('ALL');
    req.flush([]);
  });

  it('posts read, dismiss and simulate requests to the right endpoints', () => {
    service.markRead(5).subscribe();
    expect(http.expectOne('/yall/insights/5/read').request.method).toBe('POST');
    service.dismiss(6).subscribe();
    expect(http.expectOne('/yall/insights/6/dismiss').request.method).toBe('POST');
    service.simulate({ marketShockPercent: -10 }).subscribe();
    const req = http.expectOne('/yall/insights/simulate');
    expect(req.request.body).toEqual({ marketShockPercent: -10 });
    http.match(() => true).forEach(r => r.flush({}));
  });

  it('reads neural, model and scenarios', () => {
    service.neural().subscribe();
    service.model().subscribe();
    service.scenarios().subscribe();
    http.expectOne('/yall/insights/neural').flush({});
    http.expectOne('/yall/insights/model').flush({});
    http.expectOne('/yall/insights/simulate/scenarios').flush([]);
  });

  it('maps errors to friendly messages', () => {
    expect(insightsErrorMessage({ status: 400, error: { message: 'Insufficient cash' } })).toBe('Insufficient cash');
    expect(insightsErrorMessage({ status: 400, error: null })).toBe('The request was not valid.');
    expect(insightsErrorMessage({ status: 429 })).toContain('Too many simulations');
    expect(insightsErrorMessage({ status: 500 }, 'Nope')).toBe('Nope');
  });
});
