#!/usr/bin/env bash
# Runs ./run-local.sh in a detached tmux session so the app survives VS Code Remote SSH disconnects.
# Usage: bash scripts/dev-tmux.sh [start|attach|stop|status] [run-local.sh args]   (default: start)
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
SESSION="${TMUX_SESSION:-yall-dev}"
action="${1:-start}"
[[ $# -gt 0 ]] && shift

if ! command -v tmux >/dev/null 2>&1; then
  echo "tmux is not installed. Install it with: sudo dnf install -y tmux   (or: sudo apt-get install -y tmux)" >&2
  exit 1
fi

case "$action" in
  start)
    if tmux has-session -t "$SESSION" 2>/dev/null; then
      echo "Session '$SESSION' is already running. Attach with: bash scripts/dev-tmux.sh attach"
      exit 0
    fi
    mkdir -p "$ROOT_DIR/.dev-logs"
    # run-local.sh selects Java 21 itself; output is also kept in a log file for post-mortems.
    tmux new-session -d -s "$SESSION" -c "$ROOT_DIR" \
      "bash ./run-local.sh $* 2>&1 | tee -a .dev-logs/run-local.log; echo 'run-local.sh exited; press Enter to close'; read -r"
    echo "Started tmux session '$SESSION' (log: .dev-logs/run-local.log). Attach with: bash scripts/dev-tmux.sh attach"
    ;;
  attach) exec tmux attach -t "$SESSION" ;;
  stop) tmux kill-session -t "$SESSION" && echo "Stopped '$SESSION'." ;;
  status) tmux has-session -t "$SESSION" 2>/dev/null && echo "'$SESSION' is running." || { echo "'$SESSION' is not running."; exit 1; } ;;
  *) echo "Usage: bash scripts/dev-tmux.sh [start|attach|stop|status] [run-local.sh args]" >&2; exit 2 ;;
esac
