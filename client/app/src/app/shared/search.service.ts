import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface SearchResult {
  symbol: string;
  name: string;
  type: string | null;
  exchange: string | null;
}

export interface HighlightPart {
  text: string;
  match: boolean;
}

/** Splits `text` so the first case-insensitive occurrence of `query` can be rendered bold. */
export function highlight(text: string, query: string): HighlightPart[] {
  const needle = query.trim().toLowerCase();
  const index = needle ? text.toLowerCase().indexOf(needle) : -1;
  if (index < 0) return [{ text, match: false }];
  return [
    { text: text.slice(0, index), match: false },
    { text: text.slice(index, index + needle.length), match: true },
    { text: text.slice(index + needle.length), match: false },
  ].filter(part => part.text);
}

@Injectable({ providedIn: 'root' })
export class SearchService {
  private readonly http = inject(HttpClient);

  search(query: string, limit = 8): Observable<SearchResult[]> {
    const params = new HttpParams().set('q', query).set('limit', limit);
    return this.http.get<SearchResult[]>('/yall/search', { params });
  }
}
