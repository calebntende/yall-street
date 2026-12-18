export function isFiniteFinancialValue(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value);
}

export function isNewerTimestamp(candidate: string | null | undefined, current: string | null | undefined): boolean {
  const candidateTime = Date.parse(candidate ?? '');
  if (!Number.isFinite(candidateTime)) return false;

  const currentTime = Date.parse(current ?? '');
  return !Number.isFinite(currentTime) || candidateTime > currentTime;
}
