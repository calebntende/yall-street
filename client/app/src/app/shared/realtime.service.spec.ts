import { TestBed } from '@angular/core/testing';
import { IMessage, StompConfig, StompSubscription } from '@stomp/stompjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { HIDDEN_RESYNC_MS, OFFLINE_AFTER_MS, STALE_AFTER_MS, PriceTick, RealtimeService, STOMP_FACTORY, StompClientLike } from './realtime.service';

class FakeClient implements StompClientLike {
  reconnectDelay = 1000;
  activated = 0;
  published: { destination: string; body: string }[] = [];
  subs = new Map<string, { callback: (m: IMessage) => void; unsubscribe: ReturnType<typeof vi.fn> }>();
  constructor(readonly config: StompConfig) {}
  activate(): void { this.activated++; }
  deactivated = 0;
  deactivate(): void { this.deactivated++; }
  subscribe(destination: string, callback: (m: IMessage) => void): StompSubscription {
    const unsubscribe = vi.fn(() => { this.subs.delete(destination); });
    this.subs.set(destination, { callback, unsubscribe });
    return { id: destination, unsubscribe } as StompSubscription;
  }
  publish(params: { destination: string; body: string }): void { this.published.push(params); }
  push(destination: string, body: object): void { this.subs.get(destination)?.callback({ body: JSON.stringify(body) } as IMessage); }
}

const tick = (seq: number, price: number, ts = `2026-12-01T10:00:0${seq}Z`): PriceTick =>
  ({ symbol: 'AAPL', price, bid: null, ask: null, volume: null, seq, ts });

describe('RealtimeService', () => {
  let client: FakeClient;
  let service: RealtimeService;

  beforeEach(() => {
    vi.useFakeTimers();
    sessionStorage.setItem('token', 'jwt');
    TestBed.configureTestingModule({
      providers: [{ provide: STOMP_FACTORY, useValue: (config: StompConfig) => (client = new FakeClient(config)) }],
    });
    service = TestBed.inject(RealtimeService);
  });

  afterEach(() => {
    sessionStorage.clear();
    vi.useRealTimers();
  });

  const connect = () => client.config.onConnect!({} as never);
  const drop = () => client.config.onWebSocketClose!({} as never);
  /** stompjs runs beforeConnect before every attempt, including retries. */
  const attempt = () => client.config.beforeConnect!({ connectHeaders: {} } as never);
  const jwt = (expSeconds: number) => `h.${btoa(JSON.stringify({ exp: expSeconds }))}.s`;
  const setVisibility = (state: 'hidden' | 'visible') => {
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state);
    document.dispatchEvent(new Event('visibilitychange'));
  };

  it('connects once, authenticating with the stored token, and subscribes only after connect', () => {
    const seen: number[] = [];
    service.prices('AAPL').subscribe(t => seen.push(t.price));
    service.prices('MSFT').subscribe();
    expect(client.activated).toBe(1);
    expect(client.subs.size).toBe(0);
    const probe = { connectHeaders: {} as Record<string, string> };
    client.config.beforeConnect!(probe as never);
    expect(probe.connectHeaders['Authorization']).toBe('Bearer jwt');
    connect();
    expect(service.state()).toBe('live');
    expect([...client.subs.keys()]).toEqual(expect.arrayContaining(['/topic/prices.AAPL', '/topic/prices.MSFT', '/user/queue/orders']));
    client.push('/topic/prices.AAPL', tick(1, 10));
    expect(seen).toEqual([10]);
  });

  it('shares one STOMP subscription per symbol and releases it with the last subscriber', () => {
    const a = service.prices('AAPL').subscribe();
    connect();
    const b = service.prices('AAPL').subscribe();
    const topic = client.subs.get('/topic/prices.AAPL')!;
    expect(topic).toBeDefined();
    a.unsubscribe();
    expect(topic.unsubscribe).not.toHaveBeenCalled();
    b.unsubscribe();
    expect(topic.unsubscribe).toHaveBeenCalledTimes(1);
  });

  it('subscribes to the admin feed only while requested and resubscribes after reconnect', () => {
    const seen: number[] = [];
    const a = service.adminTrades().subscribe(trade => seen.push(trade.tradeId));
    connect();
    const b = service.adminTrades().subscribe();
    const destination = '/topic/admin/trades';
    const topic = client.subs.get(destination)!;
    expect(topic).toBeDefined();
    client.push(destination, { tradeId: 7 });
    expect(seen).toEqual([7]);

    a.unsubscribe();
    expect(topic.unsubscribe).not.toHaveBeenCalled();
    b.unsubscribe();
    expect(topic.unsubscribe).toHaveBeenCalledOnce();

    const c = service.adminTrades().subscribe();
    drop();
    client.subs.clear();
    connect();
    expect(client.subs.has(destination)).toBe(true);
    c.unsubscribe();
  });

  it('ignores ticks with an older or repeated seq', () => {
    const seen: number[] = [];
    service.prices('AAPL').subscribe(t => seen.push(t.price));
    connect();
    client.push('/topic/prices.AAPL', tick(2, 12));
    client.push('/topic/prices.AAPL', tick(1, 11));
    client.push('/topic/prices.AAPL', tick(2, 99));
    client.push('/topic/prices.AAPL', tick(3, 13));
    client.push('/topic/prices.AAPL', tick(4, 14, '2026-12-01T10:00:00Z'));
    expect(seen).toEqual([12, 13]);
  });

  it('backs off exponentially from a 1-second first attempt, resubscribes, resets sequence numbers and resyncs', () => {
    const seen: number[] = [];
    let resyncs = 0;
    service.reconnected$.subscribe(() => resyncs++);
    service.prices('AAPL').subscribe(t => seen.push(t.price));
    connect();
    client.push('/topic/prices.AAPL', tick(50, 10, '2026-12-01T10:00:50Z'));
    expect(resyncs).toBe(0);

    const random = vi.spyOn(Math, 'random').mockReturnValue(1);
    drop();
    expect(service.state()).toBe('reconnecting');
    expect(client.reconnectDelay).toBe(1000);
    attempt();
    drop();
    expect(client.reconnectDelay).toBe(2000);
    random.mockReturnValue(0);
    attempt();
    drop();
    expect(client.reconnectDelay).toBe(2000);
    random.mockRestore();
    client.subs.clear();

    connect();
    expect(service.state()).toBe('live');
    expect(client.reconnectDelay).toBe(1000);
    expect(resyncs).toBe(1);
    expect(client.subs.has('/topic/prices.AAPL')).toBe(true);
    client.push('/topic/prices.AAPL', tick(1, 20));
    expect(seen).toEqual([10, 20]);
  });

  it('goes offline after 30 seconds without a connection and recovers when it returns', () => {
    service.prices('AAPL').subscribe();
    connect();
    drop();
    vi.advanceTimersByTime(OFFLINE_AFTER_MS - 1);
    expect(service.state()).toBe('reconnecting');
    vi.advanceTimersByTime(1);
    expect(service.state()).toBe('offline');
    connect();
    expect(service.state()).toBe('live');
  });

  it('stops retrying and stays offline after the broker rejects authentication, even though the socket then closes', () => {
    service.prices('AAPL').subscribe();
    const rejected = client;
    rejected.config.onStompError!({ headers: { message: 'Authentication required' } } as never);
    drop();
    expect(service.state()).toBe('offline');
    expect(rejected.deactivated).toBe(1);
    vi.advanceTimersByTime(OFFLINE_AFTER_MS * 2);
    expect(service.state()).toBe('offline');
  });

  it('counts an ERROR frame followed by a socket close as one outage', () => {
    service.prices('AAPL').subscribe();
    connect();
    const random = vi.spyOn(Math, 'random').mockReturnValue(1);
    client.config.onStompError!({ headers: { message: 'broker unavailable' } } as never);
    drop();
    random.mockRestore();
    expect(client.reconnectDelay).toBe(1000);
  });

  it('never exceeds a 30 second reconnect delay', () => {
    service.prices('AAPL').subscribe();
    connect();
    const random = vi.spyOn(Math, 'random').mockReturnValue(1);
    for (let i = 0; i < 12; i++) { attempt(); drop(); expect(client.reconnectDelay).toBeLessThanOrEqual(30_000); }
    random.mockRestore();
    expect(client.reconnectDelay).toBeGreaterThanOrEqual(15_000);
  });

  it('uses the requested retry caps through the 30-second maximum', () => {
    service.prices('AAPL').subscribe();
    connect();
    const random = vi.spyOn(Math, 'random').mockReturnValue(1);
    const expected = [1_000, 2_000, 4_000, 8_000, 16_000, 30_000, 30_000];
    expected.forEach(delay => {
      attempt();
      drop();
      expect(client.reconnectDelay).toBe(delay);
    });
    random.mockRestore();
  });

  it.each([5, 15, 30, 60])('recovers after a %i-second interruption without refreshing the page', seconds => {
    service.prices('AAPL').subscribe();
    connect();
    drop();

    vi.advanceTimersByTime(seconds * 1_000);
    expect(service.state()).toBe(seconds >= OFFLINE_AFTER_MS / 1_000 ? 'offline' : 'reconnecting');

    attempt();
    connect();
    expect(service.state()).toBe('live');
    expect(client.subs.has('/topic/prices.AAPL')).toBe(true);
    expect(client.reconnectDelay).toBe(1_000);
  });

  it('negotiates matching heartbeats and prefers worker-based scheduling', () => {
    service.connect();
    expect(client.config.heartbeatIncoming).toBe(10_000);
    expect(client.config.heartbeatOutgoing).toBe(10_000);
    expect(client.config.heartbeatStrategy).toBe('worker');
  });

  it('keeps one client and no duplicate subscriptions across repeated connects, drops and page navigation', () => {
    service.prices('AAPL').subscribe().unsubscribe();
    const first = client;
    service.connect();
    const nav = service.prices('AAPL').subscribe();
    connect();
    drop(); attempt(); connect();
    drop(); attempt(); connect();
    expect(client).toBe(first);
    expect(first.activated).toBe(1);
    expect([...first.subs.keys()].filter(k => k === '/topic/prices.AAPL')).toHaveLength(1);
    nav.unsubscribe();
    service.prices('AAPL').subscribe();
    expect(first.subs.has('/topic/prices.AAPL')).toBe(true);
    expect(first.deactivated).toBe(0);
  });

  it('re-reads the token on every attempt and does not connect with an expired one', () => {
    sessionStorage.setItem('token', jwt(Math.floor(Date.now() / 1000) + 3600));
    service.prices('AAPL').subscribe();
    connect();
    drop();
    const renewed = jwt(Math.floor(Date.now() / 1000) + 7200);
    sessionStorage.setItem('token', renewed);
    const probe = { connectHeaders: {} as Record<string, string> };
    client.config.beforeConnect!(probe as never);
    expect(probe.connectHeaders['Authorization']).toBe(`Bearer ${renewed}`);

    drop();
    sessionStorage.setItem('token', jwt(Math.floor(Date.now() / 1000) - 10));
    const expired = { connectHeaders: {} as Record<string, string> };
    client.config.beforeConnect!(expired as never);
    expect(expired.connectHeaders['Authorization']).toBeUndefined();
    expect(service.state()).toBe('offline');
    expect(service.stale()).toBe(true);
  });

  it('shows the stale hint only after an outage lasts a few seconds', () => {
    service.prices('AAPL').subscribe();
    connect();
    drop();
    expect(service.stale()).toBe(false);
    vi.advanceTimersByTime(STALE_AFTER_MS);
    expect(service.stale()).toBe(true);
    connect();
    expect(service.stale()).toBe(false);
  });

  it('resyncs over REST when a tab returns after a long time in the background, but not after a short one', () => {
    let resyncs = 0;
    service.reconnected$.subscribe(() => resyncs++);
    service.prices('AAPL').subscribe();
    connect();
    setVisibility('hidden');
    vi.advanceTimersByTime(HIDDEN_RESYNC_MS - 1);
    setVisibility('visible');
    expect(resyncs).toBe(0);
    setVisibility('hidden');
    vi.advanceTimersByTime(HIDDEN_RESYNC_MS);
    setVisibility('visible');
    expect(resyncs).toBe(1);
    vi.restoreAllMocks();
  });

  it('does not reconnect after an explicit disconnect, and ignores late events from the old client', () => {
    service.prices('AAPL').subscribe();
    connect();
    const old = client;
    service.disconnect();
    expect(old.deactivated).toBe(1);
    old.config.onWebSocketClose!({} as never);
    old.config.onConnect!({} as never);
    expect(service.state()).toBe('connecting');
    sessionStorage.removeItem('token');
    service.connect();
    expect(client).toBe(old);
    expect(old.activated).toBe(1);
  });

  it('never replays an order after reconnecting', () => {
    service.prices('AAPL').subscribe();
    connect();
    service.placeOrder({ clientOrderId: 'c-1', side: 'BUY', symbol: 'AAPL', quantity: 1 });
    drop();
    expect(() => service.placeOrder({ clientOrderId: 'c-2', side: 'BUY', symbol: 'AAPL', quantity: 1 })).toThrow();
    attempt(); connect();
    expect(client.published).toHaveLength(1);
  });

  it('drops malformed frames without throwing or breaking later messages', () => {
    const seen: number[] = [];
    service.prices('AAPL').subscribe(t => seen.push(t.price));
    connect();
    const raw = (destination: string, body: string) => client.subs.get(destination)!.callback({ body } as IMessage);
    expect(() => raw('/topic/prices.AAPL', '{not json')).not.toThrow();
    expect(() => raw('/topic/prices.AAPL', JSON.stringify({ symbol: 'AAPL', price: 1 }))).not.toThrow();
    expect(() => raw('/topic/prices.AAPL', JSON.stringify({ ...tick(2, 11), ts: 'invalid' }))).not.toThrow();
    expect(() => raw('/user/queue/orders', 'oops')).not.toThrow();
    client.push('/topic/prices.AAPL', tick(1, 10));
    client.push('/topic/prices.AAPL', tick(2, 12));
    expect(seen).toEqual([10, 12]);
    expect(service.lastUpdateAt()).toBe(Date.now());
  });

  it('only sends order commands while live', () => {
    service.prices('AAPL').subscribe();
    const command = { clientOrderId: 'c-1', side: 'BUY' as const, symbol: 'AAPL', quantity: 1 };
    expect(() => service.placeOrder(command)).toThrow();
    connect();
    service.placeOrder(command);
    expect(client.published).toEqual([{ destination: '/app/orders.place', body: JSON.stringify(command) }]);
  });

  it('routes user queue messages to their streams', () => {
    const orders: string[] = [];
    const errors: string[] = [];
    const portfolioEvents: string[] = [];
    const insights: string[] = [];
    const notifications: string[] = [];
    service.orders$.subscribe(o => orders.push(o.orderId));
    service.errors$.subscribe(e => errors.push(e.code));
    service.portfolioSnapshots$.subscribe(snapshot => portfolioEvents.push(snapshot.eventId));
    service.insights$.subscribe(insight => insights.push(insight.message));
    service.notifications$.subscribe(notification => notifications.push(notification.eventId));
    service.prices('AAPL').subscribe();
    connect();
    client.push('/user/queue/orders', { orderId: '7' });
    client.push('/user/queue/errors', { code: 'INSUFFICIENT_FUNDS' });
    client.push('/user/queue/portfolio', {
      eventId: 'portfolio-1', accountId: 7, generatedAt: '2026-12-01T10:00:00Z', account: {}, positions: [],
    });
    client.push('/user/queue/insights', {
      eventId: 'insight-1', message: 'AAPL purchase completed.', generatedAt: '2026-12-01T10:00:00Z',
    });
    client.push('/user/queue/notifications', {
      id: 5, eventId: 'notification-1', tradeId: 7, orderId: 8, title: 'Purchase successful',
      message: 'Bought 2 shares of AAPL.', symbol: 'AAPL', companyName: 'Apple Inc.', transactionType: 'BUY', quantity: 2,
      executionPrice: 100, totalValue: 200, currency: 'USD', occurredAt: '2026-12-01T10:00:00Z',
      readAt: null,
    });
    expect(orders).toEqual(['7']);
    expect(errors).toEqual(['INSUFFICIENT_FUNDS']);
    expect(portfolioEvents).toEqual(['portfolio-1']);
    expect(insights).toEqual(['AAPL purchase completed.']);
    expect(notifications).toEqual(['notification-1']);
    expect(service.lastUpdateAt()).toBe(Date.now());
  });

  it('ignores duplicate insights and stale or duplicate portfolio snapshots', () => {
    const portfolioEvents: string[] = [];
    const insights: string[] = [];
    service.portfolioSnapshots$.subscribe(snapshot => portfolioEvents.push(snapshot.eventId));
    service.insights$.subscribe(insight => insights.push(insight.eventId));
    service.prices('AAPL').subscribe();
    connect();
    const pushSnapshot = (eventId: string, generatedAt: string) => client.push('/user/queue/portfolio', {
      eventId, accountId: 7, generatedAt, account: {}, positions: [],
    });
    pushSnapshot('new', '2026-12-01T10:00:02Z');
    pushSnapshot('new', '2026-12-01T10:00:02Z');
    pushSnapshot('old', '2026-12-01T10:00:01Z');
    client.push('/user/queue/insights', {
      eventId: 'same', message: 'Generated once.', generatedAt: '2026-12-01T10:00:00Z',
    });
    client.push('/user/queue/insights', {
      eventId: 'same', message: 'Generated once.', generatedAt: '2026-12-01T10:00:00Z',
    });
    expect(portfolioEvents).toEqual(['new']);
    expect(insights).toEqual(['same']);
  });

  it('routes insights queue messages to insights$', () => {
    const seen: number[] = [];
    service.insightsUpdated$.subscribe(u => seen.push(u.newCount));
    service.connect();
    connect();
    client.push('/user/queue/insights', { type: 'INSIGHTS_UPDATED', computedAt: '2026-12-07T10:00:00Z', newCount: 2, trigger: 'TRADE' });
    expect(seen).toEqual([2]);
  });
});
