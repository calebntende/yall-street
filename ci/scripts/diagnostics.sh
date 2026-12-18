#!/usr/bin/env bash
# Read-only resource snapshot for Linux agents (never changes configuration). Usage: diagnostics.sh <label>
# Output goes to the build log and is appended to .ci/reports/resource-diagnostics.log for archiving.
set -u
label="${1:-snapshot}"
out="${CI_REPORT_DIR:-.ci/reports}/resource-diagnostics.log"
mkdir -p "$(dirname "$out")" 2>/dev/null || true
{
  printf '[ci][diag] %s %s | cpus=%s load=%s\n' "$(date -u +%FT%TZ)" "$label" "$(nproc 2>/dev/null || echo ?)" "$(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null || echo ?)"
  awk '/MemTotal|MemAvailable|SwapTotal|SwapFree/ {printf "[ci][diag]   %s %d MiB\n", $1, $2/1024}' /proc/meminfo 2>/dev/null
  if [[ -r /proc/pressure/memory ]]; then sed 's/^/[ci][diag]   psi-memory: /' /proc/pressure/memory; fi
  printf '[ci][diag]   top memory consumers (RSS MiB, %%CPU, command):\n'
  ps -eo rss,pcpu,args --sort=-rss 2>/dev/null | awk 'NR>1 && NR<=7 {printf "[ci][diag]     %d MiB %s%% %s\n", $1/1024, $2, substr($0, index($0,$3), 90)}'
  if awk '/MemAvailable/ {exit !($2 < 1048576)}' /proc/meminfo 2>/dev/null; then
    printf '[ci][diag]   WARNING: under 1 GiB available memory; builds risk OOM kills and Jenkins agent disconnects (consider PARALLEL_BUILDS=false, more RAM or swap).\n'
  fi
} | tee -a "$out"
