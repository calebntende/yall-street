#!/usr/bin/env bash
# Stage 9: optional AWS release. DISABLED unless the pipeline explicitly selects it (DEPLOY_TO_AWS, trusted
# branch, manual approval). The repository contains no AWS infrastructure definition, so this script only
# works against infrastructure that ALREADY EXISTS and was verified by its owners; it never creates any.
#
# Required environment (Jenkins job/folder configuration and credentials, never committed):
#   AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY (or an agent instance role), AWS_REGION
#   AWS_ECR_SERVER_REPOSITORY   existing ECR repository URI for the backend image (immutable tags recommended)
#   AWS_ECR_INSIGHTS_REPOSITORY optional, only when Python Insights is deployed
#   AWS_HEALTH_URL              https URL of the deployed backend health endpoint
# Rollout itself is environment specific (ECS/EC2/EKS...). Provide ci/deploy/rollout.sh in the infra
# repository/branch; it receives SERVER_IMAGE_URI (and INSIGHTS_IMAGE_URI) as environment variables.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

cd "$CI_ROOT"
: "${IMAGE_TAG:?IMAGE_TAG must be set}"

missing=()
for var in AWS_REGION AWS_ECR_SERVER_REPOSITORY AWS_HEALTH_URL; do
  [[ -n "${!var:-}" ]] || missing+=("$var")
done
if ((${#missing[@]} > 0)); then
  die "AWS deployment prerequisites are not configured: ${missing[*]}. See 'Deployment' in docs/jenkins-ci-cd.md. No resources were created or changed."
fi
[[ "$AWS_HEALTH_URL" == https://* ]] || die "AWS_HEALTH_URL must use https://."
require_cmd aws "Install the AWS CLI v2 on the agent."

identity="$(aws sts get-caller-identity --query Account --output text 2>/dev/null)" \
  || die "AWS credentials are missing or invalid (aws sts get-caller-identity failed)."
log "Authenticated to AWS account ${identity}."

repo_name() { sed -E 's#^[^/]+/##' <<<"$1"; }
push_image() { # push_image <local-image> <repository-uri>
  local local_image="$1" repo_uri="$2" name
  name="$(repo_name "$repo_uri")"
  aws ecr describe-repositories --repository-names "$name" >/dev/null 2>&1 \
    || die "ECR repository '$name' does not exist. This pipeline does not create infrastructure."
  if aws ecr describe-images --repository-name "$name" --image-ids "imageTag=$IMAGE_TAG" >/dev/null 2>&1; then
    die "Tag $IMAGE_TAG already exists in $name; release tags are immutable and are never overwritten."
  fi
  docker tag "$local_image" "$repo_uri:$IMAGE_TAG"
  docker push "$repo_uri:$IMAGE_TAG"
}

aws ecr get-login-password --region "$AWS_REGION" | docker login --username AWS --password-stdin "${AWS_ECR_SERVER_REPOSITORY%%/*}" >/dev/null
push_image "$(server_image)" "$AWS_ECR_SERVER_REPOSITORY"
export SERVER_IMAGE_URI="$AWS_ECR_SERVER_REPOSITORY:$IMAGE_TAG"
if [[ -n "${AWS_ECR_INSIGHTS_REPOSITORY:-}" ]] && flag ENABLE_ADVANCED_INSIGHTS; then
  push_image "$(insights_image)" "$AWS_ECR_INSIGHTS_REPOSITORY"
  export INSIGHTS_IMAGE_URI="$AWS_ECR_INSIGHTS_REPOSITORY:$IMAGE_TAG"
fi
log "Published immutable image(s) tagged $IMAGE_TAG."

if [[ ! -x ci/deploy/rollout.sh ]]; then
  die "Images were published, but no rollout hook exists (ci/deploy/rollout.sh). The target environment is not defined in this repository, so nothing was deployed."
fi
ci/deploy/rollout.sh

log "Post-deployment health check: $AWS_HEALTH_URL"
for ((n = 1; n <= 30; n++)); do
  if curl --silent --max-time 5 "$AWS_HEALTH_URL" | grep -q '"status":"UP"'; then
    log "Deployment of $IMAGE_TAG is healthy."
    exit 0
  fi
  sleep 10
done
die "Deployment of $IMAGE_TAG did not become healthy. Roll back by redeploying the previously released tag (docs/jenkins-ci-cd.md, 'Rollback')."
