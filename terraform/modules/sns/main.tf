###############################################################################
# SNS – Orders topic with SQS fan-out subscription
###############################################################################

resource "aws_sns_topic" "orders" {
  name              = var.topic_name
  kms_master_key_id = "alias/aws/sns"

  tags = merge(var.tags, {
    Name        = var.topic_name
    Environment = var.environment
    ManagedBy   = "terraform"
  })
}

# ─── Topic policy – restrict publish to this account ─────────────────────────
resource "aws_sns_topic_policy" "orders" {
  arn = aws_sns_topic.orders.arn

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "AllowPublishFromThisAccount"
        Effect    = "Allow"
        Principal = { AWS = "*" }
        Action    = "sns:Publish"
        Resource  = aws_sns_topic.orders.arn
        Condition = {
          StringEquals = {
            "AWS:SourceAccount" = data.aws_caller_identity.current.account_id
          }
        }
      }
    ]
  })
}

data "aws_caller_identity" "current" {}

# ─── SQS subscription ────────────────────────────────────────────────────────
resource "aws_sns_topic_subscription" "orders_to_sqs" {
  topic_arn            = aws_sns_topic.orders.arn
  protocol             = "sqs"
  endpoint             = var.sqs_queue_arn
  raw_message_delivery = true    # deliver raw payload + message attributes so the SQS
                                 # consumer receives traceparent/X-Correlation-Id as native
                                 # SQS message attributes (no SNS envelope parsing needed)
}
