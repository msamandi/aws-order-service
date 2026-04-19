#!/usr/bin/env bash
###############################################################################
# deploy.sh – build the application and provision / update AWS infrastructure
#
# Usage:
#   ./scripts/deploy.sh [--env dev|staging|prod] [--region eu-west-2]
#
# Prerequisites:
#   - AWS CLI configured (aws configure) or IAM role attached to the host
#   - Terraform >= 1.6 installed
#   - Maven + JDK 17 installed
###############################################################################

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(dirname "${SCRIPT_DIR}")"

# ─── Defaults ─────────────────────────────────────────────────────────────────
ENV="dev"
REGION="eu-west-2"
SKIP_BUILD=false
SKIP_INFRA=false

# ─── Argument parsing ─────────────────────────────────────────────────────────
while [[ $# -gt 0 ]]; do
  case $1 in
    --env)      ENV="$2";      shift 2 ;;
    --region)   REGION="$2";   shift 2 ;;
    --skip-build) SKIP_BUILD=true; shift ;;
    --skip-infra) SKIP_INFRA=true; shift ;;
    *) echo "Unknown argument: $1"; exit 1 ;;
  esac
done

echo "========================================"
echo " Deploying: env=${ENV}  region=${REGION}"
echo "========================================"

# ─── Step 1: Build ────────────────────────────────────────────────────────────
if [[ "${SKIP_BUILD}" == "false" ]]; then
  echo ""
  echo "--> Building application..."
  cd "${ROOT_DIR}"
  mvn clean package -DskipTests -q
  echo "    Build successful → target/aws-order-service-*.jar"
fi

# ─── Step 2: Terraform ────────────────────────────────────────────────────────
if [[ "${SKIP_INFRA}" == "false" ]]; then
  echo ""
  echo "--> Provisioning infrastructure (Terraform)..."
  cd "${ROOT_DIR}/terraform"

  terraform init -upgrade -reconfigure \
    -backend-config="key=aws-order-service/${ENV}/terraform.tfstate"

  terraform plan \
    -var-file="environments/${ENV}/terraform.tfvars" \
    -var="aws_region=${REGION}" \
    -out=tfplan

  echo ""
  read -r -p "Apply this plan? [y/N] " confirm
  if [[ "${confirm}" =~ ^[Yy]$ ]]; then
    terraform apply tfplan
    echo "    Infrastructure provisioned!"
  else
    echo "    Apply cancelled."
    exit 0
  fi

  # Export Terraform outputs as environment variables
  # Pull everything from the app_env_vars map in one call to avoid
  # output-name mismatches (e.g. outbox_table_name vs OUTBOX_EVENTS_TABLE_NAME)
  # that cause Terraform warnings to be captured as values when stderr is merged.
  echo ""
  echo "--> Exporting Terraform outputs..."
  APP_ENV_VARS_JSON=$(terraform output -json app_env_vars)
  ORDERS_TABLE_NAME=$(echo "${APP_ENV_VARS_JSON}"        | jq -r '.ORDERS_TABLE_NAME')
  OUTBOX_EVENTS_TABLE_NAME=$(echo "${APP_ENV_VARS_JSON}" | jq -r '.OUTBOX_EVENTS_TABLE_NAME')
  ORDERS_QUEUE_NAME=$(echo "${APP_ENV_VARS_JSON}"        | jq -r '.ORDERS_QUEUE_NAME')
  ORDERS_TOPIC_ARN=$(echo "${APP_ENV_VARS_JSON}"         | jq -r '.ORDERS_TOPIC_ARN')

  echo "    ORDERS_TABLE_NAME=${ORDERS_TABLE_NAME}"
  echo "    OUTBOX_EVENTS_TABLE_NAME=${OUTBOX_EVENTS_TABLE_NAME}"
  echo "    ORDERS_QUEUE_NAME=${ORDERS_QUEUE_NAME}"
  echo "    ORDERS_TOPIC_ARN=${ORDERS_TOPIC_ARN}"
fi

echo ""
echo "========================================"
echo " Deployment complete!"
echo " Set these environment variables before starting the app:"
echo "   export AWS_REGION=${REGION}"
if [[ "${SKIP_INFRA}" == "false" ]]; then
  echo "   export ORDERS_TABLE_NAME=${ORDERS_TABLE_NAME}"
  echo "   export OUTBOX_EVENTS_TABLE_NAME=${OUTBOX_EVENTS_TABLE_NAME}"
  echo "   export ORDERS_QUEUE_NAME=${ORDERS_QUEUE_NAME}"
  echo "   export ORDERS_TOPIC_ARN=${ORDERS_TOPIC_ARN}"
fi
echo "========================================"
