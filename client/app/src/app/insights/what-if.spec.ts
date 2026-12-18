import { Component } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SimResponse, SimState } from './insights.models';
import { InsightsService } from './insights.service';
import { DEBOUNCE_MS, WhatIfSimulator } from './what-if';

@Component({ imports: [WhatIfSimulator], template: `<app-what-if [cash]="1000" [symbols]="['AAPL']" [sectors]="['Technology']" />` })
class Host {}

const state = (total: number, over: Partial<SimState> = {}): SimState => ({
  totalValue: total, investedValue: total - 1000, cash: 1000, unrealizedPnl: 0, unrealizedPnlPercent: null,
  diversificationScore: 60, healthScore: null, riskScore: 40, ruleRiskClass: 'MODERATE', neuralRiskClass: null,
  maxHoldingWeight: 0.5, maxSectorWeight: 0.5, hhi: 0.3, volatility: null, averageCorrelation: null,
  holdings: [], sectors: [{ sector: 'Technology', value: total, weight: 0.5 }], ...over,
});

const response = (): SimResponse => ({
  scenario: null, before: state(10000), after: state(9000, { sectors: [{ sector: 'Technology', value: 5000, weight: 0.4 }] }),
  changes: { totalValue: -1000 }, assumptions: ['Prices move instantly.'], warnings: ['Largest holding exceeds 40%.'], unavailable: { volatility: 'Not enough history.' },
});

describe('WhatIfSimulator', () => {
  let fixture: ComponentFixture<Host>;
  let simulate: ReturnType<typeof vi.fn>;
  const el = () => fixture.nativeElement as HTMLElement;
  const market = () => el().querySelector('#sim-market') as HTMLInputElement;
  const type = (value: string) => { market().value = value; market().dispatchEvent(new Event('input')); fixture.detectChanges(); };
  const wait = (ms: number) => { vi.advanceTimersByTime(ms); fixture.detectChanges(); };

  beforeEach(() => {
    vi.useFakeTimers();
    simulate = vi.fn(() => of(response()));
    TestBed.configureTestingModule({ providers: [{ provide: InsightsService, useValue: { simulate, scenarios: () => of([{ id: 'crash', name: 'Market crash', description: 'Drops everything.' }]) } }] });
    fixture = TestBed.createComponent(Host);
    fixture.detectChanges();
  });
  afterEach(() => vi.useRealTimers());

  it('lists scenarios and debounces typing into a single latest-value request', () => {
    expect(el().querySelector('#sim-scenario')!.textContent).toContain('Market crash');
    type('-10');
    wait(DEBOUNCE_MS - 1);
    expect(simulate).not.toHaveBeenCalled();
    type('-20');
    wait(DEBOUNCE_MS - 1);
    expect(simulate).not.toHaveBeenCalled();
    wait(1);
    expect(simulate).toHaveBeenCalledTimes(1);
    expect(simulate).toHaveBeenCalledWith({ marketShockPercent: -20 });
  });

  it('cancels the in-flight request when a newer one starts (latest wins)', () => {
    const first = new Subject<SimResponse>();
    simulate.mockReturnValueOnce(first).mockReturnValueOnce(of(response()));
    type('-10');
    wait(DEBOUNCE_MS);
    expect(first.observed).toBe(true);
    type('-15');
    wait(DEBOUNCE_MS);
    expect(first.observed).toBe(false);
    expect(simulate).toHaveBeenCalledTimes(2);
  });

  it('blocks out-of-range input client-side', () => {
    type('600');
    wait(DEBOUNCE_MS * 2);
    expect(simulate).not.toHaveBeenCalled();
    expect(el().textContent).toContain('Must be between -90% and 500%.');
    type('-90');
    wait(DEBOUNCE_MS);
    expect(simulate).toHaveBeenCalledWith({ marketShockPercent: -90 });
  });

  it('blocks purchases that exceed cash', () => {
    (el().querySelectorAll('fieldset > button')[2] as HTMLButtonElement).click();
    fixture.detectChanges();
    const [symbol, amount] = [...el().querySelectorAll('fieldset')[2].querySelectorAll('input')] as HTMLInputElement[];
    symbol.value = 'aapl'; symbol.dispatchEvent(new Event('input'));
    amount.value = '1500'; amount.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    wait(DEBOUNCE_MS);
    expect(simulate).not.toHaveBeenCalled();
    expect(el().textContent).toContain('more than your $1,000.00 cash');
    amount.value = '500'; amount.dispatchEvent(new Event('input'));
    wait(DEBOUNCE_MS);
    expect(simulate).toHaveBeenCalledWith({ additions: [{ symbol: 'AAPL', amount: 500 }] });
  });

  it('renders before/after values, changes, sector comparison, warnings and assumptions', () => {
    type('-10');
    wait(DEBOUNCE_MS);
    const text = el().textContent!;
    expect(text).toContain('$10,000.00');
    expect(text).toContain('$9,000.00');
    expect(text).toContain('▼ −$1,000.00');
    expect(text).toContain('40.0%');
    expect(text).toContain('▼ −10.0 pts');
    expect(text).toContain('Largest holding exceeds 40%.');
    expect(text).toContain('Prices move instantly.');
    expect(text).toContain('Not enough history.');
    expect(text).toContain('Nothing here is saved');
  });

  it('shows friendly messages for 429 and 400 responses', () => {
    simulate.mockReturnValueOnce(throwError(() => ({ status: 429 }))).mockReturnValueOnce(throwError(() => ({ status: 400, error: { message: 'Insufficient cash for purchase' } })));
    type('-10');
    wait(DEBOUNCE_MS);
    expect(el().querySelector('.errbox')!.textContent).toContain('Too many simulations');
    type('-11');
    wait(DEBOUNCE_MS);
    expect(el().querySelector('.errbox')!.textContent).toContain('Insufficient cash for purchase');
  });

  it('resets inputs and results', () => {
    type('-10');
    wait(DEBOUNCE_MS);
    expect(el().querySelector('.cmp')).not.toBeNull();
    (el().querySelector('.reset') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(market().value).toBe('');
    expect(el().querySelector('.cmp')).toBeNull();
    wait(DEBOUNCE_MS * 2);
    expect(simulate).toHaveBeenCalledTimes(1);
  });
});
