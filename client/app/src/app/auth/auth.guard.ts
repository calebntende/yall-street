// AUTH INTERCEPTOR + ROUTE GUARD
// - authInterceptor: adds the bearer token header to every request once signed in.
// - roleGuard(role): only lets a signed-in user with that role open a page,
//   otherwise sends them back to the login page.
import { inject } from '@angular/core';
import { HttpInterceptorFn } from '@angular/common/http';
import { CanActivateFn, Router } from '@angular/router';
import { AuthService, Role } from './auth.service';

export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const token = inject(AuthService).token();
  const header = 'Bearer ' + token;
  return next(token ? req.clone({ setHeaders: { Authorization: header } }) : req);
};

export const roleGuard = (role: Role): CanActivateFn => () => {
  const auth = inject(AuthService);
  return auth.user()?.role === role ? true : inject(Router).createUrlTree(['/login']);
};

export const authGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.token() && auth.user() ? true : inject(Router).createUrlTree(['/login']);
};

export const clientWorkspaceGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const role = auth.user()?.role;
  return role && role !== 'ADMIN' ? true : inject(Router).createUrlTree(['/login']);
};
