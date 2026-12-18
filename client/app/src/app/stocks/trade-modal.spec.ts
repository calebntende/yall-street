import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject } from 'rxjs';
import { RealtimeService } from '../shared/realtime.service';
import { TradeModal } from './trade-modal';
import type { StockDetail } from './stock.service';

const STOCK = { symbol: 'AAPL', companyName: 'Apple Inc.', price: 10, cashBalance: 1000, sharesOwned: 5 } as StockDetail;
const EXECUTED = {
  orderId: '7', side: 'BUY', status: 'EXECUTED', symbol: 'AAPL', quantity: 2, unitPrice: 10, totalAmount: 20,
  submittedAt: '2026-01-01T10:00:00', executedAt: '2026-01-01T10:00:00', message: null, orderType: 'MARKET', limitPrice: null,
};

describe('TradeModal order submission', () => {
  let http: HttpTestingController;
  let fixture: ReturnType<typeof TestBed.createComponent<TradeModal>>;
  let component: TradeModal;
  const realtimeState = signal<'live' | 'offline'>('offline');
  let executed: number;

  beforeEach(() => {
    realtimeState.set('offline');
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]), provideHttpClient(), provideHttpClientTesting(),
        { provide: RealtimeService, useValue: {
          state: realtimeState, orders$: new Subject(), errors$: new Subject(), positions$: new Subject(),
          portfolioSnapshots$: new Subject(), reconnected$: new Subject(),
        } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(TradeModal);
    component = fixture.componentInstance;
    component.side = 'buy';
    component.stock = STOCK;
    executed = 0;
    component.executed.subscribe(() => executed++);
    fixture.detectChanges();
    component.review({ side: 'buy', orderType: 'MARKET', limitPrice: null, symbol: 'AAPL', quantity: 2,
      estimatedUnitPrice: 10, companyName: 'Apple Inc.' });
    fixture.detectChanges();
  });
  afterEach(() => http.verify());

  it('submits once with one idempotency key even when confirmed repeatedly, and does not need a WebSocket', () => {
    component.confirm();
    component.confirm();
    component.confirm();
    const req = http.expectOne('/yall/orders/buy');
    expect(req.request.headers.get('Idempotency-Key')).toBeTruthy();
    expect(component.submitting).toBe(true);
    req.flush(EXECUTED, { status: 201, statusText: 'Created' });
    expect(component.step).toBe('confirmation');
    expect(executed).toBe(1);
  });

  it('shows a rejection, not success, when the backend rejects the order', () => {
    component.confirm();
    http.expectOne('/yall/orders/buy').flush({ code: 'INSUFFICIENT_FUNDS', message: 'Not enough cash.' },
      { status: 409, statusText: 'Conflict' });
    expect(component.step).toBe('review');
    expect(component.feedback).toBe('insufficient-funds');
    expect(component.submitting).toBe(false);
    expect(executed).toBe(0);
  });
});
