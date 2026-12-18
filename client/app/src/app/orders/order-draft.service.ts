import { Injectable } from '@angular/core';

export type OrderSide = 'buy' | 'sell';
export type OrderType = 'MARKET' | 'LIMIT';

export interface OrderDraft {
  side: OrderSide;
  orderType: OrderType;
  limitPrice: number | null;
  symbol: string;
  quantity: number;
  estimatedUnitPrice: number;
  companyName: string;
}

export interface ExecutedOrder {
  orderId: string;
  side: 'BUY' | 'SELL';
  status: string;
  symbol: string;
  quantity: number;
  unitPrice: number | null;
  totalAmount: number | null;
  submittedAt: string;
  executedAt: string | null;
  message: string | null;
  orderType: OrderType;
  limitPrice: number | null;
}

export interface OrderConfirmation extends ExecutedOrder {
  companyName: string;
}

const DRAFT_STORAGE_KEY = 'pendingOrderDraft';
const CONFIRMATION_STORAGE_KEY = 'completedOrderConfirmation';

@Injectable({ providedIn: 'root' })
export class OrderDraftService {
  save(draft: OrderDraft): void {
    this.clearConfirmation();
    sessionStorage.setItem(DRAFT_STORAGE_KEY, JSON.stringify(draft));
  }

  load(): OrderDraft | null {
    const raw = sessionStorage.getItem(DRAFT_STORAGE_KEY);
    if (!raw) return null;

    try {
      const value = JSON.parse(raw) as Partial<OrderDraft>;
      if ((value.side !== 'buy' && value.side !== 'sell')
          || (value.orderType !== 'MARKET' && value.orderType !== 'LIMIT')
          || (value.orderType === 'MARKET' && value.limitPrice !== null)
          || (value.orderType === 'LIMIT' && (typeof value.limitPrice !== 'number'
            || !Number.isFinite(value.limitPrice) || value.limitPrice <= 0))
          || typeof value.symbol !== 'string' || !value.symbol
          || !Number.isInteger(value.quantity) || Number(value.quantity) < 1
          || typeof value.estimatedUnitPrice !== 'number' || value.estimatedUnitPrice <= 0
          || typeof value.companyName !== 'string') {
        this.clear();
        return null;
      }
      return value as OrderDraft;
    } catch {
      this.clear();
      return null;
    }
  }

  clear(): void {
    sessionStorage.removeItem(DRAFT_STORAGE_KEY);
  }

  saveConfirmation(confirmation: OrderConfirmation): void {
    sessionStorage.setItem(CONFIRMATION_STORAGE_KEY, JSON.stringify(confirmation));
  }

  loadConfirmation(): OrderConfirmation | null {
    const raw = sessionStorage.getItem(CONFIRMATION_STORAGE_KEY);
    if (!raw) return null;

    try {
      const value = JSON.parse(raw) as Partial<OrderConfirmation>;
      if ((value.side !== 'BUY' && value.side !== 'SELL')
          || (value.orderType !== 'MARKET' && value.orderType !== 'LIMIT')
          || (value.orderType === 'MARKET' && value.limitPrice !== null)
          || (value.orderType === 'LIMIT' && (typeof value.limitPrice !== 'number'
            || !Number.isFinite(value.limitPrice) || value.limitPrice <= 0))
          || typeof value.orderId !== 'string'
          || typeof value.symbol !== 'string'
          || typeof value.status !== 'string'
          || (value.executedAt !== null && typeof value.executedAt !== 'string')
          || typeof value.companyName !== 'string'
          || typeof value.quantity !== 'number'
          || (value.unitPrice !== null && typeof value.unitPrice !== 'number')
          || (value.totalAmount !== null && typeof value.totalAmount !== 'number')
          || typeof value.submittedAt !== 'string') {
        this.clearConfirmation();
        return null;
      }
      return value as OrderConfirmation;
    } catch {
      this.clearConfirmation();
      return null;
    }
  }

  clearConfirmation(): void {
    sessionStorage.removeItem(CONFIRMATION_STORAGE_KEY);
  }
}
