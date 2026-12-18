import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { Router, provideRouter } from '@angular/router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { OrderTicket } from './order-ticket';
import { TickerChartPanel } from './ticker-chart-panel';
import { StockDetail } from '../stocks/stock.service';

const DETAIL = {
  symbol: 'NVDA', companyName: 'NVIDIA Corp.', exchange: 'NASDAQ', currency: 'USD', price: 140, previousClose: 135,
  change: 5, changePercent: 3.7, priceAsOf: '2026-12-03T16:00:00-05:00', marketOpen: false,
};
const HISTORY = {
  symbol: 'NVDA', range: '1D', dataSource: 'X',
  points: [
    { timestamp: '2026-12-03T09:30:00-05:00', value: 135 },
    { timestamp: '2026-12-03T12:00:00-05:00', value: 138 },
    { timestamp: '2026-12-03T16:00:00-05:00', value: 140 },
  ],
};
const CAPACITY_STOCK: StockDetail = {
  ...DETAIL,
  price: 257.35,
  dataSource: 'TEST',
  open: 140,
  dayHigh: 140,
  dayLow: 135,
  week52High: 160,
  week52Low: 100,
  marketCap: null,
  peRatio: null,
  volume: null,
  dividendYield: null,
  quarterlyDividend: null,
  sessionOpen: '',
  sessionClose: '',
  cashBalance: 21_530.51,
  sharesOwned: 8,
};

describe('OrderTicket chart panel', () => {
  let http: HttpTestingController;
  let fixture: ReturnType<typeof TestBed.createComponent<OrderTicket>>;
  const root = () => fixture.nativeElement as HTMLElement;
  const input = () => root().querySelector('#symbol') as HTMLInputElement;

  const enter = (value: string) => {
    input().value = value;
    input().dispatchEvent(new Event('input'));
    const event = new KeyboardEvent('keydown', { key: 'Enter', cancelable: true });
    input().dispatchEvent(event);
    fixture.detectChanges();
    return event;
  };
  const flushOk = (range = '1D') => {
    http.expectOne('/yall/stocks/NVDA').flush(DETAIL);
    http.expectOne(r => r.url === '/yall/stocks/NVDA/history' && r.params.get('range') === range).flush(HISTORY);
    fixture.detectChanges();
  };

  beforeEach(async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(OrderTicket);
    fixture.detectChanges();
    http.expectOne('/yall/stocks').flush([]);
    await fixture.whenStable();
  });

  it('shows a placeholder, then loads the chart on Enter without submitting', async () => {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl');
    expect(root().textContent).toContain('Enter a ticker to see its chart.');
    expect(root().textContent).not.toContain('Popular tickers');

    const event = enter('nvda');
    expect(event.defaultPrevented).toBe(true);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(root().querySelector('.skeleton')).toBeTruthy();
    flushOk();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(root().textContent).toContain('NVDA:NASDAQ');
    expect(root().textContent).toContain('$140.00');
    expect(root().querySelector('svg path.line')).toBeTruthy();
    expect(navigate).not.toHaveBeenCalled();
  });

  it('refetches when the range changes', async () => {
    enter('NVDA');
    await fixture.whenStable();
    flushOk();
    await fixture.whenStable();
    fixture.detectChanges();

    const tab = Array.from(root().querySelectorAll<HTMLButtonElement>('[role=tab]')).find(b => b.textContent?.trim() === '5D')!;
    tab.click();
    await fixture.whenStable();
    flushOk('1W');
    await fixture.whenStable();
    fixture.detectChanges();
    expect(root().querySelector('[role=tab][aria-selected=true]')?.textContent?.trim()).toBe('5D');
  });

  it('shows "Ticker not found" for unknown symbols', async () => {
    enter('ZZZZ');
    await fixture.whenStable();
    http.expectOne('/yall/stocks/ZZZZ').flush({}, { status: 404, statusText: 'Not Found' });
    await fixture.whenStable();
    fixture.detectChanges();
    expect(root().textContent).toContain('Ticker not found');
    expect(root().querySelector('svg')).toBeNull();
  });

  it('shows a retryable error on server failure', async () => {
    enter('NVDA');
    await fixture.whenStable();
    http.expectOne('/yall/stocks/NVDA').flush({}, { status: 500, statusText: 'Server Error' });
    await fixture.whenStable();
    fixture.detectChanges();
    expect(root().textContent).toContain('couldn’t load the chart');
    expect(root().querySelector('.retry')).toBeTruthy();
  });

  it('marks Sell red and places the estimated proceeds below the review button', async () => {
    enter('NVDA');
    await fixture.whenStable();
    flushOk();
    await fixture.whenStable();
    fixture.detectChanges();

    const sellButton = root().querySelector<HTMLButtonElement>('.side-tabs button:nth-child(2)')!;
    sellButton.click();
    const quantity = root().querySelector<HTMLInputElement>('#quantity')!;
    quantity.value = '2';
    quantity.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    const reviewButton = root().querySelector<HTMLButtonElement>('.submit-button')!;
    expect(sellButton.classList.contains('sell-active')).toBe(true);
    expect(root().querySelector('.transaction-summary')?.textContent).toContain('Estimated proceeds$280.00');
    expect(reviewButton.textContent).toContain('Review sell order');
  });

  it('accepts only positive whole-number quantity input', () => {
    const quantity = root().querySelector<HTMLInputElement>('#quantity')!;
    expect(quantity.type).toBe('text');
    expect(quantity.inputMode).toBe('numeric');

    quantity.value = '0';
    quantity.dispatchEvent(new Event('input'));
    expect(quantity.validity.valid).toBe(false);

    quantity.value = 'e2.5a';
    quantity.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    expect(quantity.value).toBe('25');
    expect(fixture.componentInstance.quantityInput).toBe('25');
    expect(fixture.componentInstance.quantity).toBe(25);
    expect(quantity.validity.valid).toBe(true);
  });

  it('uses the entered limit price to estimate a limit order and buying capacity', () => {
    fixture.componentRef.setInput('presentationMode', 'modal');
    fixture.componentRef.setInput('initialSymbol', 'NVDA');
    fixture.componentRef.setInput('initialStock', CAPACITY_STOCK);
    fixture.componentRef.setInput('stockSelectionEditable', false);
    fixture.detectChanges();

    root().querySelector<HTMLButtonElement>('[data-order-type="LIMIT"]')!.click();
    fixture.detectChanges();
    const price = root().querySelector<HTMLInputElement>('#limit-price')!;
    price.value = '200.00';
    price.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    expect(fixture.componentInstance.orderType).toBe('LIMIT');
    expect(fixture.componentInstance.estimatedTotal).toBe(200);
    expect(fixture.componentInstance.maxBuyQuantity).toBe(107);
    expect(fixture.componentInstance.orderInvalid).toBe(false);
  });

  it('initializes the modal ticket from its stock and fills either side maximum without placing an order', () => {
    fixture.componentRef.setInput('presentationMode', 'modal');
    fixture.componentRef.setInput('initialSymbol', 'AMZN');
    fixture.componentRef.setInput('initialSide', 'sell');
    fixture.componentRef.setInput('initialStock', { ...CAPACITY_STOCK, symbol: 'AMZN', companyName: 'Amazon.com, Inc.' });
    fixture.componentRef.setInput('stockSelectionEditable', false);
    fixture.detectChanges();

    expect(root().querySelector('#symbol')).toBeNull();
    expect(root().textContent).toContain('AMZN');
    expect(root().textContent).toContain('83');
    expect(root().textContent).toContain('8');

    const sellMax = root().querySelector<HTMLButtonElement>('.sell-capacity button')!;
    sellMax.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.side).toBe('sell');
    expect(fixture.componentInstance.quantity).toBe(8);

    const buyMax = root().querySelector<HTMLButtonElement>('.buy-capacity button')!;
    buyMax.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.side).toBe('buy');
    expect(fixture.componentInstance.quantity).toBe(83);
    expect(root().querySelector('.submit-button')?.textContent).toContain('Review buy order');

    const reviewRequested = vi.fn();
    fixture.componentInstance.reviewRequested.subscribe(reviewRequested);
    root().querySelector<HTMLButtonElement>('.submit-button')!.click();
    http.expectOne('/yall/stocks/AMZN').flush({ ...CAPACITY_STOCK, symbol: 'AMZN', companyName: 'Amazon.com, Inc.' });
    fixture.detectChanges();
    expect(reviewRequested).toHaveBeenCalledWith({
      side: 'buy',
      orderType: 'MARKET',
      limitPrice: null,
      symbol: 'AMZN',
      quantity: 83,
      estimatedUnitPrice: 257.35,
      companyName: 'Amazon.com, Inc.',
    });
  });

  describe('range selection', () => {
    const load = async () => {
      enter('nvda');
      await fixture.whenStable();
      flushOk();
      await fixture.whenStable();
      fixture.detectChanges();
      const panel = fixture.debugElement.query(By.directive(TickerChartPanel)).componentInstance as TickerChartPanel;
      const wrap = root().querySelector('.chart-wrap') as HTMLElement;
      const svg = wrap.querySelector('svg') as SVGSVGElement;
      // 3 points across 600px: x = 0, 300, 600 (all x values in the viewBox are 1:1 with client pixels here).
      vi.spyOn(svg, 'getBoundingClientRect').mockReturnValue({ left: 0, top: 0, width: 600, height: 220, right: 600, bottom: 220, x: 0, y: 0, toJSON: () => ({}) });
      return { panel, wrap };
    };
    const fire = (el: Element, type: string, x: number) => el.dispatchEvent(new PointerEvent(type, { clientX: x, pointerId: 1, button: 0, bubbles: true }));

    it('drags to select, shows handles with value labels, and updates the price header', async () => {
      const { panel, wrap } = await load();
      fire(wrap, 'pointerdown', 0);
      fire(wrap, 'pointermove', 300);
      fire(wrap, 'pointerup', 300);
      fixture.detectChanges();
      expect(panel.selected()).toEqual({ start: 0, end: 1 });
      expect(root().querySelectorAll('.sel-handle').length).toBe(2);
      expect(Array.from(root().querySelectorAll('.sel-value')).map(e => e.textContent!.trim())).toEqual(['$135.00', '$138.00']);
      expect(root().querySelector('.price-row .change')!.textContent).toContain('+$3.00 (+2.22%)');
      expect(root().querySelector('.selection-summary')!.textContent).toContain('+$3.00');
      expect(root().querySelector('svg path.line.dimmed')).toBeTruthy();
      expect(root().querySelector('svg path.selected-line.sel-up')).toBeTruthy();
    });

    it('adjusts with a handle from the keyboard, then resets via the button', async () => {
      const { panel, wrap } = await load();
      fire(wrap, 'pointerdown', 0);
      fire(wrap, 'pointermove', 300);
      fire(wrap, 'pointerup', 300);
      fixture.detectChanges();
      const end = root().querySelectorAll('.sel-handle')[1] as HTMLElement;
      end.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true }));
      expect(panel.selected()).toEqual({ start: 0, end: 2 });
      fixture.detectChanges();
      (root().querySelector('.selection-reset') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(panel.selected()).toBeNull();
      expect(root().querySelector('.sel-handle')).toBeNull();
      expect(root().querySelector('.price-row .change')!.textContent).toContain('$5.00');
    });

    it('clears on an outside click and when the range tab changes', async () => {
      const { panel, wrap } = await load();
      fire(wrap, 'pointerdown', 0);
      fire(wrap, 'pointermove', 600);
      fire(wrap, 'pointerup', 600);
      expect(panel.selected()).toEqual({ start: 0, end: 2 });
      document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }));
      expect(panel.selected()).toBeNull();
      fire(wrap, 'pointerdown', 0);
      fire(wrap, 'pointermove', 600);
      fire(wrap, 'pointerup', 600);
      panel.selectRange('1M');
      expect(panel.selected()).toBeNull();
    });
  });
});
