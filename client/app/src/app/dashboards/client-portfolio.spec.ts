import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { EMPTY, of, Subject } from 'rxjs';
import { describe, expect, it } from 'vitest';
import { AuthService } from '../auth/auth.service';
import { PortfolioService } from '../auth/portfolio.service';
import { StockService } from '../stocks/stock.service';
import { ClientPortfolio } from './client-portfolio';
import { RealtimeService } from '../shared/realtime.service';

describe('ClientPortfolio position pagination', () => {
  it('shows five positions per page and navigates through the full list', () => {
    const positions = Array.from({ length: 7 }, (_, index) => ({
      symbol: `STK${index + 1}`,
      quantity: 1,
      averagePrice: 100,
    }));

    TestBed.configureTestingModule({
      imports: [ClientPortfolio],
      providers: [
        provideRouter([]),
        { provide: PortfolioService, useValue: { load: () => of({ positions }) } },
        { provide: StockService, useValue: {
          companies: () => of([]),
          detail: () => EMPTY,
          history: () => of({ points: [] }),
        } },
        { provide: AuthService, useValue: { clearSession: () => {}, logout: () => of(null) } },
        { provide: RealtimeService, useValue: {
          reconnected$: new Subject<void>(),
          portfolioSnapshots$: new Subject<void>(),
          positions$: new Subject<void>(),
          prices: () => new Subject(),
          connect: () => {},
        } },
      ],
    });

    const fixture = TestBed.createComponent(ClientPortfolio);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('.holding-item')).toHaveLength(5);
    const next = fixture.nativeElement.querySelector('.positions-pagination button[aria-label="Next positions"]') as HTMLButtonElement;
    expect(fixture.nativeElement.querySelector('.positions-pagination span').textContent.trim()).toBe('1–5 of 7');

    next.click();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('.holding-item')).toHaveLength(2);
    expect(fixture.nativeElement.querySelector('.positions-pagination span').textContent.trim()).toBe('6–7 of 7');
    expect(fixture.nativeElement.querySelector('.holding-item .identity strong').textContent).toBe('STK6');
    expect((fixture.nativeElement.querySelector('.positions-pagination button[aria-label="Next positions"]') as HTMLButtonElement).disabled).toBe(true);
    fixture.destroy();
  });
});
