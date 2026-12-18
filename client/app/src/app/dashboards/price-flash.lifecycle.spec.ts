import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PriceFlashDirective } from './price-flash.directive';

@Component({
  imports: [PriceFlashDirective],
  template: `@if (user()) { @for (u of [user()]; track u) { <b appPriceFlash [priceFlashValue]="value()">x</b> } }`,
})
class Host {
  user = signal<string | null>('alice');
  value = signal<number | null>(100);
}

describe('PriceFlashDirective lifecycle', () => {
  let fixture: ComponentFixture<Host>;
  const el = () => fixture.nativeElement.querySelector('b') as HTMLElement;
  const flashes = () => ['flash-up', 'flash-down'].filter(c => el().classList.contains(c));
  const set = (v: number | null) => { fixture.componentInstance.value.set(v); fixture.detectChanges(); };

  beforeEach(() => {
    vi.useFakeTimers();
    fixture = TestBed.createComponent(Host);
    fixture.detectChanges();
  });
  afterEach(() => vi.useRealTimers());

  it('does not flash on the first render after login', () => expect(flashes()).toEqual([]));

  it('clears after exactly the 1200ms fallback', () => {
    set(101);
    vi.advanceTimersByTime(1199);
    expect(flashes()).toEqual(['flash-up']);
    vi.advanceTimersByTime(1);
    expect(flashes()).toEqual([]);
  });

  it('latest direction wins on rapid updates and the timer restarts', () => {
    set(101);
    vi.advanceTimersByTime(500);
    set(99);
    expect(flashes()).toEqual(['flash-down']);
    vi.advanceTimersByTime(1199);
    expect(flashes()).toEqual(['flash-down']);
    vi.advanceTimersByTime(1);
    expect(flashes()).toEqual([]);
  });

  it('leaves no timers behind when destroyed mid-flash', () => {
    set(101);
    fixture.destroy();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('logout then login as another user starts clean (no flash, no carried previous value)', () => {
    set(101);
    fixture.componentInstance.user.set(null);
    fixture.detectChanges();
    expect(vi.getTimerCount()).toBe(0);
    set(50);
    fixture.componentInstance.user.set('bob');
    fixture.detectChanges();
    expect(flashes()).toEqual([]);
    set(60);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('a null gap keeps the last valid baseline, so the first post-gap move is compared against it', () => {
    set(null);
    set(100.5);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('a null gap does not cut short a running flash or leave extra timers', () => {
    set(101);
    vi.advanceTimersByTime(300);
    set(null);
    expect(flashes()).toEqual(['flash-up']);
    vi.advanceTimersByTime(899);
    expect(flashes()).toEqual(['flash-up']);
    vi.advanceTimersByTime(1);
    expect(flashes()).toEqual([]);
    expect(vi.getTimerCount()).toBe(0);
  });
});
