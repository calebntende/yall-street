import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PriceFlashDirective } from './price-flash.directive';

@Component({
  imports: [PriceFlashDirective],
  template: `<span appPriceFlash [priceFlashValue]="value()" [flashMode]="mode()" [priceFlashReset]="reset()">x</span>`,
})
class Host {
  value = signal<number | null>(100);
  mode = signal<'value' | 'sign'>('value');
  reset = signal(0);
}

describe('PriceFlashDirective', () => {
  let fixture: ComponentFixture<Host>;
  let el: HTMLElement;

  const set = (value: number | null) => { fixture.componentInstance.value.set(value); fixture.detectChanges(); };
  const flashes = () => ['flash-up', 'flash-down'].filter(c => el.classList.contains(c));

  beforeEach(() => {
    vi.useFakeTimers();
    fixture = TestBed.createComponent(Host);
    fixture.detectChanges();
    el = fixture.nativeElement.querySelector('span');
  });
  afterEach(() => vi.useRealTimers());

  it('does not flash on the first value', () => expect(flashes()).toEqual([]));

  it('flashes up when the price rises', () => { set(101); expect(flashes()).toEqual(['flash-up']); });

  it('flashes down when the price falls', () => { set(99); expect(flashes()).toEqual(['flash-down']); });

  it('does not flash when the price is unchanged', () => { set(100); expect(flashes()).toEqual([]); });

  it('keeps exactly one class and restarts on rapid updates', () => {
    set(101);
    const removed = vi.spyOn(el.classList, 'remove');
    set(100);
    expect(flashes()).toEqual(['flash-down']);
    expect(removed).toHaveBeenCalledWith('flash-up');
    set(102);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('clears the class on animationend', () => {
    set(101);
    el.dispatchEvent(new Event('animationend'));
    expect(flashes()).toEqual([]);
  });

  it('clears the class after the 1200ms fallback without animationend', () => {
    set(101);
    vi.advanceTimersByTime(1100);
    expect(flashes()).toEqual(['flash-up']);
    vi.advanceTimersByTime(100);
    expect(flashes()).toEqual([]);
  });

  it('preserves the last valid baseline across a null gap', () => {
    set(null); set(101);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('follows the product sequence 100, 102, null, null, 101, 101, 104', () => {
    set(102);
    expect(flashes()).toEqual(['flash-up']);
    vi.advanceTimersByTime(1200);
    set(null); set(null);
    expect(flashes()).toEqual([]);
    set(101);
    expect(flashes()).toEqual(['flash-down']);
    vi.advanceTimersByTime(1200);
    set(101);
    expect(flashes()).toEqual([]);
    set(104);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('does not flash when data returns at the baseline after consecutive gaps', () => {
    set(null); set(Number.NaN); set(null);
    set(100);
    expect(flashes()).toEqual([]);
  });

  it('flashes down after a gap when the price returned lower', () => {
    set(null); set(null);
    set(99);
    expect(flashes()).toEqual(['flash-down']);
  });

  it('an explicit reset during a gap clears the baseline so the next value does not flash', () => {
    set(null);
    fixture.componentInstance.reset.update(value => value + 1);
    fixture.detectChanges();
    set(150);
    expect(flashes()).toEqual([]);
    set(151);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('preserves the last valid baseline across non-finite values', () => {
    set(Number.NaN);
    set(Number.POSITIVE_INFINITY);
    set(101);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('ignores changes smaller than the displayed cent precision', () => {
    set(100.001);
    expect(flashes()).toEqual([]);
    set(100.004);
    expect(flashes()).toEqual([]);
    set(100.01);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('resets the comparison baseline for a snapshot without flashing', () => {
    set(101);
    fixture.componentInstance.reset.update(value => value + 1);
    set(99);
    expect(flashes()).toEqual([]);
    set(100);
    expect(flashes()).toEqual(['flash-up']);
  });

  it('in sign mode only flashes when the sign flips', () => {
    fixture = TestBed.createComponent(Host);
    fixture.componentInstance.mode.set('sign');
    fixture.componentInstance.value.set(1);
    fixture.detectChanges();
    el = fixture.nativeElement.querySelector('span');
    set(5);
    expect(flashes()).toEqual([]);
    set(-2);
    expect(flashes()).toEqual(['flash-down']);
  });
});
