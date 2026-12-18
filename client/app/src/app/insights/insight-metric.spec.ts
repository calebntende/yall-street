import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { InsightMetric } from './insight-metric';

@Component({ imports: [InsightMetric], template: `<app-insight-metric label="Volatility" kind="percent" [value]="value()" reason="No history." hint="Swings." />` })
class Host {
  value = signal<number | null>(0.1);
}

describe('InsightMetric rolling number', () => {
  let fixture: ComponentFixture<Host>;
  let reduced: boolean;
  const el = () => fixture.nativeElement as HTMLElement;
  const change = (value: number | null) => { vi.advanceTimersByTime(1_000); fixture.componentInstance.value.set(value); fixture.detectChanges(); };

  beforeEach(() => {
    reduced = false;
    vi.useFakeTimers();
    vi.stubGlobal('matchMedia', (query: string) => ({ matches: reduced && query.includes('reduce'), media: query }));
    fixture = TestBed.createComponent(Host);
    fixture.detectChanges();
  });
  afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

  it('animates digit changes normally', () => {
    expect(el().querySelector('.visually-hidden')!.textContent).toBe('10.0%');
    change(0.25);
    expect(el().querySelector('.visually-hidden')!.textContent).toBe('25.0%');
    expect(el().querySelectorAll('.digit.rolling').length).toBeGreaterThan(0);
  });

  it('does not animate when the user prefers reduced motion', () => {
    reduced = true;
    change(0.25);
    expect(el().querySelector('.visually-hidden')!.textContent).toBe('25.0%');
    expect(el().querySelectorAll('.digit.rolling').length).toBe(0);
  });

  it('renders Unavailable with the reason for a null value', () => {
    change(null);
    expect(el().textContent).toContain('Unavailable');
    expect(el().textContent).toContain('No history.');
    expect(el().querySelector('app-rolling-price')).toBeNull();
  });
});
