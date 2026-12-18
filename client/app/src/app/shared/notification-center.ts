import { DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { ChangeDetectorRef, Component, ElementRef, HostListener, OnDestroy, OnInit, ViewChild, inject } from '@angular/core';
import { Subscription } from 'rxjs';
import { RealtimeService, TradeNotification } from './realtime.service';

interface NotificationPage {
  notifications: TradeNotification[];
  unreadCount: number;
  hasMore: boolean;
  realTimeEnabled: boolean;
}

@Component({
  selector: 'app-notification-center',
  imports: [DatePipe],
  template: `
    <div class="notification-center" #root>
      <button class="notification-toggle" type="button" aria-label="Notifications"
        aria-haspopup="true" [attr.aria-expanded]="open" aria-controls="notification-panel"
        (click)="toggle()">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4"/></svg>
        @if (unreadCount > 0 || badgeFading) {
          <span class="notification-badge" [class.new-arrival]="recentlyArrived" [class.fading]="unreadCount === 0"
            [attr.aria-hidden]="unreadCount === 0 ? 'true' : null" aria-label="{{ unreadCount }} unread notifications">
            {{ displayedBadgeCount > 99 ? '99+' : displayedBadgeCount }}
          </span>
        }
      </button>
      @if (open) {
        <section class="notification-panel" id="notification-panel" role="region" aria-labelledby="notification-heading">
          <header class="panel-heading">
            <div>
              <h2 id="notification-heading">Notifications</h2>
              <p>{{ unreadCount > 0 ? unreadCount + ' unread' : 'All caught up' }}</p>
            </div>
            <button type="button" class="mark-all" [disabled]="unreadCount === 0 || busy"
              (click)="markAllRead()">Mark all as read</button>
          </header>
          @if (!realTimeEnabled) {
            <p class="availability" role="status">Real-time trade notifications are unavailable. Saved notifications remain accessible.</p>
          }
          @if (error) { <p class="error" role="alert">{{ error }}</p> }
          @if (loading && notifications.length === 0) {
            <p class="empty" role="status">Loading notifications…</p>
          } @else if (notifications.length === 0 && !error) {
            <p class="empty">You’re all caught up.</p>
          } @else {
            <ul class="notification-list">
              @for (notification of notifications; track notification.eventId) {
                <li [class.unread]="!notification.readAt" [class.just-arrived]="notification.eventId === newestEventId"
                  [attr.tabindex]="notification.readAt ? null : 0" [attr.role]="notification.readAt ? null : 'button'"
                  [attr.aria-label]="notification.readAt ? null : 'Mark ' + notification.title + ' as read'"
                  (click)="markRead(notification)" (keydown.enter)="markRead(notification)">
                  <span class="status-icon" aria-hidden="true">{{ notification.readAt ? '✓' : '●' }}</span>
                  <div class="notification-copy">
                    <strong>{{ notification.title }}</strong>
                    <p>{{ notification.message }}</p>
                    <time [attr.datetime]="notification.occurredAt">{{ notification.occurredAt | date:'MMM d, y, h:mm a' }}</time>
                  </div>
                </li>
              }
            </ul>
            @if (hasMore) {
              <button class="load-more" type="button" [disabled]="loading" (click)="loadMore()">
                {{ loading ? 'Loading…' : 'Load older notifications' }}
              </button>
            }
          }
        </section>
      }
    </div>
  `,
  styles: `
    :host { display: block; flex: 0 0 auto; }
    .notification-center { position: relative; }
    .notification-toggle { position: relative; display: grid; width: 44px; height: 44px; place-items: center; border: 1px solid var(--color-border); border-radius: 50%; background: var(--color-surface); color: var(--color-text); cursor: pointer; transition: background 150ms ease, transform 150ms ease; }
    .notification-toggle:hover { transform: translateY(-1px); background: var(--color-hover); }
    .notification-toggle svg { width: 20px; height: 20px; fill: none; stroke: currentColor; stroke-linecap: round; stroke-linejoin: round; stroke-width: 1.7; }
    .notification-badge { position: absolute; top: -4px; right: -5px; min-width: 19px; height: 19px; padding: 0 5px; border: 2px solid var(--color-surface); border-radius: 999px; background: var(--color-negative); color: #fff; font-size: .65rem; font-weight: 750; line-height: 15px; text-align: center; }
    .notification-badge.new-arrival { animation: badge-arrival 400ms ease-out; }
    .notification-badge.fading { animation: badge-fade 200ms ease-out forwards; pointer-events: none; }
    @keyframes badge-fade { from { opacity: 1; transform: scale(1); } to { opacity: 0; transform: scale(.8); } }
    @keyframes badge-arrival { 0% { transform: scale(.85); } 65% { transform: scale(1.08); } 100% { transform: scale(1); } }
    .notification-panel { position: absolute; z-index: 60; top: calc(100% + 10px); right: 0; width: min(390px, calc(100vw - 28px)); max-height: min(70vh, 560px); overflow: auto; border: 1px solid var(--color-border); border-radius: 16px; background: var(--color-surface); color: var(--color-text); box-shadow: 0 16px 40px rgb(15 23 42 / 20%); }
    .panel-heading { position: sticky; top: 0; display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 16px; border-bottom: 1px solid var(--color-divider); background: var(--color-surface); }
    .panel-heading h2 { margin: 0; font: 600 1rem/1.2 var(--font-heading); }
    .panel-heading p { margin: 4px 0 0; color: var(--color-muted); font-size: .74rem; }
    .mark-all, .load-more { border: 0; background: transparent; color: var(--color-link); font: inherit; font-size: .73rem; font-weight: 650; cursor: pointer; }
    button:disabled { opacity: .5; cursor: default; }
    .notification-list { margin: 0; padding: 0; list-style: none; }
    .notification-list li { display: flex; align-items: flex-start; gap: 10px; padding: 13px 15px; border-bottom: 1px solid var(--color-divider); }
    .notification-list li.unread { cursor: pointer; background: color-mix(in srgb, var(--color-brand) 5%, var(--color-surface)); }
    .notification-list li.just-arrived { animation: notification-arrival 450ms ease-out; }
    @keyframes notification-arrival { from { opacity: .7; transform: translateY(-3px); } to { opacity: 1; transform: translateY(0); } }
    .status-icon { flex: 0 0 auto; margin-top: 2px; color: var(--color-muted); font-size: .65rem; }
    .unread .status-icon { color: var(--color-link); }
    .notification-copy { flex: 1 1 auto; min-width: 0; }
    .notification-copy strong { font-size: .8rem; }
    .notification-copy p { margin: 4px 0; color: var(--color-text); font-size: .76rem; line-height: 1.4; }
    .notification-copy time { color: var(--color-muted); font-size: .68rem; }
    .mark-read { flex: 0 0 auto; padding: 4px 0 4px 4px; }
    .empty, .availability, .error { margin: 0; padding: 18px 16px; color: var(--color-muted); font-size: .78rem; }
    .availability { border-bottom: 1px solid var(--color-divider); }
    .error { color: var(--color-negative); }
    .load-more { display: block; width: 100%; padding: 13px; border-top: 1px solid var(--color-divider); }
    button:focus-visible { outline: 3px solid var(--color-focus); outline-offset: 3px; }
    @media (prefers-reduced-motion: reduce) { .notification-toggle { transition: none; } .notification-badge.new-arrival, .notification-badge.fading, .notification-list li.just-arrived { animation: none; } }
  `,
})
export class NotificationCenter implements OnInit, OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly realtime = inject(RealtimeService);
  private readonly changeDetector = inject(ChangeDetectorRef);
  @ViewChild('root') private root?: ElementRef<HTMLElement>;
  private readonly subscriptions = new Subscription();
  notifications: TradeNotification[] = [];
  unreadCount = 0;
  realTimeEnabled = true;
  open = false;
  loading = false;
  busy = false;
  hasMore = false;
  error = '';
  private page = 0;
  newestEventId: string | null = null;
  recentlyArrived = false;
  private arrivalTimer?: ReturnType<typeof setTimeout>;
  private fadeTimer?: ReturnType<typeof setTimeout>;
  badgeFading = false;
  private fadingCount = 0;

  get displayedBadgeCount(): number {
    return this.unreadCount > 0 ? this.unreadCount : this.fadingCount;
  }

  ngOnInit(): void {
    this.subscriptions.add(this.realtime.notifications$.subscribe(notification => this.receive(notification)));
    this.subscriptions.add(this.realtime.reconnected$.subscribe(() => this.loadFirstPage()));
    this.realtime.connect();
    this.loadFirstPage();
  }

  ngOnDestroy(): void {
    this.subscriptions.unsubscribe();
    clearTimeout(this.arrivalTimer);
    clearTimeout(this.fadeTimer);
  }

  @HostListener('document:click', ['$event'])
  closeOnOutsideClick(event: Event): void {
    if (this.open && !this.root?.nativeElement.contains(event.target as Node)) this.open = false;
  }

  @HostListener('document:keydown.escape')
  closeOnEscape(): void {
    this.open = false;
  }

  toggle(): void {
    this.open = !this.open;
    if (this.open) this.markAllRead();
  }

  markRead(notification: TradeNotification): void {
    if (notification.readAt || this.busy) return;
    this.busy = true;
    this.error = '';
    this.http.put<void>(`/yall/notifications/${notification.id}/read`, {}).subscribe({
      next: () => {
        this.notifications = this.notifications.map(item => item.id === notification.id
          ? { ...item, readAt: new Date().toISOString() } : item);
        this.setUnreadCount(Math.max(0, this.unreadCount - 1));
        this.busy = false;
        this.changeDetector.markForCheck();
      },
      error: () => {
        this.busy = false;
        this.error = 'We could not mark this notification as read. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  markAllRead(): void {
    if (this.unreadCount === 0 || this.busy || this.notifications.length === 0) return;
    // Only notifications known now are marked; later arrivals have higher ids and stay unread.
    const throughId = Math.max(...this.notifications.map(item => item.id));
    this.busy = true;
    this.error = '';
    this.http.put<void>(`/yall/notifications/read-all?throughId=${throughId}`, {}).subscribe({
      next: () => {
        const readAt = new Date().toISOString();
        this.notifications = this.notifications.map(item => item.id <= throughId && !item.readAt
          ? { ...item, readAt } : item);
        this.setUnreadCount(this.notifications.filter(item => !item.readAt).length);
        this.busy = false;
        this.changeDetector.markForCheck();
      },
      error: () => {
        this.busy = false;
        this.error = 'We could not update your notifications. Please try again.';
        this.loadFirstPage();
        this.changeDetector.markForCheck();
      },
    });
  }

  loadMore(): void {
    if (!this.loading && this.hasMore) this.loadPage(this.page + 1);
  }

  private loadFirstPage(): void {
    this.page = 0;
    this.loadPage(0);
  }

  private loadPage(page: number): void {
    this.loading = true;
    this.error = '';
    this.http.get<NotificationPage>(`/yall/notifications?page=${page}&pageSize=20`).subscribe({
      next: response => {
        const merged = page === 0 ? response.notifications : [...this.notifications, ...response.notifications];
        this.notifications = this.unique(merged).sort((a, b) => Date.parse(b.occurredAt) - Date.parse(a.occurredAt));
        this.setUnreadCount(response.unreadCount);
        this.realTimeEnabled = response.realTimeEnabled;
        this.hasMore = response.hasMore;
        this.page = page;
        this.loading = false;
        this.changeDetector.markForCheck();
      },
      error: () => {
        this.loading = false;
        this.error = 'Notifications could not be loaded. Please try again.';
        this.changeDetector.markForCheck();
      },
    });
  }

  private receive(notification: TradeNotification): void {
    if (this.notifications.some(item => item.eventId === notification.eventId)) return;
    this.notifications = this.unique([notification, ...this.notifications])
      .sort((a, b) => Date.parse(b.occurredAt) - Date.parse(a.occurredAt));
    if (!notification.readAt) this.setUnreadCount(this.unreadCount + 1);
    this.newestEventId = notification.eventId;
    this.recentlyArrived = true;
    clearTimeout(this.arrivalTimer);
    this.arrivalTimer = setTimeout(() => {
      this.newestEventId = null;
      this.recentlyArrived = false;
      this.changeDetector.markForCheck();
    }, 500);
    this.changeDetector.markForCheck();
  }

  private setUnreadCount(count: number): void {
    if (count === 0 && this.unreadCount > 0) {
      this.fadingCount = this.unreadCount;
      this.badgeFading = true;
      clearTimeout(this.fadeTimer);
      this.fadeTimer = setTimeout(() => {
        this.badgeFading = false;
        this.changeDetector.markForCheck();
      }, 200);
    } else if (count > 0) {
      clearTimeout(this.fadeTimer);
      this.badgeFading = false;
    }
    this.unreadCount = count;
  }

  private unique(items: TradeNotification[]): TradeNotification[] {
    return [...new Map(items.map(item => [item.eventId, item])).values()];
  }
}
