import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { HoldingView, SectorView } from './insights.models';
import { PALETTE, intensityColor, pct } from './format';

@Component({
  selector: 'app-sector-donut',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="fig">
      <figcaption><h3>Sector allocation</h3></figcaption>
      @if (segments().length === 0) {
        <p class="empty">No sector data yet.</p>
      } @else {
        <div class="body">
          <svg viewBox="0 0 36 36" role="img" [attr.aria-label]="summary()">
            <circle cx="18" cy="18" r="15.9155" fill="none" stroke="var(--color-border)" stroke-width="5" />
            @for (s of segments(); track s.sector) {
              <circle cx="18" cy="18" r="15.9155" fill="none" [attr.stroke]="s.color" stroke-width="5" [attr.stroke-dasharray]="s.dash" [attr.stroke-dashoffset]="s.offset" />
            }
          </svg>
          <ul class="legend">
            @for (s of segments(); track s.sector) {
              <li><i [style.background]="s.color" aria-hidden="true"></i><span>{{ s.sector }}</span><b>{{ s.label }}</b></li>
            }
          </ul>
        </div>
      }
    </figure>
  `,
  styles: `
    :host { display: block; }
    .fig { margin: 0; } h3 { margin: 0 0 10px; font: 650 .95rem var(--font-body); color: var(--color-text); }
    .body { display: flex; flex-wrap: wrap; align-items: center; gap: 16px; }
    svg { width: 150px; height: 150px; flex: none; transform: rotate(-90deg); }
    .legend { display: grid; flex: 1; min-width: 150px; gap: 6px; margin: 0; padding: 0; list-style: none; font-size: .8rem; }
    .legend li { display: grid; grid-template-columns: 12px 1fr auto; align-items: center; gap: 8px; color: var(--color-text); }
    .legend i { width: 12px; height: 12px; border-radius: 3px; } .legend b { font-variant-numeric: tabular-nums; }
    .empty { color: var(--color-muted); font-size: .82rem; }
  `,
})
export class SectorDonut {
  readonly sectors = input<SectorView[]>([]);
  protected readonly segments = computed(() => {
    let cumulative = 0;
    return this.sectors().filter(s => s.weight > 0).map((s, i) => {
      const length = s.weight * 100;
      const segment = { sector: s.sector, label: pct(s.weight), color: PALETTE[i % PALETTE.length], dash: `${length} ${100 - length}`, offset: -cumulative };
      cumulative += length;
      return segment;
    });
  });
  protected readonly summary = computed(() => 'Sector allocation: ' + this.segments().map(s => `${s.sector} ${s.label}`).join(', '));
}

@Component({
  selector: 'app-holdings-bars',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="fig">
      <figcaption><h3>Holdings by weight</h3></figcaption>
      @if (rows().length === 0) {
        <p class="empty">No holdings yet.</p>
      } @else {
        <ul class="rows" aria-label="Holdings by weight of portfolio value">
          @for (h of rows(); track h.symbol) {
            <li>
              <span class="sym">{{ h.symbol }}<small>{{ h.sector }}</small></span>
              <span class="track" aria-hidden="true"><i [style.width.%]="h.width"></i></span>
              <b>{{ h.weightLabel }}</b>
              <span class="chg" [class.up]="(h.dailyChangePercent ?? 0) > 0" [class.down]="(h.dailyChangePercent ?? 0) < 0"
                [attr.title]="'Daily change'">{{ h.change }}</span>
            </li>
          }
        </ul>
      }
    </figure>
  `,
  styles: `
    :host { display: block; }
    .fig { margin: 0; } h3 { margin: 0 0 10px; font: 650 .95rem var(--font-body); color: var(--color-text); }
    .rows { display: grid; gap: 8px; margin: 0; padding: 0; list-style: none; }
    li { display: grid; grid-template-columns: minmax(70px, 22%) 1fr 52px 74px; align-items: center; gap: 10px; font-size: .8rem; color: var(--color-text); }
    .sym { display: flex; flex-direction: column; font-weight: 700; } small { color: var(--color-subtle); font-weight: 400; font-size: .66rem; }
    .track { height: 10px; border-radius: 5px; background: var(--color-border); overflow: hidden; } .track i { display: block; height: 100%; background: var(--color-focus); }
    b, .chg { font-variant-numeric: tabular-nums; text-align: right; } .chg { color: var(--color-muted); }
    .chg.up { color: var(--color-positive); } .chg.down { color: var(--color-negative); }
    .empty { color: var(--color-muted); font-size: .82rem; }
  `,
})
export class HoldingsBars {
  readonly holdings = input<HoldingView[]>([]);
  protected readonly rows = computed(() => {
    const sorted = [...this.holdings()].sort((a, b) => b.weight - a.weight);
    const max = Math.max(...sorted.map(h => h.weight), 0.0001);
    return sorted.map(h => ({
      ...h,
      width: Math.max(2, (h.weight / max) * 100),
      weightLabel: pct(h.weight),
      change: h.dailyChangePercent == null ? 'n/a' : `${h.dailyChangePercent > 0 ? '▲ +' : h.dailyChangePercent < 0 ? '▼ ' : ''}${h.dailyChangePercent.toFixed(2)}%`,
    }));
  });
}

@Component({
  selector: 'app-performance-chart',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="fig">
      <figcaption><h3>Portfolio vs {{ benchmark() }} (rebased to 100)</h3></figcaption>
      @if (!chart()) {
        <p class="empty">Performance history is unavailable{{ reason() ? ': ' + reason() : '.' }}</p>
      } @else {
        <svg viewBox="0 0 600 220" role="img" [attr.aria-label]="chart()!.summary" preserveAspectRatio="none">
          @for (t of chart()!.ticks; track t.value) {
            <line x1="0" x2="600" [attr.y1]="t.y" [attr.y2]="t.y" stroke="var(--color-grid)" stroke-width="1" />
          }
          <polyline fill="none" stroke="var(--color-text)" stroke-width="2" stroke-dasharray="6 4" vector-effect="non-scaling-stroke" [attr.points]="chart()!.benchmarkPoints" />
          <polyline fill="none" stroke="var(--color-focus)" stroke-width="2.5" vector-effect="non-scaling-stroke" [attr.points]="chart()!.portfolioPoints" />
        </svg>
        <div class="axis"><span>{{ chart()!.first }}</span><span>{{ chart()!.last }}</span></div>
        <ul class="legend">
          <li><i class="solid" aria-hidden="true"></i>Portfolio: {{ chart()!.portfolioEnd }} (start 100)</li>
          <li><i class="dash" aria-hidden="true"></i>{{ benchmark() }}: {{ chart()!.benchmarkEnd }} (start 100)</li>
        </ul>
        @if (basis()) { <p class="basis">Basis: {{ basis() }}</p> }
      }
    </figure>
  `,
  styles: `
    :host { display: block; }
    .fig { margin: 0; } h3 { margin: 0 0 10px; font: 650 .95rem var(--font-body); color: var(--color-text); }
    svg { width: 100%; height: 200px; border-radius: 8px; background: var(--color-surface-2); }
    .axis { display: flex; justify-content: space-between; margin-top: 4px; color: var(--color-subtle); font-size: .7rem; }
    .legend { display: flex; flex-wrap: wrap; gap: 6px 18px; margin: 8px 0 0; padding: 0; list-style: none; font-size: .78rem; color: var(--color-text); }
    .legend i { display: inline-block; width: 22px; height: 0; margin-right: 6px; vertical-align: middle; border-top: 3px solid var(--color-focus); }
    .legend i.dash { border-top: 3px dashed var(--color-text); }
    .basis, .empty { margin: 8px 0 0; color: var(--color-muted); font-size: .76rem; }
  `,
})
export class PerformanceChart {
  readonly performance = input<{ dates: string[]; portfolio: number[]; benchmark: number[]; benchmarkSymbol: string | null; basis: string | null } | null>(null);
  readonly reason = input<string | undefined>(undefined);
  protected readonly benchmark = computed(() => this.performance()?.benchmarkSymbol ?? 'benchmark');
  protected readonly basis = computed(() => this.performance()?.basis ?? '');
  protected readonly chart = computed(() => {
    const p = this.performance();
    if (!p || !p.portfolio?.length || p.portfolio.length < 2) return null;
    const bench = p.benchmark?.length === p.portfolio.length ? p.benchmark : [];
    const all = [...p.portfolio, ...bench];
    const min = Math.min(...all), max = Math.max(...all);
    const span = max - min || 1;
    const x = (i: number) => (i / (p.portfolio.length - 1)) * 600;
    const y = (v: number) => 208 - ((v - min) / span) * 196;
    const line = (values: number[]) => values.map((v, i) => `${x(i).toFixed(1)},${y(v).toFixed(1)}`).join(' ');
    const end = (values: number[]) => values.length ? values[values.length - 1].toFixed(1) : 'unavailable';
    return {
      portfolioPoints: line(p.portfolio),
      benchmarkPoints: bench.length ? line(bench) : '',
      ticks: [min, (min + max) / 2, max].map(value => ({ value, y: y(value) })),
      first: p.dates[0], last: p.dates[p.dates.length - 1],
      portfolioEnd: end(p.portfolio), benchmarkEnd: end(bench),
      summary: `Portfolio rebased to 100 ends at ${end(p.portfolio)}; ${this.benchmark()} ends at ${end(bench)}, from ${p.dates[0]} to ${p.dates[p.dates.length - 1]}.`,
    };
  });
}

@Component({
  selector: 'app-correlation-heatmap',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <figure class="fig">
      <figcaption><h3>Correlation between holdings</h3></figcaption>
      @if (!data() || data()!.symbols.length < 2) {
        <p class="empty">Correlation needs at least two holdings with price history{{ reason() ? ': ' + reason() : '.' }}</p>
      } @else {
        <div class="scroll" tabindex="0" role="region" aria-label="Correlation matrix, scrollable">
          <table>
            <caption class="sr">Pairwise return correlation from −1 to 1. Higher means holdings move together.</caption>
            <thead><tr><td></td>@for (s of data()!.symbols; track s) { <th scope="col">{{ s }}</th> }</tr></thead>
            <tbody>
              @for (row of data()!.matrix; track $index; let r = $index) {
                <tr>
                  <th scope="row">{{ data()!.symbols[r] }}</th>
                  @for (v of row; track $index; let c = $index) {
                    <td [style.background]="color(v)" [attr.aria-label]="data()!.symbols[r] + ' and ' + data()!.symbols[c] + ': ' + label(v)">{{ label(v) }}</td>
                  }
                </tr>
              }
            </tbody>
          </table>
        </div>
        <p class="note">Darker cells mean stronger co-movement; values are shown in every cell. “n/a” means not enough shared history.</p>
      }
    </figure>
  `,
  styles: `
    :host { display: block; }
    .fig { margin: 0; } h3 { margin: 0 0 10px; font: 650 .95rem var(--font-body); color: var(--color-text); }
    .scroll { overflow-x: auto; } .scroll:focus-visible { outline: 3px solid var(--color-focus); }
    table { border-collapse: separate; border-spacing: 3px; font-size: .75rem; font-variant-numeric: tabular-nums; }
    th { padding: 4px 6px; color: var(--color-muted); font-weight: 700; }
    td { min-width: 44px; padding: 8px 6px; border-radius: 6px; color: var(--color-text); text-align: center; }
    .sr { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); }
    .note, .empty { margin: 8px 0 0; color: var(--color-muted); font-size: .74rem; }
  `,
})
export class CorrelationHeatmap {
  readonly data = input<{ symbols: string[]; matrix: (number | null)[][] } | null>(null);
  readonly reason = input<string | undefined>(undefined);
  protected label(v: number | null): string { return v == null ? 'n/a' : v.toFixed(2); }
  protected color(v: number | null): string { return v == null ? 'var(--color-surface-2)' : intensityColor(Math.abs(v) * 0.6); }
}
