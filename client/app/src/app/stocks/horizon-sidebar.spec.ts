import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { HorizonRow, HorizonSidebar } from './horizon-sidebar';

const rows = (): HorizonRow[] => [
  { symbol: 'AAA', name: 'Alpha', price: 26_652.25, previousClose: 26_100.25, series: [1, 2] },
  { symbol: 'BBB', name: 'Beta', price: 154.77, previousClose: 157.13, series: [1, 2] },
];

describe('HorizonSidebar', () => {
  let fixture: ComponentFixture<HorizonSidebar>;

  const update = (next: HorizonRow[]) => {
    fixture.componentRef.setInput('rows', next);
    fixture.detectChanges();
  };
  const row = (i: number) => fixture.nativeElement.querySelectorAll('li .row')[i] as HTMLElement;
  const price = (i: number) => row(i).querySelector('.price') as HTMLElement;
  const changes = (i: number) => Array.from(row(i).querySelectorAll('.change')) as HTMLElement[];

  beforeEach(() => {
    window.matchMedia = vi.fn().mockReturnValue({ matches: false }) as unknown as typeof window.matchMedia;
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    fixture = TestBed.createComponent(HorizonSidebar);
    update(rows());
  });

  it('formats change and percent with a visible sign', () => {
    expect(changes(0).map(c => c.textContent)).toEqual(['+552.00', '+2.11%']);
    expect(changes(1).map(c => c.textContent)).toEqual(['−2.36', '−1.50%']);
  });

  it('colors the change by sign', () => {
    expect(changes(0)[0].classList).toContain('positive');
    expect(changes(1)[0].classList).toContain('negative');
  });

  it('flashes only the changed row price', () => {
    const next = rows();
    next[0] = { ...next[0], price: 26_700 };
    update(next);
    expect(price(0).classList).toContain('flash-up');
    expect(price(1).className).not.toMatch(/flash-/);
  });

  it('colors the change cell by sign without flashing it', () => {
    const next = rows();
    next[0] = { ...next[0], price: 26_000 };
    update(next);
    expect(changes(0)[0].className).not.toMatch(/flash-/);
    expect(changes(0)[0].classList).toContain('negative');
  });

  it('keeps unchanged row elements instead of re-rendering them', () => {
    const before = row(1);
    const next = rows();
    next[0] = { ...next[0], price: 26_700 };
    update(next);
    expect(row(1)).toBe(before);
  });

  it('emits a removal without navigating from the row', () => {
    const remove = vi.fn();
    fixture.componentInstance.removeSymbol.subscribe(remove);
    const button = fixture.nativeElement.querySelector('.remove-watchlist') as HTMLButtonElement;
    button.click();
    expect(remove).toHaveBeenCalledWith('AAA');
  });
});
