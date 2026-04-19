#!/usr/bin/env bash
###############################################################################
# destroy.sh – tear down all AWS infrastructure for a given environment
#
# Usage:
#   ./scripts/destroy.sh [--env dev|staging|prod] [--region eu-west-2]
#
# ⚠️  WARNING: This deletes ALL resources including the DynamoDB table!
#               Always confirm before running against staging/prod.
###############################################################################

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(dirname "${SCRIPT_DIR}")"

ENV="dev"
REGION="eu-west-2"
FORCE=false

while [[ $# -gt 0 ]]; do
  case $1 in
    --env)    ENV="$2";    shift 2 ;;
    --region) REGION="$2"; shift 2 ;;
    --force)  FORCE=true;  shift ;;
    *) echo "Unknown argument: $1"; exit 1 ;;
  esac
done

echo "========================================"
echo " ⚠️  DESTROY: env=${ENV}  region=${REGION}"
echo "========================================"
echo ""
echo " This will permanently delete:"
echo "   • DynamoDB table (all order data!)"
echo "   • SQS queues (main + DLQ)"
echo "   • SNS topic and subscriptions"
echo "   • IAM role and policies"
echo ""

if [[ "${FORCE}" == "false" ]]; then
  read -r -p "Type the environment name to confirm (${ENV}): " confirm
  if [[ "${confirm}" != "${ENV}" ]]; then
    echo "Confirmation failed. Aborting."
    exit 1
  fi
fi

cd "${ROOT_DIR}/terraform"

terraform init -reconfigure \
  -backend-config="key=aws-order-service/${ENV}/terraform.tfstate"

terraform destroy \
  -var-file="environments/${ENV}/terraform.tfvars" \
  -var="aws_region=${REGION}" \
  -auto-approve

echo ""
echo "========================================"
echo " Infrastructure destroyed for env=${ENV}"
echo "========================================"
