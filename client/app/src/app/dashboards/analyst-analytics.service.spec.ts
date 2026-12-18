import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AnalystAnalyticsService } from './analyst-analytics.service';

describe('AnalystAnalyticsService', () => {
  let service: AnalystAnalyticsService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(AnalystAnalyticsService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('requests instrument activity and the full ranking for the selected range', () => {
    const response = { from: '2026-09-05', toExclusive: '2026-12-04', series: [] };
    service.instrumentActivity(180).subscribe(data => expect(data).toEqual(response));

    const request = http.expectOne('/yall/analytics/instrument-activity?days=180');
    expect(request.request.method).toBe('GET');
    request.flush(response);

    service.instrumentRanking(1825).subscribe();
    http.expectOne('/yall/analytics/instrument-ranking?days=1825').flush({ instruments: [] });
  });

  it('requests instrument classes and client segments for the selected range', () => {
    service.instrumentClasses(7).subscribe();
    http.expectOne('/yall/analytics/instrument-classes?days=7').flush({ classes: [] });

    service.clientSegments(365).subscribe();
    http.expectOne('/yall/analytics/client-segments?days=365').flush({ daily: [] });
  });
});
