import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NotificationCenter } from './notification-center';
import { RealtimeService, TradeNotification } from './realtime.service';

const notification: TradeNotification = {
  id: 5,
  eventId: 'trade-event-5',
  tradeId: 8,
  orderId: 10,
  title: 'Purchase successful',
  message: 'You purchased 2 shares of AAPL.',
  symbol: 'AAPL',
  companyName: 'Apple Inc.',
  transactionType: 'BUY',
  quantity: 2,
  executionPrice: 100,
  totalValue: 200,
  currency: 'USD',
  occurredAt: '2026-12-01T10:00:00Z',
  readAt: null,
};

describe('NotificationCenter', () => {
  let notifications$: Subject<TradeNotification>;
  let realtime: { notifications$: Subject<TradeNotification>; reconnected$: Subject<void>; connect: ReturnType<typeof vi.fn> };
  let http: HttpTestingController;

  beforeEach(() => {
    notifications$ = new Subject<TradeNotification>();
    realtime = { notifications$, reconnected$: new Subject<void>(), connect: vi.fn() };
    TestBed.configureTestingModule({
      imports: [NotificationCenter],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: RealtimeService, useValue: realtime },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    notifications$.complete();
  });

  it('loads persistent history, reflects unread count, deduplicates live events, and marks a notification read', () => {
    const fixture = TestBed.createComponent(NotificationCenter);
    fixture.detectChanges();
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [notification], unreadCount: 1, hasMore: false, realTimeEnabled: true,
    });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.notification-badge')?.textContent.trim()).toBe('1');
    notifications$.next(notification);
    fixture.detectChanges();
    expect(fixture.componentInstance.notifications).toHaveLength(1);
    expect(fixture.componentInstance.unreadCount).toBe(1);

    fixture.componentInstance.markRead(notification);
    http.expectOne('/yall/notifications/5/read').flush(null);
    fixture.detectChanges();
    expect(fixture.componentInstance.unreadCount).toBe(0);
    expect(fixture.nativeElement.querySelector('.notification-badge.fading')).not.toBeNull();
    fixture.destroy();
  });

  it('marks existing notifications read on open once, and keeps newer arrivals unread', () => {
    const fixture = TestBed.createComponent(NotificationCenter);
    fixture.detectChanges();
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [notification], unreadCount: 1, hasMore: false, realTimeEnabled: true,
    });
    const component = fixture.componentInstance;
    component.toggle();
    component.markAllRead();
    notifications$.next({ ...notification, id: 6, eventId: 'trade-event-6', occurredAt: '2026-12-01T11:00:00Z' });
    http.expectOne('/yall/notifications/read-all?throughId=5').flush(null);
    fixture.detectChanges();

    expect(component.unreadCount).toBe(1);
    expect(component.notifications).toHaveLength(2);
    expect(component.notifications.find(item => item.id === 5)?.readAt).not.toBeNull();
    component.toggle();
    component.toggle();
    http.expectOne('/yall/notifications/read-all?throughId=6').flush(null);
    expect(component.unreadCount).toBe(0);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('All caught up');
    fixture.destroy();
  });

  it('reconciles with the server when marking read fails', () => {
    const fixture = TestBed.createComponent(NotificationCenter);
    fixture.detectChanges();
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [notification], unreadCount: 1, hasMore: false, realTimeEnabled: true,
    });
    fixture.componentInstance.toggle();
    http.expectOne('/yall/notifications/read-all?throughId=5').flush('', { status: 500, statusText: 'Error' });
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [notification], unreadCount: 1, hasMore: false, realTimeEnabled: true,
    });
    expect(fixture.componentInstance.unreadCount).toBe(1);
    fixture.destroy();
  });

  it('reports the unavailable real-time state without fabricating notifications', () => {
    const fixture = TestBed.createComponent(NotificationCenter);
    fixture.detectChanges();
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [], unreadCount: 0, hasMore: false, realTimeEnabled: false,
    });
    fixture.componentInstance.toggle();
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Real-time trade notifications are unavailable');
    expect(fixture.componentInstance.notifications).toEqual([]);
    fixture.destroy();
  });

  it('hides an empty unread badge and caps large counts at 99+', () => {
    const fixture = TestBed.createComponent(NotificationCenter);
    fixture.detectChanges();
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [], unreadCount: 0, hasMore: false, realTimeEnabled: true,
    });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.notification-badge')).toBeNull();

    // Component is OnPush, so drive the count through a server refresh rather than mutating the field.
    realtime.reconnected$.next();
    http.expectOne('/yall/notifications?page=0&pageSize=20').flush({
      notifications: [], unreadCount: 100, hasMore: false, realTimeEnabled: true,
    });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.notification-badge')?.textContent.trim()).toBe('99+');
    fixture.destroy();
  });
});
