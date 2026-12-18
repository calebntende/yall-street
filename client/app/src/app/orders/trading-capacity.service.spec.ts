import { describe, expect, it } from 'vitest';
import { TradingCapacityService } from './trading-capacity.service';

describe('TradingCapacityService', () => {
  const capacity = new TradingCapacityService();

  it('uses whole shares for buying power and owned positions', () => {
    expect(capacity.calculate(21_530.51, 257.35, 8)).toEqual({
      maxBuyQuantity: 83,
      maxSellQuantity: 8,
    });
  });

  it('reports unavailable capacity for invalid market/account data', () => {
    expect(capacity.calculate(100, 0, null)).toEqual({
      maxBuyQuantity: null,
      maxSellQuantity: null,
    });
  });
});
