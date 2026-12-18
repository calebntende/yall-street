// AUTH SERVICE: talks to the server's login/logout and remembers who is signed in.
// The JWT is kept in sessionStorage (cleared when the browser tab closes).
import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, tap, timeout } from 'rxjs';
import { RealtimeService } from '../shared/realtime.service';
import { WatchlistService } from '../stocks/watchlist.service';

// The three roles (same names as the server's Role enum).
export type Role = 'CLIENT' | 'TRADING_OPS' | 'ANALYST' | 'ADMIN';

export interface User {
  username: string;
  email: string;
  role: Role;
  lastLoginAt: string | null;
}

/** Admins normally do not need a connection banner; Priya is identified by her authenticated login id. */
export function shouldShowRealtimeStatus(user: User | null): boolean {
  return user !== null && (user.role !== 'ADMIN' || user.username.toLowerCase() === 'priya');
}

// Shape of the server's login response.
export interface AuthResponse {
  token: string;
  expiresAt: string;
  user: User;
}

export interface RegisterProfile {
  citizenshipStatus?: string;
  streetAddress?: string;
  city?: string;
  state?: string;
  zipCode?: string;
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly realtime = inject(RealtimeService);
  private readonly watchlist = inject(WatchlistService);
  constructor(private http: HttpClient) {}

  // POST /yall/users/login. On success we save the token and user.
  login(username: string, password: string): Observable<AuthResponse> {
    return this.http
      .post<AuthResponse>('/yall/users/login', { username, password })
      .pipe(timeout({ first: 10000 }))
      .pipe(tap(res => {
        sessionStorage.setItem('token', res.token);
        sessionStorage.setItem('user', JSON.stringify(res.user));
        this.watchlist.load().subscribe({ error: () => undefined });
      }));
  }

  register(
    username: string,
    email: string,
    password: string,
    dateOfBirth: string,
    profile: RegisterProfile = {},
  ): Observable<User> {
    return this.http
      .post<User>('/yall/users/register', { username, email, password, dateOfBirth, ...profile })
      .pipe(timeout({ first: 15000 }));
  }

  // Tells the server to revoke the token, then forgets it locally.
  logout(): Observable<unknown> {
    return this.http.post('/yall/users/logout', {}).pipe(tap({
      next: () => this.clear(),
      error: () => this.clear(),
    }));
  }

  token(): string | null {
    return sessionStorage.getItem('token');
  }

  user(): User | null {
    const raw = sessionStorage.getItem('user');
    if (!raw) return null;
    try { return JSON.parse(raw) as User; }
    catch { this.clear(); return null; }
  }

  clearSession(): void { this.clear(); }

  private clear(): void {
    this.realtime.disconnect();
    this.watchlist.clear();
    sessionStorage.removeItem('token');
    sessionStorage.removeItem('user');
  }
}
