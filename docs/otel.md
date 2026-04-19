# OpenTelemetry Collector (ADOT) — local setup

This document explains how to run a local OpenTelemetry Collector (ADOT) that receives OTLP traces from the app and forwards them to AWS X‑Ray.

Prerequisites
- Docker installed and running.
- AWS credentials available locally (either in `~/.aws` or via environment variables).

Example collector config (repo root: `otel-collector-config.yaml`)
```yaml
receivers:
  otlp:
    protocols:
      grpc:
        endpoint: 0.0.0.0:4317

processors:
  batch:
    timeout: 5s

exporters:
  awsxray: {}

service:
  pipelines:
    traces:
      receivers: [otlp]
      processors: [batch]
      exporters: [awsxray]
```

Run the collector (recommended)
1. Start the collector using the helper script:

```bash
# make script executable once
chmod +x scripts/run-collector.sh
# start the collector (binds port 4317)
./scripts/run-collector.sh
```

2. Alternatively run manually (explicit credentials):

```bash
# Use either your ~/.aws mounted or pass env vars
docker run --rm -p 4317:4317 \
  -v "${PWD}/otel-collector-config.yaml":/otel-local-config.yaml \
  -v ~/.aws:/root/.aws:ro \
  -e AWS_PROFILE=default \
  -e AWS_REGION=eu-west-2 \
  -e AWS_SHARED_CREDENTIALS_FILE=/root/.aws/credentials \
  -e AWS_CONFIG_FILE=/root/.aws/config \
  public.ecr.aws/aws-observability/aws-otel-collector:v0.47.0 \
  --config /otel-local-config.yaml
```

3. If you prefer to pass credentials via environment variables (less secure):

```bash
docker run --rm -p 4317:4317 \
  -v "${PWD}/otel-collector-config.yaml":/otel-local-config.yaml \
  -e AWS_REGION=eu-west-2 \
  -e AWS_ACCESS_KEY_ID=... \
  -e AWS_SECRET_ACCESS_KEY=... \
  public.ecr.aws/aws-observability/aws-otel-collector:v0.47.0 \
  --config /otel-local-config.yaml
```

Verify
- Collector logs should show OTLP receiver started and pipelines started.
- Run the app pointing at `http://localhost:4317` and generate a request; check AWS X‑Ray for traces.

Troubleshooting
- If collector errors with IMDS/GetRegion, ensure `AWS_REGION` is set or `exporters.awsxray.region` is present in the config.
- If your `~/.aws` uses SSO or `credential_process`, prefer creating a small static credentials file for testing or pass env vars.

Security
- Do not commit credentials to the repo. Use `~/.aws` or environment variables and rotate keys if accidentally exposed.

