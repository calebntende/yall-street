import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable, tap } from 'rxjs';

export interface Position {
  symbol: string;
  quantity: number;
  averagePrice: number;
  currentPrice: number | null;
  marketValue: number | null;
  dailyChangePercent: number | null;
  priceAsOf: string | null;
}

export interface AccountValuePoint {
  recordedAt: string;
  cashBalance: number;
  equityValue: number;
  totalAccountValue: number;
}

export interface RecentTrade {
  id: number;
  side: 'BUY' | 'SELL';
  symbol: string;
  quantity: number;
  unitPrice: number;
  totalValue: number;
  executedAt: string;
}

export interface WatchlistItem {
  symbol: string;
  currentPrice: number | null;
  dailyChangePercent: number | null;
  status: string;
  priceAsOf?: string | null;
}

export interface HomeData {
  accountName: string;
  cashBalance: number;
  equityValue: number | null;
  currentTotalAccountValue: number | null;
  inceptionValue: number;
  valuationComplete: boolean;
  currentPositions: Position[];
  positionsTruncated: boolean;
  marketOpen: boolean;
  accountValueHistory: AccountValuePoint[];
  intradayAccountValueHistory: AccountValuePoint[];
  weeklyAccountValueHistory: AccountValuePoint[];
  weeklySessions: { open: string; close: string }[];
  marketSessionOpen: string;
  marketSessionClose: string;
  marketSessionTradingDay: boolean;
  marketSessionEarlyClose: boolean;
  previousCloseAccountValue: number | null;
  marketDataAsOf: string | null;
  recentTrades: RecentTrade[];
  marketCarousel: { code: string; name: string; value: number | null; change: number | null; status: string }[];
  watchlist: WatchlistItem[];
  todoMenu: { label: string; route: string }[];
}

export interface HomeChartHistory {
  range: string;
  points: AccountValuePoint[];
  sessions: { open: string; close: string }[];
}

@Injectable({ providedIn: 'root' })
export class HomeService {
  constructor(private http: HttpClient) {}

  /** Last successful response; lets views paint immediately while a refresh is in flight. */
  lastKnown: HomeData | null = null;

  load(includeChartHistory = true, positionLimit?: number): Observable<HomeData> {
    const params: Record<string, boolean | number> = {};
    if (!includeChartHistory) params['includeChartHistory'] = false;
    if (positionLimit != null) params['positionLimit'] = positionLimit;
    const options = Object.keys(params).length ? { params } : {};
    return this.http.get<HomeData>('/yall/home', options).pipe(tap(data => (this.lastKnown = data)));
  }

  chartHistory(range: string): Observable<HomeChartHistory> {
    return this.http.get<HomeChartHistory>('/yall/home/chart-history', { params: { range } });
  }
}
