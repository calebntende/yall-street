import { Injectable, inject } from '@angular/core';
import { Observable, merge } from 'rxjs';

export interface PriceTick {
  symbol: string;
  price: number;
}

// Override with `{ provide: PriceFeedService, useClass: ... }` to plug in a real HTTP/WebSocket feed.
@Injectable({ providedIn: 'root', useFactory: () => inject(MockPriceFeedService) })
export abstract class PriceFeedService {
  abstract prices(startPrices: Record<string, number>): Observable<PriceTick>;
}

/** Random-walk feed: each symbol ticks every 1-3 s around its starting price. */
@Injectable({ providedIn: 'root' })
export class MockPriceFeedService extends PriceFeedService {
  prices(startPrices: Record<string, number>): Observable<PriceTick> {
    return merge(...Object.entries(startPrices).map(([symbol, start]) => this.walk(symbol, start)));
  }

  private walk(symbol: string, start: number): Observable<PriceTick> {
    return new Observable<PriceTick>(subscriber => {
      let price = start;
      let handle: ReturnType<typeof setTimeout>;
      const schedule = () => {
        handle = setTimeout(() => {
          price = Math.max(0.01, +(price * (1 + (Math.random() - 0.5) * 0.004)).toFixed(2));
          subscriber.next({ symbol, price });
          schedule();
        }, 1_000 + Math.random() * 2_000);
      };
      schedule();
      return () => clearTimeout(handle);
    });
  }
}
