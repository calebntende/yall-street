#!/usr/bin/env bash
# Stage 3b: Spring Boot compile, unit tests, jar. Integration-style tests run in stage 4.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

select_java_21
cd "$CI_ROOT/server"
log "Java: $(java -version 2>&1 | head -n 1)"

# Tests named *PipelineTest start an embedded Kafka broker; they run in stage 4 (RUN_INTEGRATION_TESTS).
# Resolve only when the dependency set changed; ~/.m2 is the persistent cache shared by all builds on this agent.
pom_stamp="$HOME/.m2/.ci-pom-$(sha256sum pom.xml | cut -c1-16)"
if [[ -f "$pom_stamp" ]]; then
  log "Maven dependencies for this pom.xml are already cached; skipping go-offline."
else
  retry 2 10 "Maven dependency resolution" mvn_cmd dependency:go-offline -q && touch "$pom_stamp" \
    || warn "go-offline failed; the build will resolve on demand."
fi

log "Compiling and running unit tests."
mvn_cmd clean package -DargLine=-Xmx512m -Dtest='!*PipelineTest' -Dsurefire.failIfNoSpecifiedTests=false

[[ -f target/team-skeleton.jar ]] || die "Expected server/target/team-skeleton.jar was not produced."
log "Backend artifact: $(ls -l target/team-skeleton.jar | awk '{print $5" bytes"}')"
