import { describe, expect, it, vi } from 'vitest';
import { RangeSelection, SelectionRange, selectionStats } from './range-selection';

const pointer = (clientX: number, pointerId = 1, button = 0) =>
  ({ clientX, pointerId, button, currentTarget: null, preventDefault: () => undefined, stopPropagation: () => undefined }) as unknown as PointerEvent;
const key = (name: string, shiftKey = false) => ({ key: name, shiftKey, preventDefault: vi.fn() }) as unknown as KeyboardEvent;

function setup(count = 100) {
  const changes: (SelectionRange | null)[] = [];
  // One index per 10px.
  const selection = new RangeSelection({ count: () => count, indexAt: x => Math.max(0, Math.min(count - 1, Math.round(x / 10))), changed: r => changes.push(r) });
  return { selection, changes };
}

describe('RangeSelection', () => {
  it('selects the dragged span regardless of drag direction', () => {
    const { selection } = setup();
    selection.begin(pointer(500));
    selection.move(pointer(200));
    selection.end(pointer(200));
    expect(selection.range).toEqual({ start: 20, end: 50 });
  });

  it('treats a small movement as a click, which clears an existing selection', () => {
    const { selection } = setup();
    selection.begin(pointer(100));
    selection.move(pointer(300));
    selection.end(pointer(300));
    expect(selection.range).not.toBeNull();
    selection.begin(pointer(400));
    selection.move(pointer(402));
    selection.end(pointer(402));
    expect(selection.range).toBeNull();
  });

  it('adjusts one boundary by dragging its handle and keeps the other fixed', () => {
    const { selection } = setup();
    selection.begin(pointer(100));
    selection.move(pointer(300));
    selection.end(pointer(300));
    selection.beginHandle(pointer(300), 'end');
    selection.move(pointer(700));
    selection.end(pointer(700));
    expect(selection.range).toEqual({ start: 10, end: 70 });
    selection.beginHandle(pointer(100), 'start');
    selection.move(pointer(900));
    selection.end(pointer(900));
    expect(selection.range).toEqual({ start: 70, end: 90 });
  });

  it('ignores other pointers and non-primary buttons', () => {
    const { selection } = setup();
    expect(selection.begin(pointer(100, 1, 2))).toBe(false);
    selection.begin(pointer(100, 1));
    expect(selection.move(pointer(500, 2))).toBe(false);
    expect(selection.range).toBeNull();
  });

  it('extends from the cursor with Shift+arrow and clears with Escape on a handle', () => {
    const { selection } = setup(10);
    let cursor = selection.extend(5, 1);
    cursor = selection.extend(cursor, 1);
    expect(selection.range).toEqual({ start: 5, end: 7 });
    selection.extend(cursor, -5);
    expect(selection.range).toEqual({ start: 2, end: 5 });
    expect(selection.handleKey(key('Escape'), 'start')).toBe(true);
    expect(selection.range).toBeNull();
  });

  it('moves a focused handle with arrows, Shift for big steps, Home/End, and never crosses its partner', () => {
    const { selection } = setup(100);
    selection.extend(20, 10);
    expect(selection.range).toEqual({ start: 20, end: 30 });
    selection.handleKey(key('ArrowRight'), 'end');
    expect(selection.range).toEqual({ start: 20, end: 31 });
    selection.handleKey(key('ArrowLeft', true), 'start');
    expect(selection.range).toEqual({ start: 10, end: 31 });
    selection.handleKey(key('End'), 'end');
    expect(selection.range?.end).toBe(99);
    selection.handleKey(key('ArrowRight', true), 'start');
    selection.handleKey(key('Home'), 'end');
    expect(selection.range?.end).toBeGreaterThan(selection.range!.start);
    expect(selection.handleKey(key('x'), 'end')).toBe(false);
  });

  it('notifies only on real changes', () => {
    const { selection, changes } = setup();
    selection.begin(pointer(100));
    selection.move(pointer(300));
    selection.move(pointer(301));
    selection.end(pointer(301));
    selection.clear();
    selection.clear();
    expect(changes).toEqual([{ start: 10, end: 30 }, null]);
  });
});

describe('selectionStats', () => {
  const points = [{ time: 1, value: 100 }, { time: 2, value: 110 }, { time: 3, value: 90 }];
  it('computes change and percent from the start value with the right tone', () => {
    expect(selectionStats(points, { start: 0, end: 1 })).toMatchObject({ change: 10, percent: 10, tone: 'positive' });
    expect(selectionStats(points, { start: 1, end: 2 })).toMatchObject({ change: -20, tone: 'negative' });
    expect(selectionStats(points, { start: 0, end: 0 })).toMatchObject({ change: 0, tone: 'neutral' });
    expect(selectionStats(points, null)).toBeNull();
  });
});
