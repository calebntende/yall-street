export interface SelectionRange { start: number; end: number; }
export type SelectionHandle = 'start' | 'end';
export type SelectionTone = 'positive' | 'negative' | 'neutral';

export interface SelectionStats {
  change: number;
  percent: number;
  tone: SelectionTone;
  startTime: number;
  endTime: number;
  startValue: number;
  endValue: number;
}

export interface SelectionHost {
  /** Number of selectable points on the chart. */
  count(): number;
  /** Maps a pointer position to a point index, clamped to the plotted data; null when the chart cannot be measured. */
  indexAt(clientX: number): number | null;
  changed(range: SelectionRange | null): void;
}

const DRAG_THRESHOLD_PX = 4;
const BIG_STEP = 10;

/** Index-based drag selection shared by every stock chart: drag to select, drag a handle to adjust, keyboard to nudge. */
export class RangeSelection {
  range: SelectionRange | null = null;
  private anchor: number | null = null;
  private pointerId: number | null = null;
  private captureTarget: Element | null = null;
  private originX = 0;
  private moved = false;

  constructor(private readonly host: SelectionHost) {}

  get busy(): boolean { return this.pointerId !== null; }
  get dragging(): boolean { return this.pointerId !== null && this.moved; }

  begin(event: PointerEvent): boolean {
    if (event.button !== 0 || !this.host.count()) return false;
    const index = this.host.indexAt(event.clientX);
    if (index === null) return false;
    this.track(event, index, false);
    return true;
  }

  beginHandle(event: PointerEvent, handle: SelectionHandle): void {
    if (!this.range || event.button !== 0) return;
    event.preventDefault();
    event.stopPropagation();
    this.track(event, handle === 'start' ? this.range.end : this.range.start, true);
  }

  /** Returns true when the event belongs to an active drag. */
  move(event: PointerEvent): boolean {
    if (this.pointerId === null || event.pointerId !== this.pointerId) return false;
    if (!this.moved && Math.abs(event.clientX - this.originX) >= DRAG_THRESHOLD_PX) this.moved = true;
    if (!this.moved) return false;
    const index = this.host.indexAt(event.clientX);
    if (index !== null && this.anchor !== null) this.set(this.anchor, index);
    return true;
  }

  /** Finishes the gesture; a click or tap without a drag clears any existing selection. */
  end(event: PointerEvent): void {
    if (this.pointerId === null || event.pointerId !== this.pointerId) return;
    this.move(event);
    const wasClick = !this.moved;
    this.release();
    if (wasClick) this.clear();
  }

  cancel(event: PointerEvent): void {
    if (this.pointerId === null || event.pointerId !== this.pointerId) return;
    this.release();
  }

  clear(): void {
    this.release();
    this.anchor = null;
    if (this.range) {
      this.range = null;
      this.host.changed(null);
    }
  }

  /** Shift+arrow: grows or shrinks the selection from the point the cursor started on. Returns the new cursor index. */
  extend(cursor: number, delta: number): number {
    const last = this.host.count() - 1;
    if (last < 1) return cursor;
    const next = Math.max(0, Math.min(last, cursor + delta));
    if (!this.range || this.anchor === null) this.anchor = cursor;
    this.set(this.anchor, next);
    return next;
  }

  /** Arrow/Home/End on a focused handle. Returns true when the key was consumed. */
  handleKey(event: KeyboardEvent, handle: SelectionHandle): boolean {
    const range = this.range;
    if (!range) return false;
    const step = event.shiftKey ? BIG_STEP : 1;
    const last = this.host.count() - 1;
    const current = range[handle];
    let target: number;
    switch (event.key) {
      case 'ArrowLeft': case 'ArrowDown': target = current - step; break;
      case 'ArrowRight': case 'ArrowUp': target = current + step; break;
      case 'Home': target = 0; break;
      case 'End': target = last; break;
      case 'Escape': this.clear(); event.preventDefault(); return true;
      default: return false;
    }
    event.preventDefault();
    // A handle can't cross its partner from the keyboard; use the mouse to flip the selection.
    const clamped = handle === 'start' ? Math.max(0, Math.min(range.end - 1, target)) : Math.min(last, Math.max(range.start + 1, target));
    this.anchor = handle === 'start' ? range.end : range.start;
    this.set(this.anchor, clamped);
    return true;
  }

  private track(event: PointerEvent, anchor: number, moved: boolean): void {
    this.release();
    this.anchor = anchor;
    this.pointerId = event.pointerId;
    this.originX = event.clientX;
    this.moved = moved;
    const target = event.currentTarget as Element | null;
    try {
      target?.setPointerCapture?.(event.pointerId);
      this.captureTarget = target;
    } catch { /* The browser may have released the pointer already. */ }
  }

  private release(): void {
    if (this.captureTarget && this.pointerId !== null) {
      try {
        if (this.captureTarget.hasPointerCapture?.(this.pointerId)) this.captureTarget.releasePointerCapture(this.pointerId);
      } catch { /* Capture may already be gone. */ }
    }
    this.captureTarget = null;
    this.pointerId = null;
    this.moved = false;
  }

  private set(a: number, b: number): void {
    const next = a === b ? null : { start: Math.min(a, b), end: Math.max(a, b) };
    const previous = this.range;
    if (previous?.start === next?.start && previous?.end === next?.end) return;
    this.range = next;
    this.host.changed(next);
  }
}

export function selectionStats(points: readonly { time: number; value: number }[], range: SelectionRange | null): SelectionStats | null {
  if (!range) return null;
  const start = points[range.start];
  const end = points[range.end];
  if (!start || !end) return null;
  const change = end.value - start.value;
  const percent = start.value === 0 ? 0 : (change / start.value) * 100;
  return {
    change, percent,
    tone: change > 0 ? 'positive' : change < 0 ? 'negative' : 'neutral',
    startTime: start.time, endTime: end.time, startValue: start.value, endValue: end.value,
  };
}
