import { ChangeDetectionStrategy, Component, EventEmitter, Input, OnChanges, Output } from '@angular/core';
import { formatNumber } from '@angular/common';
import { RouterLink } from '@angular/router';
import { PriceFlashDirective } from '../dashboards/price-flash.directive';
import { RollingPrice } from './rolling-price';

export interface HorizonRow {
  symbol: string;
  name: string;
  price: number | null;
  previousClose: number | null;
  series: number[];
}

interface HorizonView extends HorizonRow {
  change: number | null;
  percent: number | null;
  line: string;
  area: string;
  referenceY: number;
}

const WIDTH = 100;
const HEIGHT = 32;

@Component({
  selector: 'app-horizon-sidebar',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, PriceFlashDirective, RollingPrice],
  templateUrl: './horizon-sidebar.html',
  styleUrl: './horizon-sidebar.css',
})
export class HorizonSidebar implements OnChanges {
  @Input() rows: HorizonRow[] = [];
  @Input() activeSymbol = '';
  @Input() loading = false;
  @Input() watchlistPending = false;
  @Input() error = false;
  @Input() priceFlashReset = 0;
  @Output() removeSymbol = new EventEmitter<string>();

  views: HorizonView[] = [];

  ngOnChanges(): void {
    this.views = this.rows.map(row => this.toView(row));
  }

  trackRow(_index: number, row: HorizonView): string { return row.symbol; }

  remove(event: MouseEvent, symbol: string): void {
    event.preventDefault();
    event.stopPropagation();
    this.removeSymbol.emit(symbol);
  }

  money(value: number | null): string {
    return value == null ? '—' : new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value);
  }

  signed(value: number | null, suffix = ''): string {
    if (value == null) return '—';
    return `${value > 0 ? '+' : value < 0 ? '−' : ''}${formatNumber(Math.abs(value), 'en-US', '1.2-2')}${suffix}`;
  }

  tone(value: number | null): string {
    return value == null || value === 0 ? 'neutral' : value > 0 ? 'positive' : 'negative';
  }

  private toView(row: HorizonRow): HorizonView {
    const change = row.price != null && row.previousClose != null ? row.price - row.previousClose : null;
    const percent = change != null && row.previousClose ? (change / row.previousClose) * 100 : null;
    const values = row.previousClose != null ? [...row.series, row.previousClose] : [...row.series];
    const min = Math.min(...values);
    const max = Math.max(...values);
    const range = max - min || 1;
    const yFor = (value: number) => 3 + ((max - value) / range) * (HEIGHT - 6);
    const step = row.series.length > 1 ? WIDTH / (row.series.length - 1) : 0;
    const coordinates = row.series.map((value, index) => `${(index * step).toFixed(1)} ${yFor(value).toFixed(1)}`);
    const line = coordinates.length > 1 ? `M${coordinates.join(' L')}` : '';
    const lastX = ((row.series.length - 1) * step).toFixed(1);
    const area = line ? `${line} L${lastX} ${HEIGHT} L0 ${HEIGHT} Z` : '';
    return { ...row, change, percent, line, area, referenceY: row.previousClose == null ? HEIGHT / 2 : yFor(row.previousClose) };
  }
}
