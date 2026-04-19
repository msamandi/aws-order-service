variable "role_name" {
  description = "IAM role name for the order service"
  type        = string
}

variable "environment" {
  type = string
}

variable "dynamodb_table_arn" {
  description = "ARN of the DynamoDB orders table"
  type        = string
}

variable "sqs_queue_arn" {
  description = "ARN of the SQS orders queue"
  type        = string
}

variable "sqs_dlq_arn" {
  description = "ARN of the SQS dead-letter queue"
  type        = string
}

variable "sns_topic_arn" {
  description = "ARN of the SNS orders topic"
  type        = string
}

# ── Outbox / Lambda additions ──────────────────────────────────────────────────

variable "outbox_table_arn" {
  description = "ARN of the DynamoDB outbox-events table (app needs TransactWriteItems)"
  type        = string
}

variable "outbox_stream_arn" {
  description = "ARN of the DynamoDB Stream on the outbox-events table (Lambda needs read access)"
  type        = string
}

variable "lambda_dlq_arn" {
  description = "ARN of the SQS DLQ for failed Lambda batches"
  type        = string
}

variable "tags" {
  type    = map(string)
  default = {}
}

variable "dev_user_arns" {
  description = "IAM user ARNs allowed to assume this role locally (dev only — empty in prod)"
  type        = list(string)
  default     = []
}
