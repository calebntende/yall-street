import { describe, expect, it } from 'vitest';
import { isFiniteFinancialValue, isNewerTimestamp } from './financial-update';

describe('financial update guards', () => {
  it('accepts only finite numeric values', () => {
    expect(isFiniteFinancialValue(0)).toBe(true);
    expect(isFiniteFinancialValue(Number.NaN)).toBe(false);
    expect(isFiniteFinancialValue(Number.POSITIVE_INFINITY)).toBe(false);
    expect(isFiniteFinancialValue('12')).toBe(false);
  });

  it('accepts a strictly newer timestamp and rejects equal, stale, and invalid timestamps', () => {
    const current = '2026-12-08T12:00:00Z';
    expect(isNewerTimestamp('2026-12-08T12:00:01Z', current)).toBe(true);
    expect(isNewerTimestamp(current, current)).toBe(false);
    expect(isNewerTimestamp('2026-12-08T11:59:59Z', current)).toBe(false);
    expect(isNewerTimestamp('invalid', current)).toBe(false);
    expect(isNewerTimestamp(current, null)).toBe(true);
  });
});
