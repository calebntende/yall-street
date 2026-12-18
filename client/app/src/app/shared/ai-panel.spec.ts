import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AiPanel, ResponseState, WORD_INTERVAL_MS } from './ai-panel';
import { RealtimeService, TradeInsight } from './realtime.service';

describe('AiPanel', () => {
  let insights$: Subject<TradeInsight>;
  let realtime: { insights$: Subject<TradeInsight>; connect: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    insights$ = new Subject<TradeInsight>();
    realtime = { insights$, connect: vi.fn() };
    TestBed.configureTestingModule({
      imports: [AiPanel],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: RealtimeService, useValue: realtime },
      ],
    });
  });

  afterEach(() => {
    insights$.complete();
  });

  it('appends automatic insights once and preserves them when the panel closes', () => {
    const fixture = TestBed.createComponent(AiPanel);
    fixture.detectChanges();
    const insight = {
      eventId: 'trade-1',
      message: 'Your purchase of 2 shares of AAPL is complete.',
      generatedAt: '2026-12-01T10:00:00Z',
    };

    insights$.next(insight);
    insights$.next(insight);
    fixture.detectChanges();
    fixture.componentInstance.closed.emit();

    expect(fixture.componentInstance.messages).toHaveLength(1);
    expect(fixture.nativeElement.textContent).toContain(insight.message);
    expect(fixture.nativeElement.textContent).toContain('Dec 1, 10:00 AM');
    expect(realtime.connect).toHaveBeenCalledOnce();
    fixture.destroy();
  });

  it('shows supported starter questions in a welcome state before the conversation begins', () => {
    const fixture = TestBed.createComponent(AiPanel);
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Welcome to Y’all Street Insights');
    expect(fixture.nativeElement.textContent).toContain('How is my portfolio performing?');

    fixture.componentInstance.messages.push({ role: 'user', text: 'How is my portfolio performing?' });
    (fixture.componentInstance as unknown as { changeDetector: { markForCheck(): void } }).changeDetector.markForCheck();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Welcome to Y’all Street Insights');
    fixture.destroy();
  });

  describe('progressive responses', () => {
    const ANSWER = 'Your portfolio is worth $12,345.67 today.\n\n- AAPL: +4.25%\n- MSFT: -1.10%';
    const reply = { answer: ANSWER, chart: { type: 'bar', title: 'Holdings', yLabel: '%', labels: ['AAPL'], series: [{ name: 's', values: [4.25] }] }, sources: [{ name: 'Portfolio', asOf: null }], followUps: [], intent: 'x', generatedAt: '2026-12-01T10:00:00Z' };
    let http: HttpTestingController;

    function setup(reducedMotion = false) {
      vi.stubGlobal('matchMedia', () => ({ matches: reducedMotion }));
      vi.stubGlobal('requestAnimationFrame', (cb: () => void) => { cb(); return 0; });
      const fixture = TestBed.createComponent(AiPanel);
      fixture.detectChanges();
      http = TestBed.inject(HttpTestingController);
      return fixture;
    }
    const text = (f: { nativeElement: HTMLElement }) => f.nativeElement.textContent ?? '';
    const button = (f: { nativeElement: HTMLElement }) => f.nativeElement.querySelector('.ai-input button') as HTMLButtonElement;

    beforeEach(() => vi.useFakeTimers());
    afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

    it('shows the user message and thinking indicator, then reveals text progressively with Stop button', () => {
      const f = setup();
      f.componentInstance.send('How am I doing?');
      f.detectChanges();
      expect(text(f)).toContain('How am I doing?');
      expect(f.nativeElement.querySelector('.thinking')).not.toBeNull();
      expect(button(f).getAttribute('aria-label')).toBe('Stop response');

      http.expectOne('/api/assistant/query').flush(reply);
      expect(f.componentInstance.state).toBe(ResponseState.STREAMING);
      vi.advanceTimersByTime(WORD_INTERVAL_MS);
      f.detectChanges();
      expect(f.nativeElement.querySelector('.thinking')).toBeNull();
      expect(f.nativeElement.querySelector('.cursor')).not.toBeNull();
      expect(text(f)).toContain('Your');
      expect(text(f)).not.toContain('12,345.67');
      expect(f.nativeElement.querySelector('.chart')).toBeNull();

      vi.advanceTimersByTime(WORD_INTERVAL_MS * 40);
      f.detectChanges();
      const msg = f.componentInstance.messages[1];
      expect(msg.text).toBe(ANSWER);
      expect(f.componentInstance.state).toBe(ResponseState.COMPLETED);
      expect(f.nativeElement.querySelector('.cursor')).toBeNull();
      expect(f.nativeElement.querySelector('.chart')).not.toBeNull();
      expect(text(f)).toContain('$12,345.67');
      expect(text(f)).toContain('Sources: Portfolio');
      expect(button(f).getAttribute('aria-label')).toBe('Send message');
      f.destroy();
    });

    it('prevents overlapping submissions and keeps the draft typed while responding', () => {
      const f = setup();
      f.componentInstance.send('one');
      f.componentInstance.draft = 'next question';
      f.componentInstance.send('two');
      http.expectOne('/api/assistant/query').flush(reply);
      vi.advanceTimersByTime(WORD_INTERVAL_MS * 40);
      expect(f.componentInstance.messages.filter(m => m.role === 'user')).toHaveLength(1);
      expect(f.componentInstance.draft).toBe('next question');
      f.destroy();
    });

    it('stops mid-animation, keeps partial text, and allows a new question', () => {
      const f = setup();
      f.componentInstance.send('one');
      http.expectOne('/api/assistant/query').flush(reply);
      vi.advanceTimersByTime(WORD_INTERVAL_MS * 2);
      const partial = f.componentInstance.messages[1].displayedResponse;
      f.componentInstance.stop();
      vi.advanceTimersByTime(WORD_INTERVAL_MS * 40);
      f.detectChanges();
      expect(f.componentInstance.state).toBe(ResponseState.STOPPED);
      expect(f.componentInstance.messages[1].displayedResponse).toBe(partial);
      expect(f.componentInstance.messages[1].stopped).toBe(true);
      expect(f.nativeElement.querySelector('.cursor')).toBeNull();
      expect(f.nativeElement.querySelector('.chart')).toBeNull();
      expect(button(f).getAttribute('aria-label')).toBe('Send message');
      f.componentInstance.send('again');
      http.expectOne('/api/assistant/query');
      f.destroy();
    });

    it('cancels the pending request when stopped and ignores late responses', () => {
      const f = setup();
      f.componentInstance.send('one');
      const req = http.expectOne('/api/assistant/query');
      f.componentInstance.stop();
      expect(req.cancelled).toBe(true);
      expect(f.componentInstance.messages).toHaveLength(1);
      expect(f.componentInstance.state).toBe(ResponseState.STOPPED);
      f.destroy();
    });

    it('restores Send after a backend error', () => {
      const f = setup();
      f.componentInstance.send('one');
      http.expectOne('/api/assistant/query').flush({}, { status: 500, statusText: 'err' });
      f.detectChanges();
      expect(f.componentInstance.state).toBe(ResponseState.ERROR);
      expect(f.componentInstance.messages[1].error).toBe(true);
      expect(button(f).getAttribute('aria-label')).toBe('Send message');
      f.destroy();
    });

    it('still reveals text progressively under reduced motion but skips decorative animation', () => {
      const f = setup(true);
      f.componentInstance.send('one');
      http.expectOne('/api/assistant/query').flush(reply);
      vi.advanceTimersByTime(WORD_INTERVAL_MS);
      f.detectChanges();
      expect(f.componentInstance.state).toBe(ResponseState.STREAMING);
      expect(text(f)).not.toContain('12,345.67');
      vi.advanceTimersByTime(WORD_INTERVAL_MS * 40);
      f.detectChanges();
      expect(f.componentInstance.state).toBe(ResponseState.COMPLETED);
      expect(text(f)).toContain('$12,345.67');
      f.destroy();
    });

    it('reveals a 60-word answer over about 5.4s with Stop visible throughout', () => {
      const f = setup();
      const answer = Array.from({ length: 60 }, (_, i) => `w${i + 1}`).join(' ');
      const wordsShown = () => (f.nativeElement.querySelector('.msg:not(.user) .msg-text')?.textContent ?? '').trim().split(/\s+/).filter(Boolean).length;
      f.componentInstance.send('one');
      http.expectOne('/api/assistant/query').flush({ ...reply, answer });
      f.detectChanges();
      expect(wordsShown()).toBe(0);
      expect(button(f).getAttribute('aria-label')).toBe('Stop response');

      vi.advanceTimersByTime(500);
      f.detectChanges();
      const at500 = wordsShown();
      expect(at500).toBeGreaterThan(0);
      expect(at500).toBeLessThan(10);
      expect(button(f).getAttribute('aria-label')).toBe('Stop response');
      expect(f.nativeElement.querySelector('.chart')).toBeNull();

      vi.advanceTimersByTime(1000);
      f.detectChanges();
      const at1500 = wordsShown();
      expect(at1500).toBeGreaterThan(at500);
      expect(at1500).toBeLessThan(60);
      expect(button(f).getAttribute('aria-label')).toBe('Stop response');

      f.componentInstance.stop();
      vi.advanceTimersByTime(5000);
      f.detectChanges();
      expect(wordsShown()).toBe(at1500);
      expect(button(f).getAttribute('aria-label')).toBe('Send message');
      f.destroy();
    });

    it('completes a 60-word answer after the configured duration and restores Send', () => {
      const f = setup();
      const answer = Array.from({ length: 60 }, (_, i) => `w${i + 1}`).join(' ');
      f.componentInstance.send('one');
      http.expectOne('/api/assistant/query').flush({ ...reply, answer });
      vi.advanceTimersByTime(WORD_INTERVAL_MS * 60 - 1);
      f.detectChanges();
      expect(text(f)).not.toContain('w60');
      expect(button(f).getAttribute('aria-label')).toBe('Stop response');

      vi.advanceTimersByTime(1);
      f.detectChanges();
      expect(text(f)).toContain('w60');
      expect(button(f).getAttribute('aria-label')).toBe('Send message');
      expect(f.nativeElement.querySelector('.chart')).not.toBeNull();
      f.destroy();
    });

    it('uses the same progressive pipeline for suggested questions and repeated questions', () => {
      const f = setup();
      f.nativeElement.querySelector('.welcome-questions button').click();
      http.expectOne('/api/assistant/query').flush(reply);
      expect(f.componentInstance.state).toBe(ResponseState.STREAMING);
      vi.advanceTimersByTime(WORD_INTERVAL_MS * 40);
      f.componentInstance.send('How is my portfolio performing?');
      http.expectOne('/api/assistant/query').flush(reply);
      expect(f.componentInstance.state).toBe(ResponseState.STREAMING);
      expect(f.componentInstance.messages[3].displayedResponse).toBe('');
      f.destroy();
    });

    it('clears timers on destroy', () => {
      const f = setup();
      f.componentInstance.send('one');
      http.expectOne('/api/assistant/query').flush(reply);
      expect(vi.getTimerCount()).toBeGreaterThan(0);
      f.destroy();
      expect(vi.getTimerCount()).toBe(0);
    });
  });
});
