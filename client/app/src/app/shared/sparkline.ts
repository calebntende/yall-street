import { ChangeDetectionStrategy, Component, Input } from '@angular/core';

const WIDTH = 60;
const HEIGHT = 28;
const PAD = 2;
let nextId = 0;

/** Axis-free mini area chart. Pass `data = null` for a skeleton; an empty array draws a flat gray line. */
@Component({
  selector: 'app-sparkline',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (data === null) {
      <span class="skeleton" aria-hidden="true"></span>
    } @else {
      <svg [attr.viewBox]="'0 0 ' + width + ' ' + height" preserveAspectRatio="none" role="img" [attr.aria-label]="label">
        @if (line) {
          <defs>
            <linearGradient [attr.id]="gradientId" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" [attr.stop-color]="color" stop-opacity=".18"/>
              <stop offset="100%" [attr.stop-color]="color" stop-opacity="0"/>
            </linearGradient>
          </defs>
          <path [attr.d]="area" [attr.fill]="'url(#' + gradientId + ')'"/>
          @if (referenceY != null) {
            <line class="ref" x1="0" [attr.x2]="width" [attr.y1]="referenceY" [attr.y2]="referenceY"/>
          }
          <path class="line" [attr.d]="line" [attr.stroke]="color"/>
          @if (endDot) { <circle class="end" [attr.cx]="width" [attr.cy]="endY" r="2" [attr.fill]="color"/> }
        } @else {
          <line class="flat" x1="0" [attr.x2]="width" [attr.y1]="height / 2" [attr.y2]="height / 2"/>
        }
      </svg>
    }
  `,
  styles: `
    :host { display: block; width: 60px; height: 28px; }
    svg, .skeleton { display: block; width: 100%; height: 100%; }
    svg { overflow: visible; }
    .line, .flat { fill: none; stroke-width: 1.5; stroke-linejoin: round; stroke-linecap: round; vector-effect: non-scaling-stroke; }
    .flat { stroke: var(--color-muted); }
    .ref { stroke: var(--color-muted); stroke-width: 1; stroke-dasharray: 1 3; opacity: .7; vector-effect: non-scaling-stroke; }
    .skeleton { border-radius: 4px; background: linear-gradient(90deg, var(--color-grid), var(--color-surface-2), var(--color-grid)); background-size: 200% 100%; animation: shimmer 1.4s linear infinite; }
    @keyframes shimmer { to { background-position: -200% 0; } }
    @media (prefers-reduced-motion: reduce) { .skeleton { animation: none; } }
  `,
})
export class Sparkline {
  @Input() data: number[] | null = null;
  @Input() positive = true;
  @Input() previousClose: number | null = null;
  @Input() label = 'Intraday trend';
  /** Marks the latest point with a dot. */
  @Input() endDot = false;

  readonly width = WIDTH;
  readonly height = HEIGHT;
  readonly gradientId = `spark-${nextId++}`;

  get color(): string { return this.positive ? 'var(--color-positive)' : 'var(--color-negative)'; }

  private get points(): number[] { return (this.data ?? []).filter(Number.isFinite); }

  private get bounds(): { min: number; range: number } {
    const values = this.previousClose != null ? [...this.points, this.previousClose] : this.points;
    const min = Math.min(...values);
    return { min, range: Math.max(...values) - min || 1 };
  }

  private y(value: number): number {
    const { min, range } = this.bounds;
    return PAD + (1 - (value - min) / range) * (HEIGHT - PAD * 2);
  }

  get line(): string {
    const points = this.points;
    if (points.length < 2) return '';
    const step = WIDTH / (points.length - 1);
    return 'M' + points.map((v, i) => `${(i * step).toFixed(1)} ${this.y(v).toFixed(1)}`).join(' L');
  }

  get endY(): number { return this.y(this.points[this.points.length - 1]); }

  get area(): string { return this.line ? `${this.line} L${WIDTH} ${HEIGHT} L0 ${HEIGHT} Z` : ''; }

  get referenceY(): number | null { return this.previousClose == null ? null : this.y(this.previousClose); }
}
