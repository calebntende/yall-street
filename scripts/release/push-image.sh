#!/usr/bin/env bash
# Builds and pushes the backend image <ECR_REPO>:<RELEASE_SHA> (reuses an existing tag, never overwrites it) and prints
# image=<uri> to GITHUB_OUTPUT. Done before the migration step because the migration task runs this exact image.
# Env: RELEASE_SHA AWS_REGION AWS_ACCOUNT_ID ECR_REPO; expects server/target/team-skeleton.jar.
set -Eeuo pipefail

RELEASE_SHA="${RELEASE_SHA:?RELEASE_SHA is required}"
AWS_REGION="${AWS_REGION:-us-east-1}"
AWS_ACCOUNT_ID="${AWS_ACCOUNT_ID:-003089284842}"
ECR_REPO="${ECR_REPO:-yall-street-api}"
REGISTRY="${AWS_ACCOUNT_ID}.dkr.ecr.${AWS_REGION}.amazonaws.com"
IMAGE="$REGISTRY/$ECR_REPO:$RELEASE_SHA"

[[ "$(aws sts get-caller-identity --query Account --output text)" == "$AWS_ACCOUNT_ID" ]] || { echo "Wrong AWS account." >&2; exit 1; }
if aws ecr describe-images --repository-name "$ECR_REPO" --image-ids "imageTag=$RELEASE_SHA" >/dev/null 2>&1; then
  echo "[image] $IMAGE already exists; reusing it."
else
  test -s server/target/team-skeleton.jar
  docker_config="$(mktemp -d)"; trap 'rm -rf -- "$docker_config"' EXIT
  export DOCKER_CONFIG="$docker_config"
  aws ecr get-login-password | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null
  docker build --label "org.opencontainers.image.revision=$RELEASE_SHA" -t "$IMAGE" server
  docker push "$IMAGE"
fi
aws ecr describe-images --repository-name "$ECR_REPO" --image-ids "imageTag=$RELEASE_SHA" >/dev/null
echo "image=$IMAGE"
[[ -z "${GITHUB_OUTPUT:-}" ]] || echo "image=$IMAGE" >> "$GITHUB_OUTPUT"
