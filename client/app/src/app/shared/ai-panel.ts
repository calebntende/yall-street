import { DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { ChangeDetectorRef, Component, ElementRef, EventEmitter, Input, OnDestroy, OnInit, Output, ViewChild, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Subscription } from 'rxjs';
import { RealtimeService, TradeInsight } from './realtime.service';

interface Chart { type: 'line' | 'bar'; title: string; yLabel: string; labels: string[]; series: { name: string; values: number[] }[]; }
interface Reply { answer: string; chart: Chart | null; sources: { name: string; asOf: string | null }[]; followUps: string[]; intent: string; generatedAt: string; }
interface ChatMessage {
  role: 'user' | 'ai';
  text: string;
  reply?: Reply;
  error?: boolean;
  automated?: boolean;
  eventId?: string;
  generatedAt?: string;
  /** Complete backend answer; `displayedResponse` is the portion currently visible. */
  fullResponse?: string;
  displayedResponse?: string;
  isStreaming?: boolean;
  stopped?: boolean;
  done?: boolean;
}

export enum ResponseState { IDLE = 'IDLE', WAITING_FOR_RESPONSE = 'WAITING_FOR_RESPONSE', STREAMING = 'STREAMING', COMPLETED = 'COMPLETED', STOPPED = 'STOPPED', ERROR = 'ERROR' }

/** Animation tuning: one tick every WORD_INTERVAL_MS, revealing WORDS_PER_TICK words (more for long answers). */
export const WORD_INTERVAL_MS = 90;
/** The word reveal is the feature itself, so it is paced even when the OS requests reduced motion; decorative motion (fades, cursor blink, bar growth, pulsing dots) is still disabled. */
export const REVEAL_IGNORES_REDUCED_MOTION = true;
export const LONG_RESPONSE_WORDS = 150;
export const MAX_WORDS_PER_TICK = 4;
const BOTTOM_THRESHOLD_PX = 48;

const COLORS = ['#38bdf8', '#34d399', '#fbbf24', '#f472b6'];
const STARTERS = ['How is my portfolio performing?', 'Which holdings are my best and worst?', 'How does my portfolio compare to the S&P 500?', 'What is diversification?'];

/** Y'all Street Insights: a rule-based, read-only assistant backed by POST /api/assistant/query (not generative AI). */
@Component({
  selector: 'app-ai-panel',
  imports: [FormsModule, DatePipe, RouterLink],
  template: `
    <header class="ai-head">
      <div>
        <h2>Y’all Street Insights</h2>
        <p>Rule-based financial assistant · not generative AI</p>
      </div>
      <button type="button" class="ai-close" aria-label="Close assistant panel" (click)="closed.emit()">✕</button>
    </header>
    <a class="ai-insights-link" routerLink="/insights">Open Portfolio Intelligence →</a>
    <div class="ai-log" #log role="log" aria-live="off" (scroll)="onScroll()">
      <p class="ai-note">Answers are calculated from your account and market data using fixed rules. Read-only; not investment advice.</p>
      @if (messages.length === 0) {
        <section class="welcome" aria-labelledby="welcome-heading">
          <p class="welcome-eyebrow">Portfolio intelligence</p>
          <h3 id="welcome-heading">Welcome to Y’all Street Insights</h3>
          <p>Better understand your portfolio, explore market movements, and evaluate potential investment scenarios.</p>
          <h4>Explore your portfolio</h4>
          <div class="welcome-questions">
            @for (q of suggestions; track q) { <button type="button" (click)="send(q)" [disabled]="busy">{{ q }}</button> }
          </div>
        </section>
      }
      @for (m of messages; track $index) {
        <div class="msg" [class.user]="m.role === 'user'" [class.error]="m.error" [class.automated]="m.automated">
          <span class="msg-text">{{ m.displayedResponse ?? m.text }}</span>@if (m.isStreaming) {<span class="cursor" aria-hidden="true"></span>}
          @if (m.stopped) { <small class="stopped-note">Response stopped</small> }
          @if (m.automated && m.generatedAt) {
            <small class="message-time">{{ m.generatedAt | date: 'MMM d, h:mm a' }}</small>
          }
          @if (m.done && m.reply?.chart; as c) {
            <figure class="chart fade-in">
              <figcaption>{{ c.title }} <span>({{ c.yLabel }})</span></figcaption>
              @if (c.type === 'bar') {
                @for (label of c.labels; track $index; let i = $index) {
                  <div class="bar-row">
                    <span>{{ label }}</span>
                    <div class="track"><i [style.width.%]="barWidth(c, c.series[0].values[i])" [class.neg]="c.series[0].values[i] < 0" [class.pos]="c.yLabel === '%' && c.series[0].values[i] >= 0"></i></div>
                    <b>{{ c.series[0].values[i] }}{{ c.yLabel === '%' ? '%' : '' }}</b>
                  </div>
                }
              } @else {
                <svg viewBox="0 0 200 80" preserveAspectRatio="none" role="img" [attr.aria-label]="c.title">
                  @for (l of c.series; track l.name; let i = $index) { <polyline fill="none" [attr.stroke]="color(i)" stroke-width="1.5" vector-effect="non-scaling-stroke" [attr.points]="points(c, l.values)" /> }
                </svg>
                <div class="legend">@for (l of c.series; track l.name; let i = $index) { <span><i [style.background]="color(i)"></i>{{ l.name }}</span> }</div>
              }
            </figure>
          }
          @if ((m.done || (m.stopped && m.displayedResponse)) && m.reply?.sources?.length) {
            <small class="src">Sources: @for (s of m.reply!.sources; track s.name; let last = $last) {{{ s.name }}{{ s.asOf ? ' (' + (s.asOf | date: 'MMM d, h:mm a') + ')' : '' }}{{ last ? '' : '; ' }}}</small>
          }
        </div>
      }
      @if (state === 'WAITING_FOR_RESPONSE') {
        <div class="msg thinking" role="status" aria-label="Assistant is thinking"><i></i><i></i><i></i></div>
      }
    </div>
    @if (!atBottom) {
      <button type="button" class="scroll-bottom" aria-label="Scroll to latest message" (click)="scrollToBottom()">↓</button>
    }
    <div class="sr-only" role="status" aria-live="polite">{{ announcement }}</div>
    @if (messages.length > 0 && suggestions.length > 0) {
      <div class="ai-suggest" aria-label="Suggested follow-up questions">
        @for (q of suggestions; track q) { <button type="button" (click)="send(q)" [disabled]="busy">{{ q }}</button> }
      </div>
    }
    <form class="ai-input" (submit)="send(draft); $event.preventDefault()">
      <input name="draft" [(ngModel)]="draft" maxlength="300" placeholder="Ask about your portfolio or the market" aria-label="Message" autocomplete="off">
      <button type="button" class="action" [class.stop]="busy" [attr.aria-label]="busy ? 'Stop response' : 'Send message'" [disabled]="!busy && !draft.trim()" (click)="onAction()">
        @if (busy) { <svg viewBox="0 0 24 24" aria-hidden="true"><rect x="6" y="6" width="12" height="12" rx="2" fill="currentColor"/></svg> } @else { Send }
      </button>
    </form>
  `,
  styles: `
    :host { position: relative; display: flex; height: 100%; flex-direction: column; background: var(--color-surface); color: var(--color-text); }
    .ai-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; padding: 16px 18px; border-bottom: 1px solid var(--color-border); }
    .ai-head h2 { margin: 0; font: 500 1.3rem/1.2 var(--font-heading); }
    .ai-head p { margin: 4px 0 0; color: var(--color-muted); font-size: .72rem; }
    .ai-insights-link { margin: 10px 18px 0; color: var(--color-link); font-size: .8rem; font-weight: 650; }
    .ai-close { border: 0; background: transparent; color: var(--color-muted); font-size: 1.1rem; cursor: pointer; }
    .ai-log { display: flex; flex: 1; min-height: 0; flex-direction: column; gap: 10px; padding: 16px 18px; overflow-y: auto; }
    .ai-note { margin: 0; color: var(--color-muted); font-size: .72rem; }
    .welcome { padding: 15px; border: 1px solid var(--color-border); border-radius: 14px; background: var(--color-surface-2); }
    .welcome-eyebrow { margin: 0 0 6px; color: var(--color-link); font-size: .66rem; font-weight: 700; letter-spacing: .12em; text-transform: uppercase; }
    .welcome h3 { margin: 0; font: 600 1rem/1.3 var(--font-heading); }
    .welcome > p:not(.welcome-eyebrow) { margin: 8px 0 14px; color: var(--color-muted); font-size: .78rem; line-height: 1.45; }
    .welcome h4 { margin: 0 0 8px; font-size: .73rem; }
    .welcome-questions { display: flex; flex-wrap: wrap; gap: 7px; }
    .welcome-questions button { padding: 7px 10px; border: 1px solid var(--color-border); border-radius: 999px; background: var(--color-surface); color: var(--color-link); font: inherit; font-size: .71rem; text-align: left; cursor: pointer; }
    .welcome-questions button:hover, .ai-suggest button:hover { background: var(--color-hover); }
    .welcome-questions button:focus-visible, .ai-suggest button:focus-visible, .ai-close:focus-visible, .ai-input button:focus-visible { outline: 3px solid var(--color-focus); outline-offset: 2px; }
    .msg { max-width: 85%; padding: 10px 13px; border: 1px solid var(--color-border); border-radius: 12px 12px 12px 3px; background: var(--color-surface-2); align-self: flex-start; font-size: .85rem; line-height: 1.45; white-space: pre-wrap; }
    .msg.user { border-radius: 12px 12px 3px 12px; background: var(--color-brand); color: var(--color-on-brand, #fff); align-self: flex-end; }
    .msg.error { border-color: var(--color-negative, #ef4444); }
    .msg.automated { border-color: color-mix(in srgb, var(--color-brand) 40%, var(--color-border)); }
    .message-time { display: block; margin-top: 5px; color: var(--color-muted); font-size: .68rem; }
    .msg.tools { color: var(--color-muted); font-style: italic; }
    .chart { margin: 10px 0 0; white-space: normal; }
    .chart figcaption { margin-bottom: 6px; color: var(--color-muted); font-size: .72rem; }
    .chart svg { width: 100%; height: 90px; }
    .legend { display: flex; flex-wrap: wrap; gap: 10px; font-size: .7rem; }
    .legend i { display: inline-block; width: 8px; height: 8px; margin-right: 4px; border-radius: 50%; }
    .bar-row { display: grid; grid-template-columns: minmax(48px, 30%) 1fr auto; align-items: center; gap: 8px; margin: 3px 0; font-size: .72rem; }
    .bar-row span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .track { height: 8px; border-radius: 4px; background: var(--color-border); overflow: hidden; }
    .track i { display: block; height: 100%; border-radius: 4px; background: var(--color-brand); transform-origin: left center; animation: grow 450ms ease-out; }
    .track i.pos { background: var(--color-positive, #22c55e); }
    .track i.neg { background: var(--color-negative, #ef4444); }
    .src { display: block; margin-top: 8px; color: var(--color-muted); font-size: .68rem; white-space: normal; }
    .ai-suggest { display: flex; flex-wrap: wrap; gap: 8px; padding: 0 18px 12px; }
    .ai-suggest button { padding: 6px 11px; border: 1px solid var(--color-border); border-radius: 999px; background: transparent; color: var(--color-link); font: inherit; font-size: .75rem; cursor: pointer; }
    .ai-input { display: flex; gap: 8px; padding: 12px 18px; border-top: 1px solid var(--color-border); }
    .ai-input input { flex: 1; min-width: 0; padding: 10px 12px; border: 1px solid var(--color-border); border-radius: 999px; background: var(--color-search-bg); color: var(--color-text); }
    .ai-input button { width: 72px; flex: none; display: inline-flex; align-items: center; justify-content: center; padding: 0; border: 0; border-radius: 999px; background: var(--color-brand); color: #fff; font-weight: 650; cursor: pointer; transition: background-color 180ms ease, color 180ms ease; }
    .ai-input button.stop { background: var(--color-text); color: var(--color-surface); }
    .ai-input button svg { width: 18px; height: 18px; }
    .msg:not(.user):not(.thinking) { animation: fade-in 150ms ease-out; }
    .msg.thinking { display: flex; gap: 5px; padding: 14px 16px; }
    .thinking i { width: 6px; height: 6px; border-radius: 50%; background: var(--color-muted); animation: pulse 1.2s ease-in-out infinite; }
    .thinking i:nth-child(2) { animation-delay: .15s; }
    .thinking i:nth-child(3) { animation-delay: .3s; }
    .cursor { display: inline-block; width: 2px; height: 1em; margin-left: 2px; vertical-align: text-bottom; background: currentColor; animation: blink 1s steps(2, start) infinite; }
    .chart.fade-in { animation: fade-in 250ms ease-out; }
    .stopped-note { display: block; margin-top: 5px; color: var(--color-muted); font-size: .68rem; }
    .scroll-bottom { position: absolute; right: 24px; bottom: 76px; width: 32px; height: 32px; border: 1px solid var(--color-border); border-radius: 50%; background: var(--color-surface-2); color: var(--color-text); cursor: pointer; }
    .sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
    @keyframes grow { from { transform: scaleX(0); } to { transform: scaleX(1); } }
    @keyframes fade-in { from { opacity: 0; } to { opacity: 1; } }
    @keyframes pulse { 0%, 80%, 100% { opacity: .25; } 40% { opacity: 1; } }
    @keyframes blink { to { visibility: hidden; } }
    @media (prefers-reduced-motion: reduce) { .msg, .chart, .track i, .thinking i, .cursor, .ai-input button { animation: none !important; transition: none !important; } }
    button:disabled { opacity: .5; cursor: default; }
  `,
})
export class AiPanel implements OnInit, OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly realtime = inject(RealtimeService);
  private readonly seenInsightIds = new Set<string>();
  private insightSubscription?: Subscription;
  @Output() closed = new EventEmitter<void>();
  @ViewChild('log') private log?: ElementRef<HTMLElement>;
  suggestions = STARTERS;
  messages: ChatMessage[] = [];
  draft = '';
  state: ResponseState = ResponseState.IDLE;
  atBottom = true;
  announcement = '';
  private requestSub?: Subscription;
  private timer?: ReturnType<typeof setTimeout>;
  private requestId = 0;
  private active?: ChatMessage;

  get isWaiting(): boolean { return this.state === ResponseState.WAITING_FOR_RESPONSE; }
  get isStreaming(): boolean { return this.state === ResponseState.STREAMING; }

  get busy(): boolean {
    return this.state === ResponseState.WAITING_FOR_RESPONSE || this.state === ResponseState.STREAMING;
  }

  ngOnInit(): void {
    if (!this.realtimeEnabled) return;
    this.insightSubscription = this.realtime.insights$.subscribe(insight => this.appendInsight(insight));
    this.realtime.connect();
  }

  @Input() realtimeEnabled = true;

  ngOnDestroy(): void {
    this.insightSubscription?.unsubscribe();
    this.cancelPending();
  }

  onAction(): void {
    if (this.busy) this.stop(); else this.send(this.draft);
  }

  send(text: string): void {
    const message = text.trim();
    if (!message || this.busy) return;
    this.messages.push({ role: 'user', text: message });
    if (text === this.draft) this.draft = '';
    this.state = ResponseState.WAITING_FOR_RESPONSE;
    this.announcement = '';
    this.changeDetector.markForCheck();
    const id = ++this.requestId;
    this.requestSub = this.http.post<Reply>('/api/assistant/query', { message }).subscribe({
      next: r => {
        if (id !== this.requestId) return;
        this.suggestions = r.followUps?.length ? r.followUps : STARTERS;
        this.startStreaming({ role: 'ai', text: r.answer, fullResponse: r.answer, displayedResponse: '', reply: r });
      },
      error: e => {
        if (id !== this.requestId) return;
        this.messages.push({ role: 'ai', error: true, text: e?.error?.message ?? 'Sorry, I could not answer that right now.' });
        this.state = ResponseState.ERROR;
        this.finishUi();
      },
    });
    this.forceScroll();
  }

  /** Cancels the in-flight request and animation, keeping whatever text is already visible. */
  stop(): void {
    if (!this.busy) return;
    this.requestId++;
    this.cancelPending();
    const m = this.active;
    if (m) {
      m.isStreaming = false;
      m.stopped = true;
    }
    this.active = undefined;
    this.state = ResponseState.STOPPED;
    this.finishUi();
  }

  onScroll(): void {
    const el = this.log?.nativeElement;
    if (el) this.atBottom = el.scrollHeight - el.scrollTop - el.clientHeight <= BOTTOM_THRESHOLD_PX;
    this.changeDetector.markForCheck();
  }

  scrollToBottom(): void {
    this.atBottom = true;
    this.forceScroll();
  }

  color(i: number): string { return COLORS[i % COLORS.length]; }

  barWidth(chart: Chart, value: number): number {
    const max = Math.max(...chart.series[0].values.map(Math.abs), 0.0001);
    return Math.max(2, (Math.abs(value) / max) * 100);
  }

  points(chart: Chart, values: number[]): string {
    const all = chart.series.flatMap(l => l.values);
    const min = Math.min(...all), span = (Math.max(...all) - min) || 1;
    return values.map((v, i) => `${(i / Math.max(values.length - 1, 1)) * 200},${76 - ((v - min) / span) * 72}`).join(' ');
  }

  private startStreaming(message: ChatMessage): void {
    this.messages.push(message);
    this.active = message;
    // Tokens keep whitespace so paragraphs, lists and values reassemble exactly; words are never cut in half.
    const tokens = (message.fullResponse ?? message.text).split(/(\s+)/);
    const wordCount = tokens.length / 2;
    if (wordCount <= 1 || (!REVEAL_IGNORES_REDUCED_MOTION && this.prefersReducedMotion())) {
      this.complete(message);
      return;
    }
    message.displayedResponse = '';
    message.isStreaming = true;
    this.state = ResponseState.STREAMING;
    const perTick = Math.min(MAX_WORDS_PER_TICK, Math.max(1, Math.ceil(wordCount / LONG_RESPONSE_WORDS)));
    let index = 0;
    const tick = () => {
      if (this.active !== message) return;
      let words = 0;
      while (index < tokens.length && words < perTick) {
        message.displayedResponse += tokens[index];
        if (tokens[index].trim()) words++;
        index++;
      }
      if (index >= tokens.length) {
        this.complete(message);
        return;
      }
      this.changeDetector.markForCheck();
      this.followScroll();
      this.timer = setTimeout(tick, WORD_INTERVAL_MS);
    };
    this.timer = setTimeout(tick, WORD_INTERVAL_MS);
    this.changeDetector.markForCheck();
  }

  private complete(message: ChatMessage): void {
    message.displayedResponse = message.fullResponse ?? message.text;
    message.isStreaming = false;
    message.done = true;
    this.active = undefined;
    this.timer = undefined;
    this.state = ResponseState.COMPLETED;
    this.announcement = message.text;
    this.finishUi();
  }

  private finishUi(): void {
    this.changeDetector.markForCheck();
    this.followScroll();
  }

  private cancelPending(): void {
    this.requestSub?.unsubscribe();
    this.requestSub = undefined;
    if (this.timer !== undefined) clearTimeout(this.timer);
    this.timer = undefined;
  }

  private prefersReducedMotion(): boolean {
    return typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  }

  private appendInsight(insight: TradeInsight): void {
    if (this.seenInsightIds.has(insight.eventId)) return;
    this.seenInsightIds.add(insight.eventId);
    this.messages.push({
      role: 'ai',
      text: insight.message,
      automated: true,
      eventId: insight.eventId,
      generatedAt: insight.generatedAt,
    });
    this.changeDetector.markForCheck();
    this.followScroll();
  }

  private followScroll(): void {
    if (this.atBottom) this.forceScroll();
  }

  private forceScroll(): void {
    requestAnimationFrame(() => this.log && (this.log.nativeElement.scrollTop = this.log.nativeElement.scrollHeight));
  }
}
