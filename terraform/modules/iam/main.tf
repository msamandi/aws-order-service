###############################################################################
# IAM – Role and policies for the Order Service
#
# Follows least-privilege: only the permissions the service actually needs.
###############################################################################

# ─── Trust policy ─────────────────────────────────────────────────────────────
data "aws_iam_policy_document" "assume_role" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com", "ecs-tasks.amazonaws.com"]
    }
  }

  # Local dev only: allow named IAM users to assume this role via a named profile.
  # Kept empty in staging/prod — pass dev_user_arns only in the dev environment.
  dynamic "statement" {
    for_each = length(var.dev_user_arns) > 0 ? [1] : []
    content {
      sid     = "LocalDevAssumeRole"
      actions = ["sts:AssumeRole"]
      principals {
        type        = "AWS"
        identifiers = var.dev_user_arns
      }
    }
  }
}

resource "aws_iam_role" "order_service" {
  name               = var.role_name
  assume_role_policy = data.aws_iam_policy_document.assume_role.json

  tags = merge(var.tags, {
    Name        = var.role_name
    Environment = var.environment
    ManagedBy   = "terraform"
  })
}

# ─── DynamoDB permissions ──────────────────────────────────────────────────────
#
# The Spring Boot app needs TransactWriteItems to atomically write an Order
# and an OutboxEvent in a single call.  Both table ARNs are included.
data "aws_iam_policy_document" "dynamodb" {
  statement {
    sid    = "DynamoDBCRUD"
    effect = "Allow"
    actions = [
      "dynamodb:GetItem",
      "dynamodb:PutItem",
      "dynamodb:UpdateItem",
      "dynamodb:DeleteItem",
      "dynamodb:Query",
      "dynamodb:Scan",
      "dynamodb:BatchGetItem",
      "dynamodb:BatchWriteItem",
      "dynamodb:DescribeTable",
      # TransactWriteItems is required by OutboxEventRepository.saveOrderWithOutboxEvent()
      # which atomically writes to both the orders table and the outbox-events table.
      "dynamodb:TransactWriteItems",
    ]
    resources = [
      var.dynamodb_table_arn,
      "${var.dynamodb_table_arn}/index/*",
      # The outbox table must also be included so TransactWriteItems can write to it.
      var.outbox_table_arn,
    ]
  }
}

# ─── Lambda DynamoDB Streams permissions ──────────────────────────────────────
#
# The Lambda function needs to read from the DynamoDB Stream on the outbox table.
# This is a separate policy attached to a separate Lambda role (see lambda_role below).
data "aws_iam_policy_document" "lambda_streams" {
  statement {
    sid    = "DynamoDBStreamsRead"
    effect = "Allow"
    actions = [
      "dynamodb:GetRecords",
      "dynamodb:GetShardIterator",
      "dynamodb:DescribeStream",
      "dynamodb:ListStreams",
    ]
    resources = [var.outbox_stream_arn]
  }
}

# ─── Lambda SNS publish permission ────────────────────────────────────────────
data "aws_iam_policy_document" "lambda_sns" {
  statement {
    sid    = "SNSPublishFromLambda"
    effect = "Allow"
    actions = [
      "sns:Publish",
      "sns:GetTopicAttributes",
    ]
    resources = [var.sns_topic_arn]
  }
}

# ─── Lambda DLQ send permission ───────────────────────────────────────────────
data "aws_iam_policy_document" "lambda_dlq" {
  statement {
    sid    = "SQSSendToDLQ"
    effect = "Allow"
    actions = ["sqs:SendMessage"]
    resources = [var.lambda_dlq_arn]
  }
}

# ─── Lambda IAM role ──────────────────────────────────────────────────────────
#
# Separate role for the Lambda — principle of least privilege means the Lambda
# does not inherit the Spring Boot service's SQS consumer permissions, and the
# Spring Boot service does not get DynamoDB Streams read access.

data "aws_iam_policy_document" "lambda_assume_role" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["lambda.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "outbox_lambda" {
  name               = "${var.role_name}-outbox-lambda"
  assume_role_policy = data.aws_iam_policy_document.lambda_assume_role.json

  tags = merge(var.tags, {
    Name        = "${var.role_name}-outbox-lambda"
    ManagedBy   = "terraform"
  })
}

resource "aws_iam_policy" "lambda_streams" {
  name   = "${var.role_name}-lambda-streams"
  policy = data.aws_iam_policy_document.lambda_streams.json
}

resource "aws_iam_policy" "lambda_sns" {
  name   = "${var.role_name}-lambda-sns"
  policy = data.aws_iam_policy_document.lambda_sns.json
}

resource "aws_iam_policy" "lambda_dlq" {
  name   = "${var.role_name}-lambda-dlq"
  policy = data.aws_iam_policy_document.lambda_dlq.json
}

resource "aws_iam_role_policy_attachment" "lambda_streams" {
  role       = aws_iam_role.outbox_lambda.name
  policy_arn = aws_iam_policy.lambda_streams.arn
}

resource "aws_iam_role_policy_attachment" "lambda_sns" {
  role       = aws_iam_role.outbox_lambda.name
  policy_arn = aws_iam_policy.lambda_sns.arn
}

resource "aws_iam_role_policy_attachment" "lambda_dlq" {
  role       = aws_iam_role.outbox_lambda.name
  policy_arn = aws_iam_policy.lambda_dlq.arn
}

# Lambda also needs CloudWatch Logs for its own log group.
resource "aws_iam_role_policy_attachment" "lambda_cloudwatch" {
  role       = aws_iam_role.outbox_lambda.name
  policy_arn = aws_iam_policy.cloudwatch.arn
}

resource "aws_iam_policy" "dynamodb" {
  name   = "${var.role_name}-dynamodb"
  policy = data.aws_iam_policy_document.dynamodb.json
}

resource "aws_iam_role_policy_attachment" "dynamodb" {
  role       = aws_iam_role.order_service.name
  policy_arn = aws_iam_policy.dynamodb.arn
}

# ─── SQS permissions ──────────────────────────────────────────────────────────
data "aws_iam_policy_document" "sqs" {
  statement {
    sid    = "SQSConsume"
    effect = "Allow"
    actions = [
      "sqs:ReceiveMessage",
      "sqs:DeleteMessage",
      "sqs:GetQueueUrl",          # ← add this
      "sqs:GetQueueAttributes",
      "sqs:ChangeMessageVisibility",
    ]
    resources = [var.sqs_queue_arn, var.sqs_dlq_arn]
  }
}

resource "aws_iam_policy" "sqs" {
  name   = "${var.role_name}-sqs"
  policy = data.aws_iam_policy_document.sqs.json
}

resource "aws_iam_role_policy_attachment" "sqs" {
  role       = aws_iam_role.order_service.name
  policy_arn = aws_iam_policy.sqs.arn
}

# ─── SNS publish permission ────────────────────────────────────────────────────
data "aws_iam_policy_document" "sns" {
  statement {
    sid    = "SNSPublish"
    effect = "Allow"
    actions = [
      "sns:Publish",
      "sns:GetTopicAttributes",
    ]
    resources = [var.sns_topic_arn]
  }
}

resource "aws_iam_policy" "sns" {
  name   = "${var.role_name}-sns"
  policy = data.aws_iam_policy_document.sns.json
}

resource "aws_iam_role_policy_attachment" "sns" {
  role       = aws_iam_role.order_service.name
  policy_arn = aws_iam_policy.sns.arn
}

# ─── CloudWatch Logs (for ECS / EC2 application logs) ─────────────────────────
data "aws_iam_policy_document" "cloudwatch" {
  statement {
    sid    = "CloudWatchLogs"
    effect = "Allow"
    actions = [
      "logs:CreateLogGroup",
      "logs:CreateLogStream",
      "logs:PutLogEvents",
      "logs:DescribeLogStreams",
    ]
    resources = ["arn:aws:logs:*:*:*"]
  }
}

resource "aws_iam_policy" "cloudwatch" {
  name   = "${var.role_name}-cloudwatch"
  policy = data.aws_iam_policy_document.cloudwatch.json
}

resource "aws_iam_role_policy_attachment" "cloudwatch" {
  role       = aws_iam_role.order_service.name
  policy_arn = aws_iam_policy.cloudwatch.arn
}

# ─── Instance profile (needed when running on EC2) ────────────────────────────
resource "aws_iam_instance_profile" "order_service" {
  name = "${var.role_name}-profile"
  role = aws_iam_role.order_service.name
}
