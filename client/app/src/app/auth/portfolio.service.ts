import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';

export interface PortfolioPosition {
  symbol: string;
  quantity: number;
  averagePrice: number;
}

export interface PortfolioResponse {
  positions: PortfolioPosition[];
}

@Injectable({ providedIn: 'root' })
export class PortfolioService {
  constructor(private http: HttpClient) {}

  load(): Observable<PortfolioResponse> {
    return this.http.get<PortfolioResponse>('/yall/portfolio');
  }
}