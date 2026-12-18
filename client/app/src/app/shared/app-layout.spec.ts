import { Component } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { describe, expect, it } from 'vitest';
import { AppLayout } from './app-layout';

@Component({ template: '<main>page</main>' })
class Page {}

const TABS = ['Overview', 'Portfolio', 'Orders'];
const CASES: [string, string][] = [
  ['/dashboard', 'Overview'],
  ['/portfolio', 'Portfolio'],
  ['/orders', 'Orders'],
  ['/orders/history', 'Orders'],
  ['/orders/new', 'Orders'],
];

describe('AppLayout navigation', () => {
  for (const [url, active] of CASES) {
    it(`renders the primary tabs on ${url} with ${active} active`, async () => {
      TestBed.configureTestingModule({
        providers: [
          provideRouter([{ path: '', component: AppLayout, children: [{ path: '**', component: Page }] }]),
          provideHttpClient(),
          provideHttpClientTesting(),
        ],
      });
      const harness = await RouterTestingHarness.create();
      await harness.navigateByUrl(url);
      TestBed.inject(HttpTestingController).match(() => true);
      harness.detectChanges();

      const root = harness.routeNativeElement!.ownerDocument.body;
      const links = Array.from(root.querySelectorAll('.primary-nav a')) as HTMLElement[];
      expect(links.map(a => a.textContent?.trim())).toEqual(TABS);
      // The dashboard page renders its own search in its header; other pages get it from the sidebar.
      const hasSearch = !url.startsWith('/dashboard');
      expect(root.querySelector('input[placeholder="Search for tickers or companies"]') !== null).toBe(hasSearch);
      const current = links.filter(a => a.getAttribute('aria-current') === 'page').map(a => a.textContent?.trim());
      expect(current).toEqual([active]);
      expect(TestBed.inject(Router).url).toBe(url);
    });
  }
});
