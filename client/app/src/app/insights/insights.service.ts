import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { FeedQuery, InsightView, ModelInfo, NeuralView, Overview, Scenario, SimRequest, SimResponse } from './insights.models';

const BASE = '/yall/insights';

/** Friendly message for a failed insights call; 400 carries a server-side validation message, 429 means rate limited. */
export function insightsErrorMessage(error: unknown, fallback = 'Something went wrong. Please try again.'): string {
  const response = error as Partial<HttpErrorResponse> | null;
  if (response?.status === 429) return 'Too many simulations in a short time. Please wait a moment and try again.';
  if (response?.status === 400) {
    const message = (response.error as { message?: unknown } | null)?.message;
    return typeof message === 'string' && message ? message : 'The request was not valid.';
  }
  return fallback;
}

@Injectable({ providedIn: 'root' })
export class InsightsService {
  private readonly http = inject(HttpClient);

  overview(): Observable<Overview> {
    return this.http.get<Overview>(`${BASE}/overview`);
  }

  feed(query: FeedQuery = {}): Observable<InsightView[]> {
    let params = new HttpParams();
    if (query.category) params = params.set('category', query.category);
    if (query.severity) params = params.set('severity', query.severity);
    params = params.set('status', query.status ?? 'ACTIVE');
    return this.http.get<InsightView[]>(`${BASE}/feed`, { params });
  }

  markRead(id: number | string): Observable<InsightView> {
    return this.http.post<InsightView>(`${BASE}/${id}/read`, {});
  }

  dismiss(id: number | string): Observable<InsightView> {
    return this.http.post<InsightView>(`${BASE}/${id}/dismiss`, {});
  }

  neural(): Observable<{ computedAt: string; neural: NeuralView; model: ModelInfo }> {
    return this.http.get<{ computedAt: string; neural: NeuralView; model: ModelInfo }>(`${BASE}/neural`);
  }

  model(): Observable<ModelInfo> {
    return this.http.get<ModelInfo>(`${BASE}/model`);
  }

  scenarios(): Observable<Scenario[]> {
    return this.http.get<Scenario[]>(`${BASE}/simulate/scenarios`);
  }

  simulate(request: SimRequest): Observable<SimResponse> {
    return this.http.post<SimResponse>(`${BASE}/simulate`, request);
  }
}
