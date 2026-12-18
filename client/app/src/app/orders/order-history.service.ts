import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';

export type OrderHistoryStatus = 'ALL' | 'PENDING' | 'EXECUTED' | 'REJECTED' | 'CANCELLED';

export interface OrderHistoryRecord {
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
  notes: string | null;
  statusChangedAt?: string | null;
  settledAt?: string | null;
  settled?: boolean;
}

export interface OrderHistoryPage {
  content: OrderHistoryRecord[];
  page: number;
  pageSize: number;
  totalPages: number;
  totalElements: number;
}

export type OrderSideFilter = 'ALL' | 'BUY' | 'SELL';

export interface OrderAttributeFilters {
  symbol: string;
  side: OrderSideFilter;
  instrumentType: string;
}

export const INSTRUMENT_TYPES = ['Equity', 'ETF', 'Crypto'];

export interface OrderHistoryFilters extends Partial<OrderAttributeFilters> {
  page: number;
  pageSize: number;
  status: OrderHistoryStatus;
  startDate: string;
  endDate: string;
}

@Injectable({ providedIn: 'root' })
export class OrderHistoryService {
  constructor(private readonly http: HttpClient) {}

  load(filters: OrderHistoryFilters): Observable<OrderHistoryPage> {
    let params = new HttpParams()
      .set('page', filters.page)
      .set('pageSize', filters.pageSize)
      .set('status', filters.status);
    if (filters.startDate) params = params.set('startDate', filters.startDate);
    if (filters.endDate) params = params.set('endDate', filters.endDate);
    if (filters.symbol?.trim()) params = params.set('symbol', filters.symbol.trim());
    if (filters.side && filters.side !== 'ALL') params = params.set('side', filters.side);
    if (filters.instrumentType) params = params.set('instrumentType', filters.instrumentType);
    return this.http.get<OrderHistoryPage>('/yall/orders/history', { params });
  }

  saveNotes(orderId: number, notes: string): Observable<OrderHistoryRecord> {
    return this.http.patch<OrderHistoryRecord>(`/yall/orders/${orderId}/note`, { notes });
  }

  cancel(orderId: number): Observable<OrderHistoryRecord> {
    return this.http.post<OrderHistoryRecord>(`/yall/orders/${orderId}/cancel`, {});
  }
}
