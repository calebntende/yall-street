import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { UpperCasePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Router } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { HomeService } from '../auth/home.service';
import { OrderDraft, OrderDraftService } from './order-draft.service';
import { OrderSubmissionService, newClientOrderId } from './order-submission.service';

@Component({
  selector: 'app-order-review',
  imports: [UpperCasePipe],
  templateUrl: './order-review.html',
  styleUrl: './order-review.css',
})
export class OrderReview implements OnInit {
  private readonly submission = inject(OrderSubmissionService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly drafts = inject(OrderDraftService);
  private readonly homeApi = inject(HomeService);
  private readonly changeDetector = inject(ChangeDetectorRef);

  draft: OrderDraft | null = null;
  submitting = false;
  message = '';
  error = false;
  marketOpen: boolean | null = null;
  private clientOrderId?: string;
  private unknownOutcome = false;

  ngOnInit(): void {
    this.draft = this.drafts.load();
    if (!this.draft) void this.router.navigateByUrl('/orders');
    this.homeApi.load().subscribe({
      next: data => { this.marketOpen = data.marketOpen; this.changeDetector.markForCheck(); },
      error: (response: HttpErrorResponse) => {
        if (response.status === 401) {
          this.auth.clearSession();
          void this.router.navigateByUrl('/login');
        }
      },
    });
  }

  get authUser(): string {
    return this.auth.user()?.username ?? 'Signed-in account';
  }

  get estimatedTotal(): number {
    return this.draft ? (this.draft.limitPrice ?? this.draft.estimatedUnitPrice) * this.draft.quantity : 0;
  }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  editOrder(): void {
    void this.router.navigateByUrl('/orders');
  }

  confirmOrder(): void {
    if (!this.draft || this.submitting) return;

    this.submitting = true;
    this.message = '';
    this.error = false;
    // One id per review, kept across retries, so an uncertain outcome can never become a second order.
    this.clientOrderId ??= newClientOrderId();
    const request$ = this.unknownOutcome
      ? this.submission.reconcile(this.clientOrderId)
      : this.submission.submitAndReconcile({
        clientOrderId: this.clientOrderId, side: this.draft.side, symbol: this.draft.symbol,
        quantity: this.draft.quantity, orderType: this.draft.orderType, limitPrice: this.draft.limitPrice,
      });
    request$.subscribe(result => {
      this.submitting = false;
      this.unknownOutcome = false;
      if (result.kind === 'executed' || result.kind === 'pending') {
        const confirmation = { ...result.order, companyName: this.draft!.companyName };
        this.drafts.saveConfirmation(confirmation);
        this.drafts.clear();
        void this.router.navigateByUrl('/orders/confirmation', { state: { confirmation } });
        return;
      }
      if (result.kind === 'unauthenticated') {
        this.drafts.clear();
        this.auth.clearSession();
        void this.router.navigateByUrl('/login');
        return;
      }
      this.error = true;
      if (result.kind === 'rejected') {
        this.clientOrderId = undefined;
        this.message = result.message;
      } else if (result.kind === 'not-recorded') {
        this.message = 'The order did not reach the server and was not placed. You can confirm again.';
      } else {
        this.unknownOutcome = true;
        this.message = 'Order status temporarily unknown. It may have been placed; confirm again to check its status before anything new is submitted.';
      }
      this.changeDetector.markForCheck();
    });
  }

  backToOrders(): void {
    this.drafts.clear();
    void this.router.navigateByUrl('/orders');
  }

  signOut(): void {
    this.drafts.clear();
    this.auth.logout().subscribe({
      next: () => void this.router.navigateByUrl('/login'),
      error: () => void this.router.navigateByUrl('/login'),
    });
  }
}
