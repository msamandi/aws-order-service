#!/usr/bin/env bash
###############################################################################
# LocalStack bootstrap – creates all AWS resources needed locally.
# This script runs automatically on LocalStack startup.
###############################################################################

set -euo pipefail

REGION="eu-west-2"
ENDPOINT="http://localhost:4566"
ACCOUNT_ID="000000000000"

echo "==> [LocalStack] Bootstrapping AWS resources..."

# ─── DynamoDB Table ───────────────────────────────────────────────────────────
echo "  Creating DynamoDB table: orders"
awslocal dynamodb create-table \
  --table-name orders \
  --attribute-definitions \
      AttributeName=PK,AttributeType=S \
      AttributeName=SK,AttributeType=S \
      AttributeName=customerId,AttributeType=S \
      AttributeName=createdAt,AttributeType=S \
  --key-schema \
      AttributeName=PK,KeyType=HASH \
      AttributeName=SK,KeyType=RANGE \
  --billing-mode PAY_PER_REQUEST \
  --global-secondary-indexes '[
    {
      "IndexName": "customer-index",
      "KeySchema": [
        {"AttributeName": "customerId", "KeyType": "HASH"},
        {"AttributeName": "createdAt",  "KeyType": "RANGE"}
      ],
      "Projection": {"ProjectionType": "ALL"}
    }
  ]' \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  2>/dev/null || echo "  Table already exists, skipping."

# ─── DynamoDB Outbox Table ───────────────────────────────────────────────────
echo "  Creating DynamoDB table: outbox-events"
awslocal dynamodb create-table \
  --table-name outbox-events \
  --attribute-definitions \
      AttributeName=eventId,AttributeType=S \
  --key-schema \
      AttributeName=eventId,KeyType=HASH \
  --billing-mode PAY_PER_REQUEST \
  --stream-specification StreamEnabled=true,StreamViewType=NEW_IMAGE \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  2>/dev/null || echo "  Table already exists, skipping."

# Enable TTL on the outbox table (records self-expire after 24h)
awslocal dynamodb update-time-to-live \
  --table-name outbox-events \
  --time-to-live-specification "Enabled=true,AttributeName=ttl" \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  2>/dev/null || true

# ─── SQS Dead-letter Queue ────────────────────────────────────────────────────
echo "  Creating SQS DLQ: orders-dlq"
DLQ_URL=$(awslocal sqs create-queue \
  --queue-name orders-dlq \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  --query 'QueueUrl' --output text 2>/dev/null || \
  awslocal sqs get-queue-url --queue-name orders-dlq --query 'QueueUrl' --output text)

DLQ_ARN=$(awslocal sqs get-queue-attributes \
  --queue-url "${DLQ_URL}" \
  --attribute-names QueueArn \
  --query 'Attributes.QueueArn' --output text \
  --region "${REGION}" --endpoint-url "${ENDPOINT}")

# ─── SQS Main Queue ───────────────────────────────────────────────────────────
echo "  Creating SQS queue: orders-queue"
TOPIC_ARN="arn:aws:sns:${REGION}:${ACCOUNT_ID}:orders-topic"

awslocal sqs create-queue \
  --queue-name orders-queue \
  --attributes "{
    \"VisibilityTimeout\": \"60\",
    \"RedrivePolicy\": \"{\\\"deadLetterTargetArn\\\":\\\"${DLQ_ARN}\\\",\\\"maxReceiveCount\\\":\\\"3\\\"}\"
  }" \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  2>/dev/null || echo "  Queue already exists, skipping."

QUEUE_URL=$(awslocal sqs get-queue-url --queue-name orders-queue \
  --query 'QueueUrl' --output text \
  --region "${REGION}" --endpoint-url "${ENDPOINT}")

QUEUE_ARN=$(awslocal sqs get-queue-attributes \
  --queue-url "${QUEUE_URL}" \
  --attribute-names QueueArn \
  --query 'Attributes.QueueArn' --output text \
  --region "${REGION}" --endpoint-url "${ENDPOINT}")

# ─── SNS Topic ────────────────────────────────────────────────────────────────
echo "  Creating SNS topic: orders-topic"
awslocal sns create-topic \
  --name orders-topic \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  2>/dev/null || echo "  Topic already exists, skipping."

# ─── SNS → SQS Subscription ──────────────────────────────────────────────────
# RawMessageDelivery=true: SNS delivers the raw message body directly to SQS
# (no JSON envelope wrapper) and preserves message attributes as SQS message
# attributes.  This allows trace headers (traceparent, X-Correlation-Id) set
# by the publisher to arrive as proper SQS message attributes that Spring Cloud
# AWS surfaces as MessageHeaders in the @SqsListener.
echo "  Subscribing SQS queue to SNS topic (RawMessageDelivery=true)"
awslocal sns subscribe \
  --topic-arn "${TOPIC_ARN}" \
  --protocol sqs \
  --notification-endpoint "${QUEUE_ARN}" \
  --attributes '{"RawMessageDelivery":"true"}' \
  --region "${REGION}" \
  --endpoint-url "${ENDPOINT}" \
  2>/dev/null || echo "  Subscription already exists, skipping."

echo "==> [LocalStack] Bootstrap complete!"
echo "    DynamoDB table  : orders"
echo "    DynamoDB table  : outbox-events (streams enabled, TTL on ttl attribute)"
echo "    SQS queue URL   : ${QUEUE_URL}"
echo "    SQS DLQ URL     : ${DLQ_URL}"
echo "    SNS topic ARN   : ${TOPIC_ARN}"
