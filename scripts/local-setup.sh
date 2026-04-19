#!/usr/bin/env bash
###############################################################################
# local-setup.sh – start LocalStack and bootstrap AWS resources for local dev
###############################################################################

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(dirname "${SCRIPT_DIR}")"

echo "========================================"
echo " AWS Order Service – Local Setup"
echo "========================================"

# ─── Prerequisite checks ──────────────────────────────────────────────────────
command -v docker        &>/dev/null || { echo "ERROR: docker is required"; exit 1; }
command -v docker-compose &>/dev/null || \
  docker compose version &>/dev/null || { echo "ERROR: docker compose is required"; exit 1; }
command -v mvn           &>/dev/null || { echo "ERROR: maven is required"; exit 1; }

# ─── Start LocalStack ─────────────────────────────────────────────────────────
echo ""
echo "--> Starting LocalStack..."
cd "${ROOT_DIR}"
docker compose -f docker/docker-compose.yml up -d localstack

echo "--> Waiting for LocalStack to be healthy..."
for i in $(seq 1 30); do
  if curl -sf http://localhost:4566/_localstack/health | grep -q '"dynamodb": "available"'; then
    echo "    LocalStack is ready!"
    break
  fi
  echo "    Attempt ${i}/30 – waiting..."
  sleep 3
done

# ─── Print connection info ────────────────────────────────────────────────────
echo ""
echo "========================================"
echo " LocalStack running at: http://localhost:4566"
echo " AWS resources bootstrapped (see docker/localstack-init/01-bootstrap.sh)"
echo ""
echo " Run the application with:"
echo "   mvn spring-boot:run -pl aws-order-service \\"
echo "     -Dspring-boot.run.arguments='--spring.profiles.active=local'"
echo ""
echo " Or via IDE: set VM arg  -Dspring.profiles.active=local"
echo "========================================"
