import { Injectable } from '@angular/core';

export interface TradingCapacity {
  maxBuyQuantity: number | null;
  maxSellQuantity: number | null;
}

@Injectable({ providedIn: 'root' })
export class TradingCapacityService {
  calculate(buyingPower: number | null, price: number | null, sharesOwned: number | null): TradingCapacity {
    const maxBuyQuantity = buyingPower !== null && Number.isFinite(buyingPower) && buyingPower >= 0
      && price !== null && Number.isFinite(price) && price > 0
      ? Math.floor(buyingPower / price)
      : null;
    const maxSellQuantity = sharesOwned !== null && Number.isFinite(sharesOwned) && sharesOwned >= 0
      ? Math.floor(sharesOwned)
      : null;
    return { maxBuyQuantity, maxSellQuantity };
  }
}
