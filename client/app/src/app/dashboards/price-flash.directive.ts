import { Directive, ElementRef, Input, OnChanges, OnDestroy, Renderer2, SimpleChanges, inject } from '@angular/core';

const UP = 'flash-up';
const DOWN = 'flash-down';
// Fallback when animationend never fires (hidden tab, reduced motion, display:none). The 700ms CSS animation
// clears the class earlier via animationend, so this does not lengthen the normal flash.
const CLEANUP_MS = 1_200;

/** Flashes the host green/red when the bound value rises/falls. Null or non-finite values never replace the last valid baseline. In `sign` mode it only flashes when the sign flips. */
@Directive({
  selector: '[appPriceFlash]',
  standalone: true,
})
export class PriceFlashDirective implements OnChanges, OnDestroy {
  @Input() priceFlashValue: number | null = null;
  @Input() priceFlashReset = 0;
  @Input() flashMode: 'value' | 'sign' = 'value';

  private readonly element = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  private readonly renderer = inject(Renderer2);
  private previous: number | null = null;
  private timer?: ReturnType<typeof setTimeout>;
  private readonly stopListening = this.renderer.listen(this.element, 'animationend', (event: AnimationEvent) => {
    if (event.target === this.element) this.clear();
  });

  ngOnChanges(changes: SimpleChanges): void {
    if (!changes['priceFlashValue'] && !changes['priceFlashReset']) return;
    const next = this.comparable(this.priceFlashValue);
    if (changes['priceFlashReset']) {
      // An authoritative reset replaces the baseline, including with "no data" so nothing stale survives.
      this.previous = next;
      this.clear();
      return;
    }

    // Temporary data gaps keep the last valid baseline (and any flash already running) untouched.
    if (next == null) return;

    const previous = this.previous;
    this.previous = next;
    if (previous == null || next === previous) return;
    this.restart(next > previous ? UP : DOWN);
  }

  ngOnDestroy(): void {
    this.stopListening();
    this.clear();
  }

  private comparable(value: number | null): number | null {
    if (value == null || !Number.isFinite(value)) return null;
    const scaled = Math.abs(value) * 100;
    const cents = Number.isFinite(scaled) ? Math.sign(value) * Math.round(scaled) / 100 : value;
    return this.flashMode === 'sign' ? Math.sign(cents) : cents;
  }

  private restart(className: string): void {
    this.clear();
    // Reading offsetWidth forces a reflow so the animation restarts instead of stacking.
    void this.element.offsetWidth;
    this.renderer.addClass(this.element, className);
    this.timer = setTimeout(() => this.clear(), CLEANUP_MS);
  }

  private clear(): void {
    clearTimeout(this.timer);
    this.renderer.removeClass(this.element, UP);
    this.renderer.removeClass(this.element, DOWN);
  }
}
