// Every signed-in role uses the same Angular dashboard and portfolio pages.
import { Routes } from '@angular/router';
import { Login } from './login/login';
import { ClientDashboard } from './dashboards/client-dashboard';
import { authGuard, clientWorkspaceGuard, roleGuard } from './auth/auth.guard';
import { AppLayout } from './shared/app-layout';

export const routes: Routes = [
  { path: 'login', component: Login },
  { path: 'register', loadComponent: () => import('./register/register').then(module => module.Register) },
  {
    // Authenticated pages share one layout so the header is identical everywhere.
    path: '',
    component: AppLayout,
    canActivate: [authGuard],
    children: [
      { path: 'dashboard', component: ClientDashboard, canActivate: [clientWorkspaceGuard] },
      { path: 'admin', loadComponent: () => import('./dashboards/admin-dashboard').then(module => module.AdminDashboard), canActivate: [roleGuard('ADMIN')] },
      { path: 'admin/clients', loadComponent: () => import('./dashboards/admin-clients').then(module => module.AdminClients), canActivate: [roleGuard('ADMIN')] },
      { path: 'admin/clients/:username/positions', data: { kind: 'positions' }, loadComponent: () => import('./dashboards/admin-client-list').then(module => module.AdminClientList), canActivate: [roleGuard('ADMIN')] },
      { path: 'admin/clients/:username/orders', data: { kind: 'orders' }, loadComponent: () => import('./dashboards/admin-client-list').then(module => module.AdminClientList), canActivate: [roleGuard('ADMIN')] },
      { path: 'admin/clients/:username', component: ClientDashboard, canActivate: [roleGuard('ADMIN')] },
      { path: 'admin/orders', loadComponent: () => import('./dashboards/admin-order-lookup').then(module => module.AdminOrderLookup), canActivate: [roleGuard('ADMIN')] },
      { path: 'admin/orders/:orderId', loadComponent: () => import('./dashboards/admin-order-detail').then(module => module.AdminOrderDetail), canActivate: [roleGuard('ADMIN')] },
      { path: 'analyst/instruments', loadComponent: () => import('./dashboards/analyst-instruments').then(module => module.AnalystInstruments), canActivate: [roleGuard('ANALYST')] },
      { path: 'analyst/activity', loadComponent: () => import('./dashboards/analyst-activity').then(module => module.AnalystActivity), canActivate: [roleGuard('ANALYST')] },
      { path: 'analyst/clients', loadComponent: () => import('./dashboards/analyst-clients').then(module => module.AnalystClients), canActivate: [roleGuard('ANALYST')] },
      { path: 'analyst', loadComponent: () => import('./dashboards/analyst-dashboard').then(module => module.AnalystDashboard), canActivate: [roleGuard('ANALYST')] },
      { path: 'stocks/:symbol', loadComponent: () => import('./stocks/stock-details').then(module => module.StockDetails), canActivate: [clientWorkspaceGuard] },
      { path: 'account', loadComponent: () => import('./account/account').then(module => module.Account) },
      { path: 'insights', loadComponent: () => import('./insights/insights-page').then(module => module.InsightsPage), canActivate: [clientWorkspaceGuard] },
      { path: 'settings', loadComponent: () => import('./settings/settings').then(module => module.Settings) },
      { path: 'portfolio', loadComponent: () => import('./dashboards/client-portfolio').then(module => module.ClientPortfolio), canActivate: [clientWorkspaceGuard] },
      { path: 'orders', loadComponent: () => import('./orders/order-ticket').then(module => module.OrderTicket), canActivate: [clientWorkspaceGuard] },
      { path: 'orders/history', loadComponent: () => import('./orders/order-history').then(module => module.OrderHistory), canActivate: [clientWorkspaceGuard] },
      { path: 'orders/review', loadComponent: () => import('./orders/order-review').then(module => module.OrderReview), canActivate: [clientWorkspaceGuard] },
      { path: 'orders/confirmation', loadComponent: () => import('./orders/order-confirmation').then(module => module.OrderConfirmationPage), canActivate: [clientWorkspaceGuard] },
    ],
  },
  { path: 'client', redirectTo: 'dashboard' },
  { path: 'client/portfolio', redirectTo: 'portfolio' },
  { path: 'trading-ops', redirectTo: 'dashboard' },
  { path: '**', redirectTo: 'login' },
];
