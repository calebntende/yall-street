#!/usr/bin/env bash
# Stage 7: validate Compose files and build the repository's existing Docker images.
# Images are tagged <git-short-sha>-<jenkins-build-number>. Nothing is pushed from this script.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

cd "$CI_ROOT"
: "${IMAGE_TAG:?IMAGE_TAG (<short-sha>-<build-number>) must be set}"
detect_compose
load_ci_env

log "Validating docker-compose.yml with every profile (variables resolved with placeholder values only)."
# --env-file /dev/null keeps a developer's local .env (with a real API key) out of the validation.
"${COMPOSE_BIN[@]}" --env-file /dev/null -f docker-compose.yml \
  --profile kafka --profile insights --profile relay --profile app config --quiet
log "Validating ci/docker-compose.ci.yml."
SERVER_IMAGE="$(server_image)" INSIGHTS_IMAGE="$(insights_image)" \
  "${COMPOSE_BIN[@]}" --env-file /dev/null -p "$CI_PROJECT" -f ci/docker-compose.ci.yml \
  --profile kafka --profile insights --profile relay --profile app config --quiet

[[ -f server/target/team-skeleton.jar ]] || die "server/target/team-skeleton.jar is missing; server/Dockerfile copies it, so the backend build must run first."
bash -n run-local.sh && log "run-local.sh syntax check passed (Linux startup script unchanged)."

commit="${GIT_COMMIT:-unknown}"
build="${BUILD_NUMBER:-0}"
labels=(--label "org.opencontainers.image.revision=$commit" --label "org.opencontainers.image.version=$IMAGE_TAG"
        --label "com.yallstreet.ci.project=$CI_PROJECT" --label "com.yallstreet.ci.build=$build")

log "Building $(server_image)"
retry 2 15 "server image build" docker build "${labels[@]}" -t "$(server_image)" server
log "Building $(insights_image)"
retry 2 15 "insights image build" docker build "${labels[@]}" -t "$(insights_image)" insights

docker image inspect "$(server_image)" "$(insights_image)" --format '{{index .RepoTags 0}} id={{.Id}} created={{.Created}} size={{.Size}}' | tee "$CI_REPORT_DIR/images.txt"
{ echo "SERVER_IMAGE=$(server_image)"; echo "INSIGHTS_IMAGE=$(insights_image)"; } >"$CI_STATE_DIR/images.env"
cp -f "$CI_STATE_DIR/images.env" "$CI_REPORT_DIR/images.env"
log "Docker packaging passed. Images are local to this agent; nothing was published."
