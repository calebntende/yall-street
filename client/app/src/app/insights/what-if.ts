import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, computed, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Observable, Subject, catchError, debounceTime, map, of, switchMap } from 'rxjs';
import { InsightsService, insightsErrorMessage } from './insights.service';
import { Scenario, SimRequest, SimResponse, SimState } from './insights.models';
import { money, num, pct, riskLabel } from './format';

export const SHOCK_MIN = -90;
export const SHOCK_MAX = 500;
export const DEBOUNCE_MS = 400;

interface Row { a: string; b: string }
interface Form { scenario: string; market: string; sector: Row[]; stock: Row[]; add: Row[]; reduce: Row[] }
type RowKind = 'sector' | 'stock' | 'add' | 'reduce';
type SimOutcome = { result: SimResponse } | { error: string } | null;

const EMPTY: Form = { scenario: '', market: '', sector: [], stock: [], add: [], reduce: [] };

interface Line { label: string; before: string; after: string; change: string; reason?: string }

/** Read-only what-if simulator: the server recomputes analytics on a hypothetical copy and never touches the real portfolio. */
@Component({
  selector: 'app-what-if',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="panel" aria-labelledby="sim-title">
      <div class="head">
        <h2 id="sim-title">What-if simulator</h2>
        <p class="note" role="note">Simulation only. Nothing here is saved, and no orders are placed or changed.</p>
      </div>

      <form class="form" (submit)="$event.preventDefault()" aria-label="Simulation inputs">
        <div class="field">
          <label for="sim-scenario">Scenario</label>
          <select id="sim-scenario" [value]="form().scenario" (change)="patch({ scenario: $any($event.target).value })">
            <option value="">Custom (no preset)</option>
            @for (s of scenarios(); track s.id) { <option [value]="s.id">{{ s.name }}</option> }
          </select>
          @if (selectedScenario(); as s) { <small>{{ s.description }}</small> }
        </div>

        <div class="field">
          <label for="sim-market">Market shock (%)</label>
          <div class="pair">
            <input id="sim-market" type="number" inputmode="decimal" [min]="min" [max]="max" step="1" placeholder="0" [value]="form().market"
              [attr.aria-invalid]="errors()['market'] ? 'true' : null" [attr.aria-describedby]="errors()['market'] ? 'err-market' : null"
              (input)="patch({ market: $any($event.target).value })">
            <input type="range" [min]="min" [max]="max" step="1" [value]="form().market || 0" aria-label="Market shock slider" (input)="patch({ market: $any($event.target).value })">
          </div>
          @if (errors()['market']) { <small class="err" id="err-market">{{ errors()['market'] }}</small> }
          <small>Applies to every holding. Allowed range {{ min }}% to {{ max }}%.</small>
        </div>

        <fieldset class="rows">
          <legend>Sector shocks</legend>
          @for (r of form().sector; track $index; let i = $index) {
            <div class="row">
              <input [attr.aria-label]="'Sector name, row ' + (i + 1)" list="sim-sectors" placeholder="Sector" [value]="r.a" (input)="edit('sector', i, 'a', $any($event.target).value)">
              <input type="number" [attr.aria-label]="'Sector shock percent, row ' + (i + 1)" placeholder="%" [min]="min" [max]="max" [value]="r.b"
                [attr.aria-invalid]="errors()['sector-' + i] ? 'true' : null" (input)="edit('sector', i, 'b', $any($event.target).value)">
              <button type="button" class="ghost" [attr.aria-label]="'Remove sector shock row ' + (i + 1)" (click)="remove('sector', i)">Remove</button>
              @if (errors()['sector-' + i]) { <small class="err">{{ errors()['sector-' + i] }}</small> }
            </div>
          }
          <button type="button" class="ghost" (click)="addRow('sector')">+ Add sector shock</button>
        </fieldset>

        <fieldset class="rows">
          <legend>Stock shocks</legend>
          @for (r of form().stock; track $index; let i = $index) {
            <div class="row">
              <input [attr.aria-label]="'Stock symbol, shock row ' + (i + 1)" list="sim-symbols" placeholder="Symbol" [value]="r.a" (input)="edit('stock', i, 'a', $any($event.target).value)">
              <input type="number" [attr.aria-label]="'Stock shock percent, row ' + (i + 1)" placeholder="%" [min]="min" [max]="max" [value]="r.b"
                [attr.aria-invalid]="errors()['stock-' + i] ? 'true' : null" (input)="edit('stock', i, 'b', $any($event.target).value)">
              <button type="button" class="ghost" [attr.aria-label]="'Remove stock shock row ' + (i + 1)" (click)="remove('stock', i)">Remove</button>
              @if (errors()['stock-' + i]) { <small class="err">{{ errors()['stock-' + i] }}</small> }
            </div>
          }
          <button type="button" class="ghost" (click)="addRow('stock')">+ Add stock shock</button>
        </fieldset>

        <fieldset class="rows">
          <legend>Buy more (paid from cash)</legend>
          @for (r of form().add; track $index; let i = $index) {
            <div class="row">
              <input [attr.aria-label]="'Symbol to buy, row ' + (i + 1)" list="sim-symbols" placeholder="Symbol" [value]="r.a" (input)="edit('add', i, 'a', $any($event.target).value)">
              <input type="number" [attr.aria-label]="'Dollar amount to buy, row ' + (i + 1)" placeholder="$ amount" min="0" [value]="r.b"
                [attr.aria-invalid]="errors()['add-' + i] ? 'true' : null" (input)="edit('add', i, 'b', $any($event.target).value)">
              <button type="button" class="ghost" [attr.aria-label]="'Remove purchase row ' + (i + 1)" (click)="remove('add', i)">Remove</button>
              @if (errors()['add-' + i]) { <small class="err">{{ errors()['add-' + i] }}</small> }
            </div>
          }
          @if (errors()['cash']) { <small class="err">{{ errors()['cash'] }}</small> }
          <button type="button" class="ghost" (click)="addRow('add')">+ Add purchase</button>
        </fieldset>

        <fieldset class="rows">
          <legend>Sell part of a position</legend>
          @for (r of form().reduce; track $index; let i = $index) {
            <div class="row">
              <input [attr.aria-label]="'Symbol to reduce, row ' + (i + 1)" list="sim-symbols" placeholder="Symbol" [value]="r.a" (input)="edit('reduce', i, 'a', $any($event.target).value)">
              <input type="number" [attr.aria-label]="'Percent of position to sell, row ' + (i + 1)" placeholder="% of position" min="0" max="100" [value]="r.b"
                [attr.aria-invalid]="errors()['reduce-' + i] ? 'true' : null" (input)="edit('reduce', i, 'b', $any($event.target).value)">
              <button type="button" class="ghost" [attr.aria-label]="'Remove reduction row ' + (i + 1)" (click)="remove('reduce', i)">Remove</button>
              @if (errors()['reduce-' + i]) { <small class="err">{{ errors()['reduce-' + i] }}</small> }
            </div>
          }
          <button type="button" class="ghost" (click)="addRow('reduce')">+ Add reduction</button>
        </fieldset>

        <datalist id="sim-sectors">@for (s of sectors(); track s) { <option [value]="s"></option> }</datalist>
        <datalist id="sim-symbols">@for (s of symbols(); track s) { <option [value]="s"></option> }</datalist>

        <button type="button" class="reset" (click)="reset()">Reset</button>
      </form>

      <div class="out" aria-live="polite">
        @if (running()) { <p class="msg" role="status">Running simulation…</p> }
        @if (serverError()) { <p class="msg errbox" role="alert">{{ serverError() }}</p> }
        @if (hasErrors()) { <p class="msg errbox" role="alert">Fix the highlighted inputs to run the simulation.</p> }
        @if (!result() && !running() && !serverError() && !hasErrors()) { <p class="msg">Choose a scenario or enter a change to see its effect. Results update automatically.</p> }
      </div>

      @if (result(); as res) {
        <h3>Before vs after</h3>
        <div class="scroll">
          <table class="cmp">
            <caption class="sr">Portfolio metrics before and after the simulated change</caption>
            <thead><tr><th scope="col">Metric</th><th scope="col">Now</th><th scope="col">Simulated</th><th scope="col">Change</th></tr></thead>
            <tbody>
              @for (l of lines(); track l.label) {
                <tr><th scope="row">{{ l.label }}</th><td>{{ l.before }}</td><td>{{ l.after }}</td><td>{{ l.change }}</td></tr>
                @if (l.reason) { <tr class="why"><td colspan="4">{{ l.label }}: {{ l.reason }}</td></tr> }
              }
            </tbody>
          </table>
        </div>

        <h3>Sector allocation</h3>
        <div class="scroll">
          <table class="cmp">
            <caption class="sr">Sector weights before and after</caption>
            <thead><tr><th scope="col">Sector</th><th scope="col">Now</th><th scope="col">Simulated</th><th scope="col">Change</th></tr></thead>
            <tbody>
              @for (s of sectorRows(); track s.sector) {
                <tr><th scope="row">{{ s.sector }}</th><td>{{ s.before }}</td><td>{{ s.after }}</td><td>{{ s.change }}</td></tr>
              }
            </tbody>
          </table>
        </div>

        @if (res.warnings.length) {
          <ul class="warnings" aria-label="Warnings">@for (w of res.warnings; track $index) { <li>⚠ {{ w }}</li> }</ul>
        }
        @if (res.assumptions.length) {
          <details class="assume"><summary>Assumptions ({{ res.assumptions.length }})</summary><ul>@for (a of res.assumptions; track $index) { <li>{{ a }}</li> }</ul></details>
        }
      }
    </section>
  `,
  styles: `
    .panel { padding: 22px; border: 1px solid var(--color-border); border-radius: 16px; background: var(--color-surface); box-shadow: var(--shadow-card); }
    h2 { margin: 0; font: 500 1.35rem/1.2 Georgia, 'Times New Roman', serif; color: var(--color-text); }
    h3 { margin: 20px 0 8px; font: 650 .95rem var(--font-body); color: var(--color-text); }
    .note { margin: 6px 0 14px; padding: 8px 12px; border: 1px solid var(--color-warning-border); border-radius: 9px; background: var(--color-warning-bg); color: var(--color-warning-text); font-size: .78rem; }
    .form { display: grid; grid-template-columns: repeat(auto-fit, minmax(300px, 1fr)); gap: 16px; align-items: start; }
    .field, .rows { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; border: 0; min-width: 0; }
    label, legend { padding: 0; color: var(--color-muted); font-size: .74rem; font-weight: 700; }
    input, select { min-height: 38px; min-width: 0; padding: 0 10px; border: 1px solid var(--color-border); border-radius: 9px; background: var(--color-surface-2); color: var(--color-text); font: inherit; font-size: .84rem; }
    input[type='range'] { padding: 0; accent-color: var(--color-focus); }
    input[aria-invalid='true'] { border-color: var(--color-negative); }
    input:focus-visible, select:focus-visible, button:focus-visible, summary:focus-visible { outline: 3px solid var(--color-focus); outline-offset: 2px; }
    .pair { display: grid; grid-template-columns: 100px 1fr; gap: 10px; align-items: center; }
    .row { display: grid; grid-template-columns: 1fr 1fr auto; gap: 8px; align-items: center; }
    small { color: var(--color-subtle); font-size: .72rem; } .row small { grid-column: 1 / -1; }
    small.err, .err { color: var(--color-negative); font-weight: 650; }
    .ghost, .reset { min-height: 36px; padding: 0 12px; border: 1px solid var(--color-border); border-radius: 9px; background: transparent; color: var(--color-link); font: inherit; font-size: .78rem; font-weight: 650; cursor: pointer; align-self: flex-start; }
    .reset { background: var(--color-brand); border-color: var(--color-brand); color: var(--color-on-brand); }
    .out { min-height: 24px; margin-top: 12px; }
    .msg { margin: 0; color: var(--color-muted); font-size: .82rem; }
    .errbox { padding: 10px 12px; border: 1px solid var(--color-negative); border-radius: 9px; background: var(--color-negative-bg); color: var(--color-text); font-weight: 600; }
    .scroll { overflow-x: auto; }
    .cmp { width: 100%; border-collapse: collapse; font-size: .82rem; font-variant-numeric: tabular-nums; color: var(--color-text); }
    .cmp th, .cmp td { padding: 8px 10px; border-bottom: 1px solid var(--color-border); text-align: right; }
    .cmp th:first-child, .cmp td:first-child { text-align: left; } .cmp thead th { color: var(--color-muted); font-size: .7rem; text-transform: uppercase; letter-spacing: .04em; }
    .cmp tbody th { font-weight: 600; } .why td { color: var(--color-subtle); font-size: .72rem; text-align: left; border-bottom-style: dashed; }
    .sr { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); }
    .warnings { margin: 14px 0 0; padding: 10px 14px; list-style: none; border: 1px solid var(--color-warning-border); border-radius: 9px; background: var(--color-warning-bg); color: var(--color-warning-text); font-size: .8rem; }
    .assume { margin-top: 12px; color: var(--color-muted); font-size: .8rem; } .assume summary { cursor: pointer; font-weight: 650; }
  `,
})
export class WhatIfSimulator implements OnInit {
  private readonly service = inject(InsightsService);
  private readonly destroyRef = inject(DestroyRef);

  readonly sectors = input<string[]>([]);
  readonly symbols = input<string[]>([]);
  readonly cash = input<number | null>(null);

  protected readonly min = SHOCK_MIN;
  protected readonly max = SHOCK_MAX;
  protected readonly form = signal<Form>(EMPTY);
  protected readonly scenarios = signal<Scenario[]>([]);
  protected readonly running = signal(false);
  protected readonly result = signal<SimResponse | null>(null);
  protected readonly serverError = signal<string | null>(null);
  private readonly schedule$ = new Subject<SimRequest | null>();

  protected readonly selectedScenario = computed(() => this.scenarios().find(s => s.id === this.form().scenario));

  protected readonly errors = computed<Record<string, string>>(() => {
    const f = this.form();
    const out: Record<string, string> = {};
    const shock = (value: string): string | null => {
      const n = Number(value);
      if (value.trim() === '' || !Number.isFinite(n)) return 'Enter a number.';
      return n < SHOCK_MIN || n > SHOCK_MAX ? `Must be between ${SHOCK_MIN}% and ${SHOCK_MAX}%.` : null;
    };
    if (f.market.trim() !== '') { const e = shock(f.market); if (e) out['market'] = e; }
    const check = (kind: RowKind, rows: Row[], validate: (r: Row) => string | null) =>
      rows.forEach((r, i) => { if (!this.blank(r)) { const e = validate(r); if (e) out[`${kind}-${i}`] = e; } });
    check('sector', f.sector, r => !r.a.trim() ? 'Choose a sector.' : shock(r.b));
    check('stock', f.stock, r => !r.a.trim() ? 'Enter a symbol.' : shock(r.b));
    check('add', f.add, r => !r.a.trim() ? 'Enter a symbol.' : !(Number(r.b) > 0) || r.b.trim() === '' ? 'Amount must be greater than 0.' : null);
    check('reduce', f.reduce, r => {
      if (!r.a.trim()) return 'Enter a symbol.';
      const n = Number(r.b);
      return r.b.trim() === '' || !(n > 0 && n <= 100) ? 'Percent must be above 0 and at most 100.' : null;
    });
    const cash = this.cash();
    const spend = f.add.filter(r => !this.blank(r)).reduce((sum, r) => sum + (Number(r.b) || 0), 0);
    if (cash != null && spend > cash) out['cash'] = `Purchases total ${money(spend)}, which is more than your ${money(cash)} cash.`;
    return out;
  });
  protected readonly hasErrors = computed(() => Object.keys(this.errors()).length > 0);

  protected readonly lines = computed<Line[]>(() => {
    const res = this.result();
    if (!res) return [];
    const { before: b, after: a } = res;
    const row = (label: string, key: keyof SimState, fmt: (v: number | null) => string, unit: (d: number) => string, reasonKey?: string): Line => {
      const x = b[key] as number | null, y = a[key] as number | null;
      return { label, before: fmt(x), after: fmt(y), change: x == null || y == null ? 'Unavailable' : unit(y - x), reason: x == null || y == null ? res.unavailable[reasonKey ?? key] : undefined };
    };
    const sign = (d: number) => (d > 0 ? '▲ +' : d < 0 ? '▼ −' : '');
    const abs = Math.abs;
    const score = (d: number) => `${sign(d)}${num(abs(d), 1)}`;
    const percent = (d: number) => `${sign(d)}${pct(abs(d))}`;
    const dollars = (d: number) => `${sign(d)}${money(abs(d))}`;
    const text = (label: string, before: string | null, after: string | null): Line => ({ label, before: riskLabel(before), after: riskLabel(after), change: before === after ? 'No change' : 'Changed' });
    return [
      row('Total value', 'totalValue', money, dollars),
      row('Cash', 'cash', money, dollars),
      row('Invested', 'investedValue', money, dollars),
      row('Health score', 'healthScore', v => num(v, 1), score),
      row('Diversification score', 'diversificationScore', v => num(v, 1), score),
      row('Risk score', 'riskScore', v => num(v, 1), score),
      text('Rule-based risk class', b.ruleRiskClass, a.ruleRiskClass),
      text('Neural risk class', b.neuralRiskClass, a.neuralRiskClass),
      row('Largest holding', 'maxHoldingWeight', v => pct(v), percent),
      row('Largest sector', 'maxSectorWeight', v => pct(v), percent),
      row('Volatility', 'volatility', v => pct(v), percent),
      row('Average correlation', 'averageCorrelation', v => num(v, 2), d => `${sign(d)}${num(abs(d), 2)}`),
    ];
  });

  protected readonly sectorRows = computed(() => {
    const res = this.result();
    if (!res) return [];
    const names = [...new Set([...res.before.sectors, ...res.after.sectors].map(s => s.sector))];
    const weight = (list: { sector: string; weight: number }[], name: string) => list.find(s => s.sector === name)?.weight ?? 0;
    return names.map(sector => {
      const x = weight(res.before.sectors, sector), y = weight(res.after.sectors, sector);
      const d = (y - x) * 100;
      return { sector, before: pct(x), after: pct(y), change: d === 0 ? '0.0 pts' : `${d > 0 ? '▲ +' : '▼ −'}${Math.abs(d).toFixed(1)} pts`, delta: d };
    });
  });

  ngOnInit(): void {
    this.service.scenarios().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({ next: list => this.scenarios.set(list), error: () => this.scenarios.set([]) });
    this.schedule$.pipe(
      debounceTime(DEBOUNCE_MS),
      // switchMap cancels the in-flight HTTP call, so only the latest request's response is applied.
      switchMap((request): Observable<SimOutcome> => request
        ? this.service.simulate(request).pipe(map(result => ({ result })), catchError(error => of({ error: insightsErrorMessage(error, 'The simulation could not be completed. Please try again.') })))
        : of(null)),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(outcome => {
      this.running.set(false);
      if (!outcome) { this.result.set(null); this.serverError.set(null); return; }
      if ('result' in outcome) { this.result.set(outcome.result); this.serverError.set(null); } else { this.serverError.set(outcome.error); }
    });
  }

  protected patch(change: Partial<Form>): void {
    this.form.update(f => ({ ...f, ...change }));
    this.queue();
  }

  protected addRow(kind: RowKind): void {
    this.form.update(f => ({ ...f, [kind]: [...f[kind], { a: '', b: '' }] }));
  }

  protected remove(kind: RowKind, index: number): void {
    this.form.update(f => ({ ...f, [kind]: f[kind].filter((_, i) => i !== index) }));
    this.queue();
  }

  protected edit(kind: RowKind, index: number, field: 'a' | 'b', value: string): void {
    this.form.update(f => ({ ...f, [kind]: f[kind].map((r, i) => i === index ? { ...r, [field]: value } : r) }));
    this.queue();
  }

  protected reset(): void {
    this.form.set(EMPTY);
    this.running.set(false);
    this.serverError.set(null);
    this.result.set(null);
    this.schedule$.next(null);
  }

  /** Pushes the current form (or null when invalid/empty) into the debounced stream. */
  private queue(): void {
    const request = this.hasErrors() ? null : this.build();
    this.running.set(request !== null);
    if (request === null) { this.serverError.set(null); }
    this.schedule$.next(request);
  }

  private build(): SimRequest | null {
    const f = this.form();
    const request: SimRequest = {};
    if (f.scenario) request.scenario = f.scenario;
    if (f.market.trim() !== '') request.marketShockPercent = Number(f.market);
    const used = (rows: Row[]) => rows.filter(r => !this.blank(r));
    if (used(f.sector).length) request.sectorShocks = used(f.sector).map(r => ({ sector: r.a.trim(), percent: Number(r.b) }));
    if (used(f.stock).length) request.stockShocks = used(f.stock).map(r => ({ symbol: r.a.trim().toUpperCase(), percent: Number(r.b) }));
    if (used(f.add).length) request.additions = used(f.add).map(r => ({ symbol: r.a.trim().toUpperCase(), amount: Number(r.b) }));
    if (used(f.reduce).length) request.reductions = used(f.reduce).map(r => ({ symbol: r.a.trim().toUpperCase(), percent: Number(r.b) }));
    return Object.keys(request).length ? request : null;
  }

  private blank(row: Row): boolean {
    return !row.a.trim() && !row.b.trim();
  }
}
