import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { RealtimeService } from '../shared/realtime.service';
import { WatchlistService } from './watchlist.service';

describe('WatchlistService', () => {
  let service: WatchlistService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(WatchlistService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  it('loads the authenticated watchlist once and shares it with subsequent callers', () => {
    service.load().subscribe();
    http.expectOne('/yall/watchlist').flush(['GOOGL', 'NVDA']);

    service.load().subscribe(symbols => expect(symbols).toEqual(['GOOGL', 'NVDA']));
    expect(service.symbols()).toEqual(['GOOGL', 'NVDA']);
    http.expectNone('/yall/watchlist');
  });

  it('refetches the watchlist over REST after a realtime reconnect and keeps the last list if that fails', () => {
    service.load().subscribe();
    http.expectOne('/yall/watchlist').flush(['NVDA']);
    const realtime = TestBed.inject(RealtimeService);

    realtime.reconnected$.next();
    http.expectOne('/yall/watchlist').flush(['NVDA', 'AAPL']);
    expect(service.symbols()).toEqual(['NVDA', 'AAPL']);

    realtime.reconnected$.next();
    http.expectOne('/yall/watchlist').flush('down', { status: 503, statusText: 'Unavailable' });
    expect(service.symbols()).toEqual(['NVDA', 'AAPL']);
  });

  it('optimistically adds a symbol and adopts the server ordering on success', () => {
    service.load().subscribe();
    http.expectOne('/yall/watchlist').flush(['NVDA', 'AAPL']);
    service.setWatched('TSLA', true).subscribe();

    expect(service.symbols()).toEqual(['TSLA', 'NVDA', 'AAPL']);
    http.expectOne('/yall/watchlist').flush(['TSLA', 'NVDA', 'AAPL']);
    expect(service.symbols()).toEqual(['TSLA', 'NVDA', 'AAPL']);
    expect(service.pending()).toBe(false);
  });

  it('rolls back an optimistic removal after an API failure', () => {
    service.load().subscribe();
    http.expectOne('/yall/watchlist').flush(['NVDA', 'AAPL']);
    service.setWatched('NVDA', false).subscribe({ error: () => undefined });

    expect(service.symbols()).toEqual(['AAPL']);
    http.expectOne('/yall/watchlist/NVDA').flush({}, { status: 500, statusText: 'Server error' });
    expect(service.symbols()).toEqual(['NVDA', 'AAPL']);
    expect(service.error()).toContain('could not be updated');
  });

  it('does not repopulate user state when a request completes after logout', () => {
    service.load().subscribe();
    const request = http.expectOne('/yall/watchlist');
    service.clear();

    request.flush(['GOOGL']);

    expect(service.symbols()).toEqual([]);
    expect(service.loading()).toBe(false);
  });
});
