import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';
import { AdminService } from '../auth/admin.service';
import { AuthService } from '../auth/auth.service';
import { AdminClients } from '../dashboards/admin-clients';
import { AdminDashboard } from '../dashboards/admin-dashboard';
import { AdminOrderLookup } from '../dashboards/admin-order-lookup';
import { AppLayout } from './app-layout';
import { TopBar } from './top-bar';

@Component({ selector: 'app-top-bar', template: '' })
class TopBarStub {}

describe('AppLayout admin pages', () => {
  it.each(['admin', 'admin/clients', 'admin/orders'])('renders the top bar exactly once on /%s', async path => {
    TestBed.configureTestingModule({
      providers: [
        { provide: AdminService, useValue: new Proxy({}, { get: () => vi.fn(() => of([])) }) },
        { provide: AuthService, useValue: { clearSession: vi.fn(), user: () => null } },
        provideRouter([{
          path: '',
          component: AppLayout,
          children: [
            { path: 'admin', component: AdminDashboard },
            { path: 'admin/clients', component: AdminClients },
            { path: 'admin/orders', component: AdminOrderLookup },
          ],
        }]),
      ],
    });
    TestBed.overrideComponent(AppLayout, { remove: { imports: [TopBar] }, add: { imports: [TopBarStub] } });
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/' + path);
    harness.detectChanges();
    expect(harness.routeNativeElement!.ownerDocument.body.querySelectorAll('app-top-bar').length).toBe(1);
  });
});
