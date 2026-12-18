import { DatePipe, LowerCasePipe } from '@angular/common';
import { Component, OnInit, inject } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth/auth.service';
import { OrderConfirmation, OrderDraftService } from './order-draft.service';

@Component({
  selector: 'app-order-confirmation',
  imports: [DatePipe, RouterLink, LowerCasePipe],
  templateUrl: './order-confirmation.html',
  styleUrl: './order-confirmation.css',
})
export class OrderConfirmationPage implements OnInit {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly drafts = inject(OrderDraftService);

  confirmation: OrderConfirmation | null = null;

  ngOnInit(): void {
    const storedConfirmation = this.drafts.loadConfirmation();
    const navigationConfirmation = this.router.getCurrentNavigation()?.extras.state?.['confirmation'] as OrderConfirmation | undefined;
    const historyConfirmation = history.state?.confirmation as OrderConfirmation | undefined;
    this.confirmation = storedConfirmation ?? navigationConfirmation ?? historyConfirmation ?? null;

    if (this.confirmation && !storedConfirmation) {
      this.drafts.saveConfirmation(this.confirmation);
    }
  }

  get authUser(): string {
    return this.auth.user()?.username ?? 'Signed-in account';
  }

  money(value: number): string {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  get isScheduled(): boolean {
    return this.confirmation?.status === 'PENDING';
  }

  createAnotherOrder(): void {
    this.drafts.clearConfirmation();
    void this.router.navigateByUrl('/orders');
  }

  signOut(): void {
    this.drafts.clearConfirmation();
    this.auth.logout().subscribe({
      next: () => void this.router.navigateByUrl('/login'),
      error: () => void this.router.navigateByUrl('/login'),
    });
  }
}
