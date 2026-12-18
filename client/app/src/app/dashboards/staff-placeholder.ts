// DASHBOARD PLACEHOLDER: shown until a teammate builds the role-specific dashboards.
import { Component, inject } from '@angular/core';
import { Router } from '@angular/router';
import { AuthService } from '../auth/auth.service';

@Component({
  selector: 'app-staff-placeholder',
  template: `
    <div class="page">
      <h1>Welcome, {{ user?.username }}</h1>
      <section class="card">
        <h3>{{ user?.role === 'CLIENT' ? 'Client' : user?.role === 'TRADING_OPS' ? 'Trading Operations' : 'Analyst' }} dashboard</h3>
        <p class="muted">Coming soon - this dashboard is being built.</p>
      </section>
      <button (click)="signOut()">Sign out</button>
    </div>
  `,
})
export class StaffPlaceholder {
  private auth = inject(AuthService);
  private router = inject(Router);
  user = this.auth.user();

  signOut(): void {
    this.auth.logout().subscribe(() => this.router.navigateByUrl('/login'));
  }
}
