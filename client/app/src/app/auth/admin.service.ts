import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';
import { OrderAttributeFilters, OrderHistoryPage } from '../orders/order-history.service';
import type { AdminMetricsSnapshot } from '../shared/realtime.service';
import { HomeChartHistory, HomeData } from './home.service';

export interface AdminClient {
  username: string;
}

export interface AdminClientAccount {
  username: string;
  accountNumber: string;
  status: 'ACTIVE' | 'DISABLED';
}

export interface AdminClientProfile {
  username: string;
  email: string;
  dateOfBirth: string | null;
  citizenshipStatus: string | null;
  streetAddress: string | null;
  city: string | null;
  state: string | null;
  zipCode: string | null;
}

export interface AdminOrderDetails {
  username: string;
  orderId: number;
  side: 'BUY' | 'SELL';
  orderType: 'MARKET' | 'LIMIT';
  limitPrice: number | null;
  status: string;
  symbol: string;
  quantity: number;
  unitPrice: number | null;
  totalAmount: number | null;
  submittedAt: string;
  executedAt: string | null;
  rejectionCode: string | null;
  rejectionReason: string | null;
  statusChangedAt?: string | null;
  settledAt?: string | null;
  settled?: boolean;
}

export interface AdminDashboardMetrics {
  activeUsers: number;
  activeUsersYesterday: number;
  ordersToday: number;
  ordersYesterday: number;
  tradingVolumeToday: number;
  tradingVolumeYesterday: number;
}

export type VolumeRange = '1D' | '7D' | '1M';

export interface AdminVolumePoint {
  start: string;
  volume: number;
}

export interface AdminAlert {
  severity: 'CRITICAL' | 'WARNING' | 'INFO';
  title: string;
  detail: string;
  occurredAt: string;
}

export interface AdminTrade {
  tradeId: number;
  orderId: number | null;
  accountId: number;
  userId: number;
  tradeType: 'BUY' | 'SELL';
  stockSymbol: string;
  quantity: number;
  executionPrice: number;
  totalAmount: number;
  currency: string;
  executionTimestamp: string;
  status: string;
  settledAt?: string | null;
  orderType: 'MARKET' | 'LIMIT';
  limitPrice: number | null;
}

export interface AdminLimitOrder {
  username: string;
  orderId: number;
  side: 'BUY' | 'SELL';
  symbol: string;
  quantity: number;
  limitPrice: number;
  status: 'PENDING';
  submittedAt: string;
}

@Injectable({ providedIn: 'root' })
export class AdminService {
  constructor(private readonly http: HttpClient) {}

  loadDashboardMetrics(): Observable<AdminDashboardMetrics> {
    return this.http.get<AdminDashboardMetrics>('/yall/admin/metrics');
  }

  loadMetricsSnapshot(): Observable<AdminMetricsSnapshot> {
    return this.http.get<AdminMetricsSnapshot>('/yall/admin/metrics/snapshot');
  }

  loadAlerts(): Observable<AdminAlert[]> {
    return this.http.get<AdminAlert[]>('/yall/admin/alerts');
  }

  loadRecentTrades(): Observable<AdminTrade[]> {
    return this.http.get<AdminTrade[]>('/yall/admin/trades');
  }

  loadOpenLimitOrders(): Observable<AdminLimitOrder[]> {
    return this.http.get<AdminLimitOrder[]>('/yall/admin/orders/open-limit');
  }

  loadVolumeHistory(range: VolumeRange): Observable<AdminVolumePoint[]> {
    return this.http.get<AdminVolumePoint[]>('/yall/admin/volume', { params: { range } });
  }

  searchClients(query = ''): Observable<AdminClient[]> {
    const params = new HttpParams().set('query', query);
    return this.http.get<AdminClient[]>('/yall/admin/clients', { params });
  }

  loadClientHome(username: string, includeChartHistory = true, positionLimit?: number): Observable<HomeData> {
    const params: Record<string, boolean | number> = {};
    if (!includeChartHistory) params['includeChartHistory'] = false;
    if (positionLimit) params['positionLimit'] = positionLimit;
    const options = { params };
    return this.http.get<HomeData>(`/yall/admin/clients/${encodeURIComponent(username)}/home`, options);
  }

  loadClientChartHistory(username: string, range: string): Observable<HomeChartHistory> {
    return this.http.get<HomeChartHistory>(
      `/yall/admin/clients/${encodeURIComponent(username)}/chart-history`,
      { params: { range } },
    );
  }

  loadClientOrders(username: string, page: number, filters: Partial<OrderAttributeFilters> = {}): Observable<OrderHistoryPage> {
    let params = new HttpParams().set('page', page);
    if (filters.symbol?.trim()) params = params.set('symbol', filters.symbol.trim());
    if (filters.side && filters.side !== 'ALL') params = params.set('side', filters.side);
    if (filters.instrumentType) params = params.set('instrumentType', filters.instrumentType);
    return this.http.get<OrderHistoryPage>(
      `/yall/admin/clients/${encodeURIComponent(username)}/orders/history`,
      { params },
    );
  }

  findOrder(orderId: number): Observable<AdminOrderDetails> {
    return this.http.get<AdminOrderDetails>(`/yall/admin/orders/${orderId}`);
  }

  loadClientAccount(username: string): Observable<AdminClientAccount> {
    return this.http.get<AdminClientAccount>(`/yall/admin/clients/${encodeURIComponent(username)}/account`);
  }

  loadClientProfile(username: string): Observable<AdminClientProfile> {
    return this.http.get<AdminClientProfile>(`/yall/admin/clients/${encodeURIComponent(username)}/profile`);
  }

  setClientAccountDisabled(username: string, disabled: boolean): Observable<AdminClientAccount> {
    return this.http.put<AdminClientAccount>(
      `/yall/admin/clients/${encodeURIComponent(username)}/account/status`,
      { disabled },
    );
  }
}
