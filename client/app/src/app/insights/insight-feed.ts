import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, input, output, signal } from '@angular/core';
import { CATEGORIES, InsightStatus, InsightView } from './insights.models';
import { humanize } from './format';

export interface FeedFilters { category: string; severity: string; status: InsightStatus | 'ALL' }

const SEVERITY_ICON: Record<string, string> = { CRITICAL: '▲', WARNING: '◆', INFO: '●' };

@Component({
  selector: 'app-insight-feed',
  imports: [DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="panel" aria-labelledby="feed-title">
      <div class="head">
        <h2 id="feed-title">Insight feed</h2>
        <p class="helper">Generated from your holdings and activity. Not investment advice.</p>
      </div>
      <form class="filters" (submit)="$event.preventDefault()" aria-label="Filter insights">
        <label>Category
          <select [value]="filters().category" (change)="update({ category: $any($event.target).value })">
            <option value="">All categories</option>
            @for (c of categories; track c) { <option [value]="c">{{ humanize(c) }}</option> }
          </select>
        </label>
        <label>Severity
          <select [value]="filters().severity" (change)="update({ severity: $any($event.target).value })">
            <option value="">All severities</option>
            <option value="CRITICAL">Critical</option>
            <option value="WARNING">Warning</option>
            <option value="INFO">Info</option>
          </select>
        </label>
        <label>Status
          <select [value]="filters().status" (change)="update({ status: $any($event.target).value })">
            <option value="ACTIVE">Active</option>
            <option value="DISMISSED">Dismissed</option>
            <option value="RESOLVED">Resolved</option>
            <option value="EXPIRED">Expired</option>
            <option value="ALL">All</option>
          </select>
        </label>
        <label class="check"><input type="checkbox" [checked]="unreadOnly()" (change)="unreadOnly.set($any($event.target).checked)"> Unread only</label>
      </form>

      @if (loading()) {
        <div class="state" role="status">Loading insights…</div>
      } @else if (error()) {
        <div class="state err" role="alert"><span>{{ error() }}</span> <button type="button" class="link" (click)="retry.emit()">Try again</button></div>
      } @else if (visible().length === 0) {
        <div class="state" role="status">
          <strong>No insights match.</strong>
          <span>{{ items().length ? 'Try clearing the unread filter.' : 'Nothing to flag right now. New insights appear here as your portfolio changes.' }}</span>
        </div>
      } @else {
        <ul class="list" aria-label="Insights">
          @for (item of visible(); track item.id) {
            <li class="item" [class.unread]="!item.read" [attr.data-severity]="item.severity">
              <div class="badges">
                <span class="badge sev" [class]="'badge sev ' + item.severity.toLowerCase()"><span aria-hidden="true">{{ icon(item.severity) }}</span> {{ humanize(item.severity) }}</span>
                <span class="badge src">{{ item.source === 'NEURAL_NETWORK' ? 'Neural network' : 'Rule-based' }}</span>
                <span class="badge">{{ humanize(item.category) }}</span>
                @if (!item.read) { <span class="badge new">Unread</span> }
                @if (item.status !== 'ACTIVE') { <span class="badge">{{ humanize(item.status) }}</span> }
                <time class="when" [attr.datetime]="item.createdAt">{{ item.createdAt | date: 'MMM d, h:mm a' }}</time>
              </div>
              <h3>{{ item.title }}</h3>
              <p>{{ item.message }}</p>
              @if (item.recommendation) { <p class="rec"><b>Consider:</b> {{ item.recommendation }}</p> }
              <div class="actions">
                <button type="button" class="link" [attr.aria-expanded]="isOpen(item.id)" [attr.aria-controls]="'ev-' + item.id" (click)="toggle(item.id)">
                  {{ isOpen(item.id) ? 'Hide evidence' : 'Show evidence' }}
                </button>
                @if (!item.read) { <button type="button" class="link" (click)="markRead.emit(item)" [attr.aria-label]="'Mark “' + item.title + '” as read'">Mark read</button> }
                @if (item.status === 'ACTIVE') { <button type="button" class="link danger" (click)="dismiss.emit(item)" [attr.aria-label]="'Dismiss “' + item.title + '”'">Dismiss</button> }
              </div>
              @if (isOpen(item.id)) {
                <dl class="evidence" [id]="'ev-' + item.id">
                  @if (item.metric != null) { <div><dt>Metric</dt><dd>{{ item.metric }}</dd></div> }
                  @if (item.threshold != null) { <div><dt>Threshold</dt><dd>{{ item.threshold }}</dd></div> }
                  @for (e of evidenceRows(item); track e[0]) { <div><dt>{{ humanize(e[0]) }}</dt><dd>{{ e[1] }}</dd></div> }
                  @if (item.metric == null && item.threshold == null && evidenceRows(item).length === 0) { <div><dt>Evidence</dt><dd>None recorded</dd></div> }
                </dl>
              }
            </li>
          }
        </ul>
      }
    </section>
  `,
  styles: `
    .panel { padding: 22px; border: 1px solid var(--color-border); border-radius: 16px; background: var(--color-surface); box-shadow: var(--shadow-card); }
    h2 { margin: 0; font: 500 1.35rem/1.2 Georgia, 'Times New Roman', serif; color: var(--color-text); }
    .helper { margin: 6px 0 0; color: var(--color-subtle); font-size: .78rem; }
    .filters { display: flex; flex-wrap: wrap; gap: 12px 16px; align-items: end; margin: 16px 0; }
    label { display: flex; flex-direction: column; gap: 4px; color: var(--color-muted); font-size: .72rem; font-weight: 650; }
    label.check { flex-direction: row; align-items: center; gap: 7px; min-height: 38px; }
    select { min-height: 38px; padding: 0 10px; border: 1px solid var(--color-border); border-radius: 9px; background: var(--color-surface-2); color: var(--color-text); font: inherit; font-size: .82rem; }
    select:focus-visible, input:focus-visible, .link:focus-visible { outline: 3px solid var(--color-focus); outline-offset: 2px; }
    .state { display: flex; flex-direction: column; gap: 4px; padding: 22px; border: 1px dashed var(--color-border); border-radius: 12px; background: var(--color-surface-2); color: var(--color-muted); font-size: .85rem; }
    .state.err { flex-direction: row; align-items: center; gap: 12px; border-style: solid; border-color: var(--color-negative); color: var(--color-negative); }
    .list { display: grid; gap: 10px; margin: 0; padding: 0; list-style: none; }
    .item { padding: 14px 16px; border: 1px solid var(--color-border); border-left-width: 4px; border-radius: 12px; background: var(--color-surface-2); }
    .item[data-severity='CRITICAL'] { border-left-color: var(--color-negative); }
    .item[data-severity='WARNING'] { border-left-color: var(--color-warning-border); }
    .item[data-severity='INFO'] { border-left-color: var(--color-inspection); }
    .item.unread h3 { font-weight: 750; }
    .badges { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
    .badge { padding: 2px 9px; border: 1px solid var(--color-border); border-radius: 999px; background: var(--color-surface); color: var(--color-muted); font-size: .68rem; font-weight: 650; }
    .badge.critical { background: var(--color-negative-bg); border-color: var(--color-negative); color: var(--color-negative); }
    .badge.warning { background: var(--color-warning-bg); border-color: var(--color-warning-border); color: var(--color-warning-text); }
    .badge.info { color: var(--color-inspection); border-color: var(--color-inspection); }
    .badge.new { background: var(--color-positive-bg); border-color: var(--color-positive); color: var(--color-positive); }
    .when { margin-left: auto; color: var(--color-subtle); font-size: .7rem; }
    h3 { margin: 9px 0 4px; color: var(--color-text); font: 650 .95rem/1.3 var(--font-body); }
    p { margin: 0 0 6px; color: var(--color-text); font-size: .84rem; line-height: 1.45; }
    .rec { color: var(--color-muted); }
    .actions { display: flex; flex-wrap: wrap; gap: 14px; margin-top: 8px; }
    .link { padding: 4px 0; border: 0; background: transparent; color: var(--color-link); font: inherit; font-size: .78rem; font-weight: 650; cursor: pointer; text-decoration: underline; }
    .link.danger { color: var(--color-negative); }
    .evidence { display: grid; grid-template-columns: repeat(auto-fill, minmax(170px, 1fr)); gap: 10px; margin: 10px 0 0; padding: 10px 12px; border-radius: 10px; background: var(--color-surface); border: 1px solid var(--color-border); }
    .evidence dt { color: var(--color-muted); font-size: .66rem; font-weight: 700; letter-spacing: .04em; text-transform: uppercase; }
    .evidence dd { margin: 2px 0 0; color: var(--color-text); font-size: .8rem; overflow-wrap: anywhere; }
  `,
})
export class InsightFeed {
  readonly items = input<InsightView[]>([]);
  readonly loading = input(false);
  readonly error = input<string | null>(null);
  readonly filters = input<FeedFilters>({ category: '', severity: '', status: 'ACTIVE' });
  readonly filtersChange = output<FeedFilters>();
  readonly markRead = output<InsightView>();
  readonly dismiss = output<InsightView>();
  readonly retry = output<void>();

  protected readonly categories = CATEGORIES;
  protected readonly unreadOnly = signal(false);
  private readonly opened = signal<ReadonlySet<number | string>>(new Set());
  protected readonly visible = computed(() => this.unreadOnly() ? this.items().filter(i => !i.read) : this.items());
  protected readonly humanize = humanize;

  protected icon(severity: string): string { return SEVERITY_ICON[severity] ?? '●'; }
  protected isOpen(id: number | string): boolean { return this.opened().has(id); }

  protected toggle(id: number | string): void {
    const next = new Set(this.opened());
    if (!next.delete(id)) next.add(id);
    this.opened.set(next);
  }

  protected update(change: Partial<FeedFilters>): void {
    this.filtersChange.emit({ ...this.filters(), ...change });
  }

  protected evidenceRows(item: InsightView): [string, string][] {
    return Object.entries(item.evidence ?? {}).map(([key, value]) => [key, typeof value === 'object' && value !== null ? JSON.stringify(value) : String(value)]);
  }
}
