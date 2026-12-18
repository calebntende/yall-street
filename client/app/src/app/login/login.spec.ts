import { Component } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthResponse, AuthService, Role } from '../auth/auth.service';
import { Login } from './login';

@Component({ template: 'Registration page' })
class RegistrationPage {}

describe('Login role routing', () => {
  let fixture: ComponentFixture<Login>;
  let login: ReturnType<typeof TestBed.createComponent<Login>>['componentInstance'];
  let navigateByUrl: ReturnType<typeof vi.fn>;
  let responseRole: Role;

  beforeEach(() => {
    responseRole = 'CLIENT';
    const auth = {
      login: vi.fn(() => of({
        token: 'token',
        expiresAt: '',
        user: { username: 'demo', email: 'demo@example.com', role: responseRole, lastLoginAt: null },
      } satisfies AuthResponse)),
    };
    TestBed.configureTestingModule({
      imports: [Login],
      providers: [
        provideRouter([{ path: 'register', component: RegistrationPage }]),
        { provide: AuthService, useValue: auth },
      ],
    });
    const router = TestBed.inject(Router);
    navigateByUrl = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    fixture = TestBed.createComponent(Login);
    login = fixture.componentInstance;
  });

  afterEach(() => TestBed.resetTestingModule());

  it('sends analysts to their dashboard', () => {
    responseRole = 'ANALYST';
    login.submit();
    expect(navigateByUrl).toHaveBeenCalledWith('/analyst');
  });

  it('sends administrators to the admin dashboard', () => {
    responseRole = 'ADMIN';
    login.submit();
    expect(navigateByUrl).toHaveBeenCalledWith('/admin');
  });

  it.each(['CLIENT', 'TRADING_OPS'] as const)('sends %s users to the client dashboard', role => {
    responseRole = role;
    login.submit();
    expect(navigateByUrl).toHaveBeenCalledWith('/dashboard');
  });

  it('opens the registration page directly from the sign-in page', async () => {
    navigateByUrl.mockRestore();
    fixture.detectChanges();

    const link = fixture.nativeElement.querySelector('a[routerLink="/register"]') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe('/register');
    link.click();
    await fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/register');
  });
});
