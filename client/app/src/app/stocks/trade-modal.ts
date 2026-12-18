import { AfterViewInit, ChangeDetectorRef, Component, ElementRef, EventEmitter, HostListener, Input, OnDestroy, Output, ViewChild, inject } from '@angular/core';
import { Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { AuthService } from '../auth/auth.service';
import { OrderTicket } from '../orders/order-ticket';
import { ExecutedOrder, OrderDraft, OrderDraftService, OrderSide, OrderType } from '../orders/order-draft.service';
import { RealtimeService } from '../shared/realtime.service';
import { OrderOutcome, OrderSubmissionService, RejectionKind, newClientOrderId } from '../orders/order-submission.service';
import { StockDetail } from './stock.service';

type Feedback = 'idle' | 'submitting' | 'unknown' | RejectionKind;

@Component({
  selector: 'app-trade-modal',
  imports: [OrderTicket],
  templateUrl: './trade-modal.html',
  styleUrl: './trade-modal.css',
})
export class TradeModal implements AfterViewInit, OnDestroy {
  private readonly realtime = inject(RealtimeService);
  private readonly drafts = inject(OrderDraftService);
  private readonly submission = inject(OrderSubmissionService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private outcome?: Subscription;
  private pendingOrderId?: string;

  @Input({ required: true }) side!: OrderSide;
  @Input({ required: true }) stock!: StockDetail;
  @Input() marketOpen: boolean | null = null;
  @Output() executed = new EventEmitter<void>();
  @Output() closed = new EventEmitter<void>();
  @ViewChild('dialog', { static: true }) dialog!: ElementRef<HTMLElement>;

  quantity = 1;
  orderType: OrderType = 'MARKET';
  limitPrice: number | null = null;
  step: 'entry' | 'review' | 'confirmation' = 'entry';
  reviewPrice = 0;
  submitting = false;
  feedback: Feedback = 'idle';
  message = '';
  confirmation: ExecutedOrder | null = null;
  companyName = '';
  private readonly opener = document.activeElement as HTMLElement | null;

  ngAfterViewInit(): void {
    this.dialog.nativeElement.querySelector<HTMLElement>('input, button')?.focus();
  }

  get isBuy(): boolean { return this.side === 'buy'; }
  get live(): boolean { return this.realtime.state() === 'live'; }
  get symbol(): string { return this.stock.symbol; }
  get unitPrice(): number {
    if (this.step === 'review' && this.orderType === 'LIMIT' && this.limitPrice !== null) return this.limitPrice;
    return this.step === 'review' ? this.reviewPrice : this.stock.price;
  }
  get estimatedValue(): number { return this.validQuantity ? this.quantity * this.unitPrice : 0; }
  get validQuantity(): boolean { return Number.isInteger(this.quantity) && this.quantity >= 1; }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  review(draft: OrderDraft): void {
    this.side = draft.side;
    this.quantity = draft.quantity;
    this.orderType = draft.orderType;
    this.limitPrice = draft.limitPrice;
    this.companyName = draft.companyName;
    this.reviewPrice = draft.estimatedUnitPrice;
    this.step = 'review';
    this.pendingOrderId = undefined;
    this.feedback = 'idle';
    this.message = '';
    setTimeout(() => this.dialog.nativeElement.querySelector<HTMLElement>('[data-confirm]')?.focus());
  }

  edit(): void {
    if (this.awaitingConfirmation) return;
    this.step = 'entry';
    this.pendingOrderId = undefined;
    this.feedback = 'idle';
    this.message = '';
  }

  get orderLabel(): string { return this.orderType === 'LIMIT' ? 'Limit' : 'Market'; }
  get awaitingConfirmation(): boolean { return this.feedback === 'submitting' || this.feedback === 'unknown'; }

  confirm(): void {
    if (this.submitting || this.step !== 'review') return;
    // Refuse a stale estimate only for market orders; a limit order is priced by the user.
    if (this.orderType === 'MARKET' && this.feedback !== 'unknown' && this.stock.price !== this.reviewPrice) {
      this.reviewPrice = this.stock.price;
      this.setFeedback('idle', 'The market price changed. Review the updated estimate before confirming.');
      return;
    }
    // The same id is kept until the backend confirms or rejects, so a retry can never fill twice.
    this.pendingOrderId ??= newClientOrderId();
    const clientOrderId = this.pendingOrderId;
    const wasUnknown = this.feedback === 'unknown';
    this.submitting = true;
    this.setFeedback('submitting', '');
    this.outcome?.unsubscribe();
    const request = {
      clientOrderId, side: this.side, symbol: this.symbol, quantity: this.quantity,
      orderType: this.orderType, limitPrice: this.limitPrice,
    };
    this.outcome = (wasUnknown ? this.submission.reconcile(clientOrderId) : this.submission.submitAndReconcile(request))
      .subscribe(result => this.applyOutcome(result));
  }

  private applyOutcome(result: OrderOutcome): void {
    this.submitting = false;
    switch (result.kind) {
      case 'executed':
      case 'pending':
        this.pendingOrderId = undefined;
        this.confirmation = { ...result.order, orderType: result.order.orderType ?? this.orderType,
          limitPrice: result.order.limitPrice ?? this.limitPrice };
        this.drafts.saveConfirmation({ ...this.confirmation, companyName: this.companyName });
        this.step = 'confirmation';
        this.feedback = 'idle';
        this.executed.emit();
        break;
      case 'rejected':
        this.pendingOrderId = undefined;
        this.setFeedback(result.reason, result.message);
        break;
      case 'unauthenticated':
        this.pendingOrderId = undefined;
        this.auth.clearSession();
        void this.router.navigateByUrl('/login');
        break;
      case 'not-recorded':
        // The backend has no record, so nothing was traded and the same id is safe to submit again.
        this.setFeedback('idle', 'The order did not reach the server and was not placed. You can confirm again.');
        break;
      default:
        this.setFeedback('unknown', 'We could not confirm the status of this order. It may have been placed. Check the status before trying again.');
    }
    this.changeDetector.markForCheck();
  }

  private setFeedback(feedback: Feedback, message: string): void {
    this.feedback = feedback;
    this.message = message;
  }

  ngOnDestroy(): void {
    this.outcome?.unsubscribe();
  }

  close(): void {
    if (this.submitting) return;
    this.closed.emit();
    this.opener?.focus();
  }

  @HostListener('document:keydown', ['$event'])
  onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') { this.close(); return; }
    if (event.key !== 'Tab') return;
    const focusable = Array.from(this.dialog.nativeElement.querySelectorAll<HTMLElement>('input, button:not([disabled])'));
    if (!focusable.length) return;
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
  }
}
