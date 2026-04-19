#!/usr/bin/env bash
###############################################################################
# ecs-bootstrap.sh — one-time first-image push to ECR
#
# The ECS task definition references an image URI of the form
#   <account>.dkr.ecr.<region>.amazonaws.com/order-service-<env>-app:<tag>
#
# Terraform won't create the ECS service successfully if the referenced tag
# does not exist in ECR — the first `aws ecs update-service` would fail and
# the ALB target group would have zero healthy targets.
#
# This script is the chicken-and-egg breaker: it builds the image and pushes
# it as `:latest` BEFORE the first `terraform apply`. After the initial
# deploy, CI (see .github/workflows/deploy.yml) pushes SHA-tagged images and
# Terraform stays on ecs_image_tag = "latest" (or whatever you pin to).
#
# Usage:
#   ./scripts/ecs-bootstrap.sh [env] [region]
#
# Defaults: env=dev, region=eu-west-2
#
# Prerequisites:
#   - AWS CLI configured with an admin/deploy profile (NOT the runtime role)
#   - Docker running locally
#   - Terraform has been `init`'d + `apply`'d at least for the ECR repo
#     (you can do a targeted apply: `terraform apply -target=aws_ecr_repository.app`)
###############################################################################

set -euo pipefail

ENV="${1:-dev}"
REGION="${2:-eu-west-2}"
PROJECT_NAME="${PROJECT_NAME:-order-service}"
PREFIX="${PROJECT_NAME}-${ENV}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(dirname "${SCRIPT_DIR}")"

echo "========================================"
echo " ECS bootstrap: env=${ENV}  region=${REGION}"
echo "========================================"

# ─── Resolve account ID from the current caller ───────────────────────────────
ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
REGISTRY="${ACCOUNT_ID}.dkr.ecr.${REGION}.amazonaws.com"
REPO="${REGISTRY}/${PREFIX}-app"

echo "--> ECR repository: ${REPO}"

# ─── Sanity check: repo must exist ────────────────────────────────────────────
#
# If this fails, run a targeted terraform apply first:
#   cd terraform && terraform apply -target=aws_ecr_repository.app \
#     -var-file=environments/${ENV}/terraform.tfvars
if ! aws ecr describe-repositories \
        --region "${REGION}" \
        --repository-names "${PREFIX}-app" \
        >/dev/null 2>&1; then
  echo "ERROR: ECR repository ${PREFIX}-app not found in ${REGION}."
  echo "       Run this first:"
  echo "         cd terraform && terraform apply \\"
  echo "           -target=aws_ecr_repository.app \\"
  echo "           -var-file=environments/${ENV}/terraform.tfvars"
  exit 1
fi

# ─── Docker login ─────────────────────────────────────────────────────────────
echo "--> Logging docker into ${REGISTRY}..."
aws ecr get-login-password --region "${REGION}" \
  | docker login --username AWS --password-stdin "${REGISTRY}"

# ─── Build ────────────────────────────────────────────────────────────────────
#
# buildx is used with --platform linux/amd64 so the image runs on Fargate
# even when the developer is on an Apple Silicon Mac.
cd "${ROOT_DIR}"
echo "--> Building image..."
docker buildx build \
  --platform linux/amd64 \
  -f docker/Dockerfile \
  -t "${REPO}:latest" \
  --load \
  .

# ─── Push ─────────────────────────────────────────────────────────────────────
echo "--> Pushing ${REPO}:latest..."
docker push "${REPO}:latest"

echo ""
echo "========================================"
echo " Bootstrap complete."
echo " Image available at: ${REPO}:latest"
echo ""
echo " Next steps:"
echo "   cd terraform"
echo "   terraform apply -var-file=environments/${ENV}/terraform.tfvars"
echo "========================================"
