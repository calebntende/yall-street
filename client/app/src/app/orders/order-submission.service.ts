import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, of, retry, switchMap, throwError, timeout, timer } from 'rxjs';
import { ExecutedOrder, OrderSide, OrderType } from './order-draft.service';

export const SUBMIT_TIMEOUT_MS = 15_000;
const RECONCILE_ATTEMPTS = 4;
const RECONCILE_DELAY_MS = 1_500;

export interface OrderSubmission {
  clientOrderId: string;
  side: OrderSide;
  symbol: string;
  quantity: number;
  orderType: OrderType;
  limitPrice: number | null;
}

export type RejectionKind = 'insufficient-funds' | 'insufficient-shares' | 'quote-unavailable' | 'rejected';

/**
 * executed / pending: authoritative backend confirmation.
 * rejected: the backend refused the order, nothing was traded, a new id is needed to try again.
 * unauthenticated: the session expired.
 * unknown: the outcome could not be determined; the same id must be reconciled before any new attempt.
 * not-recorded: the backend has no order for this id after reconciling.
 */
export type OrderOutcome =
  | { kind: 'executed' | 'pending'; order: ExecutedOrder }
  | { kind: 'rejected'; reason: RejectionKind; code: string | null; message: string }
  | { kind: 'unauthenticated' }
  | { kind: 'unknown' }
  | { kind: 'not-recorded' };

export function newClientOrderId(): string {
  return globalThis.crypto?.randomUUID?.() ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

function rejectionKind(code: string | null): RejectionKind {
  switch (code) {
    case 'INSUFFICIENT_FUNDS': return 'insufficient-funds';
    case 'INSUFFICIENT_SHARES': return 'insufficient-shares';
    case 'SYMBOL_NOT_FOUND': return 'quote-unavailable';
    default: return 'rejected';
  }
}

/** Places orders over the authenticated REST API; STOMP is only a live-update channel, never the source of truth. */
@Injectable({ providedIn: 'root' })
export class OrderSubmissionService {
  private readonly http = inject(HttpClient);

  submit(order: OrderSubmission): Observable<OrderOutcome> {
    return this.http.post<ExecutedOrder>(`/yall/orders/${order.side}`, {
      symbol: order.symbol,
      quantity: order.quantity,
      orderType: order.orderType,
      limitPrice: order.limitPrice,
    }, { headers: new HttpHeaders({ 'Idempotency-Key': order.clientOrderId }) }).pipe(
      timeout(SUBMIT_TIMEOUT_MS),
      map((body): OrderOutcome => ({ kind: body.status === 'PENDING' ? 'pending' : 'executed', order: body })),
      catchError(error => of(this.fromError(error))),
    );
  }

  /** Asks the backend what happened to an id whose response was lost; never places an order. */
  reconcile(clientOrderId: string): Observable<OrderOutcome> {
    return this.http.get<ExecutedOrder>(`/yall/orders/client/${encodeURIComponent(clientOrderId)}`).pipe(
      timeout(SUBMIT_TIMEOUT_MS),
      map((body): OrderOutcome => {
        if (body.status === 'EXECUTED') return { kind: 'executed', order: body };
        if (body.status === 'PENDING') return { kind: 'pending', order: body };
        return { kind: 'rejected', reason: 'rejected', code: null, message: body.message ?? 'The order was rejected.' };
      }),
      catchError((error: HttpErrorResponse) => {
        if (error.status === 404) return of<OrderOutcome>({ kind: 'not-recorded' });
        if (error.status === 401) return of<OrderOutcome>({ kind: 'unauthenticated' });
        return throwError(() => error);
      }),
      retry({ count: RECONCILE_ATTEMPTS, delay: () => timer(RECONCILE_DELAY_MS) }),
      catchError(() => of<OrderOutcome>({ kind: 'unknown' })),
    );
  }

  /** Submits, and if the result is uncertain, reconciles the same id until the backend gives a definite answer. */
  submitAndReconcile(order: OrderSubmission): Observable<OrderOutcome> {
    return this.submit(order).pipe(
      switchMap(outcome => outcome.kind === 'unknown' ? this.reconcile(order.clientOrderId) : of(outcome)),
    );
  }

  private fromError(error: unknown): OrderOutcome {
    if (!(error instanceof HttpErrorResponse)) return { kind: 'unknown' };
    if (error.status === 401) return { kind: 'unauthenticated' };
    // 0 (network/proxy failure) and 5xx/502/504 may hide a committed order.
    if (error.status === 0 || error.status >= 500) return { kind: 'unknown' };
    const code: string | null = error.error?.code ?? null;
    const message: string = error.error?.message || error.error?.detail
      || error.error?.error || `The order was rejected (${error.status}).`;
    return { kind: 'rejected', reason: rejectionKind(code), code, message };
  }
}
