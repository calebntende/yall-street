import { CurrencyPipe, DatePipe, DecimalPipe, NgClass } from '@angular/common';
import { Component, ElementRef, input, output, viewChild, AfterViewInit } from '@angular/core';
import { ActivityLogEntry, activityBadge, activityNote } from './analyst-analytics.service';

/** Read-only pop-up with everything known about one order. */
@Component({
  selector: 'app-analyst-order-dialog',
  imports: [NgClass, DatePipe, DecimalPipe, CurrencyPipe],
  templateUrl: './analyst-order-dialog.html',
  styleUrl: './analyst-order-dialog.css',
  host: { '(document:keydown.escape)': 'closed.emit()' },
})
export class AnalystOrderDialog implements AfterViewInit {
  readonly entry = input.required<ActivityLogEntry>();
  readonly closed = output<void>();
  readonly badge = activityBadge;
  readonly note = activityNote;
  private readonly closeButton = viewChild<ElementRef<HTMLButtonElement>>('closeButton');

  ngAfterViewInit(): void {
    this.closeButton()?.nativeElement.focus();
  }
}
