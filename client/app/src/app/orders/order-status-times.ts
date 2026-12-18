export interface OrderStatusTimes {
  status: string;
  submittedAt: string;
  executedAt?: string | null;
  statusChangedAt?: string | null;
  settledAt?: string | null;
  settled?: boolean;
}

export function formatOrderDateTime(value: string): string {
  return new Intl.DateTimeFormat('en-US', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value));
}

/** Labelled timestamps that describe where an order is in its life. */
export function orderStatusTimes(order: OrderStatusTimes): { label: string; value: string }[] {
  const lines = [{ label: 'Submitted', value: order.submittedAt }];
  if (order.status === 'EXECUTED') {
    if (order.executedAt) lines.push({ label: 'Executed', value: order.executedAt });
    if (order.settledAt) lines.push({ label: order.settled ? 'Settled' : 'Settles', value: order.settledAt });
  } else if (order.status === 'REJECTED' && order.statusChangedAt) {
    lines.push({ label: 'Rejected', value: order.statusChangedAt });
  } else if (order.status === 'CANCELLED' && order.statusChangedAt) {
    lines.push({ label: 'Cancelled', value: order.statusChangedAt });
  }
  return lines.map(line => ({ label: line.label, value: formatOrderDateTime(line.value) }));
}
