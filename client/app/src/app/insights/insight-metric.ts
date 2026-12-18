import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';
import { RollingPrice } from '../stocks/rolling-price';
import { Factor } from './insights.models';

export type MetricKind = 'score' | 'percent' | 'currency' | 'ratio' | 'text';

let nextId = 0;

/** One overview card. A null value renders "Unavailable" with the backend-provided reason instead of a number. */
@Component({
  selector: 'app-insight-metric',
  imports: [RollingPrice],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <article class="metric" [class.na]="unavailable()">
      <header>
        <h3>{{ label() }}</h3>
        <span class="tip-wrap" (mouseenter)="open.set(true)" (mouseleave)="open.set(false)">
          <button type="button" class="info" [attr.aria-label]="'About ' + label()" [attr.aria-describedby]="tipId" [attr.aria-expanded]="open()"
            (focus)="open.set(true)" (blur)="open.set(false)" (click)="open.set(!open())" (keydown.escape)="open.set(false)">i</button>
          <span class="tip" role="tooltip" [id]="tipId" [hidden]="!open()">
            <span>{{ hint() }}</span>
            @for (f of factors(); track f.name) {
              <span class="factor"><b>{{ f.name }}</b> ({{ weightPercent(f.weight) }}% weight): {{ f.detail }}</span>
            }
          </span>
        </span>
      </header>
      @if (unavailable()) {
        <strong class="value">Unavailable</strong>
        <small class="reason">{{ reason() || 'No data for this metric yet.' }}</small>
      } @else if (kind() === 'text') {
        <strong class="value">{{ text() }}</strong>
        @if (sub()) { <small>{{ sub() }}</small> }
      } @else {
        <strong class="value"><app-rolling-price [value]="shown()" [format]="kind() === 'currency' ? 'currency' : 'number'" [fractionDigits]="kind() === 'ratio' ? 2 : 1" [suffix]="suffix()" /></strong>
        @if (sub()) { <small>{{ sub() }}</small> }
      }
    </article>
  `,
  styles: `
    :host { display: block; min-width: 0; }
    .metric { height: 100%; padding: 16px 18px; border: 1px solid var(--color-border); border-radius: 16px; background: var(--color-surface); }
    header { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
    h3 { margin: 0; color: var(--color-muted); font: 500 .85rem/1.3 var(--font-body); }
    .value { display: block; margin-top: 9px; color: var(--color-text); font: 500 clamp(1.4rem, 2.4vw, 1.8rem)/1.1 Georgia, 'Times New Roman', serif; font-variant-numeric: tabular-nums; }
    .na .value { color: var(--color-muted); font-size: 1.1rem; }
    small { display: block; margin-top: 6px; color: var(--color-subtle); font-size: .74rem; line-height: 1.35; }
    .tip-wrap { position: relative; }
    .info { width: 22px; height: 22px; border: 1px solid var(--color-border); border-radius: 50%; background: var(--color-surface-2); color: var(--color-muted); font: italic 700 .72rem Georgia, serif; cursor: help; }
    .info:focus-visible { outline: 3px solid var(--color-focus); outline-offset: 2px; }
    .tip { position: absolute; z-index: 10; top: 28px; right: 0; display: flex; width: min(300px, 70vw); flex-direction: column; gap: 6px; padding: 10px 12px; border: 1px solid var(--color-border); border-radius: 10px; background: var(--color-tooltip); color: var(--color-text); box-shadow: 0 6px 20px rgb(0 0 0 / 18%); font-size: .75rem; line-height: 1.4; }
    .tip[hidden] { display: none; }
    .factor { color: var(--color-muted); }
  `,
})
export class InsightMetric {
  readonly label = input.required<string>();
  readonly kind = input<MetricKind>('score');
  readonly value = input<number | null>(null);
  readonly text = input('');
  readonly sub = input('');
  readonly reason = input<string | undefined>(undefined);
  readonly hint = input('');
  readonly factors = input<Factor[]>([]);

  protected readonly open = signal(false);
  protected readonly tipId = `metric-tip-${nextId++}`;
  protected readonly unavailable = computed(() => this.kind() === 'text' ? !this.text() : this.value() == null);
  protected readonly shown = computed(() => this.value() == null ? null : this.kind() === 'percent' ? this.value()! * 100 : this.value());
  protected readonly suffix = computed(() => this.kind() === 'percent' ? '%' : this.kind() === 'score' ? ' / 100' : '');

  protected weightPercent(weight: number): number { return Math.round(weight * 100); }
}
