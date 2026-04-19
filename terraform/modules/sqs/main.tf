###############################################################################
# SQS – Dead-letter queue + main queue
# Receives messages fanned out from the SNS topic.
###############################################################################

# ─── Dead-letter queue ───────────────────────────────────────────────────────
resource "aws_sqs_queue" "dlq" {
  name                       = var.dlq_name
  message_retention_seconds  = 1209600  # 14 days – max, for investigation
  kms_master_key_id          = "alias/aws/sqs"

  tags = merge(var.tags, {
    Name        = var.dlq_name
    Environment = var.environment
    ManagedBy   = "terraform"
    Role        = "dead-letter-queue"
  })
}

# ─── Main orders queue ────────────────────────────────────────────────────────
resource "aws_sqs_queue" "orders" {
  name                       = var.queue_name
  visibility_timeout_seconds = var.visibility_timeout_seconds
  message_retention_seconds  = var.message_retention_seconds
  kms_master_key_id          = "alias/aws/sqs"

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq.arn
    maxReceiveCount     = var.max_receive_count
  })

  tags = merge(var.tags, {
    Name        = var.queue_name
    Environment = var.environment
    ManagedBy   = "terraform"
    Role        = "main-queue"
  })
}

# ─── Queue policy – allow SNS to send ────────────────────────────────────────
resource "aws_sqs_queue_policy" "orders_allow_sns" {
  queue_url = aws_sqs_queue.orders.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "AllowSNSPublish"
        Effect    = "Allow"
        Principal = { Service = "sns.amazonaws.com" }
        Action    = "sqs:SendMessage"
        Resource  = aws_sqs_queue.orders.arn
        Condition = {
          ArnEquals = {
            "aws:SourceArn" = var.sns_topic_arn
          }
        }
      }
    ]
  })
}
