import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';

export interface DailyInstrumentActivity {
  date: string;
  executionCount: number;
}

export interface InstrumentActivitySeries {
  symbol: string;
  totalExecutions: number;
  points: DailyInstrumentActivity[];
}

export interface InstrumentActivityResponse {
  from: string;
  toExclusive: string;
  series: InstrumentActivitySeries[];
}

export interface RankedInstrument {
  rank: number;
  symbol: string;
  executionCount: number;
  buyCount: number;
  sellCount: number;
  sharePercent: number;
  previousExecutionCount: number;
  previousRank: number | null;
}

export interface InstrumentRankingResponse {
  from: string;
  toExclusive: string;
  previousFrom: string;
  totalExecutions: number;
  instruments: RankedInstrument[];
}

export interface RankedClass {
  rank: number;
  assetClass: string;
  executionCount: number;
  buyCount: number;
  sellCount: number;
  sharePercent: number;
  instrumentCount: number;
  topSymbol: string;
  previousExecutionCount: number;
}

export interface InstrumentClassResponse {
  from: string;
  toExclusive: string;
  previousFrom: string;
  totalExecutions: number;
  classes: RankedClass[];
}

export interface Segment {
  label: string;
  count: number;
  sharePercent: number;
}

export interface ClientSegmentsResponse {
  from: string;
  toExclusive: string;
  totalAccounts: number;
  activeTraders: number;
  totalOrders: number;
  averageOrdersPerTrader: number;
  accountSize: { proposedBands: boolean; bands: Segment[]; unavailable: number };
  engagement: Segment[];
  tradingActivity: Segment[];
  daily: { date: string; orders: number; activeTraders: number }[];
}

export type RangeDays = 1 | 7 | 30 | 180 | 365 | 1825;

export const RANGE_OPTIONS: { days: RangeDays; label: string; name: string; previous: string }[] = [
  { days: 1, label: '1D', name: 'Today', previous: 'yesterday' },
  { days: 7, label: '1W', name: 'Last 7 days', previous: 'the previous 7 days' },
  { days: 30, label: '1M', name: 'Last 30 days', previous: 'the previous 30 days' },
  { days: 180, label: '6M', name: 'Last 6 months', previous: 'the previous 6 months' },
  { days: 365, label: '1Y', name: 'Last year', previous: 'the previous year' },
  { days: 1825, label: '5Y', name: 'Last 5 years', previous: 'the previous 5 years' },
];

export type OrderStatus = 'EXECUTED' | 'PENDING' | 'REJECTED' | 'CANCELLED';

export interface ActivityLogEntry {
  id: number;
  username: string;
  side: 'BUY' | 'SELL';
  status: OrderStatus;
  orderType: 'MARKET' | 'LIMIT';
  limitPrice: number | null;
  symbol: string;
  quantity: number;
  unitPrice: number | null;
  totalValue: number | null;
  placedWhileClosed: boolean;
  rejectionReason: string | null;
  happenedAt: string;
}

/** Plain-language badge for an order outcome; `kind` drives the badge colour. */
export function activityBadge(entry: ActivityLogEntry): { label: string; kind: string } {
  switch (entry.status) {
    case 'EXECUTED': return { label: 'Filled', kind: 'filled' };
    case 'PENDING': return { label: 'Pending', kind: 'pending' };
    case 'REJECTED': return { label: 'Rejected', kind: 'rejected' };
    default: return { label: 'Cancelled', kind: 'cancelled' };
  }
}

/** One short sentence explaining what happened to the order and why. */
export function activityNote(entry: ActivityLogEntry): string {
  const limit = entry.orderType === 'LIMIT' && entry.limitPrice !== null ? ` at limit $${entry.limitPrice}` : '';
  switch (entry.status) {
    case 'EXECUTED': return entry.placedWhileClosed ? 'Placed while market closed, filled at open' : entry.orderType === 'LIMIT' ? `Limit order${limit} filled` : 'Market order filled';
    case 'PENDING': return entry.orderType === 'LIMIT' ? `Waiting for price${limit}` : 'Placed while market closed, waiting for open';
    case 'REJECTED': return entry.rejectionReason ?? 'Order could not be filled';
    default: return 'Cancelled before it filled';
  }
}

export interface ActivityLogResponse {
  entries: ActivityLogEntry[];
  nextBeforeId: number | null;
}

/** Reshapes daily client activity into the series format the trend chart draws. */
export function clientTrend(data: ClientSegmentsResponse | null): InstrumentActivityResponse | null {
  if (!data?.daily.length) return null;
  return {
    from: data.from,
    toExclusive: data.toExclusive,
    series: [
      {
        symbol: 'Orders',
        totalExecutions: data.totalOrders,
        points: data.daily.map(day => ({ date: day.date, executionCount: day.orders })),
      },
      {
        symbol: 'Active traders',
        totalExecutions: data.activeTraders,
        points: data.daily.map(day => ({ date: day.date, executionCount: day.activeTraders })),
      },
    ],
  };
}

@Injectable({ providedIn: 'root' })
export class AnalystAnalyticsService {
  constructor(private readonly http: HttpClient) {}

  instrumentActivity(days: RangeDays): Observable<InstrumentActivityResponse> {
    return this.http.get<InstrumentActivityResponse>('/yall/analytics/instrument-activity', {
      params: { days },
    });
  }

  instrumentRanking(days: RangeDays): Observable<InstrumentRankingResponse> {
    return this.http.get<InstrumentRankingResponse>('/yall/analytics/instrument-ranking', {
      params: { days },
    });
  }

  instrumentClasses(days: RangeDays): Observable<InstrumentClassResponse> {
    return this.http.get<InstrumentClassResponse>('/yall/analytics/instrument-classes', {
      params: { days },
    });
  }

  clientSegments(days: RangeDays): Observable<ClientSegmentsResponse> {
    return this.http.get<ClientSegmentsResponse>('/yall/analytics/client-segments', {
      params: { days },
    });
  }

  activityLog(limit: number, beforeId?: number): Observable<ActivityLogResponse> {
    const params: Record<string, number> = { limit };
    if (beforeId !== undefined) params['beforeId'] = beforeId;
    return this.http.get<ActivityLogResponse>('/yall/analytics/activity-log', { params });
  }
}
