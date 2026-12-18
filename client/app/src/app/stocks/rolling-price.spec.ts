import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RollingPrice } from './rolling-price';

@Component({
  imports: [RollingPrice],
  template: `<app-rolling-price [value]="value()" [currency]="currency()" [resetAnimation]="reset()" />`,
})
class Host {
  value = signal<number | null>(null);
  currency = signal('USD');
  reset = signal(0);
}

@Component({
  imports: [RollingPrice],
  template: `<app-rolling-price [value]="value()" format="number" [signed]="true" suffix="%" />`,
})
class SignedHost {
  value = signal<number | null>(null);
}

describe('RollingPrice (odometer)', () => {
  let fixture: ComponentFixture<Host>;
  let reduced = false;

  const root = () => fixture.nativeElement.querySelector('app-rolling-price') as HTMLElement;
  const text = () => root().querySelector('.visually-hidden')!.textContent;
  const rolling = () => root().querySelectorAll('.digit.rolling');
  const set = (value: number | null) => { fixture.componentInstance.value.set(value); fixture.detectChanges(); };
  const update = (value: number | null) => set(value);
  const rolledStrips = () => [...rolling()].map(d => [...d.querySelectorAll('.strip > span')].map(s => s.textContent));

  beforeEach(() => {
    reduced = false;
    vi.useFakeTimers();
    vi.stubGlobal('matchMedia', (query: string) => ({ matches: reduced && query.includes('reduce'), media: query }));
    fixture = TestBed.createComponent(Host);
  });
  afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

  it('renders the initial value without rolling', () => {
    set(1234.5);
    expect(text()).toBe('$1,234.50');
    expect(rolling().length).toBe(0);
  });

  it('shows a placeholder for null', () => {
    set(null);
    expect(text()).toBe('—');
  });

  it('rolls only changed digits, from the previous digit to the new one', () => {
    set(10.25);
    update(10.27);
    expect(text()).toBe('$10.27');
    expect(rolledStrips()).toEqual([['5', '7']]);
    expect(root().querySelector('.digit.up')).not.toBeNull();
  });

  it('rolls downward when the value falls', () => {
    set(10.27);
    update(10.25);
    expect(root().querySelector('.digit.down')).not.toBeNull();
    expect(rolledStrips()).toEqual([['5', '7']]);
  });

  it('formats thousands separators, decimals and negatives exactly', () => {
    set(0);
    expect(text()).toBe('$0.00');
    update(1234567.891);
    expect(text()).toBe('$1,234,567.89');
    update(-42.5);
    expect(text()).toBe('-$42.50');
    update(1e12);
    expect(text()).toBe('$1,000,000,000,000.00');
  });

  it('handles a digit-count change (99 -> 100)', () => {
    set(99);
    update(100);
    expect(text()).toBe('$100.00');
    expect(root().querySelectorAll('.digit').length).toBe(5);
  });

  it('keeps the requested currency boundary transitions exact and directional', () => {
    set(10_000);
    update(10_005.25);
    expect(text()).toBe('$10,005.25');
    expect(root().querySelector('.digit.up')).not.toBeNull();

    update(9_998.5);
    expect(text()).toBe('$9,998.50');
    expect(root().querySelector('.digit.down')).not.toBeNull();

    update(999.99);
    expect(text()).toBe('$999.99');
    expect(root().querySelector('.digit.down')).not.toBeNull();

    update(1_000);
    expect(text()).toBe('$1,000.00');
    expect(root().querySelector('.digit.up')).not.toBeNull();

    update(999.99);
    expect(text()).toBe('$999.99');
    expect(root().querySelector('.digit.down')).not.toBeNull();

    const digits = [...root().querySelectorAll('.digit')];
    update(999.99);
    expect(text()).toBe('$999.99');
    expect([...root().querySelectorAll('.digit')]).toEqual(digits);
  });

  it('does not re-animate when the same value is set again', () => {
    set(5);
    update(6);
    const strips = [...root().querySelectorAll('.strip')];
    update(6);
    fixture.componentInstance.currency.set('USD');
    fixture.detectChanges();
    expect([...root().querySelectorAll('.strip')]).toEqual(strips);
  });

  it('updates formatting without rolling when only the currency changes', () => {
    set(25);
    fixture.componentInstance.currency.set('EUR');
    fixture.detectChanges();
    expect(text()).toBe('€25.00');
    expect(rolling().length).toBe(0);
  });

  it('updates snapshot values immediately without rolling, then resumes for live changes', () => {
    set(10);
    fixture.componentInstance.reset.update(value => value + 1);
    set(12);
    expect(text()).toBe('$12.00');
    expect(rolling().length).toBe(0);
    set(13);
    expect(text()).toBe('$13.00');
    expect(rolling().length).toBeGreaterThan(0);
  });

  it('retargets each rapid update immediately to the latest value', () => {
    set(1);
    set(2);
    expect(text()).toBe('$2.00');
    set(3);
    expect(text()).toBe('$3.00');
  });

  it('skips the roll under prefers-reduced-motion', () => {
    reduced = true;
    set(10);
    update(11);
    expect(text()).toBe('$11.00');
    expect(rolling().length).toBe(0);
  });

  it('preserves the last valid display when the input becomes invalid', () => {
    set(1);
    set(Number.NaN);
    expect(text()).toBe('$1.00');
    set(null);
    expect(text()).toBe('$1.00');
  });

  it('renders the first real value after a null plainly, without rolling', () => {
    set(null);
    update(50);
    expect(text()).toBe('$50.00');
    expect(rolling().length).toBe(0);
  });

  it('matches old digits from the decimal side across grouping and sign boundaries', () => {
    set(999.99);
    update(1_000);
    expect(text()).toBe('$1,000.00');
    expect(rolledStrips()).toContainEqual([' ', '1']);

    update(-100);
    expect(text()).toBe('-$100.00');
    expect(root().querySelector('.digit.down')).not.toBeNull();
  });

  it('formats signed plain numbers with a true minus and a suffix', () => {
    const signedFixture = TestBed.createComponent(SignedHost);
    const signedText = () => signedFixture.nativeElement.querySelector('.visually-hidden').textContent;
    const setSigned = (value: number | null) => { signedFixture.componentInstance.value.set(value); signedFixture.detectChanges(); };
    setSigned(0.456);
    expect(signedText()).toBe('+0.46%');
    vi.advanceTimersByTime(1_000);
    setSigned(-1.2);
    expect(signedText()).toBe('−1.20%');
    vi.advanceTimersByTime(1_000);
    setSigned(0);
    expect(signedText()).toBe('0.00%');
  });
});
