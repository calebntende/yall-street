#!/usr/bin/env bash
# Read-only snapshot for chasing STOMP drops, container restarts, OOM kills, VM reboots and SSH interruptions.
# Never changes configuration. Usage: bash scripts/dev-diagnostics.sh [api-log-file]
set -u
api_log="${1:-}"
section() { printf '\n== %s ==\n' "$1"; }

section "Uptime, load and reboot history (frequent short boots = VM restarts, not app crashes)"
uptime
last -x -n 8 reboot shutdown 2>/dev/null || echo "last unavailable"
journalctl --list-boots 2>/dev/null | tail -5 || true

section "Memory (low MemAvailable with no swap precedes OOM kills and SSH stalls)"
awk '/MemTotal|MemAvailable|SwapTotal|SwapFree/ {printf "%s %d MiB\n", $1, $2/1024}' /proc/meminfo
[[ -r /proc/pressure/memory ]] && cat /proc/pressure/memory
printf 'Top memory consumers (RSS MiB, %%CPU, command):\n'
ps -eo rss,pcpu,args --sort=-rss | awk 'NR>1 && NR<=10 {printf "  %d MiB %s%% %s\n", $1/1024, $2, substr($0, index($0,$3), 100)}'

section "Kernel OOM kills (current and previous boot)"
{ journalctl -k -b 0 --no-pager 2>/dev/null; journalctl -k -b -1 --no-pager 2>/dev/null; dmesg 2>/dev/null; } \
  | grep -iE "out of memory|oom-kill|killed process" | tail -10 || true
echo "(no output above means none were found or the journal is not readable by this user)"

section "Docker containers (restart counts and OOMKilled flags)"
if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then
  docker stats --no-stream --format '{{.Name}}\t{{.MemUsage}}\t{{.CPUPerc}}'
  docker ps -a --format '{{.Names}}' | while read -r name; do
    docker inspect -f '{{.Name}} status={{.State.Status}} restarts={{.RestartCount}} oomKilled={{.State.OOMKilled}} exit={{.State.ExitCode}} startedAt={{.State.StartedAt}}' "$name"
  done
else
  echo "docker unavailable"
fi

section "Listening dev ports (4200 Angular, 8083 API, 61613 RabbitMQ STOMP, 9092 Kafka, 5433 PostgreSQL)"
ss -ltn 2>/dev/null | awk 'NR==1 || /:(4200|8083|61613|9092|5433|8080|9000)[[:space:]]/'

section "Established connections to the API port"
ss -tn state established '( sport = :8083 )' 2>/dev/null | awk 'NR>1' | wc -l | sed 's/^/open connections to :8083: /'

section "Persistent sessions and SSH keepalive settings"
if command -v tmux >/dev/null 2>&1; then tmux ls 2>/dev/null || echo "tmux: no sessions"; else echo "tmux not installed"; fi
grep -hiE "^\s*(ClientAlive|TCPKeepAlive)" /etc/ssh/sshd_config /etc/ssh/sshd_config.d/*.conf 2>/dev/null \
  || echo "sshd keepalive settings not readable or unset (defaults apply)"

if [[ -n "$api_log" && -r "$api_log" ]]; then
  section "Recent STOMP events from $api_log (session ids only; tokens are never logged)"
  grep -E "STOMP (connected|disconnected)|broker relay|Closing STOMP session" "$api_log" | tail -25
fi
