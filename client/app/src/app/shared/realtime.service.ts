import { Injectable, InjectionToken, inject, signal } from '@angular/core';
import { Client, IFrame, IMessage, StompConfig, StompSubscription, TickerStrategy } from '@stomp/stompjs';
import { Observable, Subject } from 'rxjs';
import type { HomeData } from '../auth/home.service';
import type { PortfolioPosition } from '../auth/portfolio.service';

export interface PriceTick {
  symbol: string;
  price: number;
  bid: number | null;
  ask: number | null;
  volume: number | null;
  seq: number;
  ts: string;
}

export interface OrderUpdate {
  clientOrderId: string | null;
  orderId: string;
  status: string;
  side: 'BUY' | 'SELL';
  orderType?: 'MARKET' | 'LIMIT';
  limitPrice?: number | null;
  symbol: string;
  quantity: number;
  unitPrice: number | null;
  totalAmount: number | null;
  executedAt: string | null;
}

export interface IndexQuote {
  name: string; symbol: string; proxySymbol: string; proxy: boolean;
  value: number | null; previousClose: number | null; change: number | null; changePercent: number | null;
  status: 'OPEN' | 'CLOSED' | 'UNAVAILABLE'; stale: boolean; asOf: string | null;
}
export interface MarketIndices { marketStatus: 'OPEN' | 'CLOSED'; source: string; indices: IndexQuote[]; ticker?: IndexQuote[]; updatedAt: string | null }

export interface PositionUpdate { symbol: string; side: 'BUY' | 'SELL'; ts: string }
export interface InsightsUpdate { type: 'INSIGHTS_UPDATED'; computedAt: string; newCount: number; trigger: string }
export interface RealtimeError { code: string; message: string; clientOrderId: string | null }
export interface PlaceOrderCommand {
  clientOrderId: string;
  side: 'BUY' | 'SELL';
  symbol: string;
  quantity: number;
  orderType?: 'MARKET' | 'LIMIT';
  limitPrice?: number | null;
}
export interface TradeActivityUpdate {
  eventId: string;
  eventType: 'TRADE_EXECUTED';
  schemaVersion: number;
  tradeId: number;
  orderId: number;
  accountId: number;
  userId: number;
  stockSymbol: string;
  tradeType: 'BUY' | 'SELL';
  quantity: number;
  executionPrice: number;
  totalAmount: number;
  currency: string;
  executionTimestamp: string;
  correlationId: string;
  orderType?: 'MARKET' | 'LIMIT';
  limitPrice?: number | null;
}

export interface AdminMetricsSnapshot {
  version: number;
  generatedAt: string;
  activeUsers: number;
  activeUsersYesterday: number;
  ordersToday: number;
  ordersYesterday: number;
  tradingVolumeToday: number;
  tradingVolumeYesterday: number;
  openAlerts: number;
}

export interface PortfolioSnapshot {
  eventId: string;
  accountId: number;
  generatedAt: string;
  account: HomeData;
  positions: PortfolioPosition[];
}

export interface TradeInsight {
  eventId: string;
  message: string;
  generatedAt: string;
}

export interface TradeNotification {
  id: number;
  eventId: string;
  tradeId: number;
  orderId: number;
  title: string;
  message: string;
  symbol: string;
  companyName: string | null;
  transactionType: 'BUY' | 'SELL';
  quantity: number;
  executionPrice: number;
  totalValue: number;
  currency: string;
  occurredAt: string;
  readAt: string | null;
}

/** `connecting` before the first connect, `reconnecting` for the first 30 s of an outage, then `offline`. */
export type ConnectionState = 'connecting' | 'live' | 'reconnecting' | 'offline';

/** The slice of the stompjs Client this service uses; tests supply a fake. */
export interface StompClientLike {
  activate(): void;
  deactivate(): Promise<void> | void;
  subscribe(destination: string, callback: (message: IMessage) => void): StompSubscription;
  publish(params: { destination: string; body: string }): void;
  reconnectDelay: number;
}

export type StompFactory = (config: StompConfig) => StompClientLike;

export const STOMP_FACTORY = new InjectionToken<StompFactory>('STOMP_FACTORY', {
  providedIn: 'root',
  factory: () => config => new Client(config),
});

export const OFFLINE_AFTER_MS = 30_000;
const BASE_DELAY_MS = 1_000;
const MAX_DELAY_MS = 30_000;
const HEARTBEAT_MS = 10_000;
const CONNECTION_TIMEOUT_MS = 10_000;
/** A short outage is not worth announcing. */
export const STALE_AFTER_MS = 3_000;
/** A tab hidden this long may have missed pushes (browsers throttle background timers), so screens refetch on return. */
export const HIDDEN_RESYNC_MS = 30_000;
const TOKEN_SKEW_MS = 5_000;

/** The `exp` claim in ms, or null when the token is not a decodable JWT (the server stays the authority). */
function tokenExpiry(token: string): number | null {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const exp = (JSON.parse(atob(payload)) as { exp?: unknown }).exp;
    return typeof exp === 'number' ? exp * 1000 : null;
  } catch {
    return null;
  }
}

interface TopicEntry {
  refs: number;
  subject: Subject<PriceTick>;
  subscription?: StompSubscription;
  lastSeq: number;
  lastTs: number;
}

/** One shared STOMP connection: ref-counted price topics, user queues, reconnect with backoff. */
@Injectable({ providedIn: 'root' })
export class RealtimeService {
  private readonly factory = inject(STOMP_FACTORY);

  readonly state = signal<ConnectionState>('connecting');
  /** True only once an outage has lasted STALE_AFTER_MS, so the UI can show a subtle stale-data hint. */
  readonly stale = signal(false);
  /** Timestamp of the latest accepted STOMP update; retained while disconnected to identify stale data. */
  readonly lastUpdateAt = signal<number | null>(null);
  readonly orders$ = new Subject<OrderUpdate>();
  readonly positions$ = new Subject<PositionUpdate>();
  readonly insightsUpdated$ = new Subject<InsightsUpdate>();
  readonly marketIndices$ = new Subject<MarketIndices>();
  readonly errors$ = new Subject<RealtimeError>();
  readonly portfolioSnapshots$ = new Subject<PortfolioSnapshot>();
  readonly insights$ = new Subject<TradeInsight>();
  readonly notifications$ = new Subject<TradeNotification>();
  private readonly adminTradesSubject = new Subject<TradeActivityUpdate>();
  private readonly adminMetricsSubject = new Subject<AdminMetricsSnapshot>();
  /** Emits after every reconnect so screens can refetch snapshots and fill the gap. */
  readonly reconnected$ = new Subject<void>();

  private client?: StompClientLike;
  private readonly topics = new Map<string, TopicEntry>();
  private attempts = 0;
  private hasConnected = false;
  private stopping = false;
  private offlineTimer?: ReturnType<typeof setTimeout>;
  private staleTimer?: ReturnType<typeof setTimeout>;
  private generation = 0;
  private lossHandled = false;
  private hiddenAt?: number;
  private adminTradeRefs = 0;
  private adminTradeSubscription?: StompSubscription;
  private adminMetricRefs = 0;
  private adminMetricSubscription?: StompSubscription;
  private readonly portfolioEventIds = new Set<string>();
  private readonly insightEventIds = new Set<string>();
  private readonly notificationEventIds = new Set<string>();
  private latestPortfolioTimestamp = 0;

  constructor() {
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', () => this.onVisibilityChange());
    }
  }

  prices(symbol: string): Observable<PriceTick> {
    return new Observable<PriceTick>(subscriber => {
      this.ensureConnected();
      let entry = this.topics.get(symbol);
      if (!entry) {
        entry = { refs: 0, subject: new Subject<PriceTick>(), lastSeq: 0, lastTs: 0 };
        this.topics.set(symbol, entry);
      }
      entry.refs++;
      const forward = entry.subject.subscribe(subscriber);
      if (this.state() === 'live') this.subscribeTopic(symbol, entry);
      return () => {
        forward.unsubscribe();
        if (--entry.refs === 0) {
          entry.subscription?.unsubscribe();
          this.topics.delete(symbol);
        }
      };
    });
  }

  /** Opens the shared connection without subscribing to a price topic. */
  connect(): void {
    this.ensureConnected();
  }

  /** Subscribes to the server-authorized admin feed and releases the STOMP subscription with the last listener. */
  adminTrades(): Observable<TradeActivityUpdate> {
    return new Observable<TradeActivityUpdate>(subscriber => {
      this.ensureConnected();
      const forwarding = this.adminTradesSubject.subscribe(subscriber);
      this.adminTradeRefs++;
      if (this.state() === 'live') this.subscribeAdminTrades();
      return () => {
        forwarding.unsubscribe();
        if (--this.adminTradeRefs === 0) {
          this.adminTradeSubscription?.unsubscribe();
          this.adminTradeSubscription = undefined;
        }
      };
    });
  }

  /** Admin-only metric snapshots; the STOMP subscription is released with the last listener. */
  adminMetrics(): Observable<AdminMetricsSnapshot> {
    return new Observable<AdminMetricsSnapshot>(subscriber => {
      this.ensureConnected();
      const forwarding = this.adminMetricsSubject.subscribe(subscriber);
      this.adminMetricRefs++;
      if (this.state() === 'live') this.subscribeAdminMetrics();
      return () => {
        forwarding.unsubscribe();
        if (--this.adminMetricRefs === 0) {
          this.adminMetricSubscription?.unsubscribe();
          this.adminMetricSubscription = undefined;
        }
      };
    });
  }

  /** Throws if the socket is not live; callers should disable order entry in that state. */
  placeOrder(command: PlaceOrderCommand): void {
    if (this.state() !== 'live' || !this.client) throw new Error('Not connected');
    this.client.publish({ destination: '/app/orders.place', body: JSON.stringify(command) });
  }

  disconnect(): void {
    this.stopping = true;
    this.generation++;
    clearTimeout(this.offlineTimer);
    void this.client?.deactivate();
    this.client = undefined;
    this.hasConnected = false;
    this.attempts = 0;
    this.forgetSubscriptions();
    this.setState('connecting');
  }

  /** The stored JWT unless it has already expired; a socket opened with an expired token is only rejected. */
  private currentToken(): string | null {
    const token = sessionStorage.getItem('token');
    if (!token) return null;
    const expiry = tokenExpiry(token);
    return expiry !== null && expiry <= Date.now() + TOKEN_SKEW_MS ? null : token;
  }

  private forgetSubscriptions(): void {
    this.topics.forEach(entry => { entry.subscription = undefined; });
    this.adminTradeSubscription = undefined;
    this.adminMetricSubscription = undefined;
  }

  /** Stops reconnecting outright (rejected or expired credentials); the user must sign in again. */
  private giveUp(): void {
    clearTimeout(this.offlineTimer);
    void this.client?.deactivate();
    this.client = undefined;
    this.forgetSubscriptions();
    this.setState('offline');
  }

  private setState(state: ConnectionState): void {
    this.state.set(state);
    if (state === 'live' || state === 'connecting') {
      clearTimeout(this.staleTimer);
      this.staleTimer = undefined;
      this.stale.set(false);
    } else if (state === 'offline') {
      clearTimeout(this.staleTimer);
      this.staleTimer = undefined;
      this.stale.set(true);
    } else if (!this.staleTimer && !this.stale()) {
      this.staleTimer = setTimeout(() => { this.staleTimer = undefined; this.stale.set(true); }, STALE_AFTER_MS);
    }
  }

  private onVisibilityChange(): void {
    if (document.visibilityState === 'hidden') {
      this.hiddenAt = Date.now();
      return;
    }
    const hiddenFor = this.hiddenAt === undefined ? 0 : Date.now() - this.hiddenAt;
    this.hiddenAt = undefined;
    if (this.client && this.state() === 'live' && hiddenFor >= HIDDEN_RESYNC_MS) this.reconnected$.next();
  }

  private ensureConnected(): void {
    if (this.client) return;
    if (!this.currentToken()) {
      if (sessionStorage.getItem('token')) this.setState('offline');
      return;
    }
    this.stopping = false;
    this.lossHandled = false;
    const generation = ++this.generation;
    const current = () => generation === this.generation;
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
    this.client = this.factory({
      brokerURL: `${scheme}://${location.host}/ws`,
      heartbeatIncoming: HEARTBEAT_MS,
      heartbeatOutgoing: HEARTBEAT_MS,
      // Background tabs throttle setInterval; a worker keeps outgoing heartbeats on time. Falls back to setInterval.
      heartbeatStrategy: TickerStrategy.Worker,
      connectionTimeout: CONNECTION_TIMEOUT_MS,
      reconnectDelay: BASE_DELAY_MS,
      beforeConnect: client => {
        if (!current()) return;
        this.lossHandled = false;
        // Read on every attempt so a renewed token is used and an expired one is never sent.
        const token = this.currentToken();
        if (!token) { this.giveUp(); return; }
        client.connectHeaders = { Authorization: `Bearer ${token}` };
      },
      onConnect: () => { if (current()) this.onConnect(); },
      onWebSocketClose: () => { if (current()) this.onLost(); },
      onStompError: (frame: IFrame) => { if (current()) this.onLost(frame); },
    });
    this.client.activate();
  }

  private onConnect(): void {
    const client = this.client;
    if (!client) return;
    clearTimeout(this.offlineTimer);
    this.attempts = 0;
    this.lossHandled = false;
    client.reconnectDelay = BASE_DELAY_MS;
    this.setState('live');
    console.info('[realtime] connected', { reconnect: this.hasConnected, priceTopics: this.topics.size });
    client.subscribe('/user/queue/orders', m => this.forward(m, this.orders$));
    client.subscribe('/user/queue/positions', m => this.forward(m, this.positions$));
    client.subscribe('/user/queue/errors', m => this.forward(m, this.errors$));
    client.subscribe('/user/queue/portfolio', m => this.receivePortfolioSnapshot(m));
    client.subscribe('/user/queue/insights', m => this.receiveInsight(m));
    client.subscribe('/user/queue/notifications', m => this.receiveNotification(m));
    client.subscribe('/topic/market.indices', m => this.forward(m, this.marketIndices$));
    if (this.adminTradeRefs > 0) this.subscribeAdminTrades();
    if (this.adminMetricRefs > 0) this.subscribeAdminMetrics();
    this.topics.forEach((entry, symbol) => {
      // A restarted server restarts its sequence numbers.
      entry.lastSeq = 0;
      entry.lastTs = 0;
      this.subscribeTopic(symbol, entry);
    });
    if (this.hasConnected) this.reconnected$.next();
    this.hasConnected = true;
  }

  private onLost(frame?: IFrame): void {
    if (this.stopping || !this.client) return;
    if (frame?.headers['message']?.toLowerCase().includes('authentication')) {
      // Retrying with a rejected token only repeats the failure, and the socket close that follows the ERROR
      // frame would otherwise re-arm stompjs's reconnect timer, so stop the client outright.
      this.giveUp();
      return;
    }
    // An ERROR frame is followed by a socket close; count that outage once so backoff does not double-step.
    if (this.lossHandled) return;
    this.lossHandled = true;
    console.warn('[realtime] connection lost', { attempt: this.attempts + 1, priceTopics: this.topics.size, frame: frame?.headers['message'] });
    this.forgetSubscriptions();
    // Half-jitter: the delay lands in [cap/2, cap], so clients dropped together do not reconnect together.
    const cap = Math.min(MAX_DELAY_MS, BASE_DELAY_MS * 2 ** this.attempts++);
    this.client.reconnectDelay = Math.round(cap / 2 + Math.random() * (cap / 2));
    if (this.state() === 'live' || this.state() === 'connecting') {
      this.setState('reconnecting');
      clearTimeout(this.offlineTimer);
      this.offlineTimer = setTimeout(() => this.setState('offline'), OFFLINE_AFTER_MS);
    }
  }

  private subscribeTopic(symbol: string, entry: TopicEntry): void {
    if (entry.subscription || !this.client) return;
    entry.subscription = this.client.subscribe(`/topic/prices.${symbol}`, message => {
      const tick = this.parse<PriceTick>(message);
      if (!tick || !Number.isFinite(tick.price) || !Number.isFinite(tick.seq)) return;
      const ts = Date.parse(tick.ts);
      if (!Number.isFinite(ts)) return;
      if (tick.seq <= entry.lastSeq || ts < entry.lastTs) return;
      entry.lastSeq = tick.seq;
      entry.lastTs = ts;
      this.lastUpdateAt.set(Date.now());
      entry.subject.next(tick);
    });
  }

  private subscribeAdminTrades(): void {
    if (this.adminTradeSubscription || !this.client || this.adminTradeRefs === 0) return;
    this.adminTradeSubscription = this.client.subscribe('/topic/admin/trades', message => {
      this.forward(message, this.adminTradesSubject);
    });
  }

  private subscribeAdminMetrics(): void {
    if (this.adminMetricSubscription || !this.client || this.adminMetricRefs === 0) return;
    this.adminMetricSubscription = this.client.subscribe('/topic/admin/metrics', message => {
      const snapshot = this.parse<AdminMetricsSnapshot>(message);
      if (snapshot && Number.isFinite(snapshot.version)) {
        this.lastUpdateAt.set(Date.now());
        this.adminMetricsSubject.next(snapshot);
      }
    });
  }

  private forward<T>(message: IMessage, subject: Subject<T>): void {
    const value = this.parse<T>(message);
    if (value) {
      this.lastUpdateAt.set(Date.now());
      subject.next(value);
    }
  }

  private receivePortfolioSnapshot(message: IMessage): void {
    const snapshot = this.parse<PortfolioSnapshot>(message);
    if (!snapshot || typeof snapshot.eventId !== 'string' || !snapshot.eventId
      || !Number.isSafeInteger(snapshot.accountId)
      || !Number.isFinite(Date.parse(snapshot.generatedAt))
      || !snapshot.account || typeof snapshot.account !== 'object' || Array.isArray(snapshot.account)
      || !Array.isArray(snapshot.positions)
      || this.portfolioEventIds.has(snapshot.eventId)) return;
    const timestamp = Date.parse(snapshot.generatedAt);
    if (timestamp < this.latestPortfolioTimestamp) return;
    this.latestPortfolioTimestamp = timestamp;
    this.remember(this.portfolioEventIds, snapshot.eventId);
    this.lastUpdateAt.set(Date.now());
    this.portfolioSnapshots$.next(snapshot);
  }

  private receiveInsight(message: IMessage): void {
    const payload = this.parse<TradeInsight | InsightsUpdate>(message);
    if (payload && (payload as InsightsUpdate).type === 'INSIGHTS_UPDATED') {
      this.lastUpdateAt.set(Date.now());
      this.insightsUpdated$.next(payload as InsightsUpdate);
      return;
    }
    const insight = payload as TradeInsight | null;
    if (!insight || typeof insight.eventId !== 'string' || !insight.eventId
      || typeof insight.message !== 'string' || !insight.message.trim()
      || !Number.isFinite(Date.parse(insight.generatedAt)) || this.insightEventIds.has(insight.eventId)) return;
    this.remember(this.insightEventIds, insight.eventId);
    this.lastUpdateAt.set(Date.now());
    this.insights$.next(insight);
  }

  private remember(seen: Set<string>, eventId: string): void {
    seen.add(eventId);
    if (seen.size > 1_000) {
      const oldest = seen.values().next().value;
      if (oldest) seen.delete(oldest);
    }
  }

  private receiveNotification(message: IMessage): void {
    const notification = this.parse<TradeNotification>(message);
    if (!notification || !Number.isSafeInteger(notification.id)
      || typeof notification.eventId !== 'string' || !notification.eventId
      || typeof notification.title !== 'string' || typeof notification.message !== 'string'
      || !Number.isFinite(Date.parse(notification.occurredAt))
      || this.notificationEventIds.has(notification.eventId)) return;
    this.remember(this.notificationEventIds, notification.eventId);
    this.lastUpdateAt.set(Date.now());
    this.notifications$.next(notification);
  }

  /** A malformed frame is dropped rather than thrown into stompjs's receive loop. */
  private parse<T>(message: IMessage): T | null {
    try {
      const value = JSON.parse(message.body) as T | null;
      return value && typeof value === 'object' ? value : null;
    } catch {
      return null;
    }
  }
}
