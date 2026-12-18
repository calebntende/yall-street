import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TopBar } from './top-bar';
import { SymbolSearch } from './symbol-search';
import { MarketDataStatusService } from './market-data-status';
import { RealtimeService } from './realtime.service';

const RESULTS = [
  { symbol: 'TSLA', name: 'Tesla Inc.', type: 'Equity', exchange: 'NASDAQ' },
  { symbol: 'TSLL', name: 'Direxion Daily TSLA Bull 2X Shares', type: 'ETF', exchange: 'NASDAQ' },
];
const STATUS = { configured: true, marketOpen: true, budgetUsed: 12, budgetCap: 1000, budgetReached: false, authFailed: false, pausedUntil: null };

describe('TopBar search (integration)', () => {
  let http: HttpTestingController;
  let fixture: ReturnType<typeof TestBed.createComponent<TopBar>>;
  const root = () => fixture.nativeElement as HTMLElement;
  const input = () => root().querySelector('#symbol-search') as HTMLInputElement;
  const options = () => Array.from(root().querySelectorAll('[role=option]')) as HTMLElement[];

  const type = (value: string) => {
    input().value = value;
    input().dispatchEvent(new Event('input'));
    fixture.detectChanges();
  };
  const key = (name: string) => { input().dispatchEvent(new KeyboardEvent('keydown', { key: name })); fixture.detectChanges(); };
  const settle = () => { vi.advanceTimersByTime(SymbolSearch.DEBOUNCE_MS + 1); fixture.detectChanges(); };
  const respond = (q: string, body: object = RESULTS) => {
    http.expectOne(req => req.url === '/yall/search' && req.params.get('q') === q).flush(body);
    fixture.detectChanges();
  };

  beforeEach(() => {
    vi.useFakeTimers();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(TopBar);
    fixture.detectChanges();
    http.expectOne('/yall/market-data/status').flush(STATUS);
  });

  afterEach(() => {
    fixture.destroy();
    sessionStorage.clear();
    vi.useRealTimers();
  });

  it.each([
    ['admin', 'ADMIN', false],
    ['analyst', 'ANALYST', true],
    ['priya', 'ADMIN', true],
  ])('shows the stale-data indicator for %s with role %s: %s', (username, role, visible) => {
    fixture.destroy();
    sessionStorage.setItem('user', JSON.stringify({ username, email: `${username}@example.test`, role, lastLoginAt: null }));
    fixture = TestBed.createComponent(TopBar);
    fixture.detectChanges();
    http.expectOne('/yall/market-data/status').flush(STATUS);
    const realtime = TestBed.inject(RealtimeService);
    realtime.stale.set(true);
    realtime.lastUpdateAt.set(Date.parse('2026-12-16T14:00:00Z'));
    fixture.detectChanges();

    expect(root().querySelector('.conn-stale') !== null).toBe(visible);
    expect(root().querySelector('.conn-stale time') !== null).toBe(visible);
  });

  it('debounces typing into a single request after one character', () => {
    type('t');
    expect(root().querySelector('.search-state')?.textContent).toContain('Searching');
    type('ts');
    type('tsl');
    http.expectNone(req => req.url === '/yall/search');
    settle();
    respond('tsl');
    expect(options().map(o => o.querySelector('.sym')?.textContent?.trim())).toEqual(['TSLA', 'TSLL']);
  });

  it('shows type, exchange and bolds the matching characters', () => {
    type('ts');
    settle();
    respond('ts');
    expect(options()[0].querySelector('.meta')?.textContent).toContain('Equity');
    expect(options()[0].querySelector('.meta')?.textContent).toContain('NASDAQ');
    expect(options()[0].querySelector('.hit')?.textContent).toBe('TS');
  });

  it('shows nothing for an empty query', () => {
    type('');
    settle();
    expect(root().querySelector('.search-results')).toBeNull();
  });

  it('shows an empty state and a lookup option for an unknown ticker', () => {
    type('zzzz');
    settle();
    respond('zzzz', []);
    expect(root().querySelector('.search-state')?.textContent).toContain('No results found');
    expect(root().textContent).toContain('Look up ZZZZ');
  });

  it('shows an error state with a retry', () => {
    type('a');
    settle();
    http.expectOne(req => req.url === '/yall/search').flush('boom', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(root().querySelector('.search-state')?.textContent).toContain('Symbol search is unavailable');
    (root().querySelector('.search-state button') as HTMLButtonElement).click();
    respond('a');
    expect(options().length).toBe(2);
  });

  it('moves the highlight with the arrow keys, wraps, and closes on Escape', () => {
    type('ts');
    settle();
    respond('ts');
    key('ArrowDown');
    expect(input().getAttribute('aria-activedescendant')).toBe('search-option-0');
    key('ArrowDown');
    key('ArrowDown');
    expect(input().getAttribute('aria-activedescendant')).toBe('search-option-0');
    key('ArrowUp');
    expect(input().getAttribute('aria-activedescendant')).toBe('search-option-1');
    key('Escape');
    expect(root().querySelector('.search-results')).toBeNull();
  });

  it('navigates to the highlighted result on Enter', () => {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    type('ts');
    settle();
    respond('ts');
    key('ArrowDown');
    key('ArrowDown');
    root().querySelector('form')!.dispatchEvent(new Event('submit'));
    expect(navigate).toHaveBeenCalledWith(['/stocks', 'TSLL']);
  });

  it('navigates to the stock page when a result is clicked', () => {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    type('tesla');
    settle();
    respond('tesla');
    options()[0].click();
    expect(navigate).toHaveBeenCalledWith(['/stocks', 'TSLA']);
  });

  it('clears the query with the clear button', () => {
    type('ts');
    (root().querySelector('.search-clear') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(input().value).toBe('');
    expect(root().querySelector('.search-clear')).toBeNull();
  });

  it('closes on an outside click', () => {
    type('ts');
    settle();
    respond('ts');
    document.body.click();
    fixture.detectChanges();
    expect(root().querySelector('.search-results')).toBeNull();
  });

  it('shows the budget banner when the daily budget is reached', () => {
    http.expectNone('/yall/market-data/status');
    TestBed.inject(MarketDataStatusService).refresh();
    http.expectOne('/yall/market-data/status').flush({ ...STATUS, budgetUsed: 1000, budgetReached: true });
    fixture.detectChanges();
    expect(root().querySelector('.data-banner')?.textContent).toContain('Daily data budget reached');
  });
});
