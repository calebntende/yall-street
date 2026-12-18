import { DatePipe } from '@angular/common';
import { Component, DestroyRef, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive } from '@angular/router';
import { filter } from 'rxjs';
import { AuthService, shouldShowRealtimeStatus } from '../auth/auth.service';
import { RealtimeService } from './realtime.service';
import { MarketDataStatusService } from './market-data-status';
import { SymbolSearch } from './symbol-search';

@Component({
  selector: 'app-top-bar',
  imports: [DatePipe, RouterLink, RouterLinkActive, SymbolSearch],
  templateUrl: './top-bar.html',
  styleUrl: './top-bar.css',
})
export class TopBar implements OnInit, OnDestroy {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  protected readonly realtime = inject(RealtimeService);
  private readonly marketStatus = inject(MarketDataStatusService);
  private statusTimer?: ReturnType<typeof setInterval>;

  readonly isAdmin = this.auth.user()?.role === 'ADMIN';
  readonly isAnalyst = this.auth.user()?.role === 'ANALYST';
  readonly showConnectionStatus = shouldShowRealtimeStatus(this.auth.user());
  readonly homeRoute = this.isAdmin ? '/admin' : this.isAnalyst ? '/analyst' : '/dashboard';
  readonly accountTypeLabel = this.isAdmin ? 'Admin' : this.isAnalyst ? 'Analyst' : 'Individual';
  private readonly url = signal(this.router.url);
  /** The tab highlighted for the current route; child routes map to their parent tab. */
  readonly activeTab = computed(() => {
    const route = this.url().split(/[?#]/)[0];
    if (route.startsWith('/orders')) return 'orders';
    if (route.startsWith('/portfolio')) return 'portfolio';
    if (route.startsWith('/account')) return 'account';
    if (route.startsWith('/settings')) return 'settings';
    if (route === '/dashboard' || route === '/analyst') return 'overview';
    return '';
  });
  /** The dashboard has its own search in its header; every other page gets it here. */
  readonly showSearch = computed(() => !this.url().split(/[?#]/)[0].startsWith('/dashboard'));
  readonly banner = this.marketStatus.banner;
  readonly menuOpen = signal(false);

  constructor() {
    this.router.events.pipe(
      filter((event): event is NavigationEnd => event instanceof NavigationEnd),
      takeUntilDestroyed(inject(DestroyRef)),
    ).subscribe(event => { this.url.set(event.urlAfterRedirects); this.menuOpen.set(false); });
  }

  ngOnInit(): void {
    this.marketStatus.refresh();
    this.statusTimer = setInterval(() => this.marketStatus.refresh(), 60_000);
  }

  ngOnDestroy(): void {
    clearInterval(this.statusTimer);
  }

  signOut(): void {
    this.auth.logout().subscribe({
      next: () => void this.router.navigateByUrl('/login'),
      error: () => void this.router.navigateByUrl('/login'),
    });
  }
}
