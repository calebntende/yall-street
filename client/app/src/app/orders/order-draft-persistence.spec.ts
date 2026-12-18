import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { OrderDraft, OrderDraftService } from './order-draft.service';
import { OrderReview } from './order-review';
import { OrderTicket } from './order-ticket';

const draft = (side: 'buy' | 'sell', orderType: 'MARKET' | 'LIMIT', quantity: number, symbol = 'NVDA'): OrderDraft => ({
  side, orderType, symbol, quantity, companyName: 'NVIDIA Corp.', estimatedUnitPrice: 140,
  limitPrice: orderType === 'LIMIT' ? 125.5 : null,
});

describe('order draft persistence', () => {
  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
  });

  describe.each([
    ['buy', 'MARKET'], ['buy', 'LIMIT'], ['sell', 'MARKET'], ['sell', 'LIMIT'],
  ] as const)('%s %s order', (side, orderType) => {
    it('keeps the draft when editing from review and restores it in the ticket', () => {
      const drafts = TestBed.inject(OrderDraftService);
      drafts.save(draft(side, orderType, 7));
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
      const review = TestBed.createComponent(OrderReview);
      review.detectChanges();
      TestBed.inject(HttpTestingController).match(() => true);

      review.componentInstance.editOrder();
      expect(navigate).toHaveBeenCalledWith('/orders');
      expect(drafts.load()?.quantity).toBe(7);

      const ticket = TestBed.createComponent(OrderTicket);
      ticket.detectChanges();
      TestBed.inject(HttpTestingController).match(() => true);
      const component = ticket.componentInstance;
      expect(component.side).toBe(side);
      expect(component.orderType).toBe(orderType);
      expect(component.quantity).toBe(7);
      expect(component.symbol).toBe('NVDA');
      expect(component.limitPriceInput).toBe(orderType === 'LIMIT' ? '125.5' : '');

      component.setQuantity('12');
      expect(component.quantity).toBe(12);
    });

    it('reviews the latest quantity after editing', () => {
      const drafts = TestBed.inject(OrderDraftService);
      drafts.save(draft(side, orderType, 7));
      drafts.save({ ...drafts.load()!, quantity: 12 });
      const review = TestBed.createComponent(OrderReview);
      review.detectChanges();
      TestBed.inject(HttpTestingController).match(() => true);
      expect(review.componentInstance.draft?.quantity).toBe(12);
      expect(review.componentInstance.estimatedTotal).toBe(12 * (orderType === 'LIMIT' ? 125.5 : 140));
    });
  });

  it('starts a blank ticket once the draft is cleared', () => {
    const drafts = TestBed.inject(OrderDraftService);
    drafts.save(draft('sell', 'LIMIT', 9, 'AAPL'));
    drafts.clear();
    const ticket = TestBed.createComponent(OrderTicket);
    ticket.detectChanges();
    TestBed.inject(HttpTestingController).match(() => true);
    expect(ticket.componentInstance.side).toBe('buy');
    expect(ticket.componentInstance.symbol).toBe('');
    expect(ticket.componentInstance.quantity).toBe(1);
  });
});
