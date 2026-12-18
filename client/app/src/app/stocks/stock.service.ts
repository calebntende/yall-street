import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, shareReplay } from 'rxjs';

export type StockRange = '1D' | '1W' | '1M' | '3M' | '6M' | '1Y' | '5Y' | '10Y' | 'ALL';

export interface StockDetail {
  symbol: string;
  companyName: string;
  exchange: string | null;
  currency: string;
  price: number;
  previousClose: number;
  change: number;
  changePercent: number | null;
  priceAsOf: string;
  marketOpen: boolean;
  dataSource: string;
  open: number | null;
  dayHigh: number | null;
  dayLow: number | null;
  week52High: number | null;
  week52Low: number | null;
  marketCap: number | null;
  peRatio: number | null;
  volume: number | null;
  dividendYield: number | null;
  quarterlyDividend: number | null;
  sessionOpen: string;
  sessionClose: string;
  cashBalance: number;
  sharesOwned: number;
}

export interface CompanySummary {
  symbol: string;
  name: string;
  exchange: string | null;
}

export interface StockHistoryPoint {
  timestamp: string;
  value: number;
}

export interface StockHistory {
  symbol: string;
  range: StockRange;
  dataSource: string;
  points: StockHistoryPoint[];
}

@Injectable({ providedIn: 'root' })
export class StockService {
  private readonly http = inject(HttpClient);

  private companyList?: Observable<CompanySummary[]>;

  companies(): Observable<CompanySummary[]> {
    this.companyList ??= this.http.get<CompanySummary[]>('/yall/stocks').pipe(shareReplay(1));
    return this.companyList;
  }

  detail(symbol: string): Observable<StockDetail> {
    return this.http.get<StockDetail>(`/yall/stocks/${encodeURIComponent(symbol)}`);
  }

  history(symbol: string, range: StockRange): Observable<StockHistory> {
    return this.http.get<StockHistory>(`/yall/stocks/${encodeURIComponent(symbol)}/history`, { params: { range } });
  }
}
