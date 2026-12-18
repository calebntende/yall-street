#!/usr/bin/env bash
# Manual (break-glass) release from a developer machine. Normal releases are done by GitHub Actions (deploy.yml).
# Builds the jar and the Angular app from the current commit, then runs the same scripts/aws-release.sh the workflow
# uses: sha-tagged image -> new ECS task definition -> S3/CloudFront -> smoke test -> automatic rollback on failure.
# Usage: SMOKE_USERNAME=... SMOKE_PASSWORD=... bash scripts/deploy-aws-backend.sh [--yes]
# Requires: aws (credentials for the target account), docker, git, jq, mvn, node >= 22, Java 21 (JAVA_21_HOME optional).
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

assume_yes=false
for arg in "$@"; do
  case "$arg" in
    --yes|-y) assume_yes=true ;;
    *) echo "Unknown option: $arg" >&2; exit 2 ;;
  esac
done

if [[ -z "${JAVA_21_HOME:-}" ]]; then
  for candidate in /usr/lib/jvm/java-21 /usr/lib/jvm/java-21-amazon-corretto*; do
    [[ -x "$candidate/bin/java" ]] && { JAVA_21_HOME="$candidate"; break; }
  done
fi
[[ -n "${JAVA_21_HOME:-}" ]] || { echo "Java 21 not found. Set JAVA_21_HOME." >&2; exit 1; }
export JAVA_HOME="$JAVA_21_HOME" PATH="$JAVA_21_HOME/bin:$PATH"

[[ -z "$(git status --porcelain)" ]] || { echo "Uncommitted changes present; commit first so the release matches a commit." >&2; exit 1; }
export RELEASE_SHA="$(git rev-parse HEAD)"

echo "Releasing $RELEASE_SHA to AWS (jar + UI)."
if ! $assume_yes; then
  read -r -p "Continue? [y/N] " answer
  [[ "$answer" =~ ^[Yy]$ ]] || { echo "Aborted."; exit 1; }
fi

(cd server && mvn -q package)
(cd client/app && npm ci --no-audit --no-fund && npx ng build --configuration production)
exec bash scripts/aws-release.sh
