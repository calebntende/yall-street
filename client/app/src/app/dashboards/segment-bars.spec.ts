import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { SegmentBars } from './segment-bars';

describe('SegmentBars', () => {
  it('scales bars to the largest segment, omits empty bars and describes counts', () => {
    const fixture = TestBed.createComponent(SegmentBars);
    fixture.componentRef.setInput('segments', [
      { label: 'No orders', count: 4, sharePercent: 80 },
      { label: '1–2 orders', count: 1, sharePercent: 20 },
      { label: '10+ orders', count: 0, sharePercent: 0 },
    ]);
    fixture.detectChanges();

    const root = fixture.nativeElement as HTMLElement;
    expect(Array.from(root.querySelectorAll<HTMLElement>('.segment-fill')).map(bar => bar.style.width)).toEqual(['100%', '25%']);
    expect(Array.from(root.querySelectorAll('.segment-fill')).map(bar => bar.getAttribute('data-tip'))).toEqual(['4 accounts (80%)', '1 account (20%)']);
    expect(root.querySelectorAll('.segment-track')).toHaveLength(3);
  });
});
