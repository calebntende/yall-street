import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { OrderOutcome, OrderSubmission, OrderSubmissionService } from './order-submission.service';

const ORDER: OrderSubmission = {
  clientOrderId: 'order-1', side: 'buy', symbol: 'AAPL', quantity: 2, orderType: 'MARKET', limitPrice: null,
};
const EXECUTED = {
  orderId: '7', side: 'BUY', status: 'EXECUTED', symbol: 'AAPL', quantity: 2, unitPrice: 10, totalAmount: 20,
  submittedAt: '2026-01-01T10:00:00', executedAt: '2026-01-01T10:00:00', message: null, orderType: 'MARKET', limitPrice: null,
};

describe('OrderSubmissionService', () => {
  let service: OrderSubmissionService;
  let http: HttpTestingController;
  let outcomes: OrderOutcome[];

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(OrderSubmissionService);
    http = TestBed.inject(HttpTestingController);
    outcomes = [];
  });
  afterEach(() => http.verify());

  it('posts to the authenticated REST endpoint with the idempotency key and reports an executed market buy', () => {
    service.submit(ORDER).subscribe(o => outcomes.push(o));
    const req = http.expectOne('/yall/orders/buy');
    expect(req.request.method).toBe('POST');
    expect(req.request.headers.get('Idempotency-Key')).toBe('order-1');
    expect(req.request.body).toEqual({ symbol: 'AAPL', quantity: 2, orderType: 'MARKET', limitPrice: null });
    req.flush(EXECUTED, { status: 201, statusText: 'Created' });
    expect(outcomes[0].kind).toBe('executed');
  });

  it('reports a limit order as pending, not executed', () => {
    service.submit({ ...ORDER, side: 'sell', orderType: 'LIMIT', limitPrice: 12 }).subscribe(o => outcomes.push(o));
    http.expectOne('/yall/orders/sell').flush({ ...EXECUTED, status: 'PENDING' }, { status: 202, statusText: 'Accepted' });
    expect(outcomes[0].kind).toBe('pending');
  });

  it.each([
    ['INSUFFICIENT_FUNDS', 'insufficient-funds'],
    ['INSUFFICIENT_SHARES', 'insufficient-shares'],
    ['SYMBOL_NOT_FOUND', 'quote-unavailable'],
    ['SOMETHING_ELSE', 'rejected'],
  ])('maps backend rejection %s to %s', (code, reason) => {
    service.submit(ORDER).subscribe(o => outcomes.push(o));
    http.expectOne('/yall/orders/buy').flush({ code, message: 'No.' }, { status: 409, statusText: 'Conflict' });
    expect(outcomes[0]).toMatchObject({ kind: 'rejected', reason, message: 'No.' });
  });

  it('treats an expired session as unauthenticated', () => {
    service.submit(ORDER).subscribe(o => outcomes.push(o));
    http.expectOne('/yall/orders/buy').flush({}, { status: 401, statusText: 'Unauthorized' });
    expect(outcomes[0].kind).toBe('unauthenticated');
  });

  it('never reports failure when the response is lost: it reconciles the same id and finds the committed order', () => {
    service.submitAndReconcile(ORDER).subscribe(o => outcomes.push(o));
    http.expectOne('/yall/orders/buy').error(new ProgressEvent('error'), { status: 0 });
    const lookup = http.expectOne('/yall/orders/client/order-1');
    expect(lookup.request.method).toBe('GET');
    lookup.flush(EXECUTED);
    expect(outcomes).toHaveLength(1);
    expect(outcomes[0].kind).toBe('executed');
    http.expectNone('/yall/orders/buy');
  });

  it('reports a gateway timeout as unknown until reconciliation answers', () => {
    service.submit(ORDER).subscribe(o => outcomes.push(o));
    http.expectOne('/yall/orders/buy').flush({}, { status: 504, statusText: 'Gateway Timeout' });
    expect(outcomes[0].kind).toBe('unknown');
  });

  it('reports not-recorded when the backend has no order for the id', () => {
    service.reconcile('order-1').subscribe(o => outcomes.push(o));
    http.expectOne('/yall/orders/client/order-1').flush({}, { status: 404, statusText: 'Not Found' });
    expect(outcomes[0].kind).toBe('not-recorded');
  });
});
