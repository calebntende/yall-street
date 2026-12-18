import { Component, Input } from '@angular/core';
import { Segment } from './analyst-analytics.service';

@Component({
  selector: 'app-segment-bars',
  templateUrl: './segment-bars.html',
  styleUrl: './segment-bars.css',
})
export class SegmentBars {
  @Input() segments: Segment[] = [];
  @Input() label = 'Segments';
  @Input() unit = 'accounts';

  /** Bar length is relative to the largest segment so small groups stay readable. */
  width(segment: Segment): number {
    const maximum = Math.max(1, ...this.segments.map(item => item.count));
    return (segment.count / maximum) * 100;
  }

  title(segment: Segment): string {
    return `${segment.count} ${segment.count === 1 ? this.unit.replace(/s$/, '') : this.unit} (${segment.sharePercent}%)`;
  }
}
