#!/usr/bin/env bash
# Run the ADOT Collector locally with the example config in the project root.
# Edit AWS_REGION and credentials handling as appropriate for your environment.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CONFIG="$ROOT_DIR/otel-collector-config.yaml"

if [ ! -f "$CONFIG" ]; then
  echo "Missing $CONFIG. Create it from docs/otel.md or the example in this repo." >&2
  exit 1
fi

# Recommended: mount your ~/.aws rather than passing secrets on the CLI
# This assumes your ~/.aws contains a static [default] profile (no SSO/credential_process)

AWS_REGION=${AWS_REGION:-eu-west-2}

docker run --rm -p 4317:4317 \
  -v "$CONFIG":/otel-local-config.yaml \
  -v ~/.aws:/root/.aws:ro \
  -e AWS_PROFILE=${AWS_PROFILE:-default} \
  -e AWS_REGION=$AWS_REGION \
  -e AWS_SHARED_CREDENTIALS_FILE=/root/.aws/credentials \
  -e AWS_CONFIG_FILE=/root/.aws/config \
  public.ecr.aws/aws-observability/aws-otel-collector:v0.47.0 \
  --config /otel-local-config.yaml

