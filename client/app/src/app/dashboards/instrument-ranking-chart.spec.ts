import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { InstrumentRankingChart } from './instrument-ranking-chart';

describe('InstrumentRankingChart', () => {
  it('stacks buy and sell segments and scales bars against the busiest instrument', () => {
    const fixture = TestBed.createComponent(InstrumentRankingChart);
    fixture.componentRef.setInput('instruments', [
      { rank: 1, symbol: 'AAPL', executionCount: 4, buyCount: 3, sellCount: 1, sharePercent: 80, previousExecutionCount: 0, previousRank: null },
      { rank: 2, symbol: 'MSFT', executionCount: 1, buyCount: 1, sellCount: 0, sharePercent: 20, previousExecutionCount: 3, previousRank: 1 },
    ]);
    fixture.detectChanges();

    const root = fixture.nativeElement as HTMLElement;
    const stacks = Array.from(root.querySelectorAll<HTMLElement>('.bar-stack')).map(stack => stack.style.width);
    expect(stacks).toEqual(['100%', '25%']);
    expect(Array.from(root.querySelectorAll<HTMLElement>('.segment.buy')).map(item => item.style.width)).toEqual(['75%', '100%']);
    expect(root.querySelectorAll('.segment.sell')).toHaveLength(1);
    expect(root.querySelector('.side-legend')?.textContent).toContain('Buy orders');
    expect(root.querySelector('.side-legend')?.textContent).toContain('Sell orders');
    expect(Array.from(root.querySelectorAll('.segment')).map(item => item.getAttribute('data-tip'))).toEqual(['3 buy orders', '1 sell order', '1 buy order']);
    expect(root.querySelector('.segment')?.textContent?.trim()).toBe('');
    expect(root.querySelector('.bar-total')?.textContent).toContain('4');
    expect(root.querySelector('.bar-total')?.textContent).toContain('80%');
  });
});
