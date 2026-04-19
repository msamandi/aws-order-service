###############################################################################
# Lambda – Outbox Publisher
#
# Reads DynamoDB Streams on the outbox-events table and publishes to SNS.
#
# Packaging strategy:
#   1. null_resource runs `npm ci --omit=dev` whenever package.json changes.
#      It only installs dependencies — it does NOT create the zip.
#   2. archive_file data source zips the directory after npm ci completes.
#      Because archive_file depends_on null_resource, Terraform defers the
#      data source to apply time, so the hash it computes matches the zip it
#      creates — eliminating the "inconsistent final plan" error that occurs
#      when filebase64sha256() is evaluated at plan time but the zip changes
#      during apply.
###############################################################################

# ─── Step 1: install npm dependencies ────────────────────────────────────────

resource "null_resource" "npm_install" {
  triggers = {
    # Re-run npm ci whenever package.json changes (lock-file driven install).
    package_json = filesha256("${path.root}/../lambda/outbox-publisher/package.json")
  }

  provisioner "local-exec" {
    working_dir = "${path.root}/../lambda/outbox-publisher"
    command     = "npm ci --omit=dev"
  }
}

# ─── Step 2: zip the source directory ────────────────────────────────────────
#
# archive_file is a data source, but depends_on null_resource.npm_install
# forces Terraform to defer it to apply time (after npm ci has run).
# The hash it produces is therefore always consistent with the zip on disk.

data "archive_file" "lambda_zip" {
  type        = "zip"
  source_dir  = "${path.root}/../lambda/outbox-publisher"
  output_path = "${path.root}/../lambda/outbox-publisher.zip"
  excludes    = ["*.test.js", "*.test.ts"]

  depends_on = [null_resource.npm_install]
}

# ─── Lambda function ──────────────────────────────────────────────────────────

resource "aws_lambda_function" "outbox_publisher" {
  function_name = var.function_name
  description   = "Reads DynamoDB Streams on the outbox-events table and publishes OrderEvents to SNS"

  # Runtime: Node.js 20.x — long-term support, available in all AWS regions.
  runtime = "nodejs20.x"
  handler = "index.handler"

  # filename and source_code_hash both come from archive_file, so they are
  # always in sync — no more "inconsistent final plan" errors.
  filename         = data.archive_file.lambda_zip.output_path
  source_code_hash = data.archive_file.lambda_zip.output_base64sha256

  # IAM role with least-privilege: DynamoDB Streams read + SNS publish.
  role = var.lambda_role_arn

  # Memory and timeout: each batch is small (≤100 records) and each record
  # is a single SNS publish call (~10ms).  128MB / 30s is very generous.
  memory_size = 128
  timeout     = 30

  # Environment variables injected at deploy time from Terraform outputs.
  environment {
    variables = {
      SNS_TOPIC_ARN = var.sns_topic_arn
    }
  }

  tags = merge(var.tags, {
    Name        = var.function_name
    Environment = var.environment
    ManagedBy   = "terraform"
  })
}

# ─── DynamoDB Streams event source mapping ────────────────────────────────────
#
# Wires the outbox-events DynamoDB Stream to the Lambda.
#
# Key settings:
#   starting_position = TRIM_HORIZON → process all existing records in the
#     stream first (catches any events written before the Lambda was deployed).
#     Use LATEST in production if you don't want to replay old events on deploy.
#
#   bisect_batch_on_function_error = true → if the Lambda returns a non-empty
#     batchItemFailures list, Lambda bisects the batch and retries the smaller
#     half. Combined with ReportBatchItemFailures (function_response_types),
#     this prevents a single bad record from blocking the entire shard.
#
#   maximum_retry_attempts = 3 → after 3 failures, the record is discarded
#     (or sent to the DLQ if configured). Set to -1 for infinite retries.
#
#   destination_config → failed batches are forwarded to the Lambda DLQ SQS
#     queue so you can inspect and replay them manually.

resource "aws_lambda_event_source_mapping" "outbox_stream" {
  event_source_arn  = var.outbox_stream_arn
  function_name     = aws_lambda_function.outbox_publisher.arn
  starting_position = "TRIM_HORIZON"
  batch_size        = 100

  # Enable partial batch failure reporting.
  # The Lambda handler returns { batchItemFailures: [...] } for records that
  # fail, so only those records are retried — not the entire batch.
  function_response_types = ["ReportBatchItemFailures"]

  bisect_batch_on_function_error = true
  maximum_retry_attempts         = 3

  # Forward poisoned batches to a DLQ for manual inspection and replay.
  destination_config {
    on_failure {
      destination_arn = var.lambda_dlq_arn
    }
  }
}

# ─── CloudWatch Log Group ─────────────────────────────────────────────────────
#
# Explicitly create the log group so Terraform manages its lifecycle and
# we can set a retention policy. Without this, Lambda creates the group
# automatically with no expiry (logs accumulate indefinitely).

resource "aws_cloudwatch_log_group" "outbox_publisher" {
  name              = "/aws/lambda/${var.function_name}"
  retention_in_days = var.log_retention_days

  tags = merge(var.tags, {
    Name        = "/aws/lambda/${var.function_name}"
    Environment = var.environment
    ManagedBy   = "terraform"
  })
}

# ─── CloudWatch Alarm: Lambda errors ─────────────────────────────────────────
#
# Alert when the Lambda has 1 or more errors in a 5-minute window.
# Wire var.alarm_sns_topic_arn to an ops notification topic (e.g. PagerDuty).

resource "aws_cloudwatch_metric_alarm" "lambda_errors" {
  alarm_name          = "${var.function_name}-errors"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = "Errors"
  namespace           = "AWS/Lambda"
  period              = 300
  statistic           = "Sum"
  threshold           = 1
  alarm_description   = "Outbox publisher Lambda has errors — check /aws/lambda/${var.function_name}"
  treat_missing_data  = "notBreaching"

  dimensions = {
    FunctionName = aws_lambda_function.outbox_publisher.function_name
  }

  alarm_actions = var.alarm_sns_topic_arn != "" ? [var.alarm_sns_topic_arn] : []
}
