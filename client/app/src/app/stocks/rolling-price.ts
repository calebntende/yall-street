import { ChangeDetectionStrategy, Component, Input, OnChanges, SimpleChanges } from '@angular/core';

interface Glyph {
  ch: string;
  old: string | null;
  key: string;
  digit: boolean;
}

@Component({
  selector: 'app-rolling-price',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './rolling-price.html',
  styleUrl: './rolling-price.css',
})
export class RollingPrice implements OnChanges {
  @Input() value: number | null = null;
  @Input() currency = 'USD';
  /** `number` renders plain decimals (index levels, point changes, percentages) instead of a currency amount. */
  @Input() format: 'currency' | 'number' = 'currency';
  @Input() fractionDigits = 2;
  /** Always show +/− (true minus sign) for non-zero values; number format only. */
  @Input() signed = false;
  @Input() suffix = '';
  @Input() resetAnimation = 0;

  glyphs: Glyph[] = [];
  direction: 'up' | 'down' = 'up';
  text = '—';
  private previousText: string | null = null;
  private previousValue: number | null = null;
  private tick = 0;

  ngOnChanges(changes: SimpleChanges): void {
    this.apply(!!changes['resetAnimation']);
  }

  private formatValue(): string {
    if (this.value == null || !Number.isFinite(this.value)) return '—';
    if (this.format === 'currency') return new Intl.NumberFormat('en-US', { style: 'currency', currency: this.currency }).format(this.value);
    const text = new Intl.NumberFormat('en-US', {
      minimumFractionDigits: this.fractionDigits,
      maximumFractionDigits: this.fractionDigits,
      signDisplay: this.signed ? 'exceptZero' : 'auto',
    }).format(this.value);
    return text.replace('-', '−') + this.suffix;
  }

  private apply(suppressAnimation: boolean): void {
    const next = this.formatValue();
    if (next === '—' && this.previousText != null && this.previousText !== '—') return;
    if (next === this.previousText) {
      this.previousValue = this.value;
      return;
    }

    const previous = this.previousText;
    const precision = this.format === 'currency'
      ? new Intl.NumberFormat('en-US', { style: 'currency', currency: this.currency }).resolvedOptions().maximumFractionDigits ?? 2
      : this.fractionDigits;
    const multiplier = 10 ** precision;
    const numericChange = this.value != null && this.previousValue != null
      && Math.round(Math.abs(this.value) * multiplier) !== Math.round(Math.abs(this.previousValue) * multiplier);
    const animate = previous != null && this.value != null && this.previousValue != null
      && numericChange && next !== '—' && previous !== '—'
      && !suppressAnimation
      && !window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches;
    if (animate) {
      this.tick++;
      this.direction = this.value! > this.previousValue! ? 'up' : 'down';
    }
    const previousDigits = previous == null ? [] : [...previous].filter(ch => /\d/.test(ch));
    const nextDigits = [...next].filter(ch => /\d/.test(ch));
    let digitIndex = 0;
    this.glyphs = [...next].map((ch, index) => {
      if (!/\d/.test(ch)) return { ch, digit: false, old: null, key: `symbol-${index}` };
      const fromRight = nextDigits.length - digitIndex++;
      const old = previousDigits[previousDigits.length - fromRight];
      const rolls = animate && old !== ch;
      return { ch, digit: true, old: rolls ? (old ?? ' ') : null, key: rolls ? `${fromRight}-${this.tick}` : `${fromRight}` };
    });
    this.text = next;
    this.previousText = next;
    this.previousValue = this.value;
  }
}
